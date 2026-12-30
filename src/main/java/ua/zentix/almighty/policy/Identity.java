package ua.zentix.almighty.policy;

import java.util.Locale;
import java.util.UUID;

/**
 * Whether a player's identity is verified (plan 4.6). Mojang accounts have version-4 UUIDs, including behind a proxy
 * with modern forwarding; Floodgate (Geyser) players have UUIDs starting with sixteen zero digits and are
 * Xbox-authenticated. Offline-mode UUIDs are version 3, derived from the name, so anyone can claim one: such
 * players are never more than guests (step 5) unless the owner chooses otherwise.
 */
public final class Identity {
    public enum Mode {
        /**
         * As the server really checks: version 4 and Floodgate; with {@code online-mode=false} everyone a login mod lets in
         * ({@link Logins}), and without one nobody.
         */
        AUTO,
        /** Only version-4 (Mojang) UUIDs verified. */
        MOJANG,
        /** Like auto: the proxy (Velocity modern forwarding) passes Mojang UUIDs through. */
        PROXY,
        /** The owner vouches for every name (an offline LAN of friends): everyone verified. */
        OFFLINE;

        public static Mode parse(String s) {
            return valueOf(s.toUpperCase(Locale.ROOT));
        }
    }

    private static volatile Mode mode = Mode.AUTO;
    /** Whether the server checks accounts with Mojang ({@code online-mode}); without it a client can claim any UUID. */
    private static volatile boolean onlineMode = true;

    /** Whether a login mod checks who the players are where the server does not ({@link Logins}). */
    private static volatile boolean loginMod;

    public static void onlineMode(boolean on) {
        onlineMode = on;
    }

    public static void loginMod(boolean on) {
        loginMod = on;
    }

    private Identity() {}

    public static Mode mode() {
        return mode;
    }

    public static void mode(Mode m) {
        mode = m;
    }

    /** A Floodgate (Bedrock through Geyser) player: the top 64 bits are zero. */
    public static boolean bedrock(UUID id) {
        return id.getMostSignificantBits() == 0;
    }

    /**
     * Verified as the server runs: in {@code mojang} only when the server itself authenticates
     * ({@code online-mode=true}), in {@code auto} also when a login mod does; behind a proxy the owner says {@code proxy} (modern forwarding signs the UUIDs).
     */
    public static boolean verified(UUID id) {
        Mode m = mode;
        if (!onlineMode && m == Mode.AUTO) return loginMod;
        if (!onlineMode && m == Mode.MOJANG) return false;
        return verified(id, m);
    }

    public static boolean verified(UUID id, Mode mode) {
        return switch (mode) {
            case OFFLINE -> true;
            case MOJANG -> id.version() == 4;
            case AUTO, PROXY -> id.version() == 4 || bedrock(id);
        };
    }
}
