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

import net.carriercommander.network.model.player.ItemType;

/**
 * Weapon a unit fires, used to look up the damage it deals in
 * {@link HealthModel#damage(WeaponType, int)}.
 *
 * <p>Lives in the network model because the weapon type travels with the item
 * data: a hit is only meaningful when the receiver knows what fired it. Only
 * {@link #CANON} and {@link #MISSILE} are wired up in the local game so far;
 * laser, bomb and pod are reserved for the equipment epic.</p>
 */
public enum WeaponType {

	/** particle cannon, spawns a {@link ItemType#projectile} */
	CANON(ItemType.projectile),
	/** laser, not implemented yet */
	LASER(ItemType.unknown),
	/** homing missile, spawns a {@link ItemType#missile} */
	MISSILE(ItemType.missile),
	/** drop bomb, not implemented yet */
	BOMB(ItemType.unknown),
	/** resource pod, not implemented yet */
	POD(ItemType.unknown);

	/** the item type this weapon spawns */
	private final ItemType itemType;

	WeaponType(ItemType itemType) {
		this.itemType = itemType;
	}

	public ItemType getItemType() {
		return itemType;
	}

	/** The weapon an item of the given type fires; anything else is a cannon. */
	public static WeaponType of(ItemType itemType) {
		return itemType == ItemType.missile ? MISSILE : CANON;
	}
}