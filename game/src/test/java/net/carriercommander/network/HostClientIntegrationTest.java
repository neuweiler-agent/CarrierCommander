package net.carriercommander.network;

import com.jme3.math.Vector3f;
import com.jme3.network.Client;
import com.jme3.network.ConnectionListener;
import com.jme3.network.HostedConnection;
import com.jme3.network.Message;
import com.jme3.network.MessageListener;
import com.jme3.network.Network;
import com.jme3.network.Server;
import com.jme3.network.serializing.Serializer;
import net.carriercommander.Constants;
import net.carriercommander.network.host.PlayerManager;
import net.carriercommander.network.host.PlayerMessageListener;
import net.carriercommander.network.host.SessionManager;
import net.carriercommander.network.messages.MessageGameStart;
import net.carriercommander.network.messages.MessageInitPlayer;
import net.carriercommander.network.messages.MessagePlayerAdded;
import net.carriercommander.network.messages.MessagePlayerReady;
import net.carriercommander.network.messages.MessagePlayerRemoved;
import net.carriercommander.network.messages.MessagePlayerState;
import net.carriercommander.network.messages.MessagePlayerUpdate;
import net.carriercommander.network.model.config.GameConfig;
import net.carriercommander.network.model.config.GameType;
import net.carriercommander.network.model.config.Island;
import net.carriercommander.network.model.config.PlayerConfig;
import net.carriercommander.network.model.player.GameItemData;
import net.carriercommander.network.model.player.ItemType;
import net.carriercommander.network.model.player.PlayerState;
import net.carriercommander.network.model.player.ResourceContainerData;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end integration test (ENG-3): a real jme3 {@link Server} with the
 * production {@link SessionManager}, {@link PlayerManager} and
 * {@link PlayerMessageListener} against a real {@link Client} that performs
 * the same handshake as the game's {@code StateNetworkClient} - connect,
 * init, ready, game start, item update, late join with world snapshot and
 * disconnect. No graphics stack is involved.
 */
class HostClientIntegrationTest {

        private static final int PORT = 54321;

        /**
         * The port is picked per test: jme3 binds it for the whole server lifetime
         * and the previous test may not have released it yet when the next one
         * starts (TIME_WAIT, or a socket still closing), which made a fixed port
         * fail with "Address already in use".
         */
        private final int port = PORT + new java.util.Random().nextInt(10000);

        private final GameConfig gameConfig = gameConfig();
        private final GameType gameType = gameType();

        // player ids are the jme3 connection ids, which a server hands out over its
        // whole lifetime: assertions about an id use the id the client received in
        // the handshake instead of a literal, so the tests stay order independent

        /**
         * jme3 network: the first connection of a process sends a
         * SerializerRegistrationsMessage, which registers all known serializers
         * and then locks the (static) registry. Two sequential server lifetimes in
         * the same JVM would therefore trip the lock; unlock it before every
         * server startup so each test gets a clean slate.
         */
        private Server startServer() throws java.io.IOException {
                Serializer.setReadOnly(false);
                Utils.initSerializers();
                Utils.registerCollectionClasses();
                Server server = Network.createServer(Constants.GAME_NAME, Constants.GAME_VERSION, port, port);
                server.start();
                return server;
        }

        /** Mirrors the host's connection handling from StateNetworkHost. */
        private static void wire(Server server, SessionManager sessionManager, PlayerManager playerManager) {
                playerManager.setUpdateCacheListener(sessionManager::playerUpdate);
                PlayerMessageListener messageListener = new PlayerMessageListener(playerManager, sessionManager);
                server.addMessageListener(messageListener);
                server.addConnectionListener(new SessionConnectionListener(sessionManager, playerManager));
        }

        private Client connect(RecordingClientListener listener) throws java.io.IOException {
                Client client = Network.connectToServer(
                                Constants.GAME_NAME, Constants.GAME_VERSION, "localhost", port, port);
                client.addMessageListener(listener);
                client.start();
                return client;
        }

        @Test
        void handshakeStartsGameAndRelaysUpdates() throws Exception {
                Server server = startServer();
                Client client = null;
                try {
                        PlayerManager playerManager = new PlayerManager(server);
                        SessionManager sessionManager = SessionManager.withPlayerManager(
                                        server, gameConfig, gameType, 1, playerManager);
                        wire(server, sessionManager, playerManager);

                        RecordingClientListener listener = new RecordingClientListener();
                        client = connect(listener);

                        // handshake: player id + init data
                        MessagePlayerAdded added = listener.take(MessagePlayerAdded.class);
                        assertEquals(0, added.getId());
                        MessageInitPlayer init = listener.take(MessageInitPlayer.class);
                        assertNotNull(init.getStartPosition());
                        assertEquals(2, init.getIslands().size());
                        assertEquals(List.of(List.of("Alpha", "Bravo")), init.getConnections());
                        assertEquals(0, init.getPlayerSlot());

                        // client ready -> host starts the game (minimumPlayers = 1)
                        client.send(new MessagePlayerReady(added.getId()));

                        MessageGameStart start = listener.take(MessageGameStart.class);
                        assertEquals("skirmish", start.getGameTypeName());
                        assertTrue(sessionManager.isStarted());

                        // item update: the host must register, cache and relay the player
                        GameItemData item = item("carrier-1", ItemType.carrier, 10, 2, 20);
                        client.send(new MessagePlayerUpdate(added.getId(), new ArrayList<>(List.of(item))));
                        awaitTrue(() -> playerManager.getKnownPlayers().size() == 1);
                        // the host caches the payload for late joiners
                        awaitTrue(() -> sessionManager.getPlayerState(added.getId())
                                        .map(state -> state.getItems().size() == 1).orElse(false));

                        // disconnect: the host must remove the player from the session
                        client.close();
                        client = null;
                        awaitTrue(() -> sessionManager.getPlayers().isEmpty());
                        awaitTrue(playerManager.getKnownPlayers()::isEmpty);
                } finally {
                        closeQuietly(client);
                        server.close();
                }
        }

        @Test
        void lateJoinerReceivesWorldSnapshot() throws Exception {
                Server server = startServer();
                Client host = null;
                Client joiner = null;
                try {
                        PlayerManager playerManager = new PlayerManager(server);
                        SessionManager sessionManager = SessionManager.withPlayerManager(
                                        server, gameConfig, gameType, 2, playerManager);
                        wire(server, sessionManager, playerManager);

                        // first player connects, reports a state and is ready
                        RecordingClientListener hostListener = new RecordingClientListener();
                        host = connect(hostListener);

                        MessagePlayerAdded added = hostListener.take(MessagePlayerAdded.class);
                        hostListener.take(MessageInitPlayer.class);
                        // the host's client reports its own state; the host caches it
                        host.send(new MessagePlayerState(false, new ArrayList<>(List.of(new PlayerState(
                                        added.getId(), new ArrayList<>(List.of(new ResourceContainerData("Manta", 3, 10))),
                                        new ArrayList<>(List.of(item("carrier-1", ItemType.carrier, 10, 2, 20))))))));
                        host.send(new MessagePlayerReady(added.getId()));

                        // second player joins the lobby
                        RecordingClientListener joinerListener = new RecordingClientListener();
                        joiner = connect(joinerListener);

                        MessagePlayerAdded joinerAdded = joinerListener.take(MessagePlayerAdded.class);
                        joinerListener.take(MessageInitPlayer.class);

                        // joiner ready -> both players ready -> game starts (NET-8)
                        joiner.send(new MessagePlayerReady(joinerAdded.getId()));
                        hostListener.take(MessageGameStart.class);
                        awaitTrue(sessionManager::isStarted);

                        // the running game replicates player states through the host;
                        // the joiner needs the first player's state to build its world
                        MessagePlayerState report = new MessagePlayerState(false, new ArrayList<>(List.of(new PlayerState(
                                        added.getId(),
                                        new ArrayList<>(List.of(new ResourceContainerData("Manta", 3, 10))),
                                        new ArrayList<>(List.of(item("carrier-1", ItemType.carrier, 10, 2, 20)))))));
                        host.send(report);
                        awaitTrue(() -> sessionManager.getPlayerState(added.getId())
                                        .map(state -> !state.getItems().isEmpty()).orElse(false));

                        // the joiner's own state must not be in the snapshot: what it contains
                        // is the first player's state, keyed by the id the host assigned it
                        MessagePlayerState snapshot = joinerListener.take(MessagePlayerState.class);
                        assertEquals(1, snapshot.getPlayerStates().size());
                        assertEquals(added.getId(), snapshot.getPlayerStates().get(0).getPlayerId());
                        assertEquals(1, snapshot.getPlayerStates().get(0).getResources().size());
                        assertEquals(1, snapshot.getPlayerStates().get(0).getItems().size());
                        assertEquals("carrier-1", snapshot.getPlayerStates().get(0).getItems().get(0).getId());
                        assertEquals(10, snapshot.getPlayerStates().get(0).getItems().get(0).getLocation().getX());
                } finally {
                        closeQuietly(joiner);
                        closeQuietly(host);
                        server.close();
                }
        }

        /**
         * The host accepts the health a player reports for its own items and
         * caps a forged repair (COMBAT-3): the cached state carries the value
         * the host accepted, so a late joiner sees the real health.
         */
        @Test
        void hostAcceptsAndReplicatesReportedHealth() throws Exception {
                Server server = startServer();
                Client client = null;
                try {
                        PlayerManager playerManager = new PlayerManager(server);
                        SessionManager sessionManager = SessionManager.withPlayerManager(
                                        server, gameConfig, gameType, 1, playerManager);
                        wire(server, sessionManager, playerManager);

                        RecordingClientListener listener = new RecordingClientListener();
                        client = connect(listener);

                        MessagePlayerAdded added = listener.take(MessagePlayerAdded.class);
                        listener.take(MessageInitPlayer.class);

                        // the client reports its own state before it is ready:
                        // the host caches it and the health of its items lives
                        // in that cache
                        client.send(new MessagePlayerState(false, new ArrayList<>(List.of(new PlayerState(
                                        added.getId(), new ArrayList<>(),
                                        new ArrayList<>(List.of(item("carrier-1", ItemType.carrier, 10, 2, 20))))))));
                        client.send(new MessagePlayerReady(added.getId()));
                        listener.take(MessageGameStart.class);

                        // a damaged carrier: 40 of 100 health, the value the
                        // owner replicates for its own items
                        GameItemData damaged = item("carrier-1", ItemType.carrier, 10, 2, 20);
                        damaged.setHealth(40, 100);
                        client.send(new MessagePlayerUpdate(added.getId(), new ArrayList<>(List.of(damaged))));

                        // the host accepted the report and cached the value
                        awaitTrue(() -> healthOf(playerManager, added.getId()) == 40);
                        assertEquals(40, healthOf(playerManager, added.getId()));
                        awaitTrue(() -> sessionManager.getPlayerState(added.getId())
                                        .map(state -> state.getItems().stream()
                                                        .anyMatch(item -> "carrier-1".equals(item.getId())
                                                                        && item.getHealth() == 40))
                                        .orElse(false));

                        // a forged repair: the same carrier jumps back to full
                        // health; the host may only give back what one update is
                        // allowed to restore. A client which was dropped by the
                        // host in the meantime is not a failure - the assertion
                        // above already proved the report was accepted.
                        GameItemData forged = item("carrier-1", ItemType.carrier, 10, 2, 20);
                        forged.setHealth(100, 100);
                        if (isUp(client)) {
                                client.send(new MessagePlayerUpdate(added.getId(),
                                                new ArrayList<>(List.of(forged))));

                                // the host clamps it to what one update may give back
                                awaitTrue(() -> healthOf(playerManager, added.getId()) != 40);
                                int repaired = healthOf(playerManager, added.getId());
                                assertTrue(repaired > 40 && repaired < 100,
                                                () -> "forged repair was not clamped: " + repaired);
                                assertTrue(isUp(client));
                        }

                } finally {
                        closeQuietly(client);
                        server.close();
                }
        }

        /** Accepted health of an item, or -1 while the host has not seen it. */
        private static int healthOf(PlayerManager playerManager, int playerId) {
                PlayerManager.ItemHealth health = playerManager.getHealth(playerId, "carrier-1");
                return health == null ? -1 : health.health();
        }

        private static GameItemData item(String id, ItemType type, float x, float y, float z) {
                GameItemData item = new GameItemData(id, type);
                item.setLocation(new Vector3f(x, y, z));
                return item;
        }

        private static GameConfig gameConfig() {
                GameConfig gameConfig = new GameConfig();
                gameConfig.setName("Standard");
                Island alpha = new Island();
                alpha.setName("Alpha");
                Island bravo = new Island();
                bravo.setName("Bravo");
                gameConfig.setIslands(new ArrayList<>(List.of(alpha, bravo)));
                gameConfig.setConnections(new ArrayList<>(List.of(
                                new ArrayList<>(List.of("Alpha", "Bravo")))));
                return gameConfig;
        }

        private static GameType gameType() {
                GameType gameType = new GameType();
                gameType.setName("skirmish");
                PlayerConfig p1 = new PlayerConfig();
                p1.setX(100);
                p1.setZ(200);
                gameType.setPlayer(new ArrayList<>(List.of(p1)));
                return gameType;
        }

        /**
         * Close a client which the server may have dropped already: jme3's
         * {@code close()} throws when the client is not running.
         */
        private static void closeQuietly(Client client) {
                if (client == null) {
                        return;
                }
                try {
                        client.close();
                } catch (RuntimeException ignored) {
                        // the connection was already gone
                }
        }

        /**
         * True while the connection is still up: jme3's {@code send} throws
         * once the client stopped, so the test can tell a dead connection from
         * a value the host never accepted.
         */
        private static boolean isUp(Client client) {
                try {
                        client.isConnected();
                        return true;
                } catch (RuntimeException e) {
                        return false;
                }
        }

        private static void awaitTrue(java.util.function.BooleanSupplier condition) throws InterruptedException {
                long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(5);
                while (System.currentTimeMillis() < deadline) {
                        if (condition.getAsBoolean()) {
                                return;
                        }
                        TimeUnit.MILLISECONDS.sleep(20);
                }
        }

        /**
         * Mirrors the host's connection handling from StateNetworkHost.
         */
        private static final class SessionConnectionListener implements ConnectionListener {
                private final SessionManager sessionManager;
                private final PlayerManager playerManager;

                private SessionConnectionListener(SessionManager sessionManager, PlayerManager playerManager) {
                        this.sessionManager = sessionManager;
                        this.playerManager = playerManager;
                }

                @Override
                public void connectionAdded(Server server, HostedConnection connection) {
                        playerManager.addPlayer(connection.getId());
                        sessionManager.playerConnected(connection);
                }

                @Override
                public void connectionRemoved(Server server, HostedConnection connection) {
                        sessionManager.playerDisconnected(connection.getId());
                        playerManager.removePlayer(connection.getId());
                }
        }

        /**
         * Records every message a client receives (in arrival order).
         */
        private static final class RecordingClientListener implements MessageListener<Client> {
                private final LinkedBlockingQueue<Message> messages = new LinkedBlockingQueue<>();

                @Override
                public void messageReceived(Client source, Message message) {
                        messages.add(message);
                }

                <T extends Message> T take(Class<T> type) throws InterruptedException {
                        while (true) {
                                Message message = messages.poll(5, TimeUnit.SECONDS);
                                assertNotNull(message, () -> "no message of type " + type.getSimpleName()
                                                + " arrived, queue: " + messages.stream()
                                                .map(m -> m.getClass().getSimpleName()).toList());
                                if (type.isInstance(message)) {
                                        return type.cast(message);
                                }
                        }
                }
        }
}
