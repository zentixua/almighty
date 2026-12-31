package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.BlockPos;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.query.Condition;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.EntityFields;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Which changes of the journal a call means ({@code select} of {@code scope undo} and {@code scope list}): where they were made (a
 * box, as {@code view history} takes it), when ({@code since} and {@code until}, seconds back, as there), and a {@link Condition}
 * on what is known of each: whom it was made for, whom it changed, by which call, rule, mind or agent.
 *
 * <p>Cost: a full journal (20,000 changes) is gone through in 40 to 70 ms, never on the server thread ({@link Journal#search}).
 *
 * <p>A place is asked in two steps. The index tells at once where a change may have been: the chunks it wrote in ({@code area}) and
 * the places of what is no block write ({@code spots}). Whether it wrote a block in the box itself only its own records tell, so
 * they are read for the changes that come so far, off the server thread; an undo reads them anyway.
 */
public final class ChangeChoice {
    /** What can be asked of a change. */
    static final Set<String> FIELDS = Set.of("id", "kind", "name", "agent", "mind", "scope", "for", "players");
    private static final Set<String> WORDS = Set.of("from", "to", "dimension", "since", "until", "where");
    private static final long TEN_YEARS = 10L * 366 * 24 * 3600;

    /** Every change. */
    public static final ChangeChoice ALL = new ChangeChoice(null, null, null, Long.MIN_VALUE, Long.MAX_VALUE, Condition.ALWAYS, id -> null);

    /** {@code dim} null: anywhere; {@code lo} null: anywhere in it. */
    private final String dim;
    private final BlockPos lo, hi;
    private final long since, until;
    private final Condition where;
    private final Function<UUID, String> names;
    /** Each person's name, looked up once: a journal holds up to 20,000 changes of few people. */
    private final Map<String, String> known = new HashMap<>();

    private ChangeChoice(String dim, BlockPos lo, BlockPos hi, long since, long until, Condition where, Function<UUID, String> names) {
        this.dim = dim;
        this.lo = lo;
        this.hi = hi;
        this.since = since;
        this.until = until;
        this.where = where;
        this.names = names;
    }

    /** {@code a}'s {@code select}; none: {@link #ALL}. */
    public static ChangeChoice of(GmServer gm, Args a) throws RpcException {
        if (!a.has("select")) return ALL;
        Args s = new Args(a.object("select"), a.caller());
        String dim = null;
        if (s.has("dimension") || s.has("from") || s.has("to")) dim = Dims.id(Dims.level(gm.server(), s));
        return of(s, dim, System.currentTimeMillis(), gm.people()::nameOf);
    }

    static ChangeChoice of(Args s, String dim, long now, Function<UUID, String> names) throws RpcException {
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
        Condition where = Condition.parse(s.raw().get("where"), "select.where");
        EntityFields.check(where.paths(), "select.where", FIELDS);
        return new ChangeChoice(dim, lo, hi, since, until, where, names);
    }

    /** Whether the change of this index entry may be meant: by all but where in a chunk it wrote. One thread at a time. */
    public boolean may(JsonObject e) {
        long time = e.get("time").getAsLong();
        if (time < since || time >= until) return false;
        if (!where.isEmpty() && !where.holds(told(e))) return false;
        // One still open has not said yet where it was, one a crash cut never did.
        return dim == null || e.has("open") || e.has("interrupted") || spot(e) || chunks(e);
    }

    /** Whether it is meant, by its own records where the index cannot tell. Never on the server thread: it reads the change's file. */
    public boolean is(JsonObject e, Journal journal, Function<net.minecraft.nbt.CompoundTag, net.minecraft.world.level.block.state.BlockState> states) {
        if (lo == null && !e.has("interrupted") || dim == null || e.has("open") || spot(e)) return true;
        try {
            JournalFiles.Records rec = journal.read(e.get("id").getAsLong(), states);
            for (int i = 0; i < rec.size(); i++) if (rec.dims().get(rec.dim()[i]).equals(dim) && in(BlockPos.of(rec.pos()[i]))) return true;
            return rec.blockEntities().stream().anyMatch(b -> b.dim().equals(dim) && in(BlockPos.of(b.pos())));
        } catch (IOException x) {
            // Said as one that cannot be read when it is undone.
            return true;
        }
    }

    private JsonObject told(JsonObject e) {
        JsonObject out = new JsonObject();
        String method = e.get("method").getAsString();
        int space = method.indexOf(' ');
        out.add("id", e.get("id"));
        out.addProperty("kind", space < 0 ? method : method.substring(0, space));
        if (space >= 0) out.addProperty("name", method.substring(space + 1));
        for (String k : List.of("agent", "mind", "scope")) if (e.has(k)) out.add(k, e.get(k));
        if (e.has("requester")) out.addProperty("for", name(e.get("requester")));
        if (e.has("players")) {
            JsonArray players = new JsonArray();
            for (JsonElement p : e.getAsJsonArray("players")) players.add(name(p));
            out.add("players", players);
        }
        return out;
    }

    /** Their name, or the id itself of one the server has forgotten. */
    private String name(JsonElement id) {
        return known.computeIfAbsent(id.getAsString(), k -> {
            String name = names.apply(UUID.fromString(k));
            return name == null ? k : name;
        });
    }

    private boolean in(BlockPos p) {
        return lo == null || p.getX() >= lo.getX() && p.getX() <= hi.getX() && p.getY() >= lo.getY() && p.getY() <= hi.getY()
                && p.getZ() >= lo.getZ() && p.getZ() <= hi.getZ();
    }

    /** One of the places that are no block writes is meant. */
    private boolean spot(JsonObject e) {
        if (!e.has("spots")) return false;
        for (JsonElement el : e.getAsJsonArray("spots")) {
            JsonObject s = el.getAsJsonObject();
            if (!s.get("dim").getAsString().equals(dim)) continue;
            for (JsonElement at : s.getAsJsonArray("at")) if (in(BlockPos.of(((JsonPrimitive) at).getAsLong()))) return true;
        }
        return false;
    }

    private boolean chunks(JsonObject e) {
        for (Journal.Area a : Journal.Area.of(e)) {
            if (lo == null ? a.dim().equals(dim) : a.meets(dim, lo.getX() >> 4, lo.getZ() >> 4, hi.getX() >> 4, hi.getZ() >> 4)) return true;
        }
        return false;
    }
}
