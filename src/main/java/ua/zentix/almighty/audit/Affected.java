package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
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
 * "What was done to me" (feedback F7, technical design §4.6): the changes of the last 24 hours that touched a player,
 * other than their own requests: their inventory, effects or place (the change's player deltas), blocks inside a claim
 * they belong to, blocks in chunks their own requests built in, and entities a change summoned near them. Each comes
 * with that player's {@link Journal.Part}, which a restore reverts without anyone else's word and without telling the
 * requester. Server thread (claims and entities are read there).
 */
public final class Affected {
    private Affected() {}

    /** How far back a player can look and restore. */
    public static final long WINDOW_MS = 24L * 60 * 60 * 1000;
    /** Most changes a listing shows. */
    public static final int MAX = 10;
    /** Larger areas are not checked chunk by chunk against claims and builds (as {@code Claims} bounds a box). */
    static final long MAX_CHUNKS = 4096;

    /** What about the player a change touched. */
    public enum Why {
        /** Their inventory, effects, experience, game mode or place. */
        YOU,
        /** Blocks in a claim they belong to. */
        CLAIM,
        /** Blocks where their own requests built. */
        BUILD,
        /** Entities it summoned near them. */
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
        // Where the player's own requests built (any age): a prank over their house is in those chunks.
        List<Journal.Area> own = new ArrayList<>();
        for (JsonObject e : all) {
            if (requester(e).equals(mine) && !e.has("undone_by") && !method(e).equals("undo")) own.addAll(Journal.Area.of(e));
        }
        // Changes whose summoned entities stand near the player now.
        Set<Long> near = new HashSet<>();
        ServerLevel here = Mc.level(player);
        for (Entity e : here.getEntities((Entity) null, new AABB(player.blockPosition()).inflate(Journal.Part.NEAR), x -> true)) {
            for (String t : Mc.tags(e)) {
                if (!t.startsWith("almighty.c")) continue;
                try {
                    near.add(Long.parseLong(t.substring("almighty.c".length())));
                } catch (NumberFormatException ignored) {
                    // Someone else's tag that only looks like ours.
                }
            }
        }
        boolean claims = gm.claims().active();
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
            if (e.has("players")) {
                for (var u : e.getAsJsonArray("players")) if (u.getAsString().equals(mine)) why.add(Why.YOU);
            }
            Map<String, Set<Long>> chunks = new HashMap<>();
            for (Journal.Area a : Journal.Area.of(e)) {
                if (a.size() > MAX_CHUNKS) continue;
                ServerLevel level = PlayerSnapshot.level(gm.server(), a.dim());
                a.forEach((cx, cz) -> {
                    boolean claim = claims && level != null && gm.claims().claimedFor(me, level, cx, cz);
                    boolean build = false;
                    for (Journal.Area o : own) {
                        if (o.contains(a.dim(), cx, cz)) {
                            build = true;
                            break;
                        }
                    }
                    if (claim) why.add(Why.CLAIM);
                    if (build) why.add(Why.BUILD);
                    if (claim || build) chunks.computeIfAbsent(a.dim(), k -> new HashSet<>()).add(Mc.chunkKey(cx, cz));
                });
            }
            if (near.contains(id)) why.add(Why.NEARBY);
            if (why.isEmpty()) continue;
            out.add(new Entry(id, e, why, new Journal.Part(me, chunks, Mc.id(here.dimension()).toString(), player.getX(), player.getY(), player.getZ())));
        }
        return out;
    }

    private static String requester(JsonObject e) {
        return e.has("requester") ? e.get("requester").getAsString() : "";
    }

    private static String method(JsonObject e) {
        return e.has("method") ? e.get("method").getAsString() : "";
    }
}
