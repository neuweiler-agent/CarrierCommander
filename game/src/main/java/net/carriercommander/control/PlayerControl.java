package net.carriercommander.control;

import com.jme3.bullet.collision.shapes.CollisionShape;
import net.carriercommander.Config;
import net.carriercommander.network.combat.WeaponType;
import net.carriercommander.network.model.player.ItemType;

/**
 * Control of a unit the local player can drive: rudder, attitude, throttle,
 * fuel and the weapon it fires.
 */
public class PlayerControl extends BaseControl {

        protected float rudder = 0, attitude = 0, throttle = 0, heading = 0, fuel = 1.0f;
        protected WeaponType weaponType = WeaponType.CANON;

        public PlayerControl(CollisionShape shape, float mass) {
                this(shape, mass, ItemType.unknown);
        }

        public PlayerControl(CollisionShape shape, float mass, ItemType itemType) {
                super(shape, mass, itemType);
        }

        public void steerLeft(float tpf) {
                setRudder(rudder += Config.sensitivityRudder * tpf);
        }

        public void steerRight(float tpf) {
                setRudder(rudder -= Config.sensitivityRudder * tpf);
        }

        public void steerUp(float tpf) {
                setAttitude(attitude -= Config.sensitivityAttitude * tpf);
        }

        public void steerDown(float tpf) {
                setAttitude(attitude += Config.sensitivityAttitude * tpf);
        }

        public void increaseSpeed(float tpf) {
                setThrottle(throttle += Config.sensitivityThrottle * tpf);
        }

        public void decreaseSpeed(float tpf) {
                setThrottle(throttle -= Config.sensitivityThrottle * tpf);
        }

        public float getAttitude() {
                return attitude;
        }

        public void setAttitude(float attitude) {
                this.attitude = constrain(attitude, -1.0f, 1.0f);
        }

        public float getRudder() {
                return rudder;
        }

        public void setRudder(float rudder) {
                this.rudder = constrain(rudder, -1.0f, 1.0f);
        }

        public float getThrottle() {
                return throttle;
        }

        public void setThrottle(float throttle) {
                this.throttle = constrain(throttle, -0.2f, 1.0f);
        }

        private float constrain(float value, float min, float max) {
                return value > max ? max : value < min ? min : value;
        }

        public float getFuel() {
                return fuel;
        }

        public void setFuel(float fuel) {
                this.fuel = constrain(fuel, 0.0f, 1.0f);
        }

        /**
         * The weapon the pilot selected. Defaults to the weapon the unit fires
         * anyway, so a carrier keeps using its particle cannon.
         */
        @Override
        public WeaponType getWeaponType() {
                return weaponType;
        }

        public void setWeaponType(WeaponType weaponType) {
                this.weaponType = weaponType;
        }
}
