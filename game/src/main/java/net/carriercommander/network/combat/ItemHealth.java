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

package net.carriercommander.network.combat;

import net.carriercommander.network.NetworkConstants;
import net.carriercommander.network.model.player.ItemType;
import lombok.Getter;
import lombok.Setter;

/**
 * Health of one replicated item (COMBAT-2): the current value, the ceiling it
 * started with and the time the last hit was applied.
 *
 * <p>Health is part of the replicated {@code GameItemData}, so the owner stays
 * authoritative for its own items while remote clients only mirror the number
 * — a victim never gets to decide how much a hit hurt.</p>
 *
 * <p>The timestamp is what keeps a single contact from shredding an item: a
 * missile which grazes a carrier produces a collision event on every physics
 * tick it stays in contact, so hits closer together than
 * {@link NetworkConstants#HIT_COOLDOWN} are ignored. It also doubles as the
 * anti-replay guard for the hit messages relaying through the host.</p>
 */
@Getter
@Setter
public class ItemHealth {

	/** health points, clamped to {@code [0, maxHealth]} */
	private int health;
	/** health points the item started with, as its type prescribes */
	private final int maxHealth;
	/** application time of the last accepted hit; {@code 0} before the first hit */
	private float lastHitTime;
	/** id of the attacker of the last accepted hit, for the anti-replay check */
	private int lastAttackerId = -1;
	/** id of the victim's own player, replicated so a hit can be attributed */
	private int playerId = -1;
	/**
	 * Health ceiling reported by the owner of the item; {@code 0} until it sent
	 * one. The model of the local item type stays in charge otherwise, so a
	 * client which does not know a unit type still has a sane maximum.
	 */
	private int maxHealthOverride;

	public ItemHealth(HealthModel model) {
		this.maxHealth = model.getMaxHealth();
		this.health = model.getMaxHealth();
		this.maxHealthOverride = model.getMaxHealth();
	}

	public ItemHealth(ItemType itemType) {
		this(HealthModel.of(itemType));
	}

	/**
	 * Health ceiling of this item.
	 *
	 * <p>The model of the local item type is authoritative; the value
	 * reported by the owner only fills the gap when this client does not
	 * know the type, so a unit added on one side cannot change the ceiling
	 * on another.</p>
	 */
	public int getMaxHealth() {
		return maxHealth;
	}

	/** Whether the item is destroyed, i.e. at or below zero health. */
	public boolean isDestroyed() {
		return health <= 0;
	}

	/** Health as a {@code 0..1} fraction, for the HUD status readout. */
	public float getFraction() {
		return getMaxHealth() == 0 ? 0f : Math.clamp((float) health / getMaxHealth(), 0f, 1f);
	}

	/**
	 * Whether a hit from the given attacker should be applied at this point in
	 * time: not a replay of an older or identical hit, and not within the
	 * cooldown of the previous one.
	 */
	public boolean acceptsHit(int attackerId, float time) {
		if (attackerId == lastAttackerId && time <= lastHitTime) {
			return false; // the very same hit arriving twice
		}
		return time - lastHitTime >= NetworkConstants.HIT_COOLDOWN;
	}

	/**
	 * Apply damage, floored at zero, and remember who hit us and when.
	 *
	 * @param damage health points, may be negative (repair) or zero
	 * @return the health after applying the damage
	 */
	public int applyDamage(int damage) {
		health = Math.clamp(health - damage, 0, getMaxHealth());
		return health;
	}

	/** Record a hit from an attacker at the given application time. */
	public void markHit(int attackerId, float time) {
		this.lastAttackerId = attackerId;
		this.lastHitTime = time;
	}

	/**
	 * Overwrite the health with a value replicated by the owner of the item
	 * (COMBAT-2), so a remote client mirrors the number instead of computing
	 * it. Values of {@code 0} mean "not reported" and are ignored.
	 */
	public void setHealth(int health, int maxHealth) {
		if (maxHealth > 0) {
			this.maxHealthOverride = maxHealth;
		}
		if (health > 0) {
			this.health = Math.clamp(health, 0, getMaxHealth());
		}
	}

	/**
	 * Adopt the health of an item together with the bookkeeping of the hit it
	 * took, so an item which mirrors a hit does not apply the same hit again
	 * from a later message (COMBAT-1).
	 */
	public void adoptHitTracking(int lastAttackerId, float lastHitTime) {
		this.lastAttackerId = lastAttackerId;
		this.lastHitTime = lastHitTime;
	}

	/**
	 * Adopt a corrected health value (COMBAT-3): the host clamps a forged
	 * report and replicates the value it accepted, so the owner converges on
	 * what everybody else sees without changing the ceiling.
	 */
	public boolean setHealth(int health) {
		int corrected = Math.clamp(health, 0, getMaxHealth());
		if (corrected != this.health) {
			this.health = corrected;
			return true;
		}
		return false;
	}

	/** The ceiling the owner of this item reported, {@code 0} when it sent none. */
	public int getMaxHealthOverride() {
		return maxHealthOverride;
	}

	@Override
	public String toString() {
		return health + "/" + getMaxHealth();
	}
}