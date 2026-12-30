package ua.zentix.almighty.policy;

import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.policy.rights.RightsTable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Everything a permission plugin says about one player, read together, so what is asked for a player who is away is
 * decided on the same values as while they were online (#693): a plugin that lowers someone lowers them offline too.
 * Read as they leave and asked again in the background ({@link OfflineAnswers}). Not here: zone grants
 * ({@code almighty:zone}), which count only while they are online.
 */
record PluginValues(UUID player, String role, String maxLevel, Map<Node, Boolean> nodes, Map<String, Boolean> kinds, Map<String, Integer> quotas) {
    /** Whose values this thread is reading: a node the plugin leaves unset falls back to the ladder with the role read first. */
    private static final ThreadLocal<PluginValues> READING = new ThreadLocal<>();

    static PluginValues reading(UUID player) {
        PluginValues v = READING.get();
        return v != null && v.player.equals(player) ? v : null;
    }

    /** Ask the plugin about a player ({@code online} null: offline, which may wait for its storage: never on the server thread). */
    static PluginValues ask(UUID player, ServerPlayer online) {
        Platform p = Platform.get();
        PluginValues v = new PluginValues(player, p.option(player, online, "role"), p.option(player, online, "max_level"),
                new HashMap<>(), new HashMap<>(), new HashMap<>());
        READING.set(v);
        try {
            for (Node n : Node.values()) put(v.nodes, n, p.permission(player, online, n));
            for (String k : Nodes.KIND_NODES) put(v.kinds, k, p.kind(player, online, k));
            for (String q : RightsTable.QUOTAS) put(v.quotas, q, p.quota(player, online, q));
        } finally {
            READING.remove();
        }
        return v;
    }

    private static <K, V> void put(Map<K, V> into, K key, V value) {
        if (value != null) into.put(key, value);
    }
}
