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
 * <p>Seconds back are counted once. A list answers with its choice as it was read then ({@link #fixed}: {@code between} for the time,
 * people as UUIDs), and an undo given that means the same changes however much later it is.
 *
 * <p>A place is asked in two steps. The index tells the chunks a change wrote in ({@code area}), did anything else in ({@code
 * acted}) and where the players it changed were ({@code stood}); whether it was in the box itself its own records tell, read for the
 * changes that come so far. Nothing is guessed: a change still being written, and one whose place or people nobody can tell, are named apart
 * ({@link Chosen}). Nor does it tell a caller where others stood who may not see them: a change that only that would decide is named
 * apart wherever it was, or boxes halved again and again would find them.
 *
 * <p>Cost: a full journal (20,000 changes) is gone through in 40 to 70 ms, never on the server thread ({@link Journal#search}).
 */
public final class ChangeChoice {
    /** What can be asked of a change. */
    static final Set<String> FIELDS = Set.of("id", "kind", "name", "agent", "mind", "scope", "for", "players");
    private static final Set<String> WORDS = Set.of("from", "to", "dimension", "since", "until", "between", "where");
    private static final long TEN_YEARS = 10L * 366 * 24 * 3600;

    /** Every change. */
    public static final ChangeChoice ALL = new ChangeChoice(null, null, null, 0, Long.MAX_VALUE, Condition.ALWAYS, null, null, false);

    /**
     * What is meant, newest first; {@code open}: still being written, so not judged; {@code undecided}: cannot be;
     * {@code kinds}: when {@code kind} was asked and nothing is meant, those there are.
     */
    public record Chosen(List<JsonObject> changes, List<Long> open, List<Long> undecided, Set<String> kinds) {}

    /** {@code dim} null: anywhere; {@code lo} null: anywhere in it. */
    private final String dim;
    private final BlockPos lo, hi;
    private final long since, until;
    private final Condition where;
    /** Whose place decides; null: everybody's. */
    private final Predicate<UUID> sees;
    private final JsonObject fixed;
    private final boolean narrows;
    /** Whether {@code where} asks whom a change did something to, and what of it does not. */
    private final boolean asksPlayers;
    private final Condition told;

    private ChangeChoice(String dim, BlockPos lo, BlockPos hi, long since, long until, Condition where, Predicate<UUID> sees, JsonObject fixed, boolean narrows) {
        this.dim = dim;
        this.lo = lo;
        this.hi = hi;
        this.since = since;
        this.until = until;
        this.where = where;
        this.sees = sees;
        this.fixed = fixed;
        this.narrows = narrows;
        Predicate<Set<String>> players = paths -> paths.stream().anyMatch(p -> p.startsWith("players"));
        this.asksPlayers = players.test(where.paths());
        this.told = where.part(players.negate());
    }

    /**
     * {@code a}'s {@code select}; none: {@link #ALL}. {@code now}: when the call was made ({@code Confirmations.madeAt}); {@code sees}: whose place
     * its caller may know, null: everybody's. Server thread (it finds people by name).
     */
    public static ChangeChoice of(GmServer gm, Args a, long now, Predicate<UUID> sees) throws RpcException {
        if (!a.has("select")) return ALL;
        Args s = new Args(a.object("select"), a.caller());
        String dim = null;
        if (s.has("dimension") || s.has("from") || s.has("to")) dim = Dims.id(Dims.level(gm.server(), s));
        return of(s, dim, now, text -> {
            var who = gm.people().person(text);
            if (who == null) throw RpcException.notFound(gm.people().nobody(text));
            return Mc.id(who);
        }, sees);
    }

    /** Whom a name or a UUID means. */
    interface Whom {
        UUID of(String text) throws RpcException;
    }

    static ChangeChoice of(Args s, String dim, long now, Whom whom, Predicate<UUID> sees) throws RpcException {
        for (String k : s.raw().keySet()) {
            if (!WORDS.contains(k)) throw RpcException.badRequest("select: no \"" + k + "\"; there are from and to (a box), dimension, since and until (seconds back) or a list's between, and where (conditions on "
                    + String.join(", ", new java.util.TreeSet<>(FIELDS)) + ")");
        }
        BlockPos lo = null, hi = null;
        if (s.has("from") || s.has("to")) {
            int[] from = s.ints("from", 3), to = s.ints("to", 3);
            lo = new BlockPos(Math.min(from[0], to[0]), Math.min(from[1], to[1]), Math.min(from[2], to[2]));
            hi = new BlockPos(Math.max(from[0], to[0]), Math.max(from[1], to[1]), Math.max(from[2], to[2]));
        }
        long since = s.has("since") ? now - 1000 * s.longValue("since", 0, 1, TEN_YEARS) : 0;
        // A change begun in this very millisecond is one there is.
        long until = s.has("until") ? now - 1000 * s.longValue("until", 0, 0, TEN_YEARS) : now + 1;
        if (since >= until) throw RpcException.badRequest("select.until: fewer seconds back than since");
        if (s.has("between")) {
            if (s.has("since") || s.has("until")) throw RpcException.badRequest("select: between is a list's since and until, fixed: give it or these, not both");
            long[] ends = ends(s.string("between"), now);
            since = ends[0];
            until = ends[1];
        }
        JsonElement asked = Condition.swapped(s.raw().get("where"), "select.where", field -> !GROUPS.contains(field), Set.of("ne", "in", "contains", "lt", "lte", "gt", "gte"),
                (value, field, op, at) -> value(value, field, op, at, whom));
        Condition where = Condition.parse(asked, "select.where");
        EntityFields.check(where.paths(), "select.where", FIELDS);
        for (String path : where.paths()) {
            // Never there, so under a not every change.
            if (path.contains(".")) {
                String field = path.substring(0, path.indexOf('.'));
                throw RpcException.badRequest("select.where: \"" + path + "\": a field here has nothing within it: say {\"" + field + "\": "
                        + (field.equals("players") ? "{\"contains\": \"<name or UUID>\"}" : field.equals("for") ? "\"<name or UUID>\"" : "<value>") + "}");
            }
        }
        JsonObject fixed = s.raw().deepCopy();
        fixed.remove("since");
        fixed.remove("until");
        if (dim != null) fixed.addProperty("dimension", dim);
        fixed.addProperty("between", since + "-" + until);
        if (asked != null) fixed.add("where", asked);
        return new ChangeChoice(dim, lo, hi, since, until, where, sees, fixed, dim != null || s.has("since") || s.has("until") || s.has("between") || !where.isEmpty());
    }

    private static final Set<String> GROUPS = Set.of("all", "any", "not");

    /**
     * One value of {@code where}, people by UUID. What no change could ever equal (a list, a number for a name) is refused with the form that
     * works: under a {@code not} it would mean every change.
     */
    private static JsonElement value(JsonElement value, String field, String op, String at, Whom whom) throws RpcException {
        boolean players = field.equals("players") || field.startsWith("players.");
        if (players && !(field.equals("players") && "contains".equals(op))) {
            throw RpcException.badRequest(at + ": those a change did something to are a list: say {\"players\": {\"contains\": \"<name>\"}}, within a not for the others");
        }
        if (op != null && (op.startsWith("lt") || op.startsWith("gt")) && !field.equals("id")) throw RpcException.badRequest(at + ": only id is a number");
        if (value.isJsonArray() || value.isJsonObject()) {
            throw RpcException.badRequest(at + ": one value; several are " + (players ? "{\"any\": [{\"players\": {\"contains\": \"<name>\"}}, ...]}" : "{\"" + field + "\": {\"in\": [...]}}"));
        }
        if (!players && !field.equals("for") || value.isJsonNull()) return value;
        if (!value.getAsJsonPrimitive().isString()) throw RpcException.badRequest(at + ": a player's name or UUID");
        return new JsonPrimitive(whom.of(value.getAsString()).toString());
    }

    /** {@code <since ms>-<until ms>}, as a list gave it. */
    private static long[] ends(String between, long now) throws RpcException {
        String[] parts = between.split("-");
        try {
            long[] ends = {Long.parseLong(parts[0]), Long.parseLong(parts[1])};
            if (parts.length == 2 && ends[0] < ends[1] && ends[1] <= now + 1) return ends;
        } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
            // Said below.
        }
        throw RpcException.badRequest("select.between: as a list with a select answered it, unchanged (since and until count seconds back)");
    }

    /** The {@code select} that means the same whenever it is given; null: there was none. */
    public JsonObject fixed() {
        return fixed;
    }

    /** Whether it leaves any change out by what it says. */
    public boolean narrows() {
        return narrows;
    }

    /** The changes of {@code journal} that {@code of} accepts and this means. Never on the server thread: it may read their files. */
    Chosen in(Journal journal, Predicate<JsonObject> of, Function<CompoundTag, BlockState> states) {
        List<JsonObject> changes = new ArrayList<>();
        List<Long> open = new ArrayList<>(), undecided = new ArrayList<>();
        Set<String> kinds = new java.util.TreeSet<>();
        boolean asksKind = where.paths().contains("kind");
        for (JsonObject e : journal.search(e -> {
            if (!of.test(e)) return false;
            if (asksKind) kinds.add(kind(e));
            return may(e);
        })) {
            long id = e.get("id").getAsLong();
            if (e.has("open")) {
                open.add(id);
                continue;
            }
            Boolean is = is(e, () -> journal.read(id, states));
            if (is == null) undecided.add(id);
            else if (is) changes.add(e);
        }
        return new Chosen(changes, open, undecided, changes.isEmpty() && open.isEmpty() && undecided.isEmpty() ? kinds : Set.of());
    }

    /** Whether the change of this index entry may be meant, by what the index tells. */
    boolean may(JsonObject e) {
        long time = e.get("time").getAsLong();
        if (time < since || time >= until) return false;
        if (untold(e) ? !told.holds(told(e)) : !holds(e)) return false;
        return dim == null || !e.has("placed") || cutShort(e) || near(e, "area") || near(e, "acted") || (sees == null ? near(e, "stood") : e.has("stood"));
    }

    /** Whether it asks whom the change did something to and the entry does not name them all: still open, cut by a crash, or its file failed on the way. */
    private boolean untold(JsonObject e) {
        return asksPlayers && (e.has("open") || e.has("interrupted") || e.has("failed"));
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
        boolean untold = untold(e);
        if (untold && e.has("failed")) return null;
        if (!untold && (dim == null || lo == null && (near(e, "area") || near(e, "acted") || sees == null && near(e, "stood")))) return true;
        JournalFiles.Records rec;
        try {
            rec = reading.get();
        } catch (IOException x) {
            return null;
        }
        if (untold) {
            if (!rec.players().isEmpty()) {
                JsonArray players = new JsonArray();
                for (CompoundTag p : rec.players()) players.add(Mc.text(p.get("player")));
                e.add("players", players);
            }
            if (!holds(e)) return false;
        }
        if (dim == null) return true;
        for (int i = 0; i < rec.size(); i++) if (in(rec.dims().get(rec.dim()[i]), rec.pos()[i])) return true;
        if (rec.blockEntities().stream().anyMatch(b -> in(b.dim(), b.pos())) || rec.acted().stream().anyMatch(a -> in(a.dim(), a.pos()))) return true;
        boolean hidden = false;
        for (JournalFiles.Stood p : rec.stood()) {
            if (sees != null && !sees.test(p.player())) hidden = true;
            else if (in(p.dim(), p.pos())) return true;
        }
        // From before the journal kept where: what it summoned, whom it changed.
        boolean unplaced = rec.acted().isEmpty() && !rec.entities().isEmpty() || rec.stood().isEmpty() && !rec.players().isEmpty();
        return hidden || unplaced || cutShort(e) ? null : false;
    }

    private static String kind(JsonObject e) {
        String method = e.get("method").getAsString();
        int space = method.indexOf(' ');
        return space < 0 ? method : method.substring(0, space);
    }

    private boolean holds(JsonObject e) {
        return where.isEmpty() || where.holds(told(e));
    }

    /** What {@code where} is asked of. */
    private static JsonObject told(JsonObject e) {
        JsonObject told = new JsonObject();
        String method = e.get("method").getAsString();
        int space = method.indexOf(' ');
        told.add("id", e.get("id"));
        told.addProperty("kind", kind(e));
        if (space >= 0) told.addProperty("name", method.substring(space + 1));
        for (String k : List.of("agent", "mind", "scope", "players")) if (e.has(k)) told.add(k, e.get(k));
        if (e.has("requester")) told.add("for", e.get("requester"));
        return told;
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
