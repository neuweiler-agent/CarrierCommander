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

package net.carriercommander.network.model.player;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import net.carriercommander.control.BaseControl;
import net.carriercommander.network.Utils;
import net.carriercommander.network.combat.DamageModel;
import net.carriercommander.network.combat.HealthModel;
import net.carriercommander.network.combat.ItemHealth;
import net.carriercommander.network.messages.MessageHit;
import net.carriercommander.objects.Carrier;
import net.carriercommander.objects.GameItem;
import net.carriercommander.objects.Manta;
import net.carriercommander.objects.Missile;
import net.carriercommander.objects.Projectile;
import net.carriercommander.objects.SupplyDrone;
import net.carriercommander.objects.Walrus;
import net.carriercommander.objects.resources.ResourceContainer;
import net.carriercommander.objects.resources.ResourceItem;
import net.carriercommander.objects.resources.ResourceManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Object holding all the necessary data required to transfer the state of a
 * player's items between client and server.
 *
 * <p>Thread safety: {@link #update(GameItem)} and {@link #remove(GameItem)}
 * are called from the update thread (via {@code StateNetworkClient.update})
 * and from {@code Player.addItem/removeItem} (which may run on any thread
 * because of scene-graph enqueues), while {@link #getAllItems()} may be
 * called from the network thread when a new player announces itself. The item
 * map is therefore a {@link ConcurrentHashMap} and {@link #collectUpdates()}
 * returns a drained snapshot so the outgoing message never shares mutable
 * state with the next sampling round.</p>
 *
 * @author Michael Neuweiler
 */
public class PlayerData {

        private volatile int id;
        private final Map<String, GameItemData> itemDatas = new ConcurrentHashMap<>();
        private final Vector3f tmpVec = new Vector3f(); // temporary storage to reduce object creation/destruction
        private final Quaternion tmpQuat = new Quaternion(); // temporary storage to reduce object creation/destruction
        private final List<GameItemData> updatedItems = new ArrayList<>();
        /** hits this player landed which the world still has to hear about (COMBAT-1) */
        private final List<MessageHit> pendingHits = new ArrayList<>();
        /** application time of the last hit, for the cooldown and replay checks */
        private float time;
        /** id of the running session, so hits from a previous game are dropped */
        private int sessionId = -1;

        public PlayerData() {
        }


        /**
         * Sample the current state of an item and queue it for sending if it
         * changed. Called once per network tick for every item of the local
         * player.
         */
        public void update(GameItem item) {
                ItemType type = getItemType(item);
                GameItemData itemData = itemDatas.get(item.getName());
                if (itemData == null) {
                        itemData = new GameItemData(item.getName(), type);
                        GameItemData previous = itemDatas.putIfAbsent(item.getName(), itemData);
                        if (previous != null) {
                                itemData = previous;
                        }
                }

                BaseControl control = item.getBaseControl();
                if (control != null) {
                        ItemHealth health = control.getItemHealth();
                        boolean add;
                        synchronized (itemData) {
                                add = itemData.setLocation(control.getPhysicsLocation(tmpVec));
                                add |= itemData.setRotation(control.getPhysicsRotation(tmpQuat));
                                add |= itemData.setVelocity(control.getLinearVelocity(tmpVec));
                                add |= itemData.setHealth(health);
                                add |= itemData.setWeaponType(control.getWeaponType());
                        }
                        if (add) {
                                queueUpdated(itemData);
                        }
                }
        }

        /**
         * Adopt the health the host accepted for the items of this player from a
         * full world snapshot (NET-8/COMBAT-3). Only our own slice is used: the
         * rest of the world arrives with the snapshot anyway and its health is
         * replicated by the item updates.
         */
        public void syncHealthFromSnapshot(List<PlayerState> playerStates) {
                if (playerStates == null) {
                        return;
                }
                for (PlayerState playerState : playerStates) {
                        if (playerState.getPlayerId() == id) {
                                syncHealth(playerState.getItems());
                        }
                }
        }

        /**
         * Adopt the health reported by the owner of an item, so the value we
         * replicate is the one we saw last. Called once per tick with the item
         * data received during that tick.
         *
         * <p>The value may also be a correction the host applied to our own
         * report (COMBAT-3): the host clamps a forged repair and replicates the
         * value it accepted, so the owner converges on what everybody else
         * already sees. Either way the item is queued for the next update,
         * which is what makes the correction stick.</p>
         */
        public void syncHealth(List<GameItemData> data) {
                if (data == null) {
                        return;
                }
                for (GameItemData remote : data) {
                        GameItemData local = itemDatas.get(remote.getId());
                        if (local == null) {
                                continue;
                        }
                        synchronized (local) {
                                if (local.setHealth(remote.getHealth(), remote.getMaxHealth())) {
                                        queueUpdated(local);
                                }
                                // the hit bookkeeping travels with the
                                // correction, so the receiver does not apply
                                // the same hit a second time
                                local.adoptHitTracking(remote);
                        }
                }
        }

        /**
         * Record a hit this player's weapon landed on somebody else's item.
         * The damage is computed here, on the attacker: the weapon is the
         * attacker's own item and therefore authoritative, receivers only
         * mirror the number.
         *
         * @param weapon control of the weapon which hit
         * @param target control of the victim, {@code null} when terrain was hit
         * @param impact what the weapon hit
         */
        public void recordHit(BaseControl weapon, BaseControl target, BaseControl.Impact impact) {
                if (target == null || impact != BaseControl.Impact.ITEM) {
                        return;
                }
                ItemHealth health = target.getItemHealth();
                if (health.isDestroyed()) {
                        return;
                }
                // the cooldown lives on the victim, exactly like for a hit which
                // was observed in this client's own physics space: a contact which
                // is reported over several ticks is one hit, not a shred. The
                // clock is the one the network tick stamps on the model.
                int attackerId = weapon.getPlayerId();
                if (!health.acceptsHit(attackerId, time)) {
                        return;
                }
                int damage = HealthModel.damage(weapon.getWeaponType(), health.getMaxHealth());
                if (damage <= 0) {
                        return;
                }
                health.markHit(attackerId, time);
                synchronized (pendingHits) {
                        pendingHits.add(new MessageHit(id,
                                        weapon.getSpatial() == null ? "" : weapon.getSpatial().getName(),
                                        target.getSpatial() == null ? "" : target.getSpatial().getName(),
                                        target.getPlayerId(),
                                        DamageModel.ITEM,
                                        damage,
                                        sessionId));
                }
                // the victim is ours: the same damage has to land in the health
                // we replicate, otherwise the next update reports the pre-hit
                // value and the host clamps it straight back up
                if (target.getPlayerId() == id) {
                        mirrorHitDamage(target.getSpatial() == null ? null : target.getSpatial().getName(), damage);
                }
        }

        /** Drain the hits which were not sent yet, normalized for the wire. */
        public List<MessageHit> collectHits() {
                synchronized (pendingHits) {
                        if (pendingHits.isEmpty()) {
                                return List.of();
                        }
                        List<MessageHit> hits = Utils.serializableHits(pendingHits);
                        pendingHits.clear();
                        return hits;
                }
        }



        /** Id of the local player, used to attribute hits. */
        public int getId() {
                return id;
        }
        public void setId(int id) {
                this.id = id;
        }


        /** Id of the running session, so hits from a previous game are dropped. */
        public int getSessionId() {
                return sessionId;
        }

        public void setSessionId(int sessionId) {
                this.sessionId = sessionId;
        }
        

        /** Application time of the last hit, for the cooldown check. */
        public float getTime() {
                return time;
        }

        public void setTime(float time) {
                this.time = time;
        }

        /**
         * Flag an item for destruction; the destroy entry is sent once and the
         * item dropped from the local map afterwards.
         */
        public void remove(GameItem item) {
                GameItemData itemData = itemDatas.get(item.getName());
                if (itemData == null) {
                        return;
                }
                // the victim may be an item we only know from the wire, so the
                // health it dies with travels in the same update
                itemData.setHealth(0, itemData.getMaxHealth());
                boolean firstTime;
                synchronized (itemData) {
                        firstTime = !itemData.isDestroy();
                        itemData.setDestroy(true);
                }
                if (firstTime) {
                        queueUpdated(itemData);
                }
        }

        /**
         * Drain everything that changed since the last tick. Destroyed items
         * are dropped from the local map once queued for the wire.
         */
        public List<GameItemData> collectUpdates() {
                List<GameItemData> updates;
                synchronized (this) {
                        if (updatedItems.isEmpty()) {
                                return List.of();
                        }
                        updates = new ArrayList<>(updatedItems);
                        updatedItems.clear();
                }
                updates.stream().filter(GameItemData::isDestroy).forEach(data -> itemDatas.remove(data.getId(), data));
                return updates;
        }

        /**
         * Fold the damage of a replicated hit into the health this player
         * replicates for one of its own items (COMBAT-1/COMBAT-3).
         *
         * <p>The hit was applied to the item in this client's scene already;
         * the model is what crosses the wire, so the number has to land here
         * too. Without it the owner keeps reporting the health it saw before
         * the hit and the host clamps it straight back up.</p>
         *
         * @param itemId id of the item which was hit
         * @param damage health points dealt, as computed by the attacker
         */
        public void mirrorHitDamage(String itemId, int damage) {
                if (itemId == null || damage <= 0) {
                        return;
                }
                GameItemData itemData = itemDatas.get(itemId);
                if (itemData == null) {
                        return;
                }
                synchronized (itemData) {
                        if (itemData.setHealth(Math.max(0, itemData.getHealth() - damage))) {
                                queueUpdated(itemData);
                        }
                }
        }

        private void queueUpdated(GameItemData itemData) {
                synchronized (this) {
                        if (!updatedItems.contains(itemData)) {
                                updatedItems.add(itemData);
                        }
                }
        }

        /**
         * Full snapshot of everything this player replicates: id, stockpile and
         * all live items. Used for the NET-8 world snapshots handed to late joiners.
         */
        public PlayerState snapshot(int playerId) {
                PlayerState state = new PlayerState();
                state.setPlayerId(playerId);
                state.setResources(collectResources());
                state.setItems(getAllItems());
                return state;
        }

        private List<ResourceContainerData> collectResources() {
                if (resourceManager == null) {
                        return new ArrayList<>();
                }
                return resourceManager.getContainers().stream()
                                .map(container -> new ResourceContainerData(container.getItem(), container.getAmount(), container.getWeightLimit()))
                                .collect(Collectors.toCollection(ArrayList::new));
        }

        /**
         * Adopt the items of a snapshot as the local view of one remote player:
         * items missing locally are created as fresh copies, entries flagged
         * destroy are dropped again.
         */
        public void applySnapshot(List<GameItemData> items) {
                for (GameItemData data : items) {
                        if (data.isDestroy()) {
                                itemDatas.remove(data.getId());
                                continue;
                        }
                        GameItemData existing = itemDatas.get(data.getId());
                        if (existing == null) {
                                itemDatas.put(data.getId(), data.copy());
                        } else {
                                synchronized (existing) {
                                        existing.setLocation(data.getLocation());
                                        existing.setRotation(data.getRotation());
                                        existing.setVelocity(data.getVelocity());
                                }
                        }
                }
        }

        /**
         * Replace the stockpile of the local player from a snapshot. Containers
         * whose resource class is unknown on this side are skipped.
         */
        public void applyResources(List<ResourceContainerData> resources) {
                ResourceManager manager = new ResourceManager();
                for (ResourceContainerData data : resources) {
                        ResourceItem item = data.instantiate();
                        if (item == null) {
                                continue;
                        }
                        manager.addContainer(new ResourceContainer(item, data.getAmount(), data.getWeightLimit()));
                }
                this.resourceManager = manager;
        }

        /** Stockpile of the local player, replicated with the snapshot. */
        public ResourceManager getResourceManager() {
                return resourceManager;
        }

        public void setResourceManager(ResourceManager resourceManager) {
                this.resourceManager = resourceManager;
        }

        private ResourceManager resourceManager;

        /**
         * All items of this player which are replicated, ready for the wire.
         */
        public List<GameItemData> getAllItems() {
                synchronized (itemDatas) {
                        return itemDatas.values().stream().map(GameItemData::copy).toList();
                }
        }

        /**
         * The item type of a game item, taken from its control.
         */
        private ItemType getItemType(GameItem item) {
                BaseControl control = item.getBaseControl();
                return control != null ? control.getItemType() : ItemType.unknown;
        }
}
