package net.carriercommander.control;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.PhysicsTickListener;
import com.jme3.bullet.collision.PhysicsCollisionEvent;
import com.jme3.bullet.collision.PhysicsCollisionListener;
import com.jme3.bullet.collision.shapes.CollisionShape;
import com.jme3.bullet.control.RigidBodyControl;
import com.jme3.scene.Spatial;
import net.carriercommander.Player;
import net.carriercommander.network.combat.HealthModel;
import net.carriercommander.network.combat.ItemHealth;
import net.carriercommander.network.combat.WeaponType;
import net.carriercommander.network.model.player.ItemType;
import net.carriercommander.objects.GameItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/**
 * Common control of every replicated game item: ownership, health (COMBAT-2)
 * and the collision handling every item needs.
 *
 * <p>Damage used to be {@code appliedImpulse / mass} subtracted from a float
 * starting at {@code 1.0}, which meant the heavier the item the longer it
 * survived and every water scrape counted as a hit. Health now comes from
 * {@link HealthModel}, hits are reported through {@link HitListener} so the
 * network layer can broadcast them, and the control itself only decides whether
 * the item has to be removed from the scene.</p>
 */
public class BaseControl extends RigidBodyControl implements PhysicsCollisionListener, PhysicsTickListener {

        private static final Logger logger = LoggerFactory.getLogger(BaseControl.class);

        /**
         * What a collision was against, so the damage can be classified. Mirrors
         * {@link net.carriercommander.network.combat.DamageModel}.
         */
        public enum Impact {
                /** another game item */
                ITEM,
                /** terrain (islands, sea floor) */
                TERRAIN,
                /** water */
                WATER,
                /** something else */
                UNKNOWN
        }

        /**
         * Called when an item hits something. The default implementation applies
         * the damage; the network layer overrides it to broadcast the hit as well.
         */
        @FunctionalInterface
        public interface HitListener {

                /**
                 * @param weapon  the control which landed the hit
                 * @param target  the control of the victim, if it had one
                 * @param impact  classification of the victim
                 * @param impulse magnitude of the contact, used for the splash check
                 * @return the damage dealt, {@code 0} when the hit was ignored
                 */
                int hit(BaseControl weapon, BaseControl target, Impact impact, float impulse);
        }

        /** the item type this control describes, for the health model */
        private final ItemType itemType;
        private final ItemHealth itemHealth;
        private HitListener hitListener;
        private float healthTime = 0f;

        protected Player player = null;

        public BaseControl(CollisionShape shape, float mass) {
                this(shape, mass, ItemType.unknown);
        }

        public BaseControl(CollisionShape shape, float mass, ItemType itemType) {
                super(shape, mass);
                this.itemType = itemType;
                this.itemHealth = new ItemHealth(HealthModel.of(itemType));
        }

        /** Set the listener which is told about every hit this item lands. */
        public void setHitListener(HitListener hitListener) {
                this.hitListener = hitListener;
        }

        public HitListener getHitListener() {
                return hitListener;
        }

        /** The item type of this control. */
        public ItemType getItemType() {
                return itemType;
        }

        /**
         * The weapon this item fires. Only units have one; a victim which is hit
         * does not get to decide what hit it.
         */
        public WeaponType getWeaponType() {
                return WeaponType.of(itemType);
        }

        /**
         * The health model of this item: the ceiling it was created with plus the
         * owner-reported correction, which is what a HUD or a hit indicator reads.
         */
        public ItemHealth getItemHealth() {
                return itemHealth;
        }

        public float getHealthTime() {
                return healthTime;
        }

        public void setHealthTime(float healthTime) {
                this.healthTime = healthTime;
        }

        @Override
        public void setPhysicsSpace(PhysicsSpace newSpace) {
                if (newSpace == null) {
                        PhysicsSpace oldSpace = getPhysicsSpace();
                        if (oldSpace != null) {
                                oldSpace.removeCollisionListener(this);
                                oldSpace.removeTickListener(this);
                        }
                        super.setPhysicsSpace(null);
                } else {
                        super.setPhysicsSpace(newSpace);
                        newSpace.addCollisionListener(this);
                        newSpace.addTickListener(this);
                }
        }

        @Override
        public void prePhysicsTick(PhysicsSpace space, float timeStep) {
        }

        @Override
        public void physicsTick(PhysicsSpace space, float timeStep) {
        }

        @Override
        public void collision(PhysicsCollisionEvent event) {
                if (event.getObjectA() != this && event.getObjectB() != this) {
                        return;
                }
                Object other = event.getObjectA() == this ? event.getObjectB() : event.getObjectA();
                BaseControl target = other instanceof BaseControl otherControl ? otherControl : null;
                Impact impact = classify(other);
                if (logger.isDebugEnabled()) {
                        logger.debug("collision between {} and {} ({}), impulse {}",
                                        event.getObjectA(), event.getObjectB(), impact, event.getAppliedImpulse());
                }
                if (hitListener != null) {
                        hitListener.hit(this, target, impact, event.getAppliedImpulse());
                } else {
                        hit(target, impact);
                }
        }

        /**
         * Classify what was hit. Anything with a {@code BaseControl} is a game
         * item; a spatial whose name contains "water" is the sea plane; a spatial
         * with a physics body but no control is terrain.
         */
        private Impact classify(Object other) {
                if (other instanceof BaseControl) {
                        return Impact.ITEM;
                }
                if (other instanceof Spatial spatial && spatial.getName() != null
                                && spatial.getName().toLowerCase(Locale.ROOT).contains(WATER)) {
                        return Impact.WATER;
                }
                return Impact.TERRAIN;
        }

        /** Substring which identifies the water plane among the scene's spatials. */
        public static final String WATER = "water";

        /** The id of the player owning this item, {@code -1} when unknown. */
        public int getPlayerId() {
                return player == null ? -1 : player.getId();
        }

        /** Whether this item still has health left. */
        public boolean isAlive() {
                return !itemHealth.isDestroyed();
        }

        /** Health as a {@code 0..1} fraction of the maximum. */
        public float getHealth() {
                return itemHealth.getFraction();
        }

        /**
         * Overwrite the current health, e.g. when adopting the value replicated by
         * the owner of a remote item.
         */
        public void setHealth(float fraction) {
                int damage = (int) Math.round((1f - Math.clamp(fraction, 0f, 1f)) * itemHealth.getMaxHealth());
                itemHealth.applyDamage(damage);
        }

        /**
         * Apply damage dealt by this item to the victim, honouring the cooldown
         * between hits and destroying the victim at zero health.
         *
         * <p>Called from the hit listener: the network layer overrides it to
         * broadcast the hit to every client, so a single contact is reported once
         * and the damage is computed by the attacker.</p>
         *
         * @param target the victim, {@code null} when terrain was hit
         * @param impact what was hit
         * @return the damage dealt, {@code 0} when the hit was ignored
         */
        public int applyDamage(BaseControl target, Impact impact) {
                if (target == null || impact != Impact.ITEM || target.itemHealth.isDestroyed()) {
                        return 0;
                }
                int damage = HealthModel.damage(getWeaponType(), target.itemHealth.getMaxHealth());
                int attackerId = getPlayerId();
                ItemHealth health = target.itemHealth;
                if (damage <= 0 || !health.acceptsHit(attackerId, healthTime)) {
                        return 0;
                }
                health.applyDamage(damage);
                health.markHit(attackerId, healthTime);
                if (health.isDestroyed()) {
                        target.destroyItem();
                }
                return damage;
        }

        /** Remove this item from the scene and the physics space. */
        public void destroyItem() {
                if (player != null) {
                        player.removeItem((GameItem) getSpatial());
                } else {
                        logger.error("unable to remove item {} as it doesn't belong to a player", getSpatial());
                }
        }

        /** The item this control belongs to, {@code null} before it was added. */
        public GameItem getGameItem() {
                return getSpatial() instanceof GameItem item ? item : null;
        }

        /**
         * Apply damage and report it: the victim loses health and the attacker
         * records the hit so it can be replicated (COMBAT-1).
         *
         * @param target the victim control, {@code null} when terrain was hit
         * @param impact what was hit
         * @return the damage dealt, {@code 0} when the hit was ignored
         */
        public int hit(BaseControl target, Impact impact) {
                int damage = applyDamage(target, impact);
                if (damage > 0) {
                        recordHit(target, impact);
                }
                return damage;
        }

        /**
         * Apply a hit which arrived over the wire instead of being observed in this
         * client's own physics space (COMBAT-1).
         *
         * <p>The damage travels in the {@link net.carriercommander.network.messages.MessageHit},
         * so it is not recomputed from the weapon type here. It is still validated
         * against the victim's own health model and the same cooldown which protects
         * a locally observed hit, so a replayed or duplicated message cannot shred
         * an item.</p>
         *
         * @param victim control of the victim
         * @param attackerId id of the player owning the weapon
         * @param weaponItemId id of the weapon which landed the hit
         * @param damage health points dealt, as computed by the attacker
         * @param time application time, for the cooldown check
         * @return the damage applied, {@code 0} when the hit was ignored
         */
        public int applyReplicatedHit(BaseControl victim, int attackerId, String weaponItemId, int damage, float time) {
                if (victim == null || damage <= 0) {
                        return 0;
                }
                ItemHealth health = victim.itemHealth;
                if (health.isDestroyed() || !health.acceptsHit(attackerId, time)) {
                        return 0;
                }
                health.applyDamage(damage);
                health.markHit(attackerId, time);
                if (health.isDestroyed()) {
                        victim.destroyItem();
                }
                return damage;
        }

        /**
         * Report a landed hit to the owner of this control, so the network layer
         * can queue it for replication. Overridden by the remote control.
         *
         * @param target the victim control, {@code null} when terrain was hit
         * @param impact what was hit
         */
        protected void recordHit(BaseControl target, Impact impact) {
                if (logger.isDebugEnabled()) {
                        logger.debug("{} hit {} ({}), health now {}", getSpatial().getName(),
                                        target == null ? impact : target.getSpatial().getName(), impact,
                                        target == null ? impact : target.itemHealth);
                }
        }

        public void setPlayer(Player player) {
                this.player = player;
        }

}
