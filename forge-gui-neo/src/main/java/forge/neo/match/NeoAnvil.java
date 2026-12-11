package forge.neo.match;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import forge.LobbyPlayer;
import forge.ai.anvil.AnvilLobbyPlayer;
import forge.ai.anvil.Obs;
import forge.ai.anvil.PlayerControllerAnvil;
import forge.anvil.GrpcBridge;
import forge.game.Game;
import forge.game.player.RegisteredPlayer;
import forge.neo.NeoFormat;
import forge.neo.NeoSettings;
import forge.neo.NeoVersion;

/**
 * Puente entre las partidas de NeoForge y el servidor gRPC de Anvil
 * ({@code anvil.bridge.server}).
 *
 * <p>Crea jugadores {@link AnvilLobbyPlayer} conectados a {@code host:port}
 * (por defecto {@code 127.0.0.1:50051}, ajustables con {@code anvilHost}/
 * {@code anvilPort} en {@code neo.properties} o {@code -Danvil.host}/
 * {@code -Danvil.port}) y gestiona el ciclo {@code gameStart}/{@code gameEnd}/
 * {@code close} en {@link NeoGame}. Si el servidor no responde, devuelve
 * {@code null} para que {@code NeoPlayers} caiga limpiamente a la IA de Forge.
 */
public final class NeoAnvil {

    public static final String HOST_KEY = "anvilHost";
    public static final String PORT_KEY = "anvilPort";
    public static final String DEFAULT_HOST = "127.0.0.1";
    public static final int DEFAULT_PORT = 50051;

    private static final Set<String> FALLBACK_TAGS = Set.of(
            PlayerControllerAnvil.TAG_PRIORITY,
            PlayerControllerAnvil.TAG_MULLIGAN,
            PlayerControllerAnvil.TAG_TRIGGER,
            PlayerControllerAnvil.TAG_BINARY,
            PlayerControllerAnvil.TAG_NUMBER
    );

    private static final AtomicLong GAME_SEQ = new AtomicLong();
    private static final Map<LobbyPlayer, Session> SESSIONS =
            Collections.synchronizedMap(new IdentityHashMap<>());

    private NeoAnvil() {
    }

    public static String host() {
        final String prop = System.getProperty("anvil.host", "");
        if (!prop.isBlank()) {
            return prop.trim();
        }
        final String saved = NeoSettings.get(HOST_KEY, DEFAULT_HOST);
        return saved == null || saved.isBlank() ? DEFAULT_HOST : saved.trim();
    }

    public static int port() {
        final String prop = System.getProperty("anvil.port", "");
        if (!prop.isBlank()) {
            try {
                return Integer.parseInt(prop.trim());
            } catch (final NumberFormatException ignored) {
                return DEFAULT_PORT;
            }
        }
        final String saved = NeoSettings.get(PORT_KEY, Integer.toString(DEFAULT_PORT));
        if (saved == null || saved.isBlank()) {
            return DEFAULT_PORT;
        }
        try {
            return Integer.parseInt(saved.trim());
        } catch (final NumberFormatException ignored) {
            return DEFAULT_PORT;
        }
    }

    /**
     * Conecta con el servidor gRPC de Anvil y devuelve un {@link AnvilLobbyPlayer}
     * listo para sentarse en la partida, o {@code null} si no se pudo conectar.
     */
    public static LobbyPlayer createPlayer(final int index, final String name,
                                           final int avatarIndex, final int sleeveIndex) {
        final String h = host();
        final int p = port();
        GrpcBridge bridge = null;
        try {
            bridge = new GrpcBridge(h, p, "neoforge-" + index, NeoVersion.neoVersion());
            final Set<String> tags = bridge.serverBridgedTags().isEmpty()
                    ? FALLBACK_TAGS : bridge.serverBridgedTags();
            final AnvilLobbyPlayer player = new AnvilLobbyPlayer(name, bridge, tags);
            player.setAvatarIndex(avatarIndex);
            player.setSleeveIndex(sleeveIndex);
            SESSIONS.put(player, new Session(bridge));
            System.out.printf(Locale.ROOT,
                    "  [anvil] connected seat %d (%s) to %s:%d (tags=%d)%n",
                    index + 1, name, h, p, tags.size());
            return player;
        } catch (final RuntimeException e) {
            if (bridge != null) {
                try {
                    bridge.close();
                } catch (final RuntimeException ignored) {
                }
            }
            System.err.printf(Locale.ROOT,
                    "  [anvil] could not connect to %s:%d (%s) — falling back to Forge AI%n",
                    h, p, e.getMessage());
            return null;
        }
    }

    /**
     * Recoge y retira del registro las sesiones Anvil de los asientos de esta
     * partida para notificarles el inicio y el fin.
     */
    public static List<Session> claimSessions(final List<RegisteredPlayer> players) {
        final List<Session> out = new ArrayList<>();
        if (players == null) {
            return out;
        }
        for (final RegisteredPlayer rp : players) {
            if (rp == null || rp.getPlayer() == null) {
                continue;
            }
            final Session s = SESSIONS.remove(rp.getPlayer());
            if (s != null) {
                out.add(s);
            }
        }
        return out;
    }

    /** Sesion gRPC de un asiento Anvil durante una partida. */
    public static final class Session {
        private final GrpcBridge bridge;
        private final String gameId;
        private Game game;
        private long startMs;

        Session(final GrpcBridge bridge) {
            this.bridge = bridge;
            this.gameId = "neo-" + GAME_SEQ.incrementAndGet();
        }

        public void onGameStart(final Game game, final NeoFormat format, final long seed) {
            this.game = game;
            this.startMs = System.currentTimeMillis();
            if (format != null && format.getGameType() != null) {
                bridge.setFormatTag("mtg." + format.getGameType().name().toLowerCase(Locale.ROOT));
            }
            final String fmtName = format != null && format.getGameType() != null
                    ? format.getGameType().toString() : "Commander";
            Obs.startWireGame(game, gameId, seed, fmtName, null);
            bridge.gameStart(gameId, seed, Obs.lastHeaderForBridge(game));
        }

        public void onGameEnd(final String winner, final int turns) {
            final long wallMs = startMs > 0 ? Math.max(0L, System.currentTimeMillis() - startMs) : 0L;
            if (game != null) {
                Obs.endWireGame(game);
            }
            try {
                bridge.gameEnd(gameId, winner == null ? "" : winner, turns, wallMs);
            } catch (final RuntimeException e) {
                System.err.println("  [anvil] gameEnd error: " + e.getMessage());
            }
        }

        public void close() {
            try {
                bridge.close();
            } catch (final RuntimeException e) {
                System.err.println("  [anvil] close error: " + e.getMessage());
            }
        }
    }
}
