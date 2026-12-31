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

package net.carriercommander.network;

/**
 * Tunables for the network replication layer.
 */
public interface NetworkConstants {

        /** How often player item states are sampled and sent, in Hz. */
        int UPDATE_RATE = 20;

        /** Interval between update ticks in seconds. */
        float UPDATE_INTERVAL = 1f / UPDATE_RATE;

        /**
         * Maximum age (seconds) of a remote item's last update before it is
         * considered lost (player vanished without a removal message).
         */
        float ITEM_GHOST_TIMEOUT = 10f;

        /**
         * Maximum distance (units) a remote item may drift from its last
         * known position while dead-reckoning before it snaps to the next
         * server update instead.
         */
        float INTERPOLATION_SNAP_DISTANCE = 150f;

        /**
         * Minimum time (seconds) between two hits an item takes credit for, so a
         * single physics contact reported over several ticks does not shred it.
         */
        float HIT_COOLDOWN = 0.25f;

        /**
         * How long (seconds) a client remembers an applied hit, so the same
         * relayed message is not applied twice while its victim is still in
         * the scene.
         */
        float HIT_MEMORY = 10f;

        /**
         * Health points a forged update may give an item back in one update,
         * i.e. per 1/20 s tick: the host clamps anything above it, so a repair
         * is a trickle instead of a jump back to full health.
         */
        int REPAIR_PER_UPDATE = 10;

        /**
         * How many relayed hits the host remembers before it drops the least
         * recently used ones, so a long game does not grow the bookkeeping
         * without bound.
         */
        int RELAYED_HITS_MEMORY = 1000;
}