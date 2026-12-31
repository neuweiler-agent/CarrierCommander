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

package net.carriercommander.network.messages;

import com.jme3.network.AbstractMessage;
import com.jme3.network.serializing.Serializable;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import net.carriercommander.network.combat.DamageModel;

/**
 * Broadcast when a projectile or missile hits something (COMBAT-1).
 *
 * <p>Weapons are replicated, so a shot fired by player A crosses the wire as
 * ordinary item data and comes back as a bullet collision on the client that
 * happens to see it. Without a hit message every client would compute the
 * damage on its own from its own view of the world, and the victim's health
 * would drift apart per player. The attacker therefore reports the hit it
 * observed, with the damage it computed from its own (authoritative, since the
 * weapon is its own) state.</p>
 *
 * <p>The host relays the message like any other player update: the sender is
 * trusted for <em>which</em> item was hit and <em>what</em> hit it, but the
 * damage is only applied to items which actually exist on the receiving side.
 * A receiver which has not seen the hit before applies it once - the attacker,
 * the host and every other client deduplicate by (attacker, victim) pair and
 * time, and the victim's own health is authoritative, so a repeated hit cannot
 * be applied twice.</p>
 */
@Serializable
@Getter
@RequiredArgsConstructor
@NoArgsConstructor(force = true) // required for serializer
public class MessageHit extends AbstractMessage {

	/** id of the player who owns the weapon that landed the hit */
	private final int attackerId;
	/** id of the weapon item which hit something */
	private final String weaponItemId;
	/** id of the victim item, namespaced by the victim's player id ({@code 2_carrier}) */
	private final String targetItemId;
	/** id of the player owning the target item, {@code -1} when unknown */
	private final int targetPlayerId;
	/** classification of what was hit; only item/terrain damage health */
	private final DamageModel damageModel;
	/** health points dealt, already computed by the attacker */
	private final int damage;
	/** id of the game type / session, so a stale hit from a previous game is ignored */
	private final int sessionId;
}