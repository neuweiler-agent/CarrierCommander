package net.carriercommander.network.messages;

import com.jme3.network.AbstractMessage;
import com.jme3.network.serializing.Serializable;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import net.carriercommander.network.model.player.GameItemData;

import java.util.ArrayList;
import java.util.List;

/**
 * The message sent from client to server to update the player's status.
 *
 * @author Michael Neuweiler
 */
@Serializable
@Getter
@NoArgsConstructor(force = true) // required for serializer
public class MessagePlayerUpdate extends AbstractMessage {

        private final int playerId;
        @Setter
        private List<GameItemData> itemData;

        /**
         * Hits this player's weapons landed while the message was built (COMBAT-1).
         * The host relays them to everybody but the sender; an empty list is the
         * common case and costs a couple of bytes.
         */
        @Setter
        private List<MessageHit> hits = new ArrayList<>();

        /**
         * Item updates without hits: the common case, so callers do not have to
         * spell out an empty hit list.
         */
        public MessagePlayerUpdate(int playerId, List<GameItemData> itemData) {
                this(playerId, itemData, new ArrayList<>());
        }

        public MessagePlayerUpdate(int playerId, List<GameItemData> itemData, List<MessageHit> hits) {
                this.playerId = playerId;
                this.itemData = itemData;
                this.hits = hits == null ? new ArrayList<>() : hits;
        }
}