package ua.zentix.almighty.policy.effect;

import com.google.gson.JsonPrimitive;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.SectionPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.Dims;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** The mobs the game master summoned that are alive now, and the owner's caps on them. Server thread. */
public final class LiveMobs {
    private final GmServer gm;
    private final MinecraftServer server;

    LiveMobs(GmServer gm, MinecraftServer server) {
        this.gm = gm;
        this.server = server;
    }

    /** A live mob with AI the GM summoned: its summon tags, level and chunk. */
    private record GmMob(Set<String> tags, ServerLevel level, int cx, int cz) {}

    private int gmMobsTick = Integer.MIN_VALUE;
    private List<GmMob> gmMobs = List.of();

    /**
     * Loaded mobs with AI that carry a GM summon tag, scanned at most once per tick and again after a call that passed
     * the caps (it summons): refused calls in a tick share one scan. Server thread.
     */
    private List<GmMob> gmMobs() {
        int tick = server.getTickCount();
        if (tick == gmMobsTick) return gmMobs;
        List<GmMob> out = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            for (Entity e : level.getAllEntities()) {
                if (!(e instanceof Mob m) || !m.isAlive() || m.isNoAi()) continue;
                Set<String> tags = null;
                for (String t : Mc.tags(e)) {
                    if (!t.startsWith("almighty.c")) continue;
                    if (tags == null) tags = new HashSet<>();
                    tags.add(t);
                }
                if (tags != null) out.add(new GmMob(tags, level, SectionPos.blockToSectionCoord(e.getX()),
                        SectionPos.blockToSectionCoord(e.getZ())));
            }
        }
        gmMobsTick = tick;
        gmMobs = out;
        return out;
    }

    /**
     * The caps on live mobs the GM summoned, counted from the summon tags (loaded mobs with AI):
     * {@code live_mobs} for one requester's requests (the agent's own, unasked, count as its), and
     * {@code live_mobs_area} for anyone's within the 4×4 chunks around where each command summons (its own place and
     * dimension, not the caller's). Over: 429 {@code limit} with the alternative ({@code try}: fewer, or NoAI ones,
     * which do not count). The caps are the rights table's {@code live} rows for this subject (the profile's
     * {@code [limits]}, the most specific {@code who}). Server thread; only for calls that summon mobs below the owner.
     */
    public void check(UUID requester, String agent, List<Effect> effects, CommandSourceStack source) throws RpcException {
        long adding = 0;
        for (var e : effects) adding += e.liveSummons();
        if (adding <= 0) return;
        Integer perPlayer = null, perArea = null;
        for (var h : gm.charges().amounts(agent, requester).values()) {
            if (!h.type().equals("live")) continue;
            int n = (int) Math.min(Integer.MAX_VALUE, h.n());
            if (h.counter().equals("live_mobs")) perPlayer = n;
            else if (h.counter().equals("live_mobs_area")) perArea = n;
        }
        if (perPlayer == null && perArea == null) return;
        List<GmMob> mobs = gmMobs();
        if (perPlayer != null) {
            long ofMine = 0;
            for (GmMob m : mobs) if (m.tags().stream().anyMatch(t -> gm.journal().summonedBy(t, requester, agent))) ofMine++;
            if (ofMine + adding > perPlayer) throw liveRefusal(perPlayer, ofMine, adding, "for one player's requests");
        }
        if (perArea != null) {
            // What the call's earlier commands bring is there by the later ones.
            List<GmMob> brought = new ArrayList<>();
            for (var e : effects) {
                if (e.liveSummons() <= 0) continue;
                ServerLevel level = source.getLevel();
                for (ServerLevel l : server.getAllLevels()) if (Dims.id(l).equals(e.dim())) level = l;
                double x = source.getPosition().x, z = source.getPosition().z;
                if (!e.places().isEmpty()) {
                    x = e.places().get(0)[0];
                    z = e.places().get(0)[2];
                }
                int cx = SectionPos.blockToSectionCoord(x), cz = SectionPos.blockToSectionCoord(z);
                long inArea = 0;
                // Any GM summon counts here (also changes that left the journal's index).
                for (GmMob m : mobs) if (m.level() == level && Math.abs(m.cx() - cx) < 2 && Math.abs(m.cz() - cz) < 2) inArea++;
                long here = e.liveSummons();
                for (GmMob m : brought) if (m.level() == level && Math.abs(m.cx() - cx) < 2 && Math.abs(m.cz() - cz) < 2) here++;
                if (inArea + here > perArea) throw liveRefusal(perArea, inArea, here, "in this area (4×4 chunks)");
                for (long n = 0; n < e.liveSummons(); n++) brought.add(new GmMob(Set.of(), level, cx, cz));
            }
        }
        // This call will summon: the next one scans again (a summoning call is itself bounded by the summons limit).
        gmMobsTick = Integer.MIN_VALUE;
    }

    private static RpcException liveRefusal(int cap, long live, long adding, String where) {
        long room = Math.max(0, cap - live);
        RpcException e = new RpcException(429, "limit", cap + " live mobs the game master summoned " + where + " is this server's limit ("
                + live + " alive; this call adds " + adding + ")");
        e.detail("limit", new JsonPrimitive(cap));
        e.detail("used", new JsonPrimitive(live));
        e.detail("needs", new JsonPrimitive(adding));
        e.detail("try", new JsonPrimitive((room > 0 ? "summon at most " + room + " more here, " : "")
                + "or summon them with {NoAI:1b} (they stand still and do not count), or remove some first"));
        return e;
    }
}
