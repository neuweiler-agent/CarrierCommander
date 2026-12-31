/*
 * Copyright (c) 2015, Michael Neuweiler
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice, this
 *   list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 *
 * * Neither the name of CarrierCommander nor the names of its
 *   contributors may be used to endorse or promote products derived from
 *   this software without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
 * FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
 * DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
 * SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
 * CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
 * OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
 * OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 *
 */

package net.carriercommander.network.host;

import com.jme3.network.Filter;
import com.jme3.network.HostedConnection;
import com.jme3.network.Server;
import net.carriercommander.network.NetworkConstants;
import net.carriercommander.network.Utils;
import net.carriercommander.network.combat.HealthModel;
import net.carriercommander.network.messages.MessageHit;
import net.carriercommander.network.messages.MessagePlayerUpdate;
import net.carriercommander.network.model.player.GameItemData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;

/**
 * Relays player item updates from their owner to everybody else and validates
 * that a client only sends data for its own connection.
 */
public class PlayerManager {

        private static final Logger logger = LoggerFactory.getLogger(PlayerManager.class);

        private final Server server;
        private final Set<Integer> knownPlayers = ConcurrentHashMap.newKeySet();

        /**
         * Health the host accepted per player and item (COMBAT-3), so late joiners
         * see the real health and a forged repair is capped.
         */
        private final Map<Integer, Map<String, ItemHealth>> healths = new ConcurrentHashMap<>();

        private BiConsumer<Integer, List<GameItemData>> cache;
        /** Notified with the item data whose health the host just accepted. */
        private BiConsumer<Integer, GameItemData> healthListener;

        public PlayerManager(Server server) {
                this.server = server;
        }

        public Set<Integer> getKnownPlayers() {
                return Set.copyOf(knownPlayers);
        }

        /**
         * Register a callback invoked with the relayed item data of a player so
         * the session manager can keep its host-side cache fresh and hand late
         * joiners a full world snapshot (NET-8).
         */
        public void setUpdateCacheListener(BiConsumer<Integer, List<GameItemData>> listener) {
                this.cache = listener;
        }

        public void addPlayer(int playerId) {
                knownPlayers.add(playerId);
        }

        public void removePlayer(int playerId) {
                knownPlayers.remove(playerId);
        }

        /**
         * Relay an update without hit bookkeeping: the hits of the message go
         * out as reported. Used by callers which filter them themselves.
         */
        public void updatePlayer(int playerId, MessagePlayerUpdate messagePlayerUpdate) {
                updatePlayer(playerId, messagePlayerUpdate, null);
        }

        /**
         * Validate and relay an update. The host is deliberately a relay, not
         * the authority (yet): it checks that the sender owns the connection
         * it claims to be, then broadcasts to everybody except the sender.
         * The relayed payload is also cached per player so the host can hand
         * late joiners a full world snapshot (NET-8).
         *
         * <p>Hits are filtered by the session before they go out, so a hit of
         * an earlier game and a repeated hit are not broadcast again; the
         * {@link SessionManager} keeps that bookkeeping.</p>
         *
         * @param hitFilter removes the hits which this session already saw
         */
        public void updatePlayer(int playerId, MessagePlayerUpdate messagePlayerUpdate,
                        UnaryOperator<List<MessageHit>> hitFilter) {
                if (playerId != messagePlayerUpdate.getPlayerId()) {
                        logger.error("player {} is trying to send data for player {}", playerId, messagePlayerUpdate.getPlayerId());
                        return;
                }
                if (!knownPlayers.contains(playerId)) {
                        logger.warn("update from unknown player {} - registering", playerId);
                        knownPlayers.add(playerId);
                }
                // the health the owner reports is accepted first: the cache the
                // session keeps for late joiners and the listeners read it
                // (COMBAT-3)
                List<GameItemData> itemData = messagePlayerUpdate.getItemData();
                if (itemData != null) {
                        for (GameItemData data : itemData) {
                                ItemHealth accepted = recordHealth(playerId, data);
                                if (accepted != null) {
                                        // the correction travels on, so everybody
                                        // else sees the health the host accepted
                                        data.setHealth(accepted.health(), accepted.maxHealth());
                                }
                        }
                }
                // the hits are filtered once, here: a hit of an earlier game and
                // a repeat of a hit which already went out must not be broadcast
                // a second time. A message which only carries hits still has to
                // reach everybody, so it is not dropped for having no items.
                List<MessageHit> reported = messagePlayerUpdate.getHits() == null
                                ? List.of()
                                : Utils.serializableHits(messagePlayerUpdate.getHits());
                // the session sees the normalized hits and hands back the very
                // instances it accepted, so a hit which was relayed once is
                // dropped on the repeat even though the message was re-sent
                List<MessageHit> relayed;
                try {
                        relayed = hitFilter == null ? reported : hitFilter.apply(reported);
                } catch (RuntimeException e) {
                        logger.error("hit filter failed for player {} - relaying {} hits unfiltered",
                                        playerId, reported.size(), e);
                        relayed = reported;
                }
                messagePlayerUpdate.setHits(relayed);
                boolean hasItems = itemData != null && !itemData.isEmpty();
                if (hasItems && cache != null) {
                        cache.accept(playerId, itemData);
                }
                if (hasItems || !relayed.isEmpty()) {
                        server.broadcast(relayFilter(playerId), messagePlayerUpdate);
                }
        }

        /**
         * The connections {@link #updatePlayer} relays a message to: everybody
         * but the owner.
         */
        private static Filter<HostedConnection> relayFilter(int playerId) {
                return connection -> connection.getId() != playerId;
        }

        /**
         * Adopt the health a client reports for its own items (COMBAT-3),
         * clamping what a forged update may claim, and hand the accepted value
         * to the listener so the cached state carries it to everybody else.
         *
         * @return the health the host accepted for the item
         */
        public ItemHealth recordHealth(int playerId, GameItemData itemData) {
                if (itemData == null) {
                        return null;
                }
                ItemHealth accepted = validate(playerId, itemData);
                if (accepted != null) {
                        healths.computeIfAbsent(playerId, id -> new ConcurrentHashMap<>())
                                        .put(itemData.getId(), accepted);
                        if (healthListener != null) {
                                healthListener.accept(playerId, itemData);
                        }
                }
                return accepted;
        }

        /** Notified with the item data whose health the host just accepted. */
        public void setHealthListener(BiConsumer<Integer, GameItemData> listener) {
                this.healthListener = listener;
        }

        /**
         * Authoritative health of one item (COMBAT-3), as last reported by its
         * owner and accepted by the host.
         */
        public record ItemHealth(int health, int maxHealth) {
        }

        /**
         * Adopt the health a client reports for its own items (COMBAT-3).
         *
         * <p>The owner is authoritative for the health of its items: it is the one
         * which sees the hits landing on them and it is the one which replicates
         * the number. The host accepts the report as long as it is a plausible
         * change - the ceiling stays what the item type prescribes and the health
         * never jumps up on its own - and stores it, so a late joiner receives the
         * real value instead of a freshly spawned full-health item.</p>
         *
         * <p>A client which tries to give its own carrier more health than the
         * model allows is corrected by the host and the correction is replicated,
         * so the advantage it would gain is capped.</p>
         */
        private ItemHealth validate(int playerId, GameItemData itemData) {
                HealthModel model = HealthModel.of(itemData.getType());
                if (model == null) {
                        // an item we cannot model (unknown type) is taken as reported
                        return null;
                }
                int maxHealth = model.getMaxHealth();
                if (itemData.getMaxHealth() > 0 && itemData.getMaxHealth() != maxHealth) {
                        logger.warn("player {} reports max health {} for {} - the model says {}",
                                playerId, itemData.getMaxHealth(), itemData.getId(), maxHealth);
                }
                int reported = Math.clamp(itemData.getHealth(), 0, maxHealth);
                Map<String, ItemHealth> perPlayer = healths.get(playerId);
                ItemHealth previous = perPlayer == null ? null : perPlayer.get(itemData.getId());
                if (previous != null && reported > previous.health()) {
                        // only a repair may raise the health; anything else is a forged update
                        if (reported - previous.health() > NetworkConstants.REPAIR_PER_UPDATE) {
                                logger.warn("player {} reports {} -> {} health for {} - clamping",
                                        playerId, previous.health(), reported, itemData.getId());
                                reported = Math.min(reported, previous.health() + NetworkConstants.REPAIR_PER_UPDATE);
                        }
                }
                return new ItemHealth(reported, maxHealth);
        }

        /** Health the host last accepted for an item of a player. */
        public ItemHealth getHealth(int playerId, String itemId) {
                Map<String, ItemHealth> perPlayer = healths.get(playerId);
                return perPlayer == null ? null : perPlayer.get(itemId);
        }

        /** Drop the health bookkeeping of a player which disconnected. */
        public void removePlayerHealth(int playerId) {
                healths.remove(playerId);
        }

}
