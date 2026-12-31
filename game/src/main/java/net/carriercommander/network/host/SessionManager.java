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

import com.jme3.math.Vector3f;
import com.jme3.network.HostedConnection;
import com.jme3.network.Server;
import net.carriercommander.network.NetworkConstants;
import net.carriercommander.network.Utils;
import net.carriercommander.network.messages.MessageGameStart;
import net.carriercommander.network.messages.MessageHit;
import net.carriercommander.network.messages.MessageInitPlayer;
import net.carriercommander.network.messages.MessagePlayerAdded;
import net.carriercommander.network.messages.MessagePlayerRemoved;
import net.carriercommander.network.messages.MessagePlayerState;
import net.carriercommander.network.messages.MessagePlayerUpdate;
import net.carriercommander.network.model.config.GameConfig;
import net.carriercommander.network.model.config.GameType;
import net.carriercommander.network.model.config.PlayerConfig;
import net.carriercommander.network.model.player.GameItemData;
import net.carriercommander.network.model.player.PlayerState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Authoritative game session on the host: tracks connected players, assigns
 * start positions from the selected {@link GameType} and starts the game once
 * all expected players have signalled ready.
 *
 * <p>All methods may be called from the jme3 networking threads, so the
 * internal state is a {@link ConcurrentHashMap}.</p>
 */
public class SessionManager {

        private static final Logger logger = LoggerFactory.getLogger(SessionManager.class);

        /** fallback start positions used while no game type defines player configs */
        private static final Vector3f FALLBACK_START = new Vector3f(300, 0, 1700);
        private static final float FALLBACK_SPACING = 300;

        private final Server server;
        /**
         * Relays the item updates of the players and keeps the health bookkeeping
         * the session needs, so a departed player's cache does not outlive it.
         */
        private PlayerManager playerManager;
        private final GameConfig gameConfig;
        private final GameType gameType;
        private final int minimumPlayers;

        private final Map<Integer, SessionPlayer> players = new ConcurrentHashMap<>();
        /** slot -> player id of everyone holding a start slot (ready or not) */
        private final Map<Integer, Integer> slots = new ConcurrentHashMap<>();
        private volatile boolean started = false;
        /** id of the running session, bumped on every start */
        private volatile int sessionId;

        /**
         * Latest replicated state per player id, maintained by the host so
         * late joiners get a full world snapshot (NET-8).
         */
        private final Map<Integer, PlayerState> playerStates = new ConcurrentHashMap<>();

        /**
         * Hits already relayed (attacker, target, weapon, session), least
         * recently used first, so a sender which repeats a hit is not applied
         * twice (COMBAT-1) without the set growing without bound.
         */
        private final Set<String> relayedHits = Collections.newSetFromMap(
                        Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true)));

        /**
         * Keys of the hits the very last filtered update handed back, so a
         * sender which repeats the same hit in the next tick is recognized as
         * a repeat even though {@link #filterRelayedHits} itself is pure.
         */
        private volatile Set<String> lastRelayedKeys = Set.of();

        public SessionManager(Server server, GameConfig gameConfig, GameType gameType, int minimumPlayers) {
                this.server = server;
                this.gameConfig = gameConfig;
                this.gameType = gameType;
                this.minimumPlayers = Math.max(minimumPlayers, 1);
        }

        /**
         * Session manager for a freshly created {@link PlayerManager}: wires the
         * pair so the relay knows which session filters its hits and the health
         * the host accepted, and the session can drop the bookkeeping of a
         * departed player. Production wiring is the single place which has to
         * know both halves exist.
         */
        public static SessionManager withPlayerManager(Server server, GameConfig gameConfig,
                        GameType gameType, int minimumPlayers, PlayerManager playerManager) {
                SessionManager sessionManager = new SessionManager(server, gameConfig, gameType, minimumPlayers);
                sessionManager.setPlayerManager(playerManager);
                return sessionManager;
        }

        /** Called when a new connection is established. Sends the player its init data. */
        public void playerConnected(HostedConnection connection) {
                int id = connection.getId();
                players.put(id, new SessionPlayer(id));
                logger.info("session: player {} connected ({} players in session)", id, players.size());
                connection.send(new MessagePlayerAdded(id));
                connection.send(buildInitMessage(id, connection));
                // if the game is already running, hand the newcomer a world snapshot
                // of every other player so it sees the whole world instead of an empty ocean (NET-8)
                sendPlayerStates(id);
        }

        /**
         * Set so the session can drop the health bookkeeping of a departed
         * player and so the item relay reports the health values the host
         * accepted.
         */
        public void setPlayerManager(PlayerManager playerManager) {
                this.playerManager = playerManager;
                if (playerManager != null) {
                        // the item relay of a player is also where its health is
                        // accepted, so the session caches the accepted value
                        playerManager.setHealthListener((id, itemData) -> {
                                if (started) {
                                        cacheAcceptedHealth(id, itemData);
                                        pushPlayerState(playerStates.get(id));
                                }
                        });
                }
        }

        /** Called when a connection is lost. */
        public void playerDisconnected(int id) {
                players.remove(id);
                playerStates.remove(id);
                slots.values().removeIf(playerId -> playerId == id);
                if (playerManager != null) {
                        playerManager.removePlayerHealth(id);
                }
                logger.info("session: player {} disconnected", id);
                server.broadcast(new MessagePlayerRemoved(id));
        }

        /**
         * A client finished initializing its scene and is ready to play.
         * Broadcasts the game start to everybody once the threshold is reached.
         */
        public void playerReady(int id) {
                SessionPlayer player = players.get(id);
                if (player != null) {
                        player.setReady(true);
                }
                long ready = players.values().stream().filter(SessionPlayer::isReady).count();
                if (!started && ready >= minimumPlayers) {
                        started = true;
                        sessionId++; // hits of an earlier game must not be applied again
                        relayedHits.clear();
                        lastRelayedKeys = Set.of();
                        logger.info("session: {} of {} players ready - starting game (session {})", ready, players.size(), sessionId);
                        server.broadcast(new MessageGameStart(gameType == null ? null : gameType.getName()));
                        // everybody is in the game now: hand each of them the state of all
                        // the others, so a late joiner sees the world instead of an empty ocean
                        snapshotEveryPlayer();
                }
        }

        /**
         * Hand every connected player the state of all the others. Called once the
         * game starts, so a client that connected before the game was running also
         * learns about the players whose state arrived in the meantime.
         */
        private void snapshotEveryPlayer() {
                for (HostedConnection connection : server.getConnections()) {
                        sendPlayerStates(connection.getId());
                }
        }

        /**
         * Record the latest replicated state of a player (host side cache of
         * what its owner sent us) and push it to everybody else, so the world
         * stays in sync while the game is running.
         */
        public void playerUpdate(int playerId, PlayerState playerState) {
                if (playerState == null) {
                        return;
                }
                PlayerState normalized = Utils.serializableState(playerState);
                PlayerState state = cache(playerId, normalized);
                if (started) {
                        // the world is running: everybody else needs to see the new state too
                        pushPlayerState(state);
                }
        }

        /**
         * Record the latest item data a player relayed and hand the merged state
         * to everybody else, so a client which never saw the item update still
         * learns the health the host accepted (COMBAT-3).
         */
        public void playerUpdate(int playerId, List<GameItemData> itemData) {
                if (itemData == null) {
                        return;
                }
                PlayerState state = playerStates.computeIfAbsent(playerId, id -> {
                        PlayerState fresh = new PlayerState();
                        fresh.setPlayerId(id);
                        return fresh;
                });
                synchronized (state) {
                        state.setItems(Utils.serializable(itemData));
                        applyAcceptedHealth(playerId, state);
                }
                if (started) {
                        pushPlayerState(state);
                }
        }

        /**
         * Cache the state of a player, creating the entry when the host has not
         * seen it yet.
         */
        private PlayerState cache(int playerId, PlayerState normalized) {
                PlayerState state = playerStates.computeIfAbsent(playerId, id -> {
                        PlayerState fresh = new PlayerState();
                        fresh.setPlayerId(id);
                        return fresh;
                });
                synchronized (state) {
                        state.setItems(normalized.getItems());
                        state.setResources(normalized.getResources());
                }
                return state;
        }

        /**
         * Hand one cached state to everybody but its owner (NET-8): the owner
         * is the source of the items, everybody else mirrors them.
         */
        private void pushPlayerState(PlayerState state) {
                for (HostedConnection connection : server.getConnections()) {
                        if (connection.getId() != state.getPlayerId()) {
                                connection.send(new MessagePlayerState(false, Utils.serializableStates(List.of(state))));
                        }
                }
        }

        /**
         * Replace the health of the cached items with the values the host
         * accepted (COMBAT-3): the owner reports its items' health, the host
         * caps a forged repair, and the capped value is what the rest of the
         * world sees.
         */
        private void applyAcceptedHealth(int playerId, PlayerState state) {
                if (playerManager == null || state.getItems() == null) {
                        return;
                }
                for (GameItemData itemData : state.getItems()) {
                        PlayerManager.ItemHealth accepted = playerManager.getHealth(playerId, itemData.getId());
                        if (accepted != null) {
                                itemData.setHealth(accepted.health());
                        }
                }
        }

        /**
         * Cache the health the host accepted for one item of a player (COMBAT-3),
         * so a snapshot handed out later carries the accepted value instead of
         * the one the owner claimed.
         */
        private void cacheAcceptedHealth(int playerId, GameItemData itemData) {
                if (itemData == null) {
                        return;
                }
                PlayerState state = playerStates.get(playerId);
                if (state == null) {
                        return;
                }
                PlayerManager.ItemHealth accepted = playerManager.getHealth(playerId, itemData.getId());
                if (accepted == null) {
                        return;
                }
                synchronized (state) {
                        if (state.getItems() == null) {
                                state.setItems(new ArrayList<>());
                        }
                        for (GameItemData cached : state.getItems()) {
                                if (cached.getId().equals(itemData.getId())) {
                                        cached.setHealth(accepted.health());
                                }
                        }
                }
        }

        /** Latest cached state of a player, if the host has seen any update yet. */
        public Optional<PlayerState> getPlayerState(int playerId) {
                return Optional.ofNullable(playerStates.get(playerId));
        }

        /**
         * Send a client the full state of every other player. Called once the
         * game is already running and a new connection arrives.
         */
        public void sendPlayerStates(int playerId) {
                if (!started) {
                        return;
                }
                HostedConnection connection = server.getConnection(playerId);
                if (connection == null) {
                        return;
                }
                List<PlayerState> states = playerStates.entrySet().stream()
                                .filter(entry -> entry.getKey() != playerId)
                                .map(entry -> Utils.serializableState(entry.getValue()))
                                .collect(Collectors.toCollection(ArrayList::new));
                connection.send(new MessagePlayerState(true, states));
        }

        /**
         * Deduplicate the hits a player reported (COMBAT-1) before they are
         * relayed to the rest of the world.
         *
         * <p>The host trusts the sender for <em>which</em> item was hit, not
         * for how much it hurt: the damage travels in the message, but each
         * receiver only applies it to an item which exists on its side and
         * only once per (attacker, target, weapon, session). A hit from a
         * previous game or a repeat of an already relayed one is dropped.
         * The health the same update reports is accepted by the {@link
         * PlayerManager} before this runs, so the two paths never disagree.</p>
         *
         * @param reported the hits of the update, normalized for the wire
         * @return the hits which are new to this session, in arrival order
         */
        public List<MessageHit> filterRelayedHits(List<MessageHit> reported) {
                if (reported.isEmpty() || !started) {
                        lastRelayedKeys = Set.of();
                        return new ArrayList<>();
                }
                List<MessageHit> relayed = new ArrayList<>();
                Set<String> keys = new java.util.LinkedHashSet<>();
                for (MessageHit hit : reported) {
                        if (hit.getSessionId() != sessionId) {
                                continue; // stale hit from an earlier game
                        }
                        String key = relayKey(hit);
                        if (wasRelayedInPreviousUpdate(key)) {
                                continue; // the sender repeated the hit of the last update
                        }
                        if (!relayedHits.add(key)) {
                                continue; // already relayed
                        }
                        trimRelayedHits();
                        relayed.add(hit);
                        keys.add(key);
                }
                lastRelayedKeys = Set.copyOf(keys);
                return relayed;
        }

        /**
         * Whether a hit of the update was already handed back by the previous
         * filter call, i.e. whether the sender repeated it in the next tick.
         * The {@link #relayedHits} LRU only knows that a key was seen once;
         * this answers the sharper question the relay needs, which is whether
         * the key was seen in the update right before this one.
         */
        private boolean wasRelayedInPreviousUpdate(String key) {
                return lastRelayedKeys.contains(key);
        }

        /**
         * Key of a relayed hit: who hit whom with which weapon, in which
         * session. The weapon is part of the key because a carrier is hit by
         * many weapons in a row and every one of them is a distinct hit.
         */
        private static String relayKey(MessageHit hit) {
                return hit.getAttackerId() + "->" + hit.getTargetItemId() + "/" + hit.getWeaponItemId()
                                + "@" + hit.getSessionId();
        }

        /** Drop the least recently used hits once the memory is used up. */
        private void trimRelayedHits() {
                if (relayedHits.size() <= NetworkConstants.RELAYED_HITS_MEMORY) {
                        return;
                }
                Iterator<String> iterator = relayedHits.iterator();
                while (iterator.hasNext() && relayedHits.size() > NetworkConstants.RELAYED_HITS_MEMORY) {
                        iterator.next();
                        iterator.remove();
                }
        }

        public boolean isStarted() {
                return started;
        }

        /**
         * Id of the running session: bumped whenever the game starts, so a
         * client can tell hits of the current game from leftovers of an older
         * one.
         */
        public int getSessionId() {
                return sessionId;
        }

        public List<SessionPlayer> getPlayers() {
                List<SessionPlayer> list = new ArrayList<>(players.values());
                list.sort((a, b) -> Integer.compare(a.getId(), b.getId()));
                return Collections.unmodifiableList(list);
        }

        /**
         * Build the init message for a player: islands and supply connections from the
         * game config, and a start position/heading derived from the game type's
         * player configs (matched by player slot order) or a fallback line formation.
         */
        private MessageInitPlayer buildInitMessage(int id, HostedConnection connection) {
                List<PlayerConfig> playerConfigs = (gameType != null && gameType.getPlayer() != null)
                                ? gameType.getPlayer()
                                : List.of();

                // assign the lowest free slot to this player
                int slot = 0;
                while (slots.containsKey(slot)) {
                        slot++;
                }

                Vector3f startPosition = FALLBACK_START.clone();
                if (slot < playerConfigs.size()) {
                        PlayerConfig config = playerConfigs.get(slot);
                        startPosition = new Vector3f(config.getX(), 0, config.getZ());
                } else {
                        startPosition.setZ(FALLBACK_START.getZ() - slot * FALLBACK_SPACING);
                }

                SessionPlayer player = players.get(id);
                if (player != null) {
                        player.setSlot(slot);
                }
                slots.put(slot, id);

                return new MessageInitPlayer(startPosition,
                        Utils.serializable(gameConfig.getIslands()),
                        Utils.serializableConnections(gameConfig.getConnections()), slot);
        }

        /** Snapshot of a connected player for lobby/status display. */
        public static class SessionPlayer {
                private final int id;
                private volatile boolean ready;
                private volatile int slot = -1;

                public SessionPlayer(int id) {
                        this.id = id;
                }

                public int getId() {
                        return id;
                }

                public boolean isReady() {
                        return ready;
                }

                public void setReady(boolean ready) {
                        this.ready = ready;
                }

                public int getSlot() {
                        return slot;
                }

                public void setSlot(int slot) {
                        this.slot = slot;
                }
        }
}
