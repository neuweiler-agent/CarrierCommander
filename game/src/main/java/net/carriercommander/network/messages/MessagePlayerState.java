package net.carriercommander.network.messages;

import com.jme3.network.AbstractMessage;
import com.jme3.network.serializing.Serializable;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import net.carriercommander.network.model.player.PlayerState;

import java.util.List;

/**
 * Full world snapshot sent by the host to a client which joins (or
 * reconnects) while a game is already running, so the newcomer immediately
 * sees every other player's items instead of an empty ocean (NET-8).
 *
 * <p>Shipped one player-state per message to keep the individual messages
 * small and let the client apply them incrementally.</p>
 */
@Serializable
@Getter
@RequiredArgsConstructor
@NoArgsConstructor(force = true) // required for serializer
public class MessagePlayerState extends AbstractMessage {

        /**
         * true when this is the first snapshot the client receives. A first
         * snapshot is the whole world; a later one is only the change, so a
         * receiver may replace its view of the listed players instead of
         * merging into it.
         */
        private final boolean first;

        /** The states of the players this snapshot covers, in player id order. */
        private final List<PlayerState> playerStates;
}
