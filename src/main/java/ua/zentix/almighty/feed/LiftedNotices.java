package ua.zentix.almighty.feed;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policies;
import ua.zentix.almighty.policy.Prompts;
import ua.zentix.almighty.policy.effect.Effect;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Principle 7 (E10.2, G130): a lifted default that concerns players is told to them, at every join and, for players
 * online when the owner lifts it, at once: each player hears the rows they were not told yet this session. Server
 * thread.
 */
public final class LiftedNotices {
    private final Map<UUID, Set<String>> told = new HashMap<>();
    private long seen = -1;

    /** A player joined: every lifted row (or none). */
    public void joined(GmServer gm, ServerPlayer p) {
        List<String[]> rows = gm.gate().liftedForJoin(p.getUUID());
        told.put(p.getUUID(), keys(rows));
        Component line = line(p, rows);
        if (line != null) p.sendSystemMessage(line);
    }

    public void left(ServerPlayer p) {
        told.remove(p.getUUID());
    }

    /** Once a second: after a policy, role or grant change, each online player hears the rows lifted for them since. */
    public void tick(GmServer gm, Iterable<ServerPlayer> online) {
        long now = Policies.CHANGES.get();
        if (now == seen) return;
        seen = now;
        for (ServerPlayer p : online) {
            Set<String> before = told.get(p.getUUID());
            if (before == null || gm.bots().of(p) != null) continue;   // not joined through the feed (a bot, a test)
            List<String[]> rows = gm.gate().liftedForJoin(p.getUUID());
            List<String[]> fresh = rows.stream().filter(r -> !before.contains(key(r))).toList();
            told.put(p.getUUID(), keys(rows));
            Component line = line(p, fresh);
            if (line != null) p.sendSystemMessage(line);
        }
    }

    /**
     * "Here the game master may also: bots that look like players (member and up), …", with {@code /almighty whoami}
     * for who allowed each; null when there is nothing to tell.
     */
    public static Component line(GmServer gm, ServerPlayer p) {
        return line(p, gm.gate().liftedForJoin(p.getUUID()));
    }

    static Component line(ServerPlayer p, List<String[]> rows) {
        if (rows.isEmpty()) return null;
        Set<String> parts = new LinkedHashSet<>();
        for (String[] r : rows) parts.add(Effect.words(r[0]) + " (" + r[1] + ")");
        String lang = GmMessages.language(p);
        return Prompts.line(GmMessages.get("almighty.gm.lifted", lang, String.join(", ", parts)).copy()
                .withStyle(s -> s.withClickEvent(Mc.suggestCommand("/almighty whoami"))));
    }

    private static Set<String> keys(List<String[]> rows) {
        Set<String> out = new LinkedHashSet<>();
        for (String[] r : rows) out.add(key(r));
        return out;
    }

    private static String key(String[] r) {
        return String.join("\u0000", r);
    }
}
