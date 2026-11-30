package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * "What was done to me" (feedback F7, technical design §4.6): the changes of the last 24 hours, made for others, that
 * touched a player. Each reason is checked so that nobody can claim someone else's work:
 * <ul>
 *   <li>{@link Why#YOU}: the change's own record of what it did to them (inventory, effects, place);</li>
 *   <li>{@link Why#NEARBY}: entities it summoned with them the nearest player at that moment (never by where they
 *       stand now, which anyone could walk to);</li>
 *   <li>{@link Why#CLAIM}: blocks in chunks that were claimed when written, that they belong to now and where the
 *       change's requester may not build (a claim made afterwards, or the claim owner's own requests, never count);</li>
 *   <li>{@link Why#BUILD}: chunks where their own earlier requests built; the restore then puts back only the
 *       positions where the change overwrote exactly what their own change left ({@code GmServer.revert}).</li>
 * </ul>
 * Server thread (claims are read there). The work is bounded: at most {@link #MAX_CHECKS} chunk checks per lookup;
 * each change lists at most 64 chunks per dimension (a larger one only by its box, which never counts here).
 */
public final class Affected {
    private Affected() {}

    /** How far back a player can look and restore. */
    public static final long WINDOW_MS = 24L * 60 * 60 * 1000;
    /** Most changes a listing shows. */
    public static final int MAX = 10;
    /** Most chunk checks one lookup does (claims and own builds); the rest is not looked at. */
    static final int MAX_CHECKS = 16_384;

    /** What about the player a change touched. */
    public enum Why {
        /** Their inventory, effects, experience, game mode or place. */
        YOU,
        /** Blocks in a claim they belong to. */
        CLAIM,
        /** Blocks where their own requests built. */
        BUILD,
        /** Entities it summoned at them. */
        NEARBY
    }

    /** One change that touched the player, and their part of it. */
    public record Entry(long id, JsonObject meta, Set<Why> why, Journal.Part part) {}

    /** The changes of the last {@link #WINDOW_MS} that touched {@code player}, newest first, at most {@code limit}. */
    public static List<Entry> of(GmServer gm, ServerPlayer player, int limit) {
        return find(gm, player, null, limit);
    }

    /** Change {@code id} if it touched {@code player} (and is still theirs to restore), else null. */
    public static Entry one(GmServer gm, ServerPlayer player, long id) {
        List<Entry> e = find(gm, player, id, 1);
        return e.isEmpty() ? null : e.get(0);
    }

    private static List<Entry> find(GmServer gm, ServerPlayer player, Long only, int limit) {
        UUID me = player.getUUID();
        String mine = me.toString();
        long since = System.currentTimeMillis() - WINDOW_MS;
        List<JsonObject> all = gm.journal().entries();
        // Chunks the player's own requests built in (chunk lists only), with those changes (newest 16 per chunk).
        Map<String, List<Long>> ownChunks = new HashMap<>();
        for (JsonObject e : all) {
            if (!requester(e).equals(mine) || e.has("undone_by") || method(e).equals("undo")) continue;
            long id = e.get("id").getAsLong();
            for (Journal.Area a : Journal.Area.of(e)) {
                if (a.chunks() == null) continue;
                for (long k : a.chunks()) {
                    List<Long> ids = ownChunks.computeIfAbsent(a.dim() + "/" + k, x -> new ArrayList<>());
                    if (ids.size() < 16) ids.add(id);
                }
            }
        }
        int[] checks = {0};
        List<Entry> out = new ArrayList<>();
        for (JsonObject e : all) {
            if (out.size() >= limit) break;
            long id = e.get("id").getAsLong();
            if (only != null && id != only) continue;
            if (!e.has("time") || e.get("time").getAsLong() < since) continue;
            // Their own requests are theirs to undo (/gm undo); undos, running and undone changes are not listed.
            if (requester(e).equals(mine) || method(e).equals("undo") || e.has("open") || e.has("undone_by")) continue;
            if (gm.journal().restored(id, me)) continue;
            Set<Why> why = EnumSet.noneOf(Why.class);
            if (listed(e, "players", mine)) why.add(Why.YOU);
            if (listed(e, "near", mine)) why.add(Why.NEARBY);
            UUID requester = e.has("requester") ? uuid(e.get("requester").getAsString()) : null;
            Map<String, Set<Long>> claim = new HashMap<>();
            List<Long> own = new ArrayList<>();
            for (Journal.Area a : Journal.Area.of(e)) {
                if (a.chunks() == null) continue;
                ServerLevel level = PlayerSnapshot.level(gm.server(), a.dim());
                for (long k : a.chunks()) {
                    if (checks[0]++ >= MAX_CHECKS) break;
                    for (long o : ownChunks.getOrDefault(a.dim() + "/" + k, List.of())) {
                        if (o >= id) continue;
                        why.add(Why.BUILD);
                        if (!own.contains(o) && own.size() < 64) own.add(o);
                    }
                    if (level == null || !a.claimed().contains(k)) continue;
                    var cp = Mc.chunkPos(k);
                    int cx = Mc.chunkX(cp), cz = Mc.chunkZ(cp);
                    if (gm.claims().claimedFor(me, level, cx, cz) && (requester == null || !gm.claims().mayBuild(requester, level, cx, cz))) {
                        why.add(Why.CLAIM);
                        claim.computeIfAbsent(a.dim(), x -> new HashSet<>()).add(k);
                    }
                }
            }
            if (why.isEmpty()) continue;
            java.util.Collections.sort(own);
            out.add(new Entry(id, e, why, new Journal.Part(me, claim, own)));
        }
        return out;
    }

    private static boolean listed(JsonObject e, String field, String mine) {
        if (!e.has(field)) return false;
        for (var u : e.getAsJsonArray(field)) if (u.getAsString().equals(mine)) return true;
        return false;
    }

    private static UUID uuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String requester(JsonObject e) {
        return e.has("requester") ? e.get("requester").getAsString() : "";
    }

    private static String method(JsonObject e) {
        return e.has("method") ? e.get("method").getAsString() : "";
    }
}
