package ua.zentix.almighty.audit;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import ua.zentix.almighty.mixin.AttributesAccess;
import ua.zentix.almighty.mixin.HiddenEffectAccess;
import ua.zentix.almighty.mixin.LastingModifiersAccess;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * What an undo keeps of a player beside their items ({@link PlayerSnapshot}), and of any other creature a command changed ({@link
 * CreatureState}): a list of fields, each read as values by key, so a change is the values that differ before and after it whatever
 * command made it. A new field is one more entry of {@link #FIELDS}, never a case for a command; it says itself whom it is of
 * ({@link Field#of}).
 *
 * <p>Conflict-aware, as slots are: a value goes back only while it still is what the change left. An amount (experience,
 * health, food) gives back only the change's own difference, so what the player earned or lost since stays; it stays
 * whole when the difference can no longer be taken (the given levels were spent, taking the health would kill).
 *
 * <p>Not kept: advancements, recipes, the respawn point, what someone rides, a player's own data
 * of a mod, and what a value led to while it held (items taken out in creative, a fall after a flight, the health an effect
 * or a lowered attribute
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
        /** Where the player goes back to is not loaded, or its blocks are still being put back: all of theirs waits ({@link #restore} tells so for the whole). */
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

        Back restore(Entity p, boolean blocksDone) {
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
        boolean can(Entity p) {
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

        /** Whom it is of: a player, whoever lives, or any entity. */
        abstract boolean of(Entity e);

        abstract void read(Entity p, BiConsumer<String, T> out);

        abstract Back restore(Entity p, String key, T before, T after, boolean blocksDone);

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

    /** {@code within}: the blocks they stood in the way of there ({@link #obstruction}), for whoever does not need the place free: 0 for none. */
    record Place(String dimension, double x, double y, double z, float yaw, float pitch, int within) {
        static final Codec<Place> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.STRING.fieldOf("dimension").forGetter(Place::dimension),
                Codec.DOUBLE.fieldOf("x").forGetter(Place::x), Codec.DOUBLE.fieldOf("y").forGetter(Place::y), Codec.DOUBLE.fieldOf("z").forGetter(Place::z),
                Codec.FLOAT.fieldOf("yaw").forGetter(Place::yaw), Codec.FLOAT.fieldOf("pitch").forGetter(Place::pitch),
                Codec.INT.optionalFieldOf("within", 0).forGetter(Place::within)).apply(i, Place::new));

        static Place of(Entity p) {
            return new Place(Mc.id(p.level().dimension()).toString(), p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot(), 0);
        }

        /** The same with what {@code p} stood in there, read while that is still as it was. */
        Place seen(Entity p) {
            ServerLevel level = PlayerSnapshot.level(p.level().getServer(), dimension);
            Integer now = level == null ? null : obstruction(p, level, this);
            return now == null ? this : new Place(dimension, x, y, z, yaw, pitch, now);
        }

        /** Whether two are one and the same: what stood there is beside it. */
        @Override
        public boolean equals(Object o) {
            return o instanceof Place p && at(p) && yaw == p.yaw && pitch == p.pitch;
        }

        @Override
        public int hashCode() {
            return Objects.hash(dimension, x, y, z, yaw, pitch);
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
        boolean of(Entity e) {
            return true;
        }

        @Override
        void read(Entity p, BiConsumer<String, Place> out) {
            out.accept("", Place.of(p));
        }

        @Override
        boolean still(Place after, Place now) {
            return now.near(after);
        }

        @Override
        Back restore(Entity p, String key, Place before, Place after, boolean blocksDone) {
            Place now = Place.of(p);
            if (!now.near(after)) return Back.KEPT;
            // Only turned: they turn back where they are; a teleport would throw a rider off.
            if (before.at(after)) {
                if (p.isPassenger()) return Back.KEPT;
                Mc.teleport(p, (ServerLevel) p.level(), now.x, now.y, now.z, before.yaw, before.pitch);
                return Back.DONE;
            }
            ServerLevel level = PlayerSnapshot.level(p.level().getServer(), before.dimension);
            if (level == null) return Back.KEPT;
            if (!blocksDone) return Back.LATER;
            // Whoever rides something goes where that goes.
            if (!(p instanceof ServerPlayer) && p.isPassenger()) return Back.KEPT;
            // Somebody built there since: they would stand in the blocks. Those they stood in before are no reason. A teleport loads
            // its chunk on the spot where it is not there yet: never from here.
            Integer blocks = obstruction(p, level, before);
            if (blocks == null) return Back.LATER;
            if (blocks != 0 && blocks != before.within) return Back.KEPT;
            // A fall they are in ends here, not on that floor.
            p.resetFallDistance();
            Mc.teleport(p, level, before.x, before.y, before.z, before.yaw, before.pitch);
            // A mod may refuse the way to another dimension, where a creature is a new body.
            Entity there = p.isRemoved() ? CreatureState.find(level.getServer(), p.getUUID()) : p;
            return there != null && there.level() == level ? Back.DONE : Back.KEPT;
        }
    };

    /**
     * The blocks that leave {@code p} no room at {@code at}, as one number, 0 where they leave it: of a player that of someone crawling, the least they
     * need. Null while a chunk it touches is not ready; read from ready chunks only (vanilla's own look at collisions waits for one that is loading).
     */
    private static Integer obstruction(Entity p, ServerLevel level, Place at) {
        // A display or an interaction passes through blocks, and may be as big as a house.
        if (p.noPhysics && !(p instanceof ServerPlayer)) return level.getChunkSource().getChunkNow(Mth.floor(at.x) >> 4, Mth.floor(at.z) >> 4) == null ? null : 0;
        AABB box = p.getDimensions(p instanceof ServerPlayer ? Pose.SWIMMING : p.getPose()).makeBoundingBox(at.x, at.y, at.z).deflate(1.0E-5);
        var body = Shapes.create(box);
        int found = 0;
        // From one below: a fence or a wall reaches up out of its block.
        for (BlockPos pos : BlockPos.betweenClosed(Mth.floor(box.minX), Mth.floor(box.minY) - 1, Mth.floor(box.minZ), Mth.floor(box.maxX), Mth.floor(box.maxY), Mth.floor(box.maxZ))) {
            var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk == null) return null;
            var state = chunk.getBlockState(pos);
            var shape = state.getCollisionShape(chunk, pos, CollisionContext.of(p));
            // By its words: a state's number is another one after a mod came or went.
            if (!shape.isEmpty() && Shapes.joinIsNotEmpty(shape.move(pos.getX(), pos.getY(), pos.getZ()), body, BooleanOp.AND)) found = 31 * found + Objects.hash(pos.asLong(), state.toString()) | 1;
        }
        return found;
    }

    private static final Field<GameType> MODE = new Field<>("game mode", GameType.CODEC) {
        @Override
        boolean of(Entity e) {
            return e instanceof ServerPlayer;
        }

        @Override
        void read(Entity p, BiConsumer<String, GameType> out) {
            out.accept("", ((ServerPlayer) p).gameMode.getGameModeForPlayer());
        }

        @Override
        Back restore(Entity p, String key, GameType before, GameType after, boolean blocksDone) {
            ServerPlayer player = (ServerPlayer) p;
            GameType now = player.gameMode.getGameModeForPlayer();
            if (now != after && now != before) return Back.KEPT;
            // A mod may refuse the change of mode.
            return now == before || player.setGameMode(before) ? Back.DONE : Back.KEPT;
        }
    };

    /**
     * An effect and when it was seen, on the player's own clock ({@code at}: ticks they have played), which runs as their effects do: not
     * while they are away. A creature has none that outlasts its chunk: the world's clock stands in, which runs on while it does not
     * ({@code loose}). {@code layers}: it, and under it the weaker ones it hides and gives way to ({@code MobEffectInstance.hiddenEffect}).
     */
    record Running(List<MobEffectInstance> layers, int at, boolean loose) {
        static final Codec<Running> CODEC = RecordCodecBuilder.create(i -> i.group(
                MobEffectInstance.CODEC.listOf(1, Integer.MAX_VALUE).fieldOf("layers").forGetter(Running::layers),
                Codec.INT.fieldOf("at").forGetter(Running::at),
                Codec.BOOL.optionalFieldOf("loose", false).forGetter(Running::loose)).apply(i, Running::new));

        static int clock(Entity e) {
            return e instanceof ServerPlayer p ? p.getStats().getValue(Stats.CUSTOM.get(Stats.PLAY_TIME)) : (int) e.level().getGameTime();
        }

        static Running of(Entity p, MobEffectInstance e) {
            List<MobEffectInstance> layers = new ArrayList<>();
            // Each by itself: one read before the command must not change with the one that runs on.
            for (MobEffectInstance layer = e; layer != null; layer = ((HiddenEffectAccess) layer).almighty$hidden()) {
                layers.add(new MobEffectInstance(layer.getEffect(), layer.getDuration(), layer.getAmplifier(), layer.isAmbient(), layer.isVisible(), layer.showIcon()));
            }
            return new Running(List.copyOf(layers), clock(p), !(p instanceof ServerPlayer));
        }

        /** How long it ran until {@code now}: by the clock, or, where that runs on without it, by what it has left. */
        int ran(Running now, int clock) {
            return loose && now != null && !top().isInfiniteDuration() ? Math.max(0, top().getDuration() - now.top().getDuration()) : clock - at;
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
        boolean of(Entity e) {
            return e instanceof LivingEntity;
        }

        @Override
        void read(Entity p, BiConsumer<String, Running> out) {
            for (MobEffectInstance e : ((LivingEntity) p).getActiveEffects()) out.accept(e.getEffect().getRegisteredName(), Running.of(p, e));
        }

        /** The same effect, with as much time left as it must have by now: nobody renewed it, gave a stronger one, or one of their own after it. */
        @Override
        boolean still(Running after, Running now) {
            if (after == null || now == null) return after == now;
            MobEffectInstance a = after.top(), b = now.top();
            if (b.getAmplifier() != a.getAmplifier() || b.isAmbient() != a.isAmbient() || b.isInfiniteDuration() != a.isInfiniteDuration()) return false;
            if (a.isInfiniteDuration()) return true;
            // How much longer it has than if it had run all the time since.
            int over = b.getDuration() - (a.getDuration() - (now.at - after.at));
            return over >= -SLACK && over <= SLACK + (after.loose ? now.at - after.at : 0);
        }

        @Override
        Back restore(Entity p, String key, Running before, Running after, boolean blocksDone) {
            LivingEntity body = (LivingEntity) p;
            Running now = null;
            for (MobEffectInstance e : body.getActiveEffects()) if (e.getEffect().getRegisteredName().equals(key)) now = Running.of(p, e);
            // One that acts at once (healing) has done so by now, outside the change.
            if (now == null && after != null && Mc.instant(after.top().getEffect())) return Back.KEPT;
            // Ended by itself since: as it would have been anyway.
            boolean over = now == null && after != null && !after.top().isInfiniteDuration() && after.top().getDuration() <= Running.clock(p) - after.at;
            if (!over && !still(after, now)) return still(before, now) ? Back.DONE : Back.KEPT;
            if (now != null) body.removeEffect(now.top().getEffect());
            if (before == null) return Back.DONE;
            // The time it would have run meanwhile is over; what was taken from them comes back whole.
            int ran = after == null ? 0 : after.ran(now, Running.clock(p));
            // The hidden ones first: the stronger one on top hides them again.
            for (MobEffectInstance e : before.layers.reversed()) {
                if (!e.isInfiniteDuration() && e.getDuration() <= ran) continue;
                body.addEffect(new MobEffectInstance(e.getEffect(), e.isInfiniteDuration() ? e.getDuration() : e.getDuration() - ran, e.getAmplifier(), e.isAmbient(), e.isVisible(), e.showIcon()));
            }
            return Back.DONE;
        }
    };

    /** A scoreboard tag, which a player has or has not. The mod's own marks ({@code almighty.}: a notice shown) are no command's doing. */
    private static final Field<Boolean> TAG = new Field<>("tag", Codec.BOOL) {
        @Override
        boolean of(Entity e) {
            return true;
        }

        @Override
        void read(Entity p, BiConsumer<String, Boolean> out) {
            for (String tag : Mc.tags(p)) if (!tag.startsWith("almighty.")) out.accept(tag, true);
        }

        /** With two states, whoever changed it since has put it back themselves. */
        @Override
        Back restore(Entity p, String key, Boolean before, Boolean after, boolean blocksDone) {
            if (before != null) p.addTag(key);
            else p.removeTag(key);
            return Mc.tags(p).contains(key) == (before != null) ? Back.DONE : Back.KEPT;
        }
    };

    /** What a creature is called, and whether that shows from afar. A player is called by their account. */
    record Called(Component name, boolean shown) {
        static final Codec<Called> CODEC = RecordCodecBuilder.create(i -> i.group(
                ComponentSerialization.CODEC.fieldOf("name").forGetter(Called::name),
                Codec.BOOL.fieldOf("shown").forGetter(Called::shown)).apply(i, Called::new));
    }

    private static final Field<Called> NAME = new Field<>("name", Called.CODEC) {
        @Override
        boolean of(Entity e) {
            return !(e instanceof ServerPlayer);
        }

        private Called now(Entity e) {
            return e.getCustomName() == null ? null : new Called(e.getCustomName(), e.isCustomNameVisible());
        }

        @Override
        void read(Entity p, BiConsumer<String, Called> out) {
            Called now = now(p);
            if (now != null) out.accept("", now);
        }

        @Override
        Back restore(Entity p, String key, Called before, Called after, boolean blocksDone) {
            Called now = now(p);
            if (!Objects.equals(now, after)) return Objects.equals(now, before) ? Back.DONE : Back.KEPT;
            p.setCustomName(before == null ? null : before.name);
            p.setCustomNameVisible(before != null && before.shown);
            return Back.DONE;
        }
    };

    /** An attribute's own base value ({@code operation} empty), or one of the modifiers saved with it. */
    record Tuned(double amount, Optional<AttributeModifier.Operation> operation) {
        static final Codec<Tuned> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.DOUBLE.fieldOf("amount").forGetter(Tuned::amount),
                AttributeModifier.Operation.CODEC.optionalFieldOf("operation").forGetter(Tuned::operation)).apply(i, Tuned::new));
    }

    /**
     * Attributes by name, their modifiers by {@code <attribute> <modifier>}. A base value nobody set is the kind's own and is left out; so
     * is what an effect lends while it lasts, which comes and goes with the effect.
     */
    private static final Field<Tuned> ATTRIBUTE = new Field<>("attribute", Tuned.CODEC) {
        @Override
        boolean of(Entity e) {
            return e instanceof LivingEntity;
        }

        @Override
        void read(Entity p, BiConsumer<String, Tuned> out) {
            LivingEntity body = (LivingEntity) p;
            Set<ResourceLocation> lent = new HashSet<>();
            for (MobEffectInstance e : body.getActiveEffects()) e.getEffect().value().createModifiers(e.getAmplifier(), (attribute, m) -> lent.add(m.id()));
            ((AttributesAccess) body.getAttributes()).almighty$own().forEach((attribute, at) -> {
                double base = at.getBaseValue();
                String name = attribute.getRegisteredName();
                if (base != own(body, attribute)) out.accept(name, new Tuned(base, Optional.empty()));
                for (AttributeModifier m : ((LastingModifiersAccess) at).almighty$lasting().values()) if (!lent.contains(m.id())) out.accept(name + " " + m.id(), new Tuned(m.amount(), Optional.of(m.operation())));
            });
        }

        /** The base value its kind has. */
        @SuppressWarnings("unchecked")
        private double own(LivingEntity body, Holder<Attribute> attribute) {
            var kind = DefaultAttributes.getSupplier((EntityType<? extends LivingEntity>) body.getType());
            return kind != null && kind.hasAttribute(attribute) ? kind.getBaseValue(attribute) : attribute.value().getDefaultValue();
        }

        @Override
        Back restore(Entity p, String key, Tuned before, Tuned after, boolean blocksDone) {
            LivingEntity body = (LivingEntity) p;
            String[] parts = key.split(" ", 2);
            Holder<Attribute> attribute = Mc.holder(BuiltInRegistries.ATTRIBUTE, ResourceLocation.parse(parts[0]));
            AttributeInstance at = attribute == null ? null : body.getAttribute(attribute);
            if (at == null) return Back.KEPT;
            if (parts.length == 1) {
                double own = own(body, attribute), was = before == null ? own : before.amount, left = after == null ? own : after.amount;
                if (at.getBaseValue() != left) return at.getBaseValue() == was ? Back.DONE : Back.KEPT;
                at.setBaseValue(was);
                return Back.DONE;
            }
            ResourceLocation id = ResourceLocation.parse(parts[1]);
            AttributeModifier m = at.getModifier(id);
            Tuned now = m == null ? null : new Tuned(m.amount(), Optional.of(m.operation()));
            if (!Objects.equals(now, after)) return Objects.equals(now, before) ? Back.DONE : Back.KEPT;
            at.removeModifier(id);
            if (before != null) at.addPermanentModifier(new AttributeModifier(id, before.amount, before.operation.orElseThrow()));
            return Back.DONE;
        }
    };

    /** A field whose undo takes back only the change's own difference. */
    private abstract static class Amount<T> extends Field<T> {
        Amount(String name, Codec<T> codec) {
            super(name, codec);
        }

        abstract T get(Entity p);

        /** Whether {@code b} holds more of it than {@code a}, in any part of it. */
        abstract boolean more(T a, T b);

        /** What it becomes when the change's own difference goes; null where that cannot be taken. */
        T back(Entity p, T before, T after) {
            T now = get(p);
            return now.equals(after) ? before : without(now, before, after);
        }

        /** {@code now} without the difference between {@code before} and {@code after}; null where that cannot be taken. */
        abstract T without(T now, T before, T after);

        abstract void set(Entity p, T value);

        @Override
        void read(Entity p, BiConsumer<String, T> out) {
            out.accept("", get(p));
        }

        @Override
        Back restore(Entity p, String key, T before, T after, boolean blocksDone) {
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
        boolean of(Entity e) {
            return e instanceof ServerPlayer;
        }

        @Override
        Experience get(Entity e) {
            ServerPlayer p = (ServerPlayer) e;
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
        void set(Entity e, Experience value) {
            ServerPlayer p = (ServerPlayer) e;
            p.experienceProgress = value.progress;
            p.totalExperience = value.total;
            // Tells the client too.
            p.setExperienceLevels(value.level);
        }
    };

    private static final Field<Float> HEALTH = new Amount<>("health", Codec.FLOAT) {
        @Override
        boolean of(Entity e) {
            return e instanceof LivingEntity;
        }

        @Override
        Float get(Entity p) {
            return ((LivingEntity) p).getHealth();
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
        void set(Entity p, Float value) {
            ((LivingEntity) p).setHealth(value);
        }
    };

    record Food(int level, float saturation) {
        static final Codec<Food> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("level").forGetter(Food::level), Codec.FLOAT.fieldOf("saturation").forGetter(Food::saturation)).apply(i, Food::new));
    }

    private static final Field<Food> FOOD = new Amount<>("food", Food.CODEC) {
        @Override
        boolean of(Entity e) {
            return e instanceof ServerPlayer;
        }

        @Override
        Food get(Entity e) {
            ServerPlayer p = (ServerPlayer) e;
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
        void set(Entity e, Food value) {
            ServerPlayer p = (ServerPlayer) e;
            p.getFoodData().setFoodLevel(value.level);
            p.getFoodData().setSaturation(value.saturation);
        }
    };

    /**
     * In the order they go back: the place first, so nobody loses flight or a slow fall in the air there; effects and attributes before
     * the health they may cap.
     */
    private static final List<Field<?>> FIELDS = List.of(PLACE, MODE, EFFECT, ATTRIBUTE, NAME, TAG, EXPERIENCE, HEALTH, FOOD);

    private static DataResult<Field<?>> field(String name) {
        for (Field<?> f : FIELDS) if (f.name.equals(name)) return DataResult.success(f);
        return DataResult.error(() -> "no field " + name);
    }

    /** Everything these fields hold of {@code p} now, by field and key: copies. */
    static Map<Field<?>, Map<String, Object>> read(Entity p) {
        Map<Field<?>, Map<String, Object>> out = new LinkedHashMap<>();
        for (Field<?> f : FIELDS) {
            if (!f.of(p)) continue;
            Map<String, Object> values = new LinkedHashMap<>();
            f.read(p, values::put);
            out.put(f, values);
        }
        return out;
    }

    /** What differs between two reads of {@code body}, the second of them now. */
    static List<Part<?>> diff(Entity body, Map<Field<?>, Map<String, Object>> a, Map<Field<?>, Map<String, Object>> b) {
        List<Part<?>> out = new ArrayList<>();
        for (Field<?> f : a.keySet()) diff(f, a.get(f), b.get(f), out);
        if (!out.isEmpty() && out.getFirst().before().orElse(null) instanceof Place was && out.getFirst().after().orElse(null) instanceof Place now && !was.at(now)) {
            out.set(0, new Part<>(PLACE, "", Optional.of(was.seen(body)), Optional.of(now)));
        }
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

    /** The parts of one change's writes to one body as one each (oldest first in), in the order they go back. */
    static List<Part<?>> merge(List<Part<?>> parts) {
        Map<String, Part<?>> by = new LinkedHashMap<>();
        for (Part<?> p : parts) by.merge(p.name(), p, Part::then);
        List<Part<?>> out = new ArrayList<>(by.values());
        out.removeIf(p -> p.before().equals(p.after()));
        out.sort(java.util.Comparator.comparingInt(p -> FIELDS.indexOf(p.field())));
        return out;
    }

    /**
     * What became of each part, in order; empty: later. The first is the place, if it is among them: until it is ready ({@link Back#LATER}) nothing goes back.
     * {@code creative}: who may be put back into creative or spectator mode by this undo: a right they lost since stays lost.
     */
    static Optional<Map<Part<?>, Back>> restore(Entity p, List<Part<?>> parts, boolean blocksDone, Predicate<UUID> creative) {
        Map<Part<?>, Back> out = new LinkedHashMap<>();
        var server = p.level().getServer();
        Entity body = p;
        for (Part<?> part : parts) {
            boolean lost = part.field() == MODE && part.before().orElse(null) instanceof GameType mode && !mode.isSurvival() && mode != GameType.ADVENTURE
                    && !creative.test(p.getUUID());
            // A creature is a new body in another dimension.
            if (body != null && body.isRemoved()) body = CreatureState.find(server, p.getUUID());
            Back back = lost || body == null ? Back.KEPT : part.restore(body, blocksDone);
            if (back == Back.LATER) return Optional.empty();
            out.put(part, back);
        }
        return Optional.of(out);
    }
}
