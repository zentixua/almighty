package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.Holder;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Player snapshots for undo (feedback F6, technical design §4.1): around a GM call that can touch players (a command,
 * function, script, {@code give}, an undo), each online player's inventory, effects, experience, game mode and place
 * are taken before and after; what the call changed is written into its journal change as one delta per player.
 * Undo restores each part only where it still holds what the change left (conflict-aware, as blocks): a slot that
 * holds more of the same item since keeps the later items, an effect the player drank milk for is not given back
 * twice, a player who went to another dimension since is not pulled back.
 *
 * <p>Why a diff of every online player rather than the call's parsed targets: commands, functions, scripts and mod
 * commands resolve their targets only at run time (selectors, {@code execute as}, Groovy), and the diff sees every one
 * of them without parsing. Cost: one copy of each player's non-empty slots before and after the call, measured in
 * {@code GmUndoGameTests.snapshotCostPerPlayer}. Bots (the agents' own players) are left out. A player who dies in
 * the call is left out too: their items lie where they died, and restoring the slots would duplicate them.
 *
 * <p>Not covered: the ender chest, attributes, advancements, a player's items moved into a container by a script
 * (container contents are not journaled), and changes made later by bot programs or rules.
 */
public final class PlayerSnapshot {
    private PlayerSnapshot() {}

    /** Methods whose calls can touch players: their changes carry player deltas. */
    static final Set<String> WATCHED = Set.of("command", "function", "script", "give", "undo");

    /** The change whose players are being watched on this thread: nested server-thread calls of it are not watched twice. */
    private static final ThreadLocal<Journal.Change> WATCHING = new ThreadLocal<>();

    /** Experience as the player holds it. */
    public record Xp(int level, float progress, int total) {
        static final Codec<Xp> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("level").forGetter(Xp::level),
                Codec.FLOAT.fieldOf("progress").forGetter(Xp::progress),
                Codec.INT.fieldOf("total").forGetter(Xp::total)).apply(i, Xp::new));
    }

    /** Where the player stands: dimension id, position, rotation. */
    public record Place(String dim, double x, double y, double z, float yaw, float pitch) {
        static final Codec<Place> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.STRING.fieldOf("dim").forGetter(Place::dim),
                Codec.DOUBLE.fieldOf("x").forGetter(Place::x),
                Codec.DOUBLE.fieldOf("y").forGetter(Place::y),
                Codec.DOUBLE.fieldOf("z").forGetter(Place::z),
                Codec.FLOAT.fieldOf("yaw").forGetter(Place::yaw),
                Codec.FLOAT.fieldOf("pitch").forGetter(Place::pitch)).apply(i, Place::new));
    }

    /** One inventory slot the call changed (vanilla slot numbers: 0–35 main, 36–39 armour, 40 off hand). */
    public record Slot(int slot, ItemStack before, ItemStack after) {
        static final Codec<Slot> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("slot").forGetter(Slot::slot),
                ItemStack.OPTIONAL_CODEC.fieldOf("before").forGetter(Slot::before),
                ItemStack.OPTIONAL_CODEC.fieldOf("after").forGetter(Slot::after)).apply(i, Slot::new));
    }

    /** One effect the call added, changed or removed (absent on one side). */
    public record Effect(Optional<MobEffectInstance> before, Optional<MobEffectInstance> after) {
        static final Codec<Effect> CODEC = RecordCodecBuilder.create(i -> i.group(
                MobEffectInstance.CODEC.optionalFieldOf("before").forGetter(Effect::before),
                MobEffectInstance.CODEC.optionalFieldOf("after").forGetter(Effect::after)).apply(i, Effect::new));

        Holder<MobEffect> type() {
            return before.or(() -> after).orElseThrow().getEffect();
        }
    }

    /** What one call changed on one player; each part is present only when it changed. */
    public record Delta(UUID player, String name, List<Slot> slots, List<Effect> effects, Optional<Xp> xpBefore, Optional<Xp> xpAfter,
                        Optional<String> modeBefore, Optional<String> modeAfter, Optional<Place> placeBefore, Optional<Place> placeAfter) {
        public static final Codec<Delta> CODEC = RecordCodecBuilder.create(i -> i.group(
                UUIDUtil.STRING_CODEC.fieldOf("player").forGetter(Delta::player),
                Codec.STRING.fieldOf("name").forGetter(Delta::name),
                Slot.CODEC.listOf().optionalFieldOf("slots", List.of()).forGetter(Delta::slots),
                Effect.CODEC.listOf().optionalFieldOf("effects", List.of()).forGetter(Delta::effects),
                Xp.CODEC.optionalFieldOf("xp_before").forGetter(Delta::xpBefore),
                Xp.CODEC.optionalFieldOf("xp_after").forGetter(Delta::xpAfter),
                Codec.STRING.optionalFieldOf("mode_before").forGetter(Delta::modeBefore),
                Codec.STRING.optionalFieldOf("mode_after").forGetter(Delta::modeAfter),
                Place.CODEC.optionalFieldOf("place_before").forGetter(Delta::placeBefore),
                Place.CODEC.optionalFieldOf("place_after").forGetter(Delta::placeAfter)).apply(i, Delta::new));

        /** Whether undoing it moves the player (the part of a change a victim's restore may skip). */
        public boolean moved() {
            return placeBefore.isPresent();
        }
    }

    /** A player as they are now: copies, so later changes to the live stacks do not show here. */
    record Live(ServerPlayer player, ItemStack[] slots, Map<Holder<MobEffect>, MobEffectInstance> effects, Xp xp, GameType mode, Place place) {}

    static Live capture(ServerPlayer p) {
        Inventory inv = p.getInventory();
        ItemStack[] slots = new ItemStack[inv.getContainerSize()];
        for (int i = 0; i < slots.length; i++) {
            ItemStack s = inv.getItem(i);
            slots[i] = s.isEmpty() ? ItemStack.EMPTY : s.copy();
        }
        Map<Holder<MobEffect>, MobEffectInstance> effects = new HashMap<>();
        for (MobEffectInstance e : p.getActiveEffects()) effects.put(e.getEffect(), new MobEffectInstance(e));
        return new Live(p, slots, effects, new Xp(p.experienceLevel, p.experienceProgress, p.totalExperience), p.gameMode.getGameModeForPlayer(),
                place(p));
    }

    static Place place(ServerPlayer p) {
        return new Place(Mc.id(Mc.level(p).dimension()).toString(), p.getX(), p.getY(), p.getZ(), p.getYRot(), p.getXRot());
    }

    /** What changed between two captures of one player, or null if nothing did. */
    static Delta diff(Live a, Live b) {
        List<Slot> slots = new ArrayList<>();
        int n = Math.min(a.slots.length, b.slots.length);
        for (int i = 0; i < n; i++) {
            if (!ItemStack.matches(a.slots[i], b.slots[i])) slots.add(new Slot(i, a.slots[i], b.slots[i]));
        }
        List<Effect> effects = new ArrayList<>();
        Set<Holder<MobEffect>> types = new HashSet<>(a.effects.keySet());
        types.addAll(b.effects.keySet());
        for (Holder<MobEffect> t : types) {
            MobEffectInstance x = a.effects.get(t), y = b.effects.get(t);
            if (!Objects.equals(x, y)) effects.add(new Effect(Optional.ofNullable(x), Optional.ofNullable(y)));
        }
        boolean xp = !a.xp.equals(b.xp), mode = a.mode != b.mode, moved = !a.place.equals(b.place);
        if (slots.isEmpty() && effects.isEmpty() && !xp && !mode && !moved) return null;
        ServerPlayer p = b.player;
        return new Delta(p.getUUID(), Mc.name(p.getGameProfile()), slots, effects,
                xp ? Optional.of(a.xp) : Optional.empty(), xp ? Optional.of(b.xp) : Optional.empty(),
                mode ? Optional.of(a.mode.getName()) : Optional.empty(), mode ? Optional.of(b.mode.getName()) : Optional.empty(),
                moved ? Optional.of(a.place) : Optional.empty(), moved ? Optional.of(b.place) : Optional.empty());
    }

    /**
     * Run {@code work} (server thread) with the online players watched for {@code change}: what it changed on each is
     * recorded into the change. Nothing is watched without a change, for a method that cannot touch players, or when
     * an outer call of the same change already watches.
     */
    public static <T, E extends Exception> T around(MinecraftServer server, Journal.Change change, Dispatch.ThrowingSupplier<T, E> work) throws E {
        if (change == null || !WATCHED.contains(change.method) || WATCHING.get() != null || server == null) return work.get();
        List<Live> before = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!(p instanceof ua.zentix.almighty.bot.BotPlayer)) before.add(capture(p));
        }
        WATCHING.set(change);
        try {
            return work.get();
        } finally {
            WATCHING.remove();
            if (!before.isEmpty()) {
                RegistryOps<Tag> ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
                for (Live b : before) {
                    try {
                        // Died in the call: the items lie where they died; restoring the slots would duplicate them.
                        if (b.player.isRemoved() || b.player.isDeadOrDying()) continue;
                        Delta d = diff(b, capture(b.player));
                        if (d != null) change.player(d, (CompoundTag) Delta.CODEC.encodeStart(ops, d).getOrThrow());
                    } catch (RuntimeException e) {
                        com.mojang.logging.LogUtils.getLogger().warn("Almighty journal: could not record {}'s state: {}",
                                Mc.name(b.player.getGameProfile()), e.toString());
                    }
                }
            }
        }
    }

    /** Read one recorded delta back. */
    public static Delta read(MinecraftServer server, CompoundTag tag) {
        return Delta.CODEC.parse(server.registryAccess().createSerializationContext(NbtOps.INSTANCE), tag).getOrThrow();
    }

    /** What one restore did for one player: parts put back and parts left because they changed since. */
    public record Restored(UUID player, String name, boolean online, int restored, int conflicts, int held) {
        public JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("player", name);
            if (!online) o.addProperty("offline", true);
            o.addProperty("restored", restored);
            if (conflicts > 0) o.addProperty("conflicts", conflicts);
            // Items not given back because what the change gave cannot be taken back (part of the conflicts).
            if (held > 0) o.addProperty("held", held);
            return o;
        }
    }

    /**
     * One player's deltas of one change merged into one (oldest first in, earliest before and latest after per part),
     * so a slot written twice in a change is restored once.
     */
    static Delta merge(List<Delta> ds) {
        Delta first = ds.get(0);
        if (ds.size() == 1) return first;
        Map<Integer, Slot> slots = new java.util.TreeMap<>();
        Map<Holder<MobEffect>, Effect> effects = new java.util.LinkedHashMap<>();
        Optional<Xp> xb = Optional.empty(), xa = Optional.empty();
        Optional<String> mb = Optional.empty(), ma = Optional.empty();
        Optional<Place> pb = Optional.empty(), pa = Optional.empty();
        for (Delta d : ds) {
            for (Slot sl : d.slots()) {
                Slot old = slots.get(sl.slot());
                slots.put(sl.slot(), old == null ? sl : new Slot(sl.slot(), old.before(), sl.after()));
            }
            for (Effect e : d.effects()) {
                Effect old = effects.get(e.type());
                effects.put(e.type(), old == null ? e : new Effect(old.before(), e.after()));
            }
            if (d.xpBefore().isPresent()) {
                if (xb.isEmpty()) xb = d.xpBefore();
                xa = d.xpAfter();
            }
            if (d.modeBefore().isPresent()) {
                if (mb.isEmpty()) mb = d.modeBefore();
                ma = d.modeAfter();
            }
            if (d.placeBefore().isPresent()) {
                if (pb.isEmpty()) pb = d.placeBefore();
                pa = d.placeAfter();
            }
        }
        List<Slot> ss = new ArrayList<>();
        for (Slot sl : slots.values()) if (!ItemStack.matches(sl.before(), sl.after())) ss.add(sl);
        List<Effect> es = new ArrayList<>();
        for (Effect e : effects.values()) if (!e.before().equals(e.after())) es.add(e);
        Delta last = ds.get(ds.size() - 1);
        return new Delta(first.player(), last.name(), ss, es, xb, xa, mb, ma, pb, pa);
    }

    /** Whether undoing this slot takes items away from the player (the change gave them something). */
    static boolean takes(Slot s) {
        return !s.after().isEmpty() && (s.before().isEmpty() || !ItemStack.isSameItemSameComponents(s.before(), s.after())
                || s.after().getCount() > s.before().getCount());
    }

    /** Whether undoing this slot gives the player items back (the change took something from them). */
    static boolean gives(Slot s) {
        return !s.before().isEmpty() && (s.after().isEmpty() || !ItemStack.isSameItemSameComponents(s.before(), s.after())
                || s.before().getCount() > s.after().getCount());
    }

    /**
     * Put back what one change did to players (server thread), each part only where it still holds what the change
     * left. {@code deltas}: the change's deltas in record order. {@code victim} null: every player wholly (an undo);
     * otherwise that player wholly (their restore, F7) and, from the others, only the items the change gave them, so
     * what was taken from the victim comes back only if it is taken back where it went.
     *
     * <p>Items are one plan for the whole change: an item the change took from someone comes back only if every item
     * it gave (to anyone involved) can be taken back, so undoing half a trade never duplicates (the elytra stashed in
     * a chest keeps the diamonds away too). An offline or dead player is left as is and reported; their items count as
     * not taken back. The place is restored when {@code move}.
     */
    /** What a restore did: per player, and the slots ({@code "<player>:<slot>"}) it took back from others than the victim. */
    public record Outcome(List<Restored> players, List<String> taken) {}

    public static Outcome restore(MinecraftServer server, List<Delta> deltas, UUID victim, boolean move, Set<String> skip) {
        Map<UUID, List<Delta>> by = new java.util.LinkedHashMap<>();
        for (Delta d : deltas) by.computeIfAbsent(d.player(), k -> new ArrayList<>()).add(d);
        // What the change took from the victim: from others, only items of those kinds are taken back with it.
        List<ItemStack> lost = new ArrayList<>();
        if (victim != null && by.containsKey(victim)) {
            for (Slot sl : merge(by.get(victim)).slots()) if (gives(sl)) lost.add(sl.before());
        }
        boolean victimGets = !lost.isEmpty();
        record Plan(ServerPlayer player, Slot slot, ItemStack back, boolean full) {}
        List<Plan> plans = new ArrayList<>();
        Map<UUID, Delta> whole = new java.util.LinkedHashMap<>();
        Map<UUID, int[]> counts = new java.util.LinkedHashMap<>();
        List<Restored> offline = new ArrayList<>();
        boolean takesOk = true;
        for (var en : by.entrySet()) {
            Delta d = merge(en.getValue());
            boolean full = victim == null || victim.equals(en.getKey());
            if (!full && !victimGets) continue;
            ServerPlayer p = server.getPlayerList().getPlayer(d.player());
            if (p == null || p.isDeadOrDying()) {
                for (Slot sl : d.slots()) {
                    if (takes(sl) && (full || lost.stream().anyMatch(l -> ItemStack.isSameItemSameComponents(l, sl.after())))) takesOk = false;
                }
                if (full) offline.add(new Restored(d.player(), d.name(), false, 0, 0, 0));
                continue;
            }
            Inventory inv = p.getInventory();
            for (Slot sl : d.slots()) {
                if (!full && (!takes(sl) || lost.stream().noneMatch(l -> ItemStack.isSameItemSameComponents(l, sl.after())))) continue;
                if (sl.slot() < 0 || sl.slot() >= inv.getContainerSize()) continue;
                // Already taken back by a victim's restore.
                if (skip.contains(d.player() + ":" + sl.slot())) continue;
                ItemStack back = slotBack(inv.getItem(sl.slot()), sl.before(), sl.after());
                if (back == null && takes(sl)) takesOk = false;
                plans.add(new Plan(p, sl, back, full));
            }
            if (full) whole.put(d.player(), d);
            counts.put(d.player(), new int[3]);
        }
        java.util.Set<Inventory> touched = new java.util.HashSet<>();
        List<String> taken = new ArrayList<>();
        for (Plan pl : plans) {
            int[] c = counts.get(pl.player().getUUID());
            // A gift that cannot be taken back keeps everything this change took (from anyone) where it went.
            if (pl.back() == null || gives(pl.slot()) && !takesOk) {
                c[1]++;
                if (pl.back() != null) c[2]++;
                continue;
            }
            pl.player().getInventory().setItem(pl.slot().slot(), pl.back());
            touched.add(pl.player().getInventory());
            if (!pl.full()) taken.add(pl.player().getUUID() + ":" + pl.slot().slot());
            c[0]++;
        }
        touched.forEach(Inventory::setChanged);
        List<Restored> out = new ArrayList<>(offline);
        for (var en : counts.entrySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(en.getKey());
            Delta d = whole.get(en.getKey());
            int[] c = en.getValue();
            if (d != null) restoreRest(server, p, d, move, c);
            out.add(new Restored(en.getKey(), Mc.name(p.getGameProfile()), true, c[0], c[1], c[2]));
        }
        return new Outcome(out, taken);
    }

    /** Effects, experience, game mode and place of one player ({@code c}: restored, conflicts). */
    private static void restoreRest(MinecraftServer server, ServerPlayer p, Delta d, boolean move, int[] c) {
        for (Effect e : d.effects()) {
            Holder<MobEffect> type = e.type();
            MobEffectInstance now = p.getEffect(type);
            MobEffectInstance after = e.after().orElse(null);
            // What the change left is still there (its time runs down; the level says it is the same one), or gone by
            // itself (it ran out, milk): either way the player's own effect from before comes back.
            boolean ours = after == null ? now == null : now == null || now.getAmplifier() == after.getAmplifier();
            if (!ours) {
                c[1]++;
                continue;
            }
            if (now != null) p.removeEffect(type);
            e.before().ifPresent(b -> p.addEffect(new MobEffectInstance(b)));
            c[0]++;
        }
        if (d.xpAfter().isPresent() && d.xpBefore().isPresent()) {
            Xp after = d.xpAfter().get(), before = d.xpBefore().get();
            if (new Xp(p.experienceLevel, p.experienceProgress, p.totalExperience).equals(after)) {
                p.experienceProgress = before.progress();
                p.totalExperience = before.total();
                p.setExperienceLevels(before.level());
                c[0]++;
            } else {
                c[1]++;
            }
        }
        if (d.modeAfter().isPresent() && d.modeBefore().isPresent()) {
            if (p.gameMode.getGameModeForPlayer().getName().equals(d.modeAfter().get())) {
                p.setGameMode(GameType.byName(d.modeBefore().get(), GameType.SURVIVAL));
                c[0]++;
            } else {
                c[1]++;
            }
        }
        if (move && d.placeBefore().isPresent() && d.placeAfter().isPresent()) {
            Place before = d.placeBefore().get();
            ServerLevel level = level(server, before.dim());
            // Walking about after a teleport is expected; another dimension since means another trip: left there.
            if (level != null && place(p).dim().equals(d.placeAfter().get().dim())) {
                Mc.teleport(p, level, before.x(), before.y(), before.z(), before.yaw(), before.pitch());
                c[0]++;
            } else {
                c[1]++;
            }
        }
    }

    /**
     * What slot {@code now} becomes when a change that turned {@code before} into {@code after} is undone, or null
     * when it changed since in a way the undo cannot separate. Same item with another count: only the change's own
     * difference is taken back (a gift of 5 into a slot that now holds 12 leaves 7).
     */
    static ItemStack slotBack(ItemStack now, ItemStack before, ItemStack after) {
        if (ItemStack.matches(now, after)) return before.copy();
        ItemStack kind = after.isEmpty() ? before : after;
        boolean sameKind = (before.isEmpty() || after.isEmpty() || ItemStack.isSameItemSameComponents(before, after))
                && !now.isEmpty() && ItemStack.isSameItemSameComponents(now, kind);
        if (!sameKind) return null;
        int count = now.getCount() - (after.getCount() - before.getCount());
        if (count < 0 || count > now.getMaxStackSize()) return null;
        return count == 0 ? ItemStack.EMPTY : now.copyWithCount(count);
    }

    public static ServerLevel level(MinecraftServer server, String dim) {
        try {
            return server.getLevel(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                    net.minecraft.resources.ResourceLocation.parse(dim)));
        } catch (RuntimeException e) {
            return null;
        }
    }
}
