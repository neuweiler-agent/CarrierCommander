package net.carriercommander.objects;

import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.scene.Node;
import net.carriercommander.control.BaseControl;

public class GameItem extends Node {

	public GameItem(String name) {
		super(name);
	}

	public PhysicsRigidBody getControl() {
		return getControl(BaseControl.class);
	}

	/** The item's control as a {@link BaseControl}, {@code null} when it has none. */
	public BaseControl getBaseControl() {
		return getControl(BaseControl.class);
	}

	/** Whether the item was hit often enough to be worth reporting. */
	public boolean isAlive() {
		BaseControl control = getBaseControl();
		return control == null || control.isAlive();
	}

	public void destroy() {
		removeControl(BaseControl.class);
	}
}
