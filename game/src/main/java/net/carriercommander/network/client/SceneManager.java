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

package net.carriercommander.network.client;

import com.jme3.app.SimpleApplication;
import com.jme3.bullet.BulletAppState;
import com.jme3.bullet.collision.shapes.CollisionShape;
import com.jme3.math.Vector3f;
import com.jme3.scene.Spatial;
import net.carriercommander.Player;
import net.carriercommander.control.BaseControl;
import net.carriercommander.control.ReplicatedControl;
import net.carriercommander.network.NetworkConstants;
import net.carriercommander.network.combat.ItemHealth;
import net.carriercommander.network.messages.MessageHit;
import net.carriercommander.network.model.config.Island;
import net.carriercommander.network.model.player.GameItemData;
import net.carriercommander.network.model.player.ItemType;
import net.carriercommander.network.model.player.PlayerData;
import net.carriercommander.network.model.player.PlayerState;
import net.carriercommander.objects.Carrier;
import net.carriercommander.objects.GameItem;
import net.carriercommander.objects.Manta;
import net.carriercommander.objects.Missile;
import net.carriercommander.objects.Projectile;
import net.carriercommander.objects.SupplyDrone;
import net.carriercommander.objects.Walrus;
import net.carriercommander.ui.menu.StateLoadGame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages the scene by adding, updating and removing remote player game items.
 *
 * <p>Messages arrive on the network thread and are applied via
 * {@code app.enqueue} on the update thread. Between updates remote items are
 * dead-reckoned with their last known velocity so they move smoothly instead
 * of teleporting; items whose owner disappeared without sending a removal are
 * cleaned up after a timeout.</p>
 */
public class SceneManager {

        private static final Logger logger = LoggerFactory.getLogger(SceneManager.class);

        private final Map<Integer, Player> players = new ConcurrentHashMap<>();
        private final Map<String, RemoteItem> remoteItems = new ConcurrentHashMap<>();
        private final SimpleApplication app;
        /** the player data of the local player, so its items report their hits */
        private PlayerData playerData;
        private int myPlayerId = -1;
        /**
         * Item data received since the last tick, keyed by item id. The scene
         * applies it per update and the local player's model adopts the health
         * in it (COMBAT-3), so a correction the host made to our own report
         * reaches the model even though the item itself is ours and is never
         * replicated.
         */
        private final Map<String, GameItemData> receivedItems = new ConcurrentHashMap<>();
        /**
         * Hits already applied, keyed by (attacker, victim, weapon, session):
         * a hit on somebody else's item is relayed to every client, so the
         * same message must not be applied twice.
         */
        private final Set<String> seenHits = ConcurrentHashMap.newKeySet();
        /** application time of the last hit we saw, for pruning {@link #seenHits} */
        private float lastSeenHitTime;
        private volatile boolean gameStarted = false;
        private volatile boolean sceneLoaded = false;
        private Vector3f startPosition = Vector3f.ZERO.clone();
        private List<Island> islands = List.of();
        private List<List<String>> connections = List.of();
        private float time = 0;

        public SceneManager(SimpleApplication app) {
                this.app = app;
        }

        public void setMyPlayerId(int myPlayerId) {
                this.myPlayerId = myPlayerId;
        }

        /**
         * The player data of the local player. Its items report the hits they
         * land through it (COMBAT-1), so the scene needs it to build their
         * controls.
         */
        public void setPlayerData(PlayerData playerData) {
                this.playerData = playerData;
        }

        /**
         * Called when the host's init data arrives: remember where to start
         * and which islands to build. The scene is only attached once the game
         * actually starts, so the local player uses the player id the host
         * assigned during the handshake.
         */
        public void init(Vector3f startPosition, List<Island> islands, List<List<String>> connections) {
                this.startPosition = startPosition;
                this.islands = islands;
                this.connections = connections;
        }

        /** Attach the game scene; called once the game starts. */
        private void attachScene() {
                if (sceneLoaded) {
                        return;
                }
                sceneLoaded = true;
                app.enqueue(() -> {
                        app.getStateManager().attach(new StateLoadGame(startPosition, islands, connections, myPlayerId));
                        return null;
                });
        }

        /** Host broadcast MessageGameStart: the session is live. */
        public void gameStarted() {
                gameStarted = true;
                attachScene();
        }

        public boolean isGameStarted() {
                return gameStarted;
        }

        public Player addPlayer(int id) {
                if (myPlayerId == id) {
                        return null;
                }
                logger.info("adding new player {}", id);
                Player player = new Player(app, id);
                players.put(id, player);
                return player;
        }

        /**
         * Remove a remote player's objects from the scene.
         *
         * @param id of the player
         */
        public void removePlayer(int id) {
                if (myPlayerId == id) {
                        return;
                }
                seenHits.removeIf(key -> key.startsWith(id + "|"));
                Player player = players.remove(id);
                if (player != null) {
                        String prefix = id + "_";
                        remoteItems.keySet().removeIf(name -> name.startsWith(prefix));
                        app.enqueue(() -> {
                                player.getItems().forEach(this::removeItem);
                                return null;
                        });
                }
        }

        public void updatePlayer(int playerId, Collection<GameItemData> data) {
                if (data == null || data.isEmpty()) {
                        return;
                }
                // our own items are replicated back to us with the health the
                // host accepted, so they have to reach the model even though no
                // remote item is created for them (COMBAT-3)
                if (playerId == myPlayerId) {
                        for (GameItemData gameItemData : data) {
                                if (gameItemData.getId() != null) {
                                        receivedItems.put(gameItemData.getId(), gameItemData);
                                }
                        }
                        return;
                }
                Player player = players.get(playerId);
                if (player == null) {
                        logger.info("received data from unknown remote player {}, creating it", playerId);
                        player = addPlayer(playerId);
                        if (player == null) {
                                return;
                        }
                }
                Player finalPlayer = player;
                List<GameItemData> snapshot = List.copyOf(data);
                app.enqueue(() -> {
                        snapshot.forEach(gameItemData -> updateItem(finalPlayer, gameItemData));
                        return null;
                });
        }

        /**
         * Apply a hit a weapon landed on an item (COMBAT-1).
         *
         * <p>The attacker computed the damage locally and replicated the number,
         * so every client only has to take it off the victim's health. When the
         * victim belongs to us the damage is also part of the health we
         * replicate, so the owner, the host and everybody else end up on the
         * same number; a victim we only mirror is corrected by the host
         * instead (COMBAT-3).</p>
         *
         * <p>Both the victim and the weapon are looked up in our own scene: an
         * item carries the same id on every client, so the attacker's item and
         * the victim's item resolve here without any extra bookkeeping.</p>
         */
        public void applyHit(MessageHit hit) {
                if (hit == null || hit.getTargetItemId() == null || hit.getTargetItemId().isEmpty()) {
                        return;
                }
                boolean mine = hit.getTargetPlayerId() == myPlayerId;
                lastSeenHitTime = time;
                if (!mine && !seenHits.add(relayKey(hit))) {
                        // somebody else's item: the same hit is broadcast to every
                        // client, so it is applied once per victim
                        logger.trace("hit {} on {} already applied", hit.getAttackerId(),
                                        hit.getTargetItemId());
                        return;
                }
                RemoteItem victim = findRemoteItem(hit.getTargetPlayerId(), hit.getTargetItemId());
                if (victim == null) {
                        logger.debug("hit on unknown item {} - owner will replicate the health",
                                        hit.getTargetPlayerId() + "_" + hit.getTargetItemId());
                        // the item may be one of ours, which we never mirror as a
                        // remote item: the damage still belongs in the health we
                        // replicate, so the owner and the host agree on the number
                        if (mine && playerData != null) {
                                playerData.mirrorHitDamage(hit.getTargetItemId(), hit.getDamage());
                        }
                        return;
                }
                app.enqueue(() -> {
                        BaseControl control = victim.getItem().getBaseControl();
                        if (control != null) {
                                // the weapon may live in another player's scene; only the
                                // victim's own health and cooldown decide, so the control
                                // which was hit is both the source and the target
                                control.applyReplicatedHit(control, hit.getAttackerId(),
                                                hit.getWeaponItemId(), hit.getDamage(), time);
                        }
                        if (mine && playerData != null) {
                                playerData.mirrorHitDamage(hit.getTargetItemId(), hit.getDamage());
                        }
                        return null;
                });
        }

        /**
         * Identity of a hit for the anti-replay set: the same weapon hitting the
         * same victim twice is a new hit, the same message arriving twice is not.
         */
        private static String relayKey(MessageHit hit) {
                return hit.getAttackerId() + "|" + hit.getTargetPlayerId() + "|" + hit.getTargetItemId()
                                + "|" + hit.getWeaponItemId() + "|" + hit.getSessionId();
        }

        /**
         * The replicated item of a player. Remote items live under
         * {@code playerId_itemId}, the local player's items under their plain
         * name.
         */
        private RemoteItem findRemoteItem(int playerId, String itemName) {
                RemoteItem remoteItem = remoteItems.get(playerId + "_" + itemName);
                return remoteItem != null ? remoteItem : remoteItems.get(itemName);
        }

        /**
         * Apply a full world snapshot from the host (NET-8): every other
         * player's items are created or repositioned so a client which joins
         * a running game sees the whole world at once.
         */
        public void applyPlayerStates(List<PlayerState> playerStates) {
                if (playerStates == null) {
                        return;
                }
                app.enqueue(() -> {
                        for (PlayerState playerState : playerStates) {
                                int playerId = playerState.getPlayerId();
                                if (playerId == myPlayerId) {
                                        continue;
                                }
                                Player player = players.get(playerId);
                                if (player == null) {
                                        player = addPlayer(playerId);
                                }
                                if (player == null) {
                                        continue;
                                }
                                Player finalPlayer = player;
                                playerState.getItems().forEach(gameItemData -> updateItem(finalPlayer, gameItemData));
                        }
                        return null;
                });
        }

        /**
         * Per-frame tick on the update thread: dead-reckon remote items and
         * evict ghosts whose owner stopped reporting.
         *
         * @param tpf frame time in seconds, accumulated internally into an
         *            application clock for update-age comparisons
         */
        public void update(float tpf) {
                time += tpf;
                adoptReceivedHealth();
                // a hit which arrived while its victim was not in our scene yet is
                // only worth keeping for a while
                if (!seenHits.isEmpty() && time - lastSeenHitTime > NetworkConstants.HIT_MEMORY) {
                        seenHits.clear();
                }
                if (remoteItems.isEmpty()) {
                        return;
                }
                Iterator<Map.Entry<String, RemoteItem>> iterator = remoteItems.entrySet().iterator();
                while (iterator.hasNext()) {
                        RemoteItem remoteItem = iterator.next().getValue();
                        GameItem item = remoteItem.getItem();
                        if (item.getControl() == null || item.getParent() == null) {
                                iterator.remove();
                                continue;
                        }
                        if (time - remoteItem.getLastUpdateTime() > NetworkConstants.ITEM_GHOST_TIMEOUT) {
                                logger.warn("remote item {} not updated for {}s - removing ghost", item.getName(), NetworkConstants.ITEM_GHOST_TIMEOUT);
                                iterator.remove();
                                removeItem(item);
                                continue;
                        }
                        // dead-reckon between server updates for smooth motion;
                        // extrapolation is capped at the item's own last speed
                        remoteItem.deadReckon(time, remoteItem.getLastVelocity().length());
                        item.getControl().setPhysicsLocation(remoteItem.getLastLocation());
                }
        }

        /**
         * Hand the item data received since the last tick to the local player's
         * model, so a health value the host corrected for one of our items
         * (COMBAT-3) is adopted and replicated from then on.
         */
        private void adoptReceivedHealth() {
                if (receivedItems.isEmpty() || playerData == null) {
                        return;
                }
                playerData.syncHealth(List.copyOf(receivedItems.values()));
                receivedItems.clear();
        }

        private void updateItem(Player player, GameItemData gameItemData) {
                String itemName = player.getId() + "_" + gameItemData.getId();
                // the item data may carry a health correction for the local
                // player (COMBAT-3): remember it so the tick can hand it to the
                // model, which is the only place that can adopt it
                if (player.getId() == myPlayerId && playerData != null && gameItemData.getId() != null) {
                        receivedItems.put(gameItemData.getId(), gameItemData);
                }
                RemoteItem remoteItem = remoteItems.get(itemName);

                if (gameItemData.isDestroy()) {
                        remoteItems.remove(itemName);
                        if (remoteItem != null) {
                                removeItem(remoteItem.getItem());
                        }
                        return;
                }

                if (remoteItem == null) {
                        GameItem gameItem = createItem(itemName, gameItemData.getType(), gameItemData.getPlayerId() == myPlayerId);
                        if (gameItem == null) {
                                return;
                        }
                        player.addItem(gameItem);
                        remoteItem = new RemoteItem(gameItem);
                        remoteItems.put(itemName, remoteItem);
                }

                BaseControl control = remoteItem.getItem().getBaseControl();
                if (control != null) {
                        control.setPhysicsLocation(gameItemData.getLocation());
                        control.setPhysicsRotation(gameItemData.getRotation());
                        control.setLinearVelocity(gameItemData.getVelocity());
                        // the owner is authoritative for its items' health, so a
                        // repair or a late join does not undo our own hit
                        control.getItemHealth().setHealth(gameItemData.getHealth(), gameItemData.getMaxHealth());
                        remoteItem.update(time, gameItemData.getLocation(), gameItemData.getVelocity());
                }
        }

        private void removeItem(GameItem gameItem) {
                BulletAppState bulletAppState = app.getStateManager().getState(BulletAppState.class);
                if (bulletAppState != null && bulletAppState.getPhysicsSpace() != null) {
                        bulletAppState.getPhysicsSpace().removeAll(gameItem);
                }
                gameItem.removeFromParent();
                gameItem.destroy();
        }

        private GameItem createItem(String itemName, ItemType type, boolean local) {
                switch (type) {
                        case carrier:
                                return createGameItem(itemName,
                                                Carrier.loadModel(app.getAssetManager()),
                                                createControl(Carrier.createCollisionShape(), Carrier.MASS, ItemType.carrier, local));
                        case manta:
                                return createGameItem(itemName,
                                                Manta.loadModel(app.getAssetManager()),
                                                createControl(Manta.createCollisionShape(), Manta.MASS, ItemType.manta, local));
                        case walrus:
                                return createGameItem(itemName,
                                                Walrus.loadModel(app.getAssetManager()),
                                                createControl(Walrus.createCollisionShape(), Walrus.MASS, ItemType.walrus, local));
                        case missile:
                                return createGameItem(itemName,
                                                Missile.loadModel(app.getAssetManager()),
                                                createControl(Missile.createCollisionShape(), Missile.MASS, ItemType.missile, local));
                        case projectile:
                                return createGameItem(itemName,
                                                Projectile.loadModel(app.getAssetManager()),
                                                createControl(Projectile.createCollisionShape(), Projectile.MASS, ItemType.projectile, local));
                        case supplyDrone:
                                return createGameItem(itemName,
                                                SupplyDrone.loadModel(app.getAssetManager()),
                                                createControl(SupplyDrone.createCollisionShape(), SupplyDrone.MASS, ItemType.supplyDrone, local));
                }
                logger.error("cannot create remote game item {}", type);
                return null;
        }

        private GameItem createGameItem(String itemName, Spatial spatial, BaseControl control) {
                GameItem item = new GameItem(itemName);
                item.attachChild(spatial);
                item.addControl(control);
                return item;
        }

        /**
         * Control of a replicated item: kinematic, because its owner drives it
         * and the local scene only mirrors the result. The item type feeds the
         * health model, so remote items carry the same health as the originals.
         *
         * <p>Items of the local player are {@link ReplicatedControl}s: only they
         * land hits, so only they get to report one (COMBAT-1).</p>
         */
        private BaseControl createControl(CollisionShape collisionShape, float mass, ItemType type, boolean local) {
                BaseControl control = local
                                ? new ReplicatedControl(collisionShape, mass, type, playerData)
                                : new BaseControl(collisionShape, mass, type);
                control.setKinematicSpatial(true);
                control.setGravity(Vector3f.ZERO);
                return control;
        }
}
