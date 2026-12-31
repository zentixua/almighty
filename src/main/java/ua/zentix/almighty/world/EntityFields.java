package ua.zentix.almighty.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.Inbox;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.query.Fields;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * What can be asked and shown of one thing in the world, an entity or a mod's {@link Ship}: named fields, read only when
 * asked for, and {@code data}, all the entity saves (vanilla's own form, what {@code /data get entity} shows), so a mod's
 * fields are reached without a word here. The same names serve a condition ({@code query/Condition}) and an answer. A thing
 * without a field (a cow's owner) simply has none. Saved data names players in many places (a leash's holder, whom a wolf is
 * angry at, who threw an item), mods' too, so only who may see players asks for it. Server thread.
 */
public final class EntityFields {
    private static final Logger LOG = LogUtils.getLogger();
    /** What an answer shows of each unless told otherwise. */
    static final List<String> USUAL = List.of("type", "name", "uuid", "pos", "health", "tags");
    static final String DATA = "data";
    private static final Set<String> KNOWN = Set.of("type", "name", "uuid", "pos", "health", "tags", "dimension", "distance", "rotation", "velocity",
            "speed", "max_health", "team", "vehicle", "passengers", "equipment", "effects", "owner", "gamemode", "bot", "hostile", DATA,
            // A ship's alone (Ship.describe).
            "orientation", "rotation_deg", "up", "angular_velocity", "box", "plot", "pivot");

    /** Whether whoever asks may see other players ({@code observe.players}); else nothing here tells of them. */
    private final boolean players;
    private final UUID requester;
    private final Predicate<String> isBot;
    /** The top-level keys of {@link #DATA} asked for; null: all of it. */
    private final Set<String> keys;

    /** {@code paths}: every field path that will be asked of it. */
    public EntityFields(Collection<String> paths, boolean players, UUID requester, Predicate<String> isBot) {
        this.players = players;
        this.requester = requester;
        this.isBot = isBot;
        Set<String> of = new LinkedHashSet<>();
        for (String path : paths) {
            if (path.equals(DATA)) of = null;
            else if (of != null && path.startsWith(DATA + ".")) of.add(path.split("\\.")[1]);
        }
        this.keys = of;
    }

    /**
     * {@code given}, a condition on these fields, with whole ids where it names a type of entity ({@code zombie}: {@code minecraft:zombie}), as
     * the argument {@code type} takes them; an unknown one is refused there too: equal to nothing, it would read as "none of them".
     * {@code late}: a value may be filled in when it is asked ({@code {name.field}}), and is left as it stands until then.
     */
    public static JsonElement types(JsonElement given, String at, boolean late) throws RpcException {
        if (given instanceof JsonArray a) {
            JsonArray out = new JsonArray();
            for (JsonElement e : a) out.add(types(e, at, late));
            return out;
        }
        if (!(given instanceof JsonObject o)) return given;
        JsonObject out = new JsonObject();
        for (var e : o.entrySet()) {
            JsonElement v = e.getValue();
            String here = at + "." + e.getKey();
            if (Set.of("all", "any", "not").contains(e.getKey())) v = types(v, here, late);
            else if (e.getKey().matches("type|vehicle\\.type|passengers\\.\\d+\\.type")) {
                if (v instanceof JsonObject ops) {
                    JsonObject of = new JsonObject();
                    for (var op : ops.entrySet()) of.add(op.getKey(), Set.of("ne", "in").contains(op.getKey()) ? whole(op.getValue(), here, late) : op.getValue());
                    v = of;
                } else v = whole(v, here, late);
            }
            out.add(e.getKey(), v);
        }
        return out;
    }

    private static JsonElement whole(JsonElement type, String at, boolean late) throws RpcException {
        if (type instanceof JsonArray a) {
            JsonArray out = new JsonArray();
            for (JsonElement e : a) out.add(whole(e, at, late));
            return out;
        }
        if (!(type instanceof JsonPrimitive p) || !p.isString() || late && p.getAsString().contains("{")) return type;
        String text = p.getAsString();
        if (text.startsWith("#")) throw RpcException.badRequest(at + ": a condition reads no tags: name the types with in (entities takes a tag in its argument type)");
        if (EntityList.ship(text) && Ships.available()) return new JsonPrimitive(Ship.TYPE);
        Predicate<EntityType<?>> named = EntityList.type(text);
        List<String> ids = BuiltInRegistries.ENTITY_TYPE.stream().filter(named).map(t -> EntityType.getKey(t).toString()).toList();
        if (ids.size() > 1) throw RpcException.badRequest(at + ": " + text + " is any of " + String.join(", ", ids) + ": name one whole");
        return new JsonPrimitive(ids.get(0));
    }

    /** Refuses a path whose field nothing here has: a slip would read as "none of them". */
    static void check(Collection<String> paths, String at) throws RpcException {
        check(paths, at, KNOWN);
    }

    /** The same where only {@code there} can be asked. */
    public static void check(Collection<String> paths, String at, Set<String> there) throws RpcException {
        for (String path : paths) {
            String field = path.split("\\.", 2)[0];
            if (path.endsWith(".") || path.contains("..")) throw RpcException.badRequest(at + ": \"" + path + "\" has an empty part");
            if (!there.contains(field)) {
                throw RpcException.badRequest(at + ": no field \"" + field + "\"; there are " + String.join(", ", new java.util.TreeSet<>(there))
                        + (there.contains(DATA) ? " (data.<path>: what the entity saves, as /data get entity shows it)" : ""));
            }
        }
    }

    /** What is usually shown of an entity, to whoever may see it. */
    static JsonObject usual(Entity e) {
        return new EntityFields(USUAL, true, null, n -> false).shown(e, USUAL, null);
    }

    /** Whether {@code paths} name what may be another player's to tell: who rides, whose pet it is, and by that its team. */
    static boolean ofPlayers(Collection<String> paths) {
        return paths.stream().anyMatch(p -> Set.of("vehicle", "passengers", "owner", "team").contains(p.split("\\.", 2)[0]));
    }

    static boolean data(Collection<String> paths) {
        return paths.stream().anyMatch(p -> p.equals(DATA) || p.startsWith(DATA + "."));
    }

    /** Whether whoever asks may not see it at all: another player. A bot is the game master's own. */
    boolean hidden(Entity e) {
        return !players && e instanceof ServerPlayer p && !bot(p) && !p.getUUID().equals(requester);
    }

    private boolean bot(ServerPlayer p) {
        return isBot.test(Mc.name(p.getGameProfile()));
    }

    /** The fields {@code paths} ask for, each under its first name, so that {@link Fields} finds every path in it. */
    public JsonObject of(Object thing, Collection<String> paths, Vec3 centre) {
        JsonObject out = new JsonObject();
        JsonObject ship = thing instanceof Ship s ? s.describe() : null;
        for (String path : paths) {
            String field = path.split("\\.", 2)[0];
            if (out.has(field)) continue;
            JsonElement v = ship != null ? ship((Ship) thing, ship, field, centre) : of((Entity) thing, field, centre);
            if (v != null) out.add(field, v);
        }
        return out;
    }

    private static JsonElement ship(Ship ship, JsonObject described, String field, Vec3 centre) {
        return switch (field) {
            case "type" -> new JsonPrimitive(Ship.TYPE);
            case "distance" -> centre == null ? null : new JsonPrimitive(Observe.round(ship.pos().distanceTo(centre), 1));
            default -> described.get(field);
        };
    }

    private JsonElement of(Entity e, String field, Vec3 centre) {
        LivingEntity living = e instanceof LivingEntity l ? l : null;
        return switch (field) {
            case "type" -> new JsonPrimitive(EntityType.getKey(e.getType()).toString());
            case "name" -> e instanceof ServerPlayer || e.hasCustomName() ? new JsonPrimitive(e.getName().getString()) : null;
            case "uuid" -> new JsonPrimitive(e.getUUID().toString());
            case "pos" -> Observe.vec(e.position());
            case "dimension" -> new JsonPrimitive(Dims.id((ServerLevel) e.level()));
            case "distance" -> centre == null ? null : new JsonPrimitive(Observe.round(e.position().distanceTo(centre), 1));
            case "rotation" -> {
                JsonArray r = new JsonArray();
                r.add(Observe.round(e.getYRot(), 1));
                r.add(Observe.round(e.getXRot(), 1));
                yield r;
            }
            // Blocks a second, as a ship's. A player moves on their own computer: the server knows what their last packets said.
            case "velocity" -> Observe.vec(movement(e));
            case "speed" -> new JsonPrimitive(Observe.round(movement(e).length(), 1));
            case "health" -> living == null ? null : new JsonPrimitive(Observe.round(living.getHealth(), 1));
            case "max_health" -> living == null ? null : new JsonPrimitive(Observe.round(living.getMaxHealth(), 1));
            // A pet is on its owner's team while they are online.
            case "team" -> e.getTeam() == null || !players && e instanceof OwnableEntity ? null : new JsonPrimitive(e.getTeam().getName());
            case "tags" -> {
                if (Mc.tags(e).isEmpty()) yield null;
                JsonArray tags = new JsonArray();
                Mc.tags(e).forEach(tags::add);
                yield tags;
            }
            case "vehicle" -> e.getVehicle() == null || hidden(e.getVehicle()) ? null : named(e.getVehicle());
            case "passengers" -> {
                JsonArray riders = new JsonArray();
                for (Entity p : e.getPassengers()) if (!hidden(p)) riders.add(named(p));
                yield riders.isEmpty() ? null : riders;
            }
            case "equipment" -> living == null ? null : equipment(living);
            case "effects" -> living == null || living.getActiveEffects().isEmpty() ? null : effects(living);
            case "owner" -> owner(e);
            case "gamemode" -> e instanceof ServerPlayer p ? new JsonPrimitive(p.gameMode.getGameModeForPlayer().getName()) : null;
            case "bot" -> e instanceof ServerPlayer p ? new JsonPrimitive(bot(p)) : null;
            // What vanilla itself calls an enemy: a monster, a slime, a ghast.
            case "hostile" -> living == null ? null : new JsonPrimitive(e instanceof Enemy);
            case DATA -> saved(e);
            default -> null;
        };
    }

    /**
     * Blocks a second. What nobody steers went as far as the last tick moved it: vanilla's own movement of it is what is left for the
     * next one, gravity's pull on whoever stands included. Where nothing ticks, nothing moves.
     */
    private static Vec3 movement(Entity e) {
        if (e instanceof ServerPlayer && e.getVehicle() != null && e.getVehicle().getControllingPassenger() != e) return movement(e.getVehicle());
        if (e instanceof ServerPlayer || e.getControllingPassenger() instanceof ServerPlayer) {
            Vec3 told = e.getKnownMovement();
            // A bot has no computer of its own: what it steers the server moves, and tells no one.
            boolean bot = (e instanceof ServerPlayer ? e : e.getControllingPassenger()) instanceof ua.zentix.almighty.bot.BotPlayer;
            if (!bot || !told.equals(Vec3.ZERO)) return told.scale(20);
            if (e.getVehicle() != null) return movement(e.getVehicle());
        }
        ServerLevel level = (ServerLevel) e.level();
        if (!level.isPositionEntityTicking(e.blockPosition()) || level.tickRateManager().isEntityFrozen(e.getRootVehicle())) return Vec3.ZERO;
        return e.position().subtract(e.xo, e.yo, e.zo).scale(20);
    }

    /** Enough of another entity to know it and to ask for it. */
    private static JsonObject named(Entity e) {
        JsonObject o = new JsonObject();
        o.addProperty("type", EntityType.getKey(e.getType()).toString());
        if (e instanceof ServerPlayer || e.hasCustomName()) o.addProperty("name", e.getName().getString());
        o.addProperty("uuid", e.getUUID().toString());
        return o;
    }

    /** What it holds and wears, by vanilla's slot names. */
    private static JsonObject equipment(LivingEntity e) {
        JsonObject out = new JsonObject();
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            ItemStack stack = e.getItemBySlot(slot);
            if (stack.isEmpty()) continue;
            JsonObject item = new JsonObject();
            item.addProperty("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            if (stack.getCount() > 1) item.addProperty("count", stack.getCount());
            out.add(slot.getName(), item);
        }
        return out.size() == 0 ? null : out;
    }

    static JsonArray effects(LivingEntity e) {
        JsonArray out = new JsonArray();
        for (MobEffectInstance effect : e.getActiveEffects()) {
            JsonObject o = new JsonObject();
            o.addProperty("effect", effect.getEffect().getRegisteredName());
            o.addProperty("amplifier", effect.getAmplifier());
            o.addProperty("ticks", effect.getDuration());
            out.add(o);
        }
        return out;
    }

    /** Whose pet it is: a player's name where they are online, else their UUID. */
    private JsonElement owner(Entity e) {
        if (!(e instanceof OwnableEntity o) || !(Mc.ownerId(o) instanceof UUID id) || !players && !id.equals(requester)) return null;
        ServerPlayer online = e.level().getServer() == null ? null : e.level().getServer().getPlayerList().getPlayer(id);
        return new JsonPrimitive(online == null ? id.toString() : Mc.name(online.getGameProfile()));
    }

    /** A mod's entity that cannot be saved has none: one such never fails a whole list. */
    private JsonElement saved(Entity e) {
        CompoundTag all;
        try {
            all = Mc.savedData(e);
        } catch (RuntimeException broken) {
            LOG.warn("Almighty: {} cannot be read: {}", EntityType.getKey(e.getType()), broken.toString());
            return null;
        }
        CompoundTag asked = all;
        if (keys != null) {
            asked = new CompoundTag();
            for (String k : keys) if (all.get(k) != null) asked.put(k, all.get(k));
        }
        return NbtOps.INSTANCE.convertTo(JsonOps.INSTANCE, asked);
    }

    /**
     * What an answer shows of it: the paths as they were asked, those it has; a name a player wrote is said to be
     * untrusted, data never instructions.
     */
    public JsonObject shown(Object thing, List<String> paths, Vec3 centre) {
        JsonObject read = of(thing, paths, centre), out = new JsonObject();
        List<String> theirs = new ArrayList<>();
        for (String path : paths) {
            JsonElement v = Fields.at(read, path);
            if (v == null) continue;
            out.add(path, v);
            if (path.equals("name") && !(thing instanceof ServerPlayer) || thing instanceof Entity && (path.startsWith("vehicle") || path.startsWith("passengers")
                    || path.startsWith(DATA))) theirs.add(path);
        }
        if (!theirs.isEmpty()) out.add("untrusted", Inbox.untrusted(theirs.toArray(String[]::new)));
        return out;
    }
}
