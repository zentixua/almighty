package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.query.Condition;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The entities and a mod's {@link Ship ships} of a place, a dimension or the whole server, chosen by type and by any field
 * ({@link EntityFields}): how many of each type there are, and those nearest to the place with the fields asked for.
 * Loaded ones only. What is read of them all can be much (an entity's whole saved data costs some tens of microseconds),
 * so a long list is read in portions; a short one at once.
 */
public final class EntityList extends Job {
    /** The answer is copied in one go: 500 with all they save take some 6 ms (as villagers, 3.4 KB each), 1000 took 12. */
    static final int MAX_ENTITIES = 500;
    static final int MAX_BOX = 2048;
    /** Reads a call does at once: about a millisecond; an entity's saved data counts as {@link #DATA_READS}. */
    private static final int AT_ONCE = 1000, DATA_READS = 20;

    private record Found(Object thing, String type, double distance) {}

    /** What the call asks for, read on the bridge thread. */
    public record Asked(Vec3 centre, AABB box, String type, Condition where, List<String> fields, int limit) {
        /** {@code center} + {@code radius}, a box {@code from}/{@code to}, or no place: everywhere. */
        public static Asked of(Args args) throws RpcException {
            AABB box = null;
            Vec3 centre = null;
            if (args.has("center")) {
                int[] c = args.ints("center", 3);
                int r = args.integer("radius", 64, 1, MAX_BOX / 2);
                centre = new Vec3(c[0] + 0.5, c[1] + 0.5, c[2] + 0.5);
                box = new AABB(centre, centre).inflate(r);
            } else if (args.has("from") || args.has("to")) {
                int[] a = args.ints("from", 3), b = args.ints("to", 3);
                box = new AABB(Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.min(a[2], b[2]),
                        Math.max(a[0], b[0]) + 1, Math.max(a[1], b[1]) + 1, Math.max(a[2], b[2]) + 1);
                if (box.getXsize() > MAX_BOX || box.getZsize() > MAX_BOX) throw RpcException.badRequest("Box: at most " + MAX_BOX + " blocks wide");
                centre = box.getCenter();
            } else if (args.has("radius")) {
                throw RpcException.badRequest("radius goes with center");
            }
            Condition where = Condition.parse(types(args.raw().get("where"), "where"), "where");
            EntityFields.check(where.paths(), "where");
            // It would hold for nobody, and read as "none there".
            if (centre == null && where.paths().contains("distance")) throw RpcException.badRequest("where: distance is from a place: give center or a box (from, to)");
            List<String> fields = args.has("fields") ? List.copyOf(new LinkedHashSet<>(args.strings("fields"))) : null;
            if (fields != null) EntityFields.check(fields, "fields");
            int limit = args.integer("limit", 50, 0, Integer.MAX_VALUE);
            if (limit > MAX_ENTITIES) {
                throw RpcException.badRequest("limit: at most " + MAX_ENTITIES + " in one answer (the counts are of all). For the rest ask by type or another field in where,"
                        + " or, with a place, for the field distance and then where {\"distance\": {\"gte\": the last one's}}");
            }
            return new Asked(centre, box, args.string("type", null), where, fields, limit);
        }

        /** {@code where}'s conditions on {@code type} with whole ids, as the argument {@code type} takes them; an unknown one is refused there too. */
        private static JsonElement types(JsonElement where, String at) throws RpcException {
            if (where instanceof JsonArray a) {
                JsonArray out = new JsonArray();
                for (JsonElement e : a) out.add(types(e, at));
                return out;
            }
            if (!(where instanceof JsonObject o)) return where;
            JsonObject out = new JsonObject();
            for (var e : o.entrySet()) {
                JsonElement v = e.getValue();
                if (Set.of("all", "any", "not").contains(e.getKey())) v = types(v, at + "." + e.getKey());
                else if (e.getKey().equals("type")) {
                    if (v instanceof JsonObject ops) {
                        JsonObject of = new JsonObject();
                        for (var op : ops.entrySet()) of.add(op.getKey(), Set.of("eq", "ne", "in").contains(op.getKey()) ? whole(op.getValue()) : op.getValue());
                        v = of;
                    } else v = whole(v);
                }
                out.add(e.getKey(), v);
            }
            return out;
        }

        private static JsonElement whole(JsonElement type) throws RpcException {
            if (type instanceof JsonArray a) {
                JsonArray out = new JsonArray();
                for (JsonElement e : a) out.add(whole(e));
                return out;
            }
            if (!(type instanceof JsonPrimitive p) || !p.isString()) return type;
            String text = p.getAsString();
            if (text.startsWith("#")) throw RpcException.badRequest("where.type: a tag goes in the argument type");
            if (ship(text) && Ships.available()) return new JsonPrimitive(Ship.TYPE);
            Predicate<EntityType<?>> named = EntityList.type(text);
            List<String> ids = BuiltInRegistries.ENTITY_TYPE.stream().filter(named).map(t -> EntityType.getKey(t).toString()).toList();
            if (ids.size() > 1) throw RpcException.badRequest("where.type: " + text + " is any of " + String.join(", ", ids) + ": name one whole");
            return new JsonPrimitive(ids.get(0));
        }

        /** Whether it asks for what entities save, which names other players. */
        public boolean data() {
            return EntityFields.data(where.paths()) || fields != null && EntityFields.data(fields);
        }

        /** Whether it chooses by what may be other players' to tell: to whoever may not see them "no rider" would be a lie. */
        public boolean byPlayers() {
            return EntityFields.ofPlayers(where.paths());
        }

        /** The fields an answer shows: across dimensions, where each is belongs to the usual ones. */
        private List<String> shown(boolean everywhere) {
            if (fields != null) return fields;
            if (!everywhere) return EntityFields.USUAL;
            List<String> out = new ArrayList<>(EntityFields.USUAL);
            out.add("dimension");
            return out;
        }
    }

    private final Asked asked;
    private final List<String> shown;
    private final EntityFields fields;
    private final Set<String> tested;
    private final List<Object> there = new ArrayList<>();
    private final List<Found> found = new ArrayList<>();
    /** Other players are among what was asked for, and not for whoever asks. */
    private final boolean leavesPlayersOut;
    private int next, total = -1;
    private final JsonArray list = new JsonArray();
    private JsonObject result;
    private long kept;
    private boolean dropped;

    /**
     * {@code dimension}: the one to look in; null: all, where no place is named. {@code players}: whether whoever asks
     * ({@code requester}) may see other players; {@code isBot}: the game master's own. Server thread.
     */
    public EntityList(MinecraftServer server, Asked asked, ServerLevel dimension, boolean players, UUID requester, Predicate<String> isBot) throws RpcException {
        super("entities");
        this.asked = asked;
        this.shown = asked.shown(dimension == null);
        this.tested = asked.where().paths();
        Set<String> all = new HashSet<>(tested);
        all.addAll(shown);
        this.fields = new EntityFields(all, players, requester, isBot);
        Predicate<EntityType<?>> type = type(asked.type());
        this.leavesPlayersOut = !players && (EntityFields.ofPlayers(shown) || BuiltInRegistries.ENTITY_TYPE.stream().anyMatch(t -> EntityType.getKey(t).toString().equals("minecraft:player") && type.test(t)));
        for (ServerLevel level : dimension == null ? server.getAllLevels() : List.of(dimension)) {
            // Alive only, as vanilla's selectors (@e): a mob killed in a chunk that does not tick keeps its body in the level
            // with no health and never finishes dying; counted, it read as a live mob that a kill had missed.
            Predicate<Entity> wanted = e -> e.isAlive() && type.test(e.getType())
                    && !(e instanceof ServerPlayer p && !ua.zentix.almighty.policy.Logins.here(p)) && !fields.hidden(e);
            if (asked.box() != null) there.addAll(level.getEntities((Entity) null, asked.box(), wanted));
            else for (Entity e : level.getAllEntities()) if (wanted.test(e)) there.add(e);
            if (asked.type() != null && !ship(asked.type())) continue;
            for (Ship s : Ships.all(level)) if (asked.box() == null || asked.box().intersects(s.box()) || asked.box().contains(s.pos())) there.add(s);
        }
    }

    private static boolean ship(String type) {
        return type.equals(Ship.TYPE) || type.equals("ship");
    }

    /** {@code zombie}, {@code minecraft:zombie} or a {@code #tag}; one the game does not know is refused, or it would read as "none here". */
    private static Predicate<EntityType<?>> type(String type) throws RpcException {
        if (type == null) return t -> true;
        if (ship(type) && Ships.available()) return t -> false;
        Set<EntityType<?>> any = new HashSet<>();
        if (type.startsWith("#")) {
            ResourceLocation id = ResourceLocation.tryParse(type.substring(1));
            if (id != null) {
                TagKey<EntityType<?>> tag = TagKey.create(Registries.ENTITY_TYPE, id);
                for (EntityType<?> t : BuiltInRegistries.ENTITY_TYPE) if (BuiltInRegistries.ENTITY_TYPE.wrapAsHolder(t).is(tag)) any.add(t);
            }
        } else {
            for (EntityType<?> t : BuiltInRegistries.ENTITY_TYPE) {
                ResourceLocation id = EntityType.getKey(t);
                if (id.toString().equals(type) || id.getPath().equals(type)) any.add(t);
            }
        }
        if (any.isEmpty()) throw RpcException.badRequest("type: no entity type " + type + " on this server");
        return any::contains;
    }

    /** Whether players are among what was asked for and are left out: whoever acts by the answer alone must not take it for "nobody there". */
    public boolean leavesPlayersOut() {
        return leavesPlayersOut;
    }

    /** Whether it is little enough to read at once: without a condition nothing is read of those not shown. */
    public boolean small() {
        long show = Math.min(asked.limit(), there.size());
        return (asked.where().isEmpty() ? 0 : there.size() * (long) (EntityFields.data(tested) ? DATA_READS : 1)) + show * (EntityFields.data(shown) ? DATA_READS : 1) <= AT_ONCE;
    }

    /** All of it, now. */
    public JsonObject now() {
        while (one()) { }
        return result;
    }

    @Override
    protected void step(Budget budget) {
        running();
        while (one()) if (!budget.left()) return;
        finish();
    }

    /** Reads or shows one more; false: that was all, and the answer is made. */
    private boolean one() {
        if (next < there.size()) {
            read(there.get(next++));
            return true;
        }
        if (result == null) begin();
        if (list.size() == Math.min(asked.limit(), found.size())) {
            result.add(asked.centre() == null ? "found" : "nearest", list);
            there.clear();
            found.clear();
            return false;
        }
        Object thing = found.get(list.size()).thing();
        list.add(fields.shown(thing, shown, asked.centre()));
        return true;
    }

    private void read(Object thing) {
        Entity e = thing instanceof Entity x ? x : null;
        if (e != null && e.isRemoved()) return;
        if (!asked.where().isEmpty() && !asked.where().holds(fields.of(thing, tested, asked.centre()))) return;
        Vec3 pos = e == null ? ((Ship) thing).pos() : e.position();
        found.add(new Found(thing, e == null ? Ship.TYPE : EntityType.getKey(e.getType()).toString(), asked.centre() == null ? 0 : pos.distanceToSqr(asked.centre())));
    }

    /** How many there are, before those shown. */
    private void begin() {
        Map<String, Integer> types = new HashMap<>();
        for (Found f : found) types.merge(f.type(), 1, Integer::sum);
        found.sort(Comparator.comparingDouble(Found::distance));
        result = new JsonObject();
        total = found.size();
        result.addProperty("total", total);
        result.add("by_type", Observe.top(types, types.size()));
        // Never silently: an answer without them would read as "nobody there". Said whether or not one was, which would tell where they are.
        if (leavesPlayersOut) result.addProperty("players_left_out", "other players are left out, as riders and owners too: seeing them needs almighty.observe.players");
    }

    @Override
    public boolean announce() {
        return unwatched();
    }

    @Override
    protected void release() {
        there.clear();
        found.clear();
    }

    /** Counts alone: anybody may look at the jobs, and what is listed is for who asked. */
    @Override
    protected void details(JsonObject out) {
        if (total >= 0) out.addProperty("total", total);
        if (dropped) out.addProperty("dropped", "the list is no longer kept: ask again");
    }

    /** It was read with the rights of who asked; to anybody else it may tell of players. */
    @Override
    public ua.zentix.almighty.policy.Node payloadNeeds() {
        return ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS;
    }

    /** The answer stays with the job, in about as many pixels of a picture as it takes of the heap. */
    @Override
    public long retained() {
        return kept;
    }

    @Override
    public void dropRetained() {
        if (kept == 0) return;
        kept = 0;
        dropped = true;
        withoutPayload();
    }

    @Override
    protected void payload(JsonObject out) {
        for (var e : result.entrySet()) out.add(e.getKey(), e.getValue());
        kept = list.size() * (EntityFields.data(shown) ? 10_000L : 500L);
        result = null;
    }
}
