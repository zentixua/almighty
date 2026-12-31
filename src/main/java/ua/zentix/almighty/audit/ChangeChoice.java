package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.query.Condition;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.EntityFields;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Which changes of the journal a call means ({@code select} of {@code scope undo} and {@code scope list}): where they were made (a
 * box, as {@code view history} takes it), when ({@code since} and {@code until}, seconds back, as there), and a {@link Condition}
 * on what is known of each: whom it was made for, whom it changed, by which call, rule, mind or agent. A person is compared by
 * UUID, so two of one name are never one.
 *
 * <p>A place is asked in two steps. The index tells the chunks a change wrote in ({@code area}) or did anything else in ({@code
 * acted}); whether it was in the box itself its own records tell, read for the changes that come so far. Nothing is guessed: a change still
 * being written, and one whose place or people nobody can tell, are named apart ({@link Chosen}).
 *
 * <p>Cost: a full journal (20,000 changes) is gone through in 40 to 70 ms, never on the server thread ({@link Journal#search}).
 */
public final class ChangeChoice {
    /** What can be asked of a change. */
    static final Set<String> FIELDS = Set.of("id", "kind", "name", "agent", "mind", "scope", "for", "players");
    private static final Set<String> WORDS = Set.of("from", "to", "dimension", "since", "until", "where");
    private static final long TEN_YEARS = 10L * 366 * 24 * 3600;

    /** Every change. */
    public static final ChangeChoice ALL = new ChangeChoice(null, null, null, Long.MIN_VALUE, Long.MAX_VALUE, Condition.ALWAYS);

    /** What is meant, newest first; {@code open}: still being written, so not judged; {@code undecided}: cannot be. */
    public record Chosen(List<JsonObject> changes, List<Long> open, List<Long> undecided) {}

    /** {@code dim} null: anywhere; {@code lo} null: anywhere in it. */
    private final String dim;
    private final BlockPos lo, hi;
    private final long since, until;
    private final Condition where;

    private ChangeChoice(String dim, BlockPos lo, BlockPos hi, long since, long until, Condition where) {
        this.dim = dim;
        this.lo = lo;
        this.hi = hi;
        this.since = since;
        this.until = until;
        this.where = where;
    }

    /** {@code a}'s {@code select}; none: {@link #ALL}. Server thread (it finds people by name). */
    public static ChangeChoice of(GmServer gm, Args a) throws RpcException {
        if (!a.has("select")) return ALL;
        Args s = new Args(a.object("select"), a.caller());
        String dim = null;
        if (s.has("dimension") || s.has("from") || s.has("to")) dim = Dims.id(Dims.level(gm.server(), s));
        return of(s, dim, System.currentTimeMillis(), text -> {
            var who = gm.people().person(text);
            if (who == null) throw RpcException.notFound(gm.people().nobody(text));
            return Mc.id(who);
        });
    }

    /** Whom a name or a UUID means. */
    interface Whom {
        UUID of(String text) throws RpcException;
    }

    static ChangeChoice of(Args s, String dim, long now, Whom whom) throws RpcException {
        for (String k : s.raw().keySet()) {
            if (!WORDS.contains(k)) throw RpcException.badRequest("select: no \"" + k + "\"; there are from and to (a box), dimension, since and until (seconds back), and where (conditions on "
                    + String.join(", ", new java.util.TreeSet<>(FIELDS)) + ")");
        }
        BlockPos lo = null, hi = null;
        if (s.has("from") || s.has("to")) {
            int[] from = s.ints("from", 3), to = s.ints("to", 3);
            lo = new BlockPos(Math.min(from[0], to[0]), Math.min(from[1], to[1]), Math.min(from[2], to[2]));
            hi = new BlockPos(Math.max(from[0], to[0]), Math.max(from[1], to[1]), Math.max(from[2], to[2]));
        }
        long since = s.has("since") ? now - 1000 * s.longValue("since", 0, 1, TEN_YEARS) : Long.MIN_VALUE;
        long until = s.has("until") ? now - 1000 * s.longValue("until", 0, 0, TEN_YEARS) : Long.MAX_VALUE;
        if (since >= until) throw RpcException.badRequest("select.until: fewer seconds back than since");
        JsonElement people = Condition.swapped(s.raw().get("where"), "select.where", f -> f.equals("for") || f.equals("players") || f.startsWith("players."), Set.of("ne", "in", "contains"), (who, at) -> {
            // A list equals no name: "not Petya" said of it would mean every change, those on Petya too.
            if (at.contains(".players") && !at.endsWith(".contains")) throw RpcException.badRequest(at + ": those a change did something to are a list: say {\"players\": {\"contains\": \"<name>\"}}, within a not for the others");
            return who instanceof JsonPrimitive p && p.isString() ? new JsonPrimitive(whom.of(p.getAsString()).toString()) : who;
        });
        Condition where = Condition.parse(people, "select.where");
        EntityFields.check(where.paths(), "select.where", FIELDS);
        return new ChangeChoice(dim, lo, hi, since, until, where);
    }

    /** Whether it leaves any change out by what it says. */
    public boolean narrows() {
        return dim != null || since != Long.MIN_VALUE || until != Long.MAX_VALUE || !where.isEmpty();
    }

    /** The changes of {@code journal} that {@code of} accepts and this means. Never on the server thread: it may read their files. */
    Chosen in(Journal journal, Predicate<JsonObject> of, Function<CompoundTag, BlockState> states) {
        List<JsonObject> changes = new ArrayList<>();
        List<Long> open = new ArrayList<>(), undecided = new ArrayList<>();
        for (JsonObject e : journal.search(e -> of.test(e) && may(e))) {
            long id = e.get("id").getAsLong();
            if (e.has("open")) {
                open.add(id);
                continue;
            }
            Boolean is = is(e, () -> journal.read(id, states));
            if (is == null) undecided.add(id);
            else if (is) changes.add(e);
        }
        return new Chosen(changes, open, undecided);
    }

    /** Whether the change of this index entry may be meant, by what the index tells. */
    boolean may(JsonObject e) {
        long time = e.get("time").getAsLong();
        if (time < since || time >= until) return false;
        boolean untold = e.has("open") || e.has("interrupted");
        return (untold && asksPlayers() || holds(e)) && (untold || dim == null || near(e, "area") || near(e, "acted") || unplaced(e) || cutShort(e));
    }

    /** One still open, and one a crash cut, names nobody it did something to: only its records do. */
    private boolean asksPlayers() {
        return where.paths().stream().anyMatch(p -> p.startsWith("players"));
    }

    /** Some of its records are missing. */
    private static boolean cutShort(JsonObject e) {
        return e.has("truncated") || e.has("failed");
    }

    /** A change's records. */
    interface Reading {
        JournalFiles.Records get() throws IOException;
    }

    /** Whether one that {@link #may} be is; null: nobody can tell. */
    Boolean is(JsonObject e, Reading reading) {
        boolean cut = e.has("interrupted") && asksPlayers();
        if (!cut && (dim == null || lo == null && (near(e, "area") || near(e, "acted")))) return true;
        JournalFiles.Records rec;
        try {
            rec = reading.get();
        } catch (IOException x) {
            return null;
        }
        if (cut && !rec.players().isEmpty()) {
            JsonArray players = new JsonArray();
            for (CompoundTag p : rec.players()) players.add(Mc.text(p.get("player")));
            e.add("players", players);
        }
        if (cut && !holds(e)) return false;
        if (dim == null) return true;
        for (int i = 0; i < rec.size(); i++) if (in(rec.dims().get(rec.dim()[i]), rec.pos()[i])) return true;
        if (rec.blockEntities().stream().anyMatch(b -> in(b.dim(), b.pos())) || rec.acted().stream().anyMatch(a -> in(a.dim(), a.pos()))) return true;
        return unplaced(e) || cutShort(e) || rec.acted().isEmpty() && !(rec.players().isEmpty() && rec.entities().isEmpty()) ? null : false;
    }

    /** One that summoned or changed players before the journal kept where. */
    private static boolean unplaced(JsonObject e) {
        return !e.has("interrupted") && !e.has("acted") && (e.has("entities") || e.has("players"));
    }

    private boolean holds(JsonObject e) {
        if (where.isEmpty()) return true;
        JsonObject told = new JsonObject();
        String method = e.get("method").getAsString();
        int space = method.indexOf(' ');
        told.add("id", e.get("id"));
        told.addProperty("kind", space < 0 ? method : method.substring(0, space));
        if (space >= 0) told.addProperty("name", method.substring(space + 1));
        for (String k : List.of("agent", "mind", "scope", "players")) if (e.has(k)) told.add(k, e.get(k));
        if (e.has("requester")) told.add("for", e.get("requester"));
        return where.holds(told);
    }

    private boolean in(String at, long pos) {
        if (!at.equals(dim)) return false;
        if (lo == null) return true;
        int x = BlockPos.getX(pos), y = BlockPos.getY(pos), z = BlockPos.getZ(pos);
        return x >= lo.getX() && x <= hi.getX() && y >= lo.getY() && y <= hi.getY() && z >= lo.getZ() && z <= hi.getZ();
    }

    /** Whether it did something ({@code field}) in a chunk of the place. */
    private boolean near(JsonObject e, String field) {
        for (Journal.Area a : Journal.Area.of(e, field)) {
            if (lo == null ? a.dim().equals(dim) : a.meets(dim, lo.getX() >> 4, lo.getZ() >> 4, hi.getX() >> 4, hi.getZ() >> 4)) return true;
        }
        return false;
    }
}
