package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * What an undo keeps of a player beside their items ({@link PlayerSnapshot}): a list of fields, each read as values by
 * key, so a change is the values that differ before and after it whatever command made it. A new field is one more entry
 * of {@link #FIELDS}, never a case for a command.
 *
 * <p>Conflict-aware, as slots are: a value goes back only while it still is what the change left. An amount (experience,
 * health, food) gives back only the change's own difference, so what the player earned or lost since stays; it stays
 * whole when the difference can no longer be taken (the given levels were spent, taking the health would kill).
 *
 * <p>Not kept: attributes, advancements, recipes, the respawn point, what someone rides, a player's own data
 * of a mod, and what a value led to while it held (items taken out in creative, a fall after a flight, the health an effect
 * gave or took on later ticks: also one that acts at once does so a tick after its command, {@link #acts}).
 */
public final class PlayerState {
    private PlayerState() {}

    /** Whether a parsed argument names an effect that acts at once ({@code instant_health}): what it did is in no change. */
    public static boolean acts(Object parsed) {
        return Mc.mobEffects(parsed).stream().anyMatch(Mc::instant);
    }

    /** What became of one value. */
    enum Back {
        /** As it was before the change. */
        DONE,
        /** Changed since: left as it is. */
        KEPT,
        /** Where the player goes back to is not loaded, or its blocks are still being put back: all of theirs waits ({@link PlacesBack}). */
        LATER
    }

    /** One value a change altered: {@code before} or {@code after} empty where the player had none. */
    record Part<T>(Field<T> field, String key, Optional<T> before, Optional<T> after) {
        static final Codec<Part<?>> CODEC = Codec.STRING.<Field<?>>comapFlatMap(PlayerState::field, f -> f.name).dispatch("field", Part::field, Field::parts);

        /** {@code effect minecraft:speed}, {@code place}. */
        String name() {
            return key.isEmpty() ? field.name : field.name + " " + key;
        }

        /** This part after {@code later} of the same change and key: undone once, as one. */
        @SuppressWarnings("unchecked")
        private Part<T> then(Part<?> later) {
            Part<T> next = (Part<T>) later;
            return new Part<>(field, key, field.first(before, after, next.before), next.after);
        }

        Back restore(ServerPlayer p, boolean blocksDone) {
            return field.restore(p, key, before.orElse(null), after.orElse(null), blocksDone);
        }

        /** Whether it is an amount: something a change gives or takes, one plan with the items ({@link PlayerSnapshot#restore}). */
        boolean amount() {
            return field instanceof Amount;
        }

        /** Whether the change gave them some of it: its undo takes that away. */
        boolean gave() {
            return field instanceof Amount<T> a && a.more(before.orElseThrow(), after.orElseThrow());
        }

        /** Whether the change took some of it: its undo gives that back. */
        boolean took() {
            return field instanceof Amount<T> a && a.more(after.orElseThrow(), before.orElseThrow());
        }

        /** Whether an amount's difference can be undone now. */
        boolean can(ServerPlayer p) {
            return field instanceof Amount<T> a && a.back(p, before.orElseThrow(), after.orElseThrow()) != null;
        }
    }

    /** One kind of value. */
    abstract static class Field<T> {
        final String name;
        private final Codec<T> codec;

        Field(String name, Codec<T> codec) {
            this.name = name;
            this.codec = codec;
        }

        private MapCodec<Part<T>> parts() {
            return RecordCodecBuilder.mapCodec(i -> i.group(
                    Codec.STRING.optionalFieldOf("key", "").forGetter(Part::key),
                    codec.optionalFieldOf("before").forGetter(Part::before),
                    codec.optionalFieldOf("after").forGetter(Part::after)).apply(i, (k, b, a) -> new Part<>(this, k, b, a)));
        }

        abstract void read(ServerPlayer p, BiConsumer<String, T> out);

        abstract Back restore(ServerPlayer p, String key, T before, T after, boolean blocksDone);

        /** Whether what a change left ({@code after}) is what its next write found. */
        boolean still(T after, T now) {
            return Objects.equals(after, now);
        }

        /**
         * The before of two writes of one change: the first one's, unless somebody changed the value between them. Then the
         * undo goes back to what they left, never to something they have replaced since.
         */
        Optional<T> first(Optional<T> before, Optional<T> after, Optional<T> found) {
            return still(after.orElse(null), found.orElse(null)) ? before : found;
        }
    }

    record Place(String dimension, double x, double y, double z, float yaw, float pitch) {
        static final Codec<Place> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.STRING.fieldOf("dimension").forGetter(Place::dimension),
                Codec.DOUBLE.fieldOf("x").forGetter(Place::x), Codec.DOUBLE.fieldOf("y").forGetter(Place::y), Codec.DOUBLE.fieldOf("z").forGetter(Place::z),
                Codec.FLOAT.fieldOf("yaw").forGetter(Place::yaw), Codec.FLOAT.fieldOf("pitch").forGetter(Place::pitch)).apply(i, Place::new));

        static Place of(ServerPlayer p) {
            return new Place(Mc.id(p.level().dimension()).toString(), p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot());
        }

        boolean at(Place o) {
            return dimension.equals(o.dimension) && x == o.x && y == o.y && z == o.z;
        }

        /** Within {@link #NEAR} across of {@code o}, at any height: whoever is sent somewhere takes a few steps or falls. */
        boolean near(Place o) {
            return dimension.equals(o.dimension) && Math.hypot(x - o.x, z - o.z) <= NEAR;
        }
    }

    /** How far from where a change sent them someone still counts as there: a chunk's width. */
    static final double NEAR = 16;

    private static final Field<Place> PLACE = new Field<>("place", Place.CODEC) {
        @Override
        void read(ServerPlayer p, BiConsumer<String, Place> out) {
            out.accept("", Place.of(p));
        }

        @Override
        boolean still(Place after, Place now) {
            return now.near(after);
        }

        @Override
        Back restore(ServerPlayer p, String key, Place before, Place after, boolean blocksDone) {
            Place now = Place.of(p);
            if (!now.near(after)) return Back.KEPT;
            // Only turned: they turn back where they are; a teleport would throw a rider off.
            if (before.at(after)) {
                if (p.isPassenger()) return Back.KEPT;
                Mc.teleport(p, Mc.level(p), now.x, now.y, now.z, before.yaw, before.pitch);
                return Back.DONE;
            }
            ServerLevel level = PlayerSnapshot.level(Mc.server(p), before.dimension);
            if (level == null) return Back.KEPT;
            if (!blocksDone) return Back.LATER;
            // Somebody built there since: they would stand in the blocks. A teleport loads its chunk on the spot where it is not
            // there yet: never from here.
            Boolean room = room(p, level, before);
            if (room == null) return Back.LATER;
            if (!room) return Back.KEPT;
            // A fall they are in ends here, not on that floor.
            p.resetFallDistance();
            Mc.teleport(p, level, before.x, before.y, before.z, before.yaw, before.pitch);
            return Back.DONE;
        }
    };

    /**
     * Whether the blocks leave {@code p} room at {@code at}: that of someone crawling, the least they need. Null while a chunk it touches
     * is not ready; read from ready chunks only (vanilla's own look at collisions waits for one that is loading).
     */
    private static Boolean room(ServerPlayer p, ServerLevel level, Place at) {
        AABB box = p.getDimensions(Pose.SWIMMING).makeBoundingBox(at.x, at.y, at.z).deflate(1.0E-5);
        var body = Shapes.create(box);
        boolean free = true;
        // From one below: a fence or a wall reaches up out of its block.
        for (BlockPos pos : BlockPos.betweenClosed(Mth.floor(box.minX), Mth.floor(box.minY) - 1, Mth.floor(box.minZ), Mth.floor(box.maxX), Mth.floor(box.maxY), Mth.floor(box.maxZ))) {
            var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk == null) return null;
            var shape = chunk.getBlockState(pos).getCollisionShape(chunk, pos, CollisionContext.of(p));
            free &= shape.isEmpty() || !Shapes.joinIsNotEmpty(shape.move(pos.getX(), pos.getY(), pos.getZ()), body, BooleanOp.AND);
        }
        return free;
    }

    private static final Field<GameType> MODE = new Field<>("game mode", GameType.CODEC) {
        @Override
        void read(ServerPlayer p, BiConsumer<String, GameType> out) {
            out.accept("", p.gameMode.getGameModeForPlayer());
        }

        @Override
        Back restore(ServerPlayer p, String key, GameType before, GameType after, boolean blocksDone) {
            GameType now = p.gameMode.getGameModeForPlayer();
            if (now != after && now != before) return Back.KEPT;
            // A mod may refuse the change of mode.
            return now == before || p.setGameMode(before) ? Back.DONE : Back.KEPT;
        }
    };

    /**
     * An effect and when it was seen, on the player's own clock ({@code at}: ticks they have played), which runs as their effects do: not
     * while they are away. {@code layers}: it, and under it the weaker ones it hides and gives way to ({@code MobEffectInstance.hiddenEffect}).
     */
    record Running(List<MobEffectInstance> layers, int at) {
        static final Codec<Running> CODEC = RecordCodecBuilder.create(i -> i.group(
                MobEffectInstance.CODEC.listOf(1, Integer.MAX_VALUE).fieldOf("layers").forGetter(Running::layers),
                Codec.INT.fieldOf("at").forGetter(Running::at)).apply(i, Running::new));

        static int clock(ServerPlayer p) {
            return p.getStats().getValue(Stats.CUSTOM.get(Stats.PLAY_TIME));
        }

        static Running of(ServerPlayer p, MobEffectInstance e) {
            List<MobEffectInstance> layers = new ArrayList<>();
            // What it hides is its own secret but for its saved form.
            JsonObject saved = MobEffectInstance.CODEC.encodeStart(JsonOps.INSTANCE, e).getOrThrow().getAsJsonObject();
            for (JsonObject layer = saved; layer != null; ) {
                JsonObject under = layer.get("hidden_effect") instanceof JsonObject o ? o : null;
                layer.remove("hidden_effect");
                layer.add("id", saved.get("id"));
                layers.add(MobEffectInstance.CODEC.parse(JsonOps.INSTANCE, layer).getOrThrow());
                layer = under;
            }
            return new Running(List.copyOf(layers), clock(p));
        }

        MobEffectInstance top() {
            return layers.getFirst();
        }

        /** The same effect whenever it was seen. */
        @Override
        public boolean equals(Object o) {
            return o instanceof Running r && layers.equals(r.layers);
        }

        @Override
        public int hashCode() {
            return layers.hashCode();
        }
    }

    /** How many ticks an effect may be off the player's own clock and still be the one it was. */
    private static final int SLACK = 20;

    private static final Field<Running> EFFECT = new Field<>("effect", Running.CODEC) {
        @Override
        void read(ServerPlayer p, BiConsumer<String, Running> out) {
            for (MobEffectInstance e : p.getActiveEffects()) out.accept(e.getEffect().getRegisteredName(), Running.of(p, e));
        }

        /** The same effect, with as much time left as it must have by now: nobody renewed it, gave a stronger one, or one of their own after it. */
        @Override
        boolean still(Running after, Running now) {
            if (after == null || now == null) return after == now;
            MobEffectInstance a = after.top(), b = now.top();
            return b.getAmplifier() == a.getAmplifier() && b.isAmbient() == a.isAmbient() && b.isInfiniteDuration() == a.isInfiniteDuration()
                    && (a.isInfiniteDuration() || Math.abs(a.getDuration() - (now.at - after.at) - b.getDuration()) <= SLACK);
        }

        @Override
        Back restore(ServerPlayer p, String key, Running before, Running after, boolean blocksDone) {
            Running now = null;
            for (MobEffectInstance e : p.getActiveEffects()) if (e.getEffect().getRegisteredName().equals(key)) now = Running.of(p, e);
            // One that acts at once (healing) has done so by now, outside the change.
            if (now == null && after != null && Mc.instant(after.top().getEffect())) return Back.KEPT;
            // Ended by itself since: as it would have been anyway.
            boolean over = now == null && after != null && !after.top().isInfiniteDuration() && after.top().getDuration() <= Running.clock(p) - after.at;
            if (!over && !still(after, now)) return still(before, now) ? Back.DONE : Back.KEPT;
            if (now != null) p.removeEffect(now.top().getEffect());
            if (before == null) return Back.DONE;
            // The time it would have run meanwhile is over; what was taken from them comes back whole.
            int ran = after == null ? 0 : Running.clock(p) - before.at;
            // The hidden ones first: the stronger one on top hides them again.
            for (MobEffectInstance e : before.layers.reversed()) {
                if (!e.isInfiniteDuration() && e.getDuration() <= ran) continue;
                p.addEffect(new MobEffectInstance(e.getEffect(), e.isInfiniteDuration() ? e.getDuration() : e.getDuration() - ran, e.getAmplifier(), e.isAmbient(), e.isVisible(), e.showIcon()));
            }
            return Back.DONE;
        }
    };

    /** A scoreboard tag, which a player has or has not. The mod's own marks ({@code almighty.}: a notice shown) are no command's doing. */
    private static final Field<Boolean> TAG = new Field<>("tag", Codec.BOOL) {
        @Override
        void read(ServerPlayer p, BiConsumer<String, Boolean> out) {
            for (String tag : Mc.tags(p)) if (!tag.startsWith("almighty.")) out.accept(tag, true);
        }

        /** With two states, whoever changed it since has put it back themselves. */
        @Override
        Back restore(ServerPlayer p, String key, Boolean before, Boolean after, boolean blocksDone) {
            if (before != null) p.addTag(key);
            else p.removeTag(key);
            return Mc.tags(p).contains(key) == (before != null) ? Back.DONE : Back.KEPT;
        }
    };

    /** A field whose undo takes back only the change's own difference. */
    private abstract static class Amount<T> extends Field<T> {
        Amount(String name, Codec<T> codec) {
            super(name, codec);
        }

        abstract T get(ServerPlayer p);

        /** Whether {@code b} holds more of it than {@code a}, in any part of it. */
        abstract boolean more(T a, T b);

        /** What it becomes when the change's own difference goes; null where that cannot be taken. */
        T back(ServerPlayer p, T before, T after) {
            T now = get(p);
            return now.equals(after) ? before : without(now, before, after);
        }

        /** {@code now} without the difference between {@code before} and {@code after}; null where that cannot be taken. */
        abstract T without(T now, T before, T after);

        abstract void set(ServerPlayer p, T value);

        @Override
        void read(ServerPlayer p, BiConsumer<String, T> out) {
            out.accept("", get(p));
        }

        @Override
        Back restore(ServerPlayer p, String key, T before, T after, boolean blocksDone) {
            T back = back(p, before, after);
            if (back == null) return Back.KEPT;
            set(p, back);
            return Back.DONE;
        }

        /** The differences add up: before the second write without the first one's. */
        @Override
        Optional<T> first(Optional<T> before, Optional<T> after, Optional<T> found) {
            if (found.equals(after)) return before;
            T first = without(found.orElseThrow(), before.orElseThrow(), after.orElseThrow());
            return first == null ? found : Optional.of(first);
        }
    }

    /** Level and the way to the next one; {@code total} is the game's own count of all points earned. */
    record Experience(int level, float progress, int total) {
        static final Codec<Experience> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("level").forGetter(Experience::level), Codec.FLOAT.fieldOf("progress").forGetter(Experience::progress),
                Codec.INT.fieldOf("total").forGetter(Experience::total)).apply(i, Experience::new));

        /** Points from one level to the next ({@code Player.getXpNeededForNextLevel}). */
        static long needed(long level) {
            return level >= 30 ? 112 + (level - 30) * 9 : level >= 15 ? 37 + (level - 15) * 5 : 7 + level * 2;
        }

        /** Points from nothing to {@code level}. */
        static double upTo(long level) {
            if (level <= 16) return level * level + 6.0 * level;
            if (level <= 31) return 2.5 * level * level - 40.5 * level + 360;
            return 4.5 * level * level - 162.5 * level + 2220;
        }

        double points() {
            return upTo(level) + Math.round(progress * needed(level));
        }

        static Experience of(double points, int total) {
            long low = 0, high = Integer.MAX_VALUE;
            while (low < high) {
                long mid = (low + high + 1) / 2;
                if (upTo(mid) <= points) low = mid;
                else high = mid - 1;
            }
            return new Experience((int) low, (float) ((points - upTo(low)) / needed(low)), total);
        }
    }

    private static final Field<Experience> EXPERIENCE = new Amount<>("experience", Experience.CODEC) {
        @Override
        Experience get(ServerPlayer p) {
            return new Experience(p.experienceLevel, p.experienceProgress, p.totalExperience);
        }

        @Override
        boolean more(Experience a, Experience b) {
            return b.points() > a.points();
        }

        @Override
        Experience without(Experience now, Experience before, Experience after) {
            double points = now.points() - (after.points() - before.points());
            return points < 0 ? null : Experience.of(points, Math.clamp((long) now.total - ((long) after.total - before.total), 0, Integer.MAX_VALUE));
        }

        @Override
        void set(ServerPlayer p, Experience value) {
            p.experienceProgress = value.progress;
            p.totalExperience = value.total;
            // Tells the client too.
            p.setExperienceLevels(value.level);
        }
    };

    private static final Field<Float> HEALTH = new Amount<>("health", Codec.FLOAT) {
        @Override
        Float get(ServerPlayer p) {
            return p.getHealth();
        }

        @Override
        boolean more(Float a, Float b) {
            return b > a;
        }

        @Override
        Float without(Float now, Float before, Float after) {
            float back = now - (after - before);
            return back <= 0 ? null : back;
        }

        @Override
        void set(ServerPlayer p, Float value) {
            p.setHealth(value);
        }
    };

    record Food(int level, float saturation) {
        static final Codec<Food> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("level").forGetter(Food::level), Codec.FLOAT.fieldOf("saturation").forGetter(Food::saturation)).apply(i, Food::new));
    }

    private static final Field<Food> FOOD = new Amount<>("food", Food.CODEC) {
        @Override
        Food get(ServerPlayer p) {
            return new Food(p.getFoodData().getFoodLevel(), p.getFoodData().getSaturationLevel());
        }

        @Override
        boolean more(Food a, Food b) {
            return b.level > a.level || b.saturation > a.saturation;
        }

        @Override
        Food without(Food now, Food before, Food after) {
            int level = now.level - (after.level - before.level);
            if (level < 0) return null;
            level = Math.min(level, 20);
            return new Food(level, Math.clamp(now.saturation - (after.saturation - before.saturation), 0, level));
        }

        @Override
        void set(ServerPlayer p, Food value) {
            p.getFoodData().setFoodLevel(value.level);
            p.getFoodData().setSaturation(value.saturation);
        }
    };

    /**
     * In the order they go back: the place first, so nobody loses flight or a slow fall in the air there; effects before the
     * health they may cap.
     */
    private static final List<Field<?>> FIELDS = List.of(PLACE, MODE, EFFECT, TAG, EXPERIENCE, HEALTH, FOOD);

    private static DataResult<Field<?>> field(String name) {
        for (Field<?> f : FIELDS) if (f.name.equals(name)) return DataResult.success(f);
        return DataResult.error(() -> "no player field " + name);
    }

    /** Everything these fields hold of a player now, by field and key: copies. */
    static Map<Field<?>, Map<String, Object>> read(ServerPlayer p) {
        Map<Field<?>, Map<String, Object>> out = new LinkedHashMap<>();
        for (Field<?> f : FIELDS) {
            Map<String, Object> values = new LinkedHashMap<>();
            f.read(p, values::put);
            out.put(f, values);
        }
        return out;
    }

    /** What differs between two reads of one player. */
    static List<Part<?>> diff(Map<Field<?>, Map<String, Object>> a, Map<Field<?>, Map<String, Object>> b) {
        List<Part<?>> out = new ArrayList<>();
        for (Field<?> f : FIELDS) diff(f, a.get(f), b.get(f), out);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static <T> void diff(Field<T> f, Map<String, Object> a, Map<String, Object> b, List<Part<?>> out) {
        Map<String, Object> keys = new LinkedHashMap<>(a);
        keys.putAll(b);
        for (String k : keys.keySet()) {
            T before = (T) a.get(k), after = (T) b.get(k);
            if (!Objects.equals(before, after)) out.add(new Part<>(f, k, Optional.ofNullable(before), Optional.ofNullable(after)));
        }
    }

    /** The parts of one change's writes to one player as one each (oldest first in), in the order they go back. */
    static List<Part<?>> merge(List<Part<?>> parts) {
        Map<String, Part<?>> by = new LinkedHashMap<>();
        for (Part<?> p : parts) by.merge(p.name(), p, Part::then);
        List<Part<?>> out = new ArrayList<>(by.values());
        out.removeIf(p -> p.before().equals(p.after()));
        out.sort(java.util.Comparator.comparingInt(p -> FIELDS.indexOf(p.field())));
        return out;
    }

    /**
     * What became of each part, in order. The first is the place, if it is among them: until it is ready ({@link Back#LATER}) nothing goes back.
     * {@code creative}: who may be put back into creative or spectator mode by this undo: a right they lost since stays lost.
     */
    static Map<Part<?>, Back> restore(ServerPlayer p, List<Part<?>> parts, boolean blocksDone, Predicate<UUID> creative) {
        Map<Part<?>, Back> out = new LinkedHashMap<>();
        for (Part<?> part : parts) {
            boolean lost = part.field() == MODE && part.before().orElse(null) instanceof GameType mode && !mode.isSurvival() && mode != GameType.ADVENTURE
                    && !creative.test(p.getUUID());
            Back back = lost ? Back.KEPT : part.restore(p, blocksDone);
            if (back == Back.LATER) return Map.of();
            out.put(part, back);
        }
        return out;
    }
}
