package ua.zentix.almighty.script;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.Holder;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.feed.TypedCommand;
import ua.zentix.almighty.platform.GameEvents;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.PlainText;
import ua.zentix.almighty.platform.Platform;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Script and event values to JSON for the GM; JSON parameters to Groovy values. Game data is concise and reusable
 * in commands: position as {@code [x, y, z]}, block as a {@code /setblock} string, NBT as SNBT, entity as type,
 * name, uuid and position. Events expose their properties ({@code getX}/{@code isX} methods).
 * Unknown values use {@code toString()}. Nesting, list and string lengths are bounded so an accidentally large
 * object cannot inflate the response.
 */
public final class Json {
    static final int MAX_DEPTH = 8;
    static final int MAX_ITEMS = 1000;
    static final int MAX_TEXT = 4000;
    /** Event properties expand this many levels: entity, position, list of dropped items. */
    static final int EVENT_DEPTH = 2;

    private Json() {}

    /** Deeper than this, a value given to a call is refused (a cycle, most likely), never turned into text. */
    static final int EXACT_DEPTH = 64;
    /** Items and characters a call's arguments may hold together: the bridge's own request size ({@code Bridge.MAX_BODY}). */
    static final long EXACT_SIZE = 16L << 20;
    /** The same for a value converted on the server thread ({@code gm.sync}, a rule's bot program). */
    public static final long ON_MAIN_SIZE = 1L << 18;

    /** A value the GM reads (a script's result, an event): bounded, so an accidentally large object stays readable. */
    public static JsonElement from(Object value) {
        return from(value, MAX_DEPTH);
    }

    /**
     * A value the GM gives to a call (a script's {@code gm.call} arguments, a bot program): converted whole, never
     * clipped; the call's own limits refuse what is too big, with their reason (a settings text, two
     * source files and a 1 001-op build were cut by the bounds meant for answers, and each call acted on the cut).
     * Game objects inside (an entity, an item stack, an event) are described as for answers. Throws
     * {@link IllegalArgumentException} past {@value #EXACT_DEPTH} levels or the bridge's request size.
     */
    public static JsonElement exact(Object value) {
        return exact(value, EXACT_SIZE);
    }

    /**
     * As {@link #exact(Object)}, refused past {@code size} items and characters together, counted as it goes: a value
     * converted on the server thread (a {@code gm.sync} result, a rule's bot program) gets {@value #ON_MAIN_SIZE}, so
     * a huge or endless iterable is refused within a few milliseconds instead of freezing the tick.
     */
    public static JsonElement exact(Object value, long size) {
        return from(value, EXACT_DEPTH, new Size(size));
    }

    /** A value as {@link #from(Object)} gives it, and whether it holds free text anybody may have written ({@code stream/Words}). */
    public record Read(JsonElement json, boolean words) {}

    public static Read read(Object value) {
        Size size = new Size(0);
        return new Read(from(value, MAX_DEPTH, size), size.words);
    }

    static JsonElement from(Object v, int depth) {
        return from(v, depth, new Size(0));
    }

    /**
     * One conversion: what an exact one may still take, in items and characters ({@code max} 0: the bounds for answers
     * apply), and whether it met free text, which anybody may have written ({@link ua.zentix.almighty.stream.Words}): a
     * string, a name somebody gave, an item's data. Ids, places, numbers and the names of accounts are none.
     */
    private static final class Size {
        final long max;
        long left;
        boolean words;

        Size(long max) {
            this.max = max;
            this.left = max;
        }

        JsonPrimitive words(String s) {
            words = true;
            return text(s, this);
        }

        void take(long n) {
            if (max == 0) return;
            left -= n;
            if (left < 0) throw new IllegalArgumentException("larger than " + max + " items and characters together");
        }
    }

    /** An exact conversion is bounded only by {@code size}. */
    private static JsonElement from(Object v, int depth, Size size) {
        boolean bounded = size.max == 0;
        if (v == null) return JsonNull.INSTANCE;
        if (v instanceof JsonElement e) {
            size.words = true;
            return e;
        }
        if (v instanceof Boolean b) return new JsonPrimitive(b);
        if (v instanceof Number n) {
            double d = n.doubleValue();
            return Double.isNaN(d) || Double.isInfinite(d) ? new JsonPrimitive(n.toString()) : new JsonPrimitive(n);
        }
        if (v instanceof Character || v instanceof UUID) return text(v.toString(), size);
        if (v instanceof CharSequence) return size.words(v.toString());
        if (v instanceof Optional<?> o) return from(o.orElse(null), depth, size);
        if (v instanceof Component c) return ua.zentix.almighty.stream.Words.fixed(c) ? text(c.getString(), size) : size.words(c.getString());
        if (v instanceof ResourceLocation r) return text(r.toString(), size);
        if (v instanceof ResourceKey<?> k) return text(Mc.id(k).toString(), size);
        if (v instanceof Holder<?> h) return h.unwrapKey().<JsonElement>map(k -> text(Mc.id(k).toString(), size)).orElseGet(() -> from(h.value(), depth, size));
        if (v instanceof Level l) return text(Mc.id(l.dimension()).toString(), size);
        if (v instanceof Entity e) {
            size.words |= named(e);
            return entity(e);
        }
        if (v instanceof Vec3i p) return numbers(p.getX(), p.getY(), p.getZ());
        if (v instanceof Vec3 p) return numbers(round(p.x), round(p.y), round(p.z));
        if (v instanceof ChunkPos p) return numbers(Mc.chunkX(p), Mc.chunkZ(p));
        if (v instanceof BlockState s) return text(BlockStateParser.serialize(s), size);
        if (v instanceof Block b) return text(BuiltInRegistries.BLOCK.getKey(b).toString(), size);
        if (v instanceof Item i) return text(BuiltInRegistries.ITEM.getKey(i).toString(), size);
        if (v instanceof EntityType<?> t) return text(EntityType.getKey(t).toString(), size);
        if (v instanceof ItemStack s) return stack(s, size);
        if (v instanceof Tag t) return size.words(t.toString());
        if (v instanceof DamageSource d) return damage(d, size);
        if (v instanceof MinecraftServer) return text("server", size);
        if (v instanceof Enum<?> e) return text(e instanceof StringRepresentable s ? s.getSerializedName() : e.name(), size);
        if (v instanceof Class<?> c) return text(c.getName(), size);
        if (v instanceof Throwable t) return size.words(t.toString());
        if (depth <= 0) {
            if (!bounded) throw new IllegalArgumentException("nested deeper than " + EXACT_DEPTH + " levels");
            return unknown(v, size);
        }
        if (Platform.present() && Platform.get().events().isEvent(v)) return fields(v, Math.min(depth, EVENT_DEPTH), size, null, name -> true);
        if (v instanceof Map<?, ?> m) {
            JsonObject out = new JsonObject();
            int n = 0;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (bounded && n++ == MAX_ITEMS) {
                    out.addProperty("…", (m.size() - MAX_ITEMS) + " more");
                    break;
                }
                size.take(1);
                size.words |= e.getKey() instanceof CharSequence k && !KEY.matcher(k).matches();
                out.add(String.valueOf(e.getKey()), from(e.getValue(), depth - 1, size));
            }
            return out;
        }
        if (v instanceof Iterable<?> it) {
            JsonArray out = new JsonArray();
            int n = 0;
            for (Object o : it) {
                if (bounded && n++ == MAX_ITEMS) {
                    out.add("… and more");
                    break;
                }
                size.take(1);
                out.add(from(o, depth - 1, size));
            }
            return out;
        }
        if (v.getClass().isArray()) {
            JsonArray out = new JsonArray();
            int length = Array.getLength(v);
            int shown = bounded ? Math.min(length, MAX_ITEMS) : length;
            size.take(length);
            for (int i = 0; i < shown; i++) out.add(from(Array.get(v, i), depth - 1, size));
            if (shown < length) out.add("… " + (length - MAX_ITEMS) + " more");
            return out;
        }
        if (v instanceof Record r) {
            JsonObject out = new JsonObject();
            for (RecordComponent c : r.getClass().getRecordComponents()) {
                try {
                    Method m = c.getAccessor();
                    m.trySetAccessible();
                    out.add(c.getName(), from(m.invoke(r), depth - 1, size));
                } catch (ReflectiveOperationException | RuntimeException e) {
                    out.addProperty(c.getName(), "unreadable: " + e);
                }
            }
            return out;
        }
        return unknown(v, size);
    }

    /** Of the game's own types events hand out, those whose text is ids, numbers, places and what a datapack says. */
    private static final java.util.Set<Class<?>> PLAIN = java.util.Set.of(net.minecraft.world.effect.MobEffectInstance.class,
            net.minecraft.world.phys.AABB.class, net.minecraft.core.SectionPos.class, net.minecraft.world.entity.EntityDimensions.class,
            net.minecraft.world.level.material.FluidState.class, net.minecraft.stats.Stat.class,
            net.minecraft.advancements.Advancement.class, net.minecraft.advancements.AdvancementHolder.class, net.minecraft.advancements.AdvancementProgress.class);

    private static boolean plain(Object v) {
        return PLAIN.contains(v.getClass()) || Platform.present() && Platform.get().events().plain(v);
    }

    /** A key as code names things; a longer or freer one may be somebody's text. */
    private static final java.util.regex.Pattern KEY = java.util.regex.Pattern.compile("[A-Za-z0-9_]{1,32}");

    /** A value of a type nothing here knows, by its {@code toString()}: free text, unless it says no more than which object it is or the type is known for it. */
    private static JsonPrimitive unknown(Object v, Size size) {
        String s = String.valueOf(v);
        return plain(v) || s.equals(v.getClass().getName() + "@" + Integer.toHexString(v.hashCode())) ? text(s, size) : size.words(s);
    }

    /**
     * Event properties: public parameterless {@code getX()}/{@code isX()} methods declared by the event and its
     * ancestors (excluding the loader's event base class and {@link Object}), alphabetically. Skip methods that throw.
     * A command event has one property, {@code command}, as {@link TypedCommand} lets it be read: its getters hand out the
     * line as typed, passwords included. The properties that hold free text are marked as anybody's words
     * ({@link ua.zentix.almighty.stream.Words}): who an event is about did not have to write what it says.
     */
    public static JsonObject fields(Object event) {
        return fields(event, name -> true);
    }

    /** Only the properties whose names {@code asked} accepts: a condition on one of them does not pay for the rest. */
    public static JsonObject fields(Object event, Predicate<String> asked) {
        List<String> words = new ArrayList<>();
        JsonObject out = fields(event, EVENT_DEPTH, new Size(0), words, asked);
        return words.isEmpty() ? out : ua.zentix.almighty.stream.Words.unknown(out, words.toArray(String[]::new));
    }

    /** {@code words}: told the properties that hold free text (null: nobody asks which). */
    private static JsonObject fields(Object event, int depth, Size size, List<String> words, Predicate<String> asked) {
        JsonObject out = new JsonObject();
        GameEvents.Command command = Platform.present() ? Platform.get().events().command(event) : null;
        if (command != null) {
            String readable = TypedCommand.readable(command.source(), command.text());
            if (readable != null) property(out, "command", readable, depth, size, words);
            return out;
        }
        for (Getter g : GETTERS.get(event.getClass())) {
            if (!asked.test(g.property()) || out.has(g.property())) continue;
            try {
                property(out, g.property(), g.method().invoke(event), depth, size, words);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // A property unreadable without context is not an event property.
            }
        }
        if (Platform.present()) Platform.get().events().properties(event).forEach((k, v) -> {
            if (asked.test(k) && !out.has(k)) property(out, k, v, depth, size, words);
        });
        return out;
    }

    /** The names {@link #fields} gives the getters of an event of this class. */
    public static java.util.Set<String> properties(Class<?> type) {
        return GETTERS.get(type).stream().map(Getter::property).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    record Getter(String property, Method method) {}

    static List<Getter> getters(Object event) {
        return GETTERS.get(event.getClass());
    }

    /** The getters of a class, by the methods' names: listing and sorting them costs more than calling them. */
    private static final ClassValue<List<Getter>> GETTERS = new ClassValue<>() {
        @Override
        protected List<Getter> computeValue(Class<?> type) {
            List<Getter> out = new ArrayList<>();
            for (Method m : type.getMethods()) {
                String name = property(m);
                if (name == null) continue;
                m.trySetAccessible();
                out.add(new Getter(name, m));
            }
            out.sort(Comparator.comparing(g -> g.method().getName()));
            return List.copyOf(out);
        }
    };

    private static void property(JsonObject out, String name, Object v, int depth, Size size, List<String> words) {
        Size own = new Size(0);
        out.add(name, v instanceof Tag t ? whole(data(t, own)) : from(v, depth - 1, own));
        if (!own.words || Platform.present() && Platform.get().events().names(name)) return;
        size.words = true;
        if (words != null) words.add(name);
    }

    /** Whether somebody gave it its name (a player's is their account's). */
    private static boolean named(Entity e) {
        return e.hasCustomName() && !(e instanceof net.minecraft.world.entity.player.Player);
    }

    private static String property(Method m) {
        if (m.getParameterCount() != 0 || Modifier.isStatic(m.getModifiers()) || m.getReturnType() == void.class) return null;
        Class<?> owner = m.getDeclaringClass();
        if (owner == Object.class || Platform.present() && owner == Platform.get().events().base()) return null;
        String n = m.getName();
        String bare = n.startsWith("get") && n.length() > 3 ? n.substring(3)
                : n.startsWith("is") && n.length() > 2 && m.getReturnType() == boolean.class ? n.substring(2) : null;
        if (bare == null || !Character.isUpperCase(bare.charAt(0))) return null;
        return Character.toLowerCase(bare.charAt(0)) + bare.substring(1);
    }

    /** JSON to Groovy values: object as {@code Map}, array as {@code List}, integer as {@code Integer}/{@code Long}. */
    public static Object toJava(JsonElement json) {
        if (json == null || json.isJsonNull()) return null;
        if (json.isJsonObject()) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : json.getAsJsonObject().entrySet()) out.put(e.getKey(), toJava(e.getValue()));
            return out;
        }
        if (json.isJsonArray()) {
            List<Object> out = new ArrayList<>();
            for (JsonElement e : json.getAsJsonArray()) out.add(toJava(e));
            return out;
        }
        JsonPrimitive p = json.getAsJsonPrimitive();
        if (p.isBoolean()) return p.getAsBoolean();
        if (p.isString()) return p.getAsString();
        double d = p.getAsDouble();
        if (d == Math.rint(d) && Math.abs(d) < 9e15) {
            long l = (long) d;
            return l == (int) l ? (Object) (int) l : (Object) l;
        }
        return d;
    }

    public static JsonObject entity(Entity e) {
        JsonObject out = new JsonObject();
        out.addProperty("type", EntityType.getKey(e.getType()).toString());
        if (e.hasCustomName() || e instanceof net.minecraft.world.entity.player.Player) out.addProperty("name", e.getName().getString());
        out.addProperty("uuid", e.getUUID().toString());
        out.addProperty("dimension", Mc.id(e.level().dimension()).toString());
        out.add("pos", numbers(round(e.getX()), round(e.getY()), round(e.getZ())));
        if (e instanceof LivingEntity living) out.addProperty("health", Math.round(living.getHealth() * 10) / 10.0);
        if (e.isRemoved()) out.addProperty("removed", true);
        return out;
    }

    private static JsonObject stack(ItemStack s, Size size) {
        JsonObject out = new JsonObject();
        out.addProperty("item", BuiltInRegistries.ITEM.getKey(s.getItem()).toString());
        out.addProperty("count", s.getCount());
        if (s.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME)) out.add("name", size.words(s.getHoverName().getString()));
        // What the item was marked with (#745): a rule tells its own item from any other by it; a name is anyone's to copy.
        var marked = s.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        if (marked != null && !marked.isEmpty()) {
            out.add("data", data(marked.copyTag(), size));
        }
        return out;
    }

    /**
     * NBT an event carries (an item's mark, what a dialog's button sends), by its fields, so that {@code when} and
     * {@code then} name them. Read on every event a rule listens to: a large one is not written out, and named by its size.
     */
    private static JsonElement data(Tag tag, Size size) {
        size.words = true;
        return tag.sizeInBytes() > 4 * MAX_TEXT ? new JsonPrimitive(tag.sizeInBytes() + " bytes: too large to show")
                : net.minecraft.nbt.NbtOps.INSTANCE.convertTo(com.mojang.serialization.JsonOps.INSTANCE, tag);
    }

    /** A decimal without a fraction as a whole number: a dialog's slider sends 3 as 3.0, which no command takes for a count. */
    private static JsonElement whole(JsonElement e) {
        if (e instanceof JsonObject o) o.entrySet().forEach(x -> x.setValue(whole(x.getValue())));
        else if (e instanceof JsonArray a) a.asList().replaceAll(Json::whole);
        else if (e instanceof JsonPrimitive p && p.isNumber() && p.getAsDouble() == p.getAsLong()) return new JsonPrimitive(p.getAsLong());
        return e;
    }

    private static JsonObject damage(DamageSource d, Size size) {
        JsonObject out = new JsonObject();
        out.add("type", from(d.typeHolder(), 1));
        if (d.getEntity() != null) out.add("by", from(d.getEntity(), 1, size));
        if (d.getDirectEntity() != null && d.getDirectEntity() != d.getEntity()) out.add("direct", from(d.getDirectEntity(), 1, size));
        ItemStack weapon = d.getWeaponItem();
        if (weapon != null && !weapon.isEmpty()) out.add("weapon", stack(weapon, size));
        return out;
    }

    private static JsonPrimitive text(String s, Size size) {
        if (size.max == 0) return text(s);
        size.take(s.length());
        return new JsonPrimitive(s);
    }

    private static JsonPrimitive text(String s) {
        String clipped = PlainText.clip(s, MAX_TEXT + 1);
        return new JsonPrimitive(clipped.equals(s) ? s : clipped + " (" + s.length() + " characters)");
    }

    private static JsonArray numbers(Number... values) {
        JsonArray out = new JsonArray();
        for (Number n : values) out.add(n);
        return out;
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
