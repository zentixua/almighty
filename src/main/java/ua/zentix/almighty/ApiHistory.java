package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Uuids;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.WorldHistory;

import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * {@code history} (#744): who changed what in a box, read from the logging mod the server has ({@link WorldHistory}).
 * The logger works on its own threads; the server thread only finds the player and checks claims.
 */
final class ApiHistory {
    /** Rows one call reads at most: 50 of the logger's pages at its default size. */
    static final int MAX_ROWS = 500;
    /**
     * With this many entries (about 200 characters each) a call reads no further page of the logger's; the page that got
     * there stays whole. Its size is the owner's setting in the logger (8 or 10 by default).
     */
    static final int MAX_ENTRIES = 100;
    /** Rows of one act (a crater, a chest emptied) come within this time of each other and are one entry. */
    static final long FOLD_SECONDS = 60;
    /** A call reads no further page after this long, and answers with {@code next}. */
    private static final long ENOUGH_NANOS = TimeUnit.SECONDS.toNanos(5);
    /** A read the logger never answers holds its agent's place this long, then another may be tried. */
    private static final long STUCK_NANOS = TimeUnit.MINUTES.toNanos(1);
    /** With more rows than this still to write the logger is behind, and the answer says so; fewer are the usual half second's. */
    private static final int BEHIND = 1000;
    private static final long TEN_YEARS = 10L * 366 * 24 * 3600;
    /** The game master's own changes named beside the rows at most. */
    private static final int MAX_CHANGES = 50;

    private record Running(CompletableFuture<?> read, long since) {}

    /**
     * The read each mind (or agent without one) has going, one at a time: for every page the logger counts all rows that
     * match (its {@code DatabaseManager.countActions}), on the database its own writes go to.
     */
    private final Map<String, Running> running = new ConcurrentHashMap<>();
    private final GmServer gm;

    ApiHistory(GmServer gm) {
        this.gm = gm;
    }

    /**
     * Whose rows, and what the asker may see of them. {@code placesOnly}: blocks and containers, in a claim of theirs.
     * {@code selfOnly}: only what was done by them or for them (they asked about themself, without {@code observe.players}).
     */
    private record Asked(WorldHistory.Query query, int page, boolean placesOnly, UUID selfOnly) {}

    CompletableFuture<JsonElement> history(Args a) throws RpcException {
        String logger = gm.history().name();
        int seconds = gm.history().seconds();
        if (logger == null) throw RpcException.unavailable(ua.zentix.almighty.compat.Compat.noHistory(gm.server()));
        CompletableFuture<Integer> read = new CompletableFuture<>();
        String who = a.caller().principal();
        Running mine = new Running(read, System.nanoTime());
        Running now = running.compute(who, (k, r) -> r != null && !r.read().isDone() && System.nanoTime() - r.since() < STUCK_NANOS ? r : mine);
        if (now != mine) {
            throw new RpcException(429, "limit", "Your last history call is still being answered by " + logger + ": one at a time. Wait for it,"
                    + " and ask for a smaller box or a shorter time");
        }
        read.whenComplete((v, e) -> running.remove(who, mine));
        Asked asked;
        try {
            asked = parse(a);
        } catch (RpcException | RuntimeException e) {
            read.completeExceptionally(e);
            throw e;
        }
        Folded rows = new Folded(asked.placesOnly());
        gm.history().ask(l -> l.unwritten(asked.query())).thenCompose(n -> {
            rows.unwritten = n;
            return pages(asked, asked.page(), rows, mine.since());
        }).whenComplete((next, e) -> {
            if (e != null) read.completeExceptionally(e);
            else read.complete(next);
        });
        return read.copy().orTimeout(seconds, TimeUnit.SECONDS).handle((next, e) -> {
            if (e != null) throw new CompletionException(failure(logger, seconds, e));
            return answer(logger, asked, rows, next);
        });
    }

    /** Read pages into {@code rows} until the call has enough; the page to go on from, or 0 at the end. */
    private CompletableFuture<Integer> pages(Asked asked, int page, Folded rows, long started) {
        return gm.history().ask(l -> l.read(asked.query(), page)).thenCompose(p -> {
            rows.add(p.rows());
            if (p.page() >= p.pages() || p.rows().isEmpty()) return CompletableFuture.completedFuture(0);
            if (rows.read >= MAX_ROWS || rows.entries.size() >= MAX_ENTRIES || System.nanoTime() - started > ENOUGH_NANOS) {
                return CompletableFuture.completedFuture(page + 1);
            }
            return pages(asked, page + 1, rows, started);
        });
    }

    private static RpcException failure(String logger, int seconds, Throwable e) {
        Throwable why = e;
        while (why instanceof CompletionException && why.getCause() != null) why = why.getCause();
        if (why instanceof RpcException r) return r;
        return RpcException.unavailable(why instanceof TimeoutException
                ? logger + " did not answer in " + seconds + " seconds: try a smaller box or a shorter time. While the world's saving is off"
                        + " (save-off, a running backup) it may answer only once saving is on again"
                : logger + " failed to answer: " + why);
    }

    /** The rows {@code a} names: a box, a time and who ({@code by}), as one call reads them and a rollback takes them. Bridge thread. */
    WorldHistory.Query query(Args a) throws RpcException {
        int[] from = a.ints("from", 3), to = a.ints("to", 3);
        BlockPos lo = new BlockPos(Math.min(from[0], to[0]), Math.min(from[1], to[1]), Math.min(from[2], to[2]));
        BlockPos hi = new BlockPos(Math.max(from[0], to[0]), Math.max(from[1], to[1]), Math.max(from[2], to[2]));
        ServerLevel level = Dims.level(gm.server(), a);
        Instant[] ends = ends(a);
        UUID player = null;
        String source = null;
        String by = a.string("by", null);
        if (by != null && by.startsWith("@")) source = by.substring(1).toLowerCase(java.util.Locale.ROOT);
        else if (by != null) player = player(by);
        if (source != null && source.isBlank()) throw RpcException.badRequest("by: a player's name, or a cause such as @tnt");
        return new WorldHistory.Query(Dims.id(level), lo, hi, ends[0], ends[1], player, source);
    }

    /** From when to when {@code a} asks. */
    static Instant[] ends(Args a) throws RpcException {
        if (a.has("page")) {
            long[] c = cursor(a.string("page"));
            return new Instant[] {Instant.ofEpochMilli(c[0]), Instant.ofEpochMilli(c[1])};
        }
        if (!a.has("since")) throw RpcException.badRequest("since: how many seconds back to read from (3600: the last hour)");
        // Milliseconds, as the page cursor carries them: the next page asks for exactly the same rows. A rollback that waited for a yes counts from when it was asked.
        Instant now = Instant.ofEpochMilli(Confirmations.madeAt()), since = now.minusSeconds(a.longValue("since", 0, 1, TEN_YEARS));
        // Fixed here for every page: rows logged meanwhile would move the pages.
        Instant until = now.minusSeconds(a.longValue("until", 0, 0, TEN_YEARS));
        if (!since.isBefore(until)) throw RpcException.badRequest("until: fewer seconds back than since");
        return new Instant[] {since, until};
    }

    private Asked parse(Args a) throws RpcException {
        WorldHistory.Query q = query(a);
        int page = a.has("page") ? (int) cursor(a.string("page"))[2] : 1;
        ServerLevel level = Dims.level(gm.server(), q.dim());
        List<UUID> lacking = gm.gate().lacking(a.caller(), a.raw(), Node.OBSERVE_PLAYERS);
        UUID self = q.player();
        // One's own rows are one's own; of anyone else's, a player reads what happened in the claim they belong to.
        List<UUID> others = new ArrayList<>(lacking);
        others.removeIf(p -> p != null && p.equals(self));
        if (!others.isEmpty() && !ownClaim(others, level, q.from(), q.to())) {
            gm.gate().require(a.caller(), a.raw(), Node.OBSERVE_PLAYERS, "what others did: a player may read their own history (by: their name),"
                    + " and any in a box wholly inside a claim they belong to");
        }
        return new Asked(q, page,
                !others.isEmpty(), lacking.size() > others.size() ? self : null);
    }

    /** {@code <since ms>-<until ms>-<page>}: what the first page fixed, so that the pages after it stay the same. */
    static long[] cursor(String page) throws RpcException {
        String[] parts = page.split("-");
        try {
            long[] c = {Long.parseLong(parts[0]), Long.parseLong(parts[1]), Integer.parseInt(parts[2])};
            if (parts.length == 3 && c[2] >= 1 && c[0] >= 0 && c[0] < c[1] && c[1] <= System.currentTimeMillis()) return c;
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            // Said below.
        }
        throw RpcException.badRequest("page: the next of the answer before it, unchanged");
    }

    /** A player by name (online first, then the server's name cache, which may ask Mojang) or UUID. Bridge thread. */
    private UUID player(String by) throws RpcException {
        UUID id = Uuids.parse(by);
        if (id != null) return id;
        UUID online = main(() -> {
            ServerPlayer p = ua.zentix.almighty.policy.Logins.byName(gm.server(), by);
            return p == null ? null : p.getUUID();
        });
        if (online != null) return online;
        GameProfile known = Mc.findProfile(gm.server(), by);
        if (known == null) throw RpcException.notFound("No player " + by + " is known here (a cause that is no player starts with @: @tnt)");
        return Mc.id(known);
    }

    /** Whether every chunk of the box is a claim each of {@code people} belongs to (null among them: nobody asked). */
    private boolean ownClaim(List<UUID> people, ServerLevel level, BlockPos lo, BlockPos hi) throws RpcException {
        if (people.contains(null)) return false;
        return main(() -> {
            for (UUID p : people) if (!gm.claims().claimedFor(p, level, lo.getX(), lo.getZ(), hi.getX(), hi.getZ())) return false;
            return true;
        });
    }

    private <T> T main(GmServer.MainCall<T> call) throws RpcException {
        try {
            return gm.onMain(call).get(10, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RpcException r) throw r;
            throw new RpcException(500, "error", String.valueOf(e.getCause()));
        } catch (TimeoutException e) {
            throw RpcException.unavailable("The server thread did not answer: try again");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw RpcException.unavailable("Interrupted");
        }
    }

    private JsonObject answer(String logger, Asked asked, Folded rows, int next) {
        WorldHistory.Query q = asked.query();
        ZoneId zone = gm.policies().current().timezone() != null ? gm.policies().current().timezone() : ZoneId.systemDefault();
        JsonObject out = new JsonObject();
        out.addProperty("logger", logger);
        out.addProperty("now", time(Instant.now(), zone));
        out.addProperty("rows", rows.shown);
        if (rows.unwritten > BEHIND) {
            out.addProperty("incomplete", logger + " is still writing its log, " + rows.unwritten + " rows to go: the newest may be missing here,"
                    + " ask again in a minute");
        }
        JsonArray entries = new JsonArray();
        for (Entry e : rows.entries) entries.add(e.json(zone));
        out.add("entries", entries);
        if (next > 0) out.addProperty("next", q.since().toEpochMilli() + "-" + q.until().toEpochMilli() + "-" + next);
        if (asked.placesOnly()) out.addProperty("only", "blocks and containers");
        // Our own builds are not in the logger; the journal has them. Named once, with the first page.
        if (asked.page() == 1) {
            JsonArray own = own(q, asked.selfOnly());
            if (!own.isEmpty()) out.add("own_changes", own);
        }
        return out;
    }

    /**
     * The game master's changes in the chunks of the box and the time: all of them for whoever may read everyone's rows
     * there (an admin, or a player in their own claim, who would else hear that nobody did it); {@code selfOnly}: only
     * those made for that player.
     */
    private JsonArray own(WorldHistory.Query q, UUID selfOnly) {
        JsonArray out = new JsonArray();
        for (JsonElement c : gm.journal().list(MAX_CHANGES, c -> {
            long at = c.get("time").getAsLong();
            if (at < q.since().toEpochMilli() || at > q.until().toEpochMilli()) return false;
            if (selfOnly != null && !Journal.madeFor(c, selfOnly)) return false;
            for (Journal.Area area : Journal.Area.of(c)) {
                if (area.meets(q.dim(), q.from().getX() >> 4, q.from().getZ() >> 4, q.to().getX() >> 4, q.to().getZ() >> 4)) return true;
            }
            return false;
        })) out.add(c.getAsJsonObject().get("id"));
        return out;
    }

    static String time(Instant t, ZoneId zone) {
        return t.truncatedTo(ChronoUnit.SECONDS).atZone(zone).toOffsetDateTime().toString();
    }

    /** Rows newest first, those of one act folded into one entry with its count and box, or one TNT would fill the answer. */
    static final class Folded {
        final List<Entry> entries = new ArrayList<>();
        /** Rows read from the logger, and those of them the entries hold. */
        int read, shown;
        /** Rows the logger had still to write when it was asked ({@link WorldHistory.Source#unwritten}). */
        int unwritten;
        private final boolean placesOnly;

        Folded(boolean placesOnly) {
            this.placesOnly = placesOnly;
        }

        void add(List<WorldHistory.Row> rows) {
            for (WorldHistory.Row r : rows) {
                read++;
                if (placesOnly && !r.ofPlace()) continue;
                shown++;
                Entry into = null;
                for (int i = entries.size() - 1; i >= 0 && into == null; i--) if (entries.get(i).takes(r)) into = entries.get(i);
                if (into == null) entries.add(into = new Entry(r));
                into.add(r);
            }
        }
    }

    /** One line of the answer: who did what to which thing, how often and where. */
    static final class Entry {
        private final WorldHistory.Row first;
        private Instant oldest;
        private int count;
        private BlockPos lo, hi;

        Entry(WorldHistory.Row r) {
            first = r;
            oldest = r.time();
            lo = hi = r.pos();
        }

        /** The same act: what was put into or taken out of one container stays with that container. */
        boolean takes(WorldHistory.Row r) {
            return Math.abs(ChronoUnit.SECONDS.between(r.time(), oldest)) <= FOLD_SECONDS && who(r).equals(who(first)) && r.action().equals(first.action())
                    && r.object().equals(first.object()) && java.util.Objects.equals(r.was(), first.was()) && r.rolledBack() == first.rolledBack()
                    && (!r.action().startsWith("item-") || r.pos().equals(first.pos()));
        }

        void add(WorldHistory.Row r) {
            count += r.count();
            if (r.time().isBefore(oldest)) oldest = r.time();
            lo = new BlockPos(Math.min(lo.getX(), r.pos().getX()), Math.min(lo.getY(), r.pos().getY()), Math.min(lo.getZ(), r.pos().getZ()));
            hi = new BlockPos(Math.max(hi.getX(), r.pos().getX()), Math.max(hi.getY(), r.pos().getY()), Math.max(hi.getZ(), r.pos().getZ()));
        }

        /** {@code Ann}, {@code @tnt} (nobody known) or {@code @tnt (Ann)} (Ann lit it), as the logger itself writes them. */
        static String who(WorldHistory.Row r) {
            String player = r.playerName() != null ? r.playerName() : r.player() == null ? null : r.player().toString();
            return player == null ? "@" + r.source() : r.source().equals("player") ? player : "@" + r.source() + " (" + player + ")";
        }

        JsonObject json(ZoneId zone) {
            JsonObject o = new JsonObject();
            o.addProperty("time", ApiHistory.time(first.time(), zone));
            if (ChronoUnit.SECONDS.between(oldest, first.time()) > 0) o.addProperty("began", ApiHistory.time(oldest, zone));
            o.addProperty("who", who(first));
            o.addProperty("action", first.action());
            o.addProperty("object", first.object());
            if (first.was() != null) o.addProperty("was", first.was());
            if (count != 1) o.addProperty("count", count);
            if (lo.equals(hi)) {
                o.add("at", at(lo));
            } else {
                o.add("from", at(lo));
                o.add("to", at(hi));
            }
            if (first.rolledBack()) o.addProperty("rolled_back", true);
            return o;
        }

        private static JsonArray at(BlockPos p) {
            JsonArray a = new JsonArray();
            a.add(p.getX());
            a.add(p.getY());
            a.add(p.getZ());
            return a;
        }
    }
}
