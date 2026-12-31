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

/**
 * Impact classification of a {@link net.carriercommander.network.messages.MessageHit}.
 *
 * <p>Bullet reports every contact, so a single missile can produce a hit on a
 * carrier, a scrape against terrain and a water splash in the same second. Only
 * {@link #ITEM} and {@link #TERRAIN} are allowed to cost health; everything
 * else is decoration and must not sink anything.</p>
 */
public enum DamageModel {

	/** the projectile/missile struck another game item */
	ITEM(0),
	/** the projectile/missile struck terrain (islands, sea floor) */
	TERRAIN(1),
	/** the projectile/missile struck water */
	WATER(2),
	/** the projectile/missile struck an object which is neither an item nor terrain */
	UNKNOWN(3);

	/** serialization id, stable for the wire */
	private final int id;

	DamageModel(int id) {
		this.id = id;
	}

	public int getId() {
		return id;
	}

	public static DamageModel fromId(int id) {
		for (DamageModel type : values()) {
			if (type.id == id) {
				return type;
			}
		}
		return UNKNOWN;
	}

	/**
	 * Whether an impact of this type can cost the victim any health. Terrain
	 * counts because a missile which hits an island should hurt, but a missile
	 * which splashes into the sea next to it should not.
	 */
	public boolean isDamageable() {
		return this != WATER;
	}

	/** Whether the impact happened on (or very near) the surface of the water. */
	public boolean isWater() {
		return this == WATER;
	}
}