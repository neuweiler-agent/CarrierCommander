package net.carriercommander.network.model.player;

import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.jme3.network.serializing.Serializable;
import net.carriercommander.network.NetworkConstants;
import net.carriercommander.network.combat.ItemHealth;
import net.carriercommander.network.combat.WeaponType;
import lombok.Getter;
import lombok.ToString;

/**
 * Data objects which hold the necessary data to exchange with server.
 */
@Serializable
@Getter
@ToString
public class GameItemData {

        private final ItemType type;
        private final String id;
        private boolean destroy;
        /**
         * Current health of the item (COMBAT-2). The owner of an item is
         * authoritative for it and replicates the value, so a victim never decides
         * how much a hit hurt.
         */
        private int health;
        /**
         * Health the item started with; {@code 0} means the sender did not report it,
         * so the receiver keeps its own value. A destroyed item reports {@code 0}.
         */
        private int maxHealth;
        /** id of the player owning the item, so a hit can be attributed on the receiver */
        private int playerId = -1;
        /** application time of the last hit, so relaying clients can drop replays */
        private float lastHitTime;
        /** id of the attacker of the last hit */
        private int lastAttackerId = -1;
        /** weapon the owner fires, so the receiver can classify a hit */
        private WeaponType weaponType = WeaponType.CANON;

        /**
         * The position of the object in the scene
         */
        private final Vector3f location = new Vector3f();
        /**
         * The orientation / rotation of the object
         */
        private final Quaternion rotation = new Quaternion();
        /**
         * The velocity of the object
         */
        private final Vector3f velocity = new Vector3f();

        private GameItemData() { // required for Serializer
                id = null;
                type = ItemType.unknown;
        }

        public GameItemData(String id, ItemType type) {
                this.id = id;
                this.type = type;
        }

        public boolean setLocation(Vector3f location) {
                return updateVector(location, this.location);
        }

        public boolean setRotation(Quaternion rotation) {
                return updateQuaternion(rotation, this.rotation);
        }

        public boolean setVelocity(Vector3f velocity) {
                return updateVector(velocity, this.velocity);
        }

        public boolean isDestroy() {
                return destroy;
        }

        public void setDestroy(boolean destroy) {
                this.destroy = destroy;
        }

        /**
         * Adopt the health of an item control, ignoring items which report no health
         * at all (so an item keeps its locally known value).
         *
         * @return {@code true} if the health changed
         */
        public boolean setHealth(ItemHealth itemHealth) {
                if (itemHealth == null) {
                        return false;
                }
                return setHealth(itemHealth.getHealth(), itemHealth.getMaxHealth());
        }

        /**
         * Adopt a health value without changing the ceiling: the host (COMBAT-3)
         * only ever corrects the current value of an item, because the ceiling it
         * accepted is the one every client already shows.
         */
        public boolean setHealth(int health) {
                if (health >= 0 && this.health != health) {
                        this.health = health;
                        return true;
                }
                return false;
        }

        public boolean setHealth(int health, int maxHealth) {
                boolean changed = false;
                if (maxHealth > 0 && this.maxHealth != maxHealth) {
                        this.maxHealth = maxHealth;
                        changed = true;
                }
                if (health > 0 && this.health != health) {
                        this.health = health;
                        changed = true;
                }
                return changed;
        }

        /**
         * Adopt the hit bookkeeping of another data object, so a receiver which
         * relays a hit does not apply the same hit twice.
         */
        public void adoptHitTracking(ItemHealth source) {
                this.lastHitTime = source.getLastHitTime();
                this.lastAttackerId = source.getLastAttackerId();
        }

        /**
         * Adopt the hit bookkeeping of another data object, so a receiver which
         * relays a hit does not apply the same hit twice.
         */
        public void adoptHitTracking(GameItemData source) {
                this.lastHitTime = source.getLastHitTime();
                this.lastAttackerId = source.getLastAttackerId();
        }

        /**
         * Whether a hit from the given attacker may be applied right now: neither a
         * replay of a hit already applied, nor inside the cooldown of the previous
         * one.
         */
        public boolean acceptsHit(int attackerId, float time) {
                if (attackerId == lastAttackerId && time <= lastHitTime) {
                        return false;
                }
                return time - lastHitTime >= NetworkConstants.HIT_COOLDOWN;
        }

        /** Remember who hit us and when. */
        public void markHit(int attackerId, float time) {
                this.lastAttackerId = attackerId;
                this.lastHitTime = time;
        }

        /** The weapon the owner of this item fires. */
        public WeaponType getWeaponType() {
                return weaponType;
        }

        /**
         * @return {@code true} when the weapon type changed and therefore needs
         *         to be replicated
         */
        public boolean setWeaponType(WeaponType weaponType) {
                WeaponType resolved = weaponType == null ? WeaponType.CANON : weaponType;
                if (this.weaponType == resolved) {
                        return false;
                }
                this.weaponType = resolved;
                return true;
        }

        public int getPlayerId() {
                return playerId;
        }

        public void setPlayerId(int playerId) {
                this.playerId = playerId;
        }

        /** Health as a {@code 0..1} fraction of the maximum, {@code 1} when unknown. */
        public float getHealthFraction() {
                return maxHealth == 0 ? 1f : Math.clamp((float) health / maxHealth, 0f, 1f);
        }

        /**
         * Independent copy of this data, used when handing items to the
         * serializer so the outgoing message is not mutated by subsequent
         * physics updates on the sending thread.
         */
        public GameItemData copy() {
                GameItemData copy = new GameItemData(id, type);
                copy.location.set(location);
                copy.rotation.set(rotation);
                copy.velocity.set(velocity);
                copy.destroy = destroy;
                copy.health = health;
                copy.maxHealth = maxHealth;
                copy.playerId = playerId;
                copy.lastHitTime = lastHitTime;
                copy.lastAttackerId = lastAttackerId;
                copy.weaponType = weaponType;
                return copy;
        }

        /**
         * Update a vector and flag this object as modified if necesssary
         * The idea is to skip unnecessary checks in Vector3f.equals() and enhance performance.
         * @param source source vector
         * @param dest destination vector
         */
        private boolean updateVector(Vector3f source, Vector3f dest) {
                if (source.x != dest.x || source.y != dest.y || source.z != dest.z) {
                        dest.set(source.x, source.y, source.z);
                        return true;
                }
                return false;
        }

        /**
         * Update a quaternion and flag this object as modified if necessary
         * The idea is to skip unnecessary checks in Quaternion.equals() and enhance performance.
         * @param source source quaternion
         * @param dest destination quaternion
         */
        private boolean updateQuaternion(Quaternion source, Quaternion dest) {
                if (source.getX() != dest.getX() || source.getY() != dest.getY() || source.getZ() != dest.getZ() || source.getW() != dest.getW()) {
                        dest.set(source.getX(), source.getY(), source.getZ(), source.getW());
                        return true;
                }
                return false;
        }
}
