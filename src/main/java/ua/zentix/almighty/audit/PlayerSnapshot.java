package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.mixin.ItemEntityAccess;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What an undo gives back to players: a command the GM runs on players (a kind with the trait {@code PLAYERS} in
 * {@code policy/effect/Kinds}) has those it targets copied before and after it ({@code CommandRecord}): their slots and the
 * rest of their state ({@link PlayerState}: place, game mode, effects, tags, experience, health, food); what differs is written
 * into its journal change as one delta per player, and an undo's own changes likewise. Undo restores each slot and value
 * only where it still holds what the change left (conflict-aware, as blocks): a slot that holds more of the same item since
 * keeps the later items. Every slot such a command reaches is copied: the inventory, the ender chest, and the cursor and the crafting grid,
 * which {@code clear} empties too; and what did not fit and fell beside them ({@link Slot#dropped}). Cost: one copy of each
 * targeted player's slots and values and one query for what lies beside them, before and after ({@code
 * GmUndoGameTests.snapshotCostPerPlayer}).
 * Bots (the agents' own players) are left out.
 *
 * <p>Not covered: a player who died of it, what {@link PlayerState} names, a script's own Java edits of a player, and what
 * bot programs do.
 */
public final class PlayerSnapshot {
    private PlayerSnapshot() {}

    /** Vanilla's own slot numbers beyond the inventory ({@code Entity.getSlot}, as {@code /item} names them). */
    static final int ENDER_CHEST = 200, CURSOR = 499, CRAFTING = 500, CRAFTING_SLOTS = 4;
    /** The slot number of a {@link Slot#dropped} stack. */
    static final int DROPPED = -1;
    /** How far from a player what they had no room for may lie right after the command: they drop it from their eyes. */
    private static final double DROP_REACH = 2;

    /**
     * One slot the call changed: the inventory's own numbers (0–35 main, 36–39 armour, 40 off hand), else vanilla's
     * ({@link #ENDER_CHEST}, {@link #CURSOR}, {@link #CRAFTING}). {@code dropped}: the item entity a gift without room
     * became, which counts as a slot that was empty.
     */
    public record Slot(int slot, ItemStack before, ItemStack after, Optional<UUID> dropped) {
        public Slot(int slot, ItemStack before, ItemStack after) {
            this(slot, before, after, Optional.empty());
        }

        /** What tells it from the player's other slots. */
        String key() {
            return dropped.map(UUID::toString).orElseGet(() -> String.valueOf(slot));
        }

        static final Codec<Slot> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("slot").forGetter(Slot::slot),
                ItemStack.OPTIONAL_CODEC.fieldOf("before").forGetter(Slot::before),
                ItemStack.OPTIONAL_CODEC.fieldOf("after").forGetter(Slot::after),
                UUIDUtil.STRING_CODEC.optionalFieldOf("dropped").forGetter(Slot::dropped)).apply(i, Slot::new));
    }

    /** What one call changed of one player. */
    public record Delta(UUID player, String name, List<Slot> slots, List<PlayerState.Part<?>> state) {
        public static final Codec<Delta> CODEC = RecordCodecBuilder.create(i -> i.group(
                UUIDUtil.STRING_CODEC.fieldOf("player").forGetter(Delta::player),
                Codec.STRING.fieldOf("name").forGetter(Delta::name),
                Slot.CODEC.listOf().optionalFieldOf("slots", List.of()).forGetter(Delta::slots),
                PlayerState.Part.CODEC.listOf().optionalFieldOf("state", List.of()).forGetter(Delta::state)).apply(i, Delta::new));

        public Delta(UUID player, String name, List<Slot> slots) {
            this(player, name, slots, List.of());
        }
    }

    /** A player as they are now: copies, so later changes to the live stacks do not show here; {@code lying}: what fell beside them, {@code level}, {@code stands} and {@code around}: where. */
    record Live(ServerPlayer player, ServerLevel level, net.minecraft.core.BlockPos stands, AABB around, Map<Integer, ItemStack> slots, Map<UUID, ItemStack> lying, Map<PlayerState.Field<?>, Map<String, Object>> state) {}

    static Live capture(ServerPlayer p) {
        Map<Integer, ItemStack> slots = new java.util.TreeMap<>();
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) copy(slots, p, i);
        for (int i = 0; i < p.getEnderChestInventory().getContainerSize(); i++) copy(slots, p, ENDER_CHEST + i);
        for (int i = CURSOR; i < CRAFTING + CRAFTING_SLOTS; i++) copy(slots, p, i);
        Map<UUID, ItemStack> lying = new java.util.LinkedHashMap<>();
        ServerLevel level = Mc.level(p);
        AABB around = p.getBoundingBox().inflate(DROP_REACH);
        lying(p, level, around, lying);
        return new Live(p, level, p.blockPosition(), around, slots, lying, PlayerState.read(p));
    }

    /** Only what is not empty: a slot left out is empty. */
    private static void copy(Map<Integer, ItemStack> slots, ServerPlayer p, int slot) {
        ItemStack s = get(p, slot);
        if (!s.isEmpty()) slots.put(slot, s.copy());
    }

    private static ItemStack get(ServerPlayer p, int slot) {
        if (slot < p.getInventory().getContainerSize()) return p.getInventory().getItem(slot);
        SlotAccess a = p.getSlot(slot);
        return a == null ? ItemStack.EMPTY : a.get();
    }

    /**
     * What fell beside a player this tick and is theirs to pick up: {@code /give} keeps for them alone what did not fit, so
     * neither a neighbour's gift nor a summoned item is among it.
     */
    private static void lying(ServerPlayer p, ServerLevel level, AABB around, Map<UUID, ItemStack> out) {
        for (ItemEntity e : level.getEntitiesOfClass(ItemEntity.class, around, e -> e.getAge() == 0 && p.getUUID().equals(((ItemEntityAccess) (Object) e).almighty$target()))) {
            out.put(e.getUUID(), e.getItem().copy());
        }
    }

    /** The player of {@code before} now; a gift may have fallen where they stood, before the same function sent them off. */
    private static Live afterwards(Live before) {
        Live now = capture(before.player);
        lying(before.player, before.level, before.around, now.lying);
        return now;
    }

    /** What changed between two captures of one player, or null if nothing did. */
    static Delta diff(Live a, Live b) {
        List<Slot> slots = new ArrayList<>();
        Set<Integer> held = new java.util.TreeSet<>(a.slots.keySet());
        held.addAll(b.slots.keySet());
        for (int i : held) {
            ItemStack before = a.slots.getOrDefault(i, ItemStack.EMPTY), after = b.slots.getOrDefault(i, ItemStack.EMPTY);
            if (!ItemStack.matches(before, after)) slots.add(new Slot(i, before, after));
        }
        b.lying.forEach((id, stack) -> {
            if (!a.lying.containsKey(id)) slots.add(new Slot(DROPPED, ItemStack.EMPTY, stack, Optional.of(id)));
        });
        List<PlayerState.Part<?>> state = PlayerState.diff(a.state, b.state);
        if (slots.isEmpty() && state.isEmpty()) return null;
        return new Delta(b.player.getUUID(), Mc.name(b.player.getGameProfile()), slots, state);
    }

    /** The online players among {@code players} as they are now (bots left out: the agents' own players). */
    static List<Live> capture(java.util.Collection<ServerPlayer> players) {
        List<Live> out = new ArrayList<>();
        for (ServerPlayer p : players) if (!(p instanceof ua.zentix.almighty.bot.BotPlayer)) out.add(capture(p));
        return out;
    }

    /**
     * What changed on each captured player since {@link #capture}, recorded into {@code change} as one delta per player
     * (server thread). A player who died meanwhile is left out: their items lie where they died, and restoring the slots
     * would duplicate them.
     */
    static void record(MinecraftServer server, Journal.Change change, List<Live> before) {
        if (before.isEmpty() || change == null) return;
        for (Live b : before) {
            try {
                if (b.player.isRemoved() || b.player.isDeadOrDying()) continue;
                Delta d = diff(b, afterwards(b));
                if (d == null) continue;
                // Where they were sent from; where they are now it says itself.
                change.stood(Mc.id(b.level.dimension()).toString(), b.stands, d.player());
                change.player(server, d);
            } catch (RuntimeException e) {
                com.mojang.logging.LogUtils.getLogger().warn("Almighty journal: could not record {}: {}",
                        Mc.name(b.player.getGameProfile()), e.toString());
            }
        }
    }

    /** Capture {@code players}, run {@code work}, then record what it changed on them into {@code change}. */
    public static <T, E extends Exception> T around(MinecraftServer server, Journal.Change change, java.util.Collection<ServerPlayer> players,
                                                    Dispatch.ThrowingSupplier<T, E> work) throws E {
        if (change == null || players.isEmpty()) return work.get();
        List<Live> before = capture(players);
        try {
            return work.get();
        } finally {
            record(server, change, before);
        }
    }

    static CompoundTag encoded(MinecraftServer server, Delta d) {
        RegistryOps<Tag> ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        return (CompoundTag) Delta.CODEC.encodeStart(ops, d).getOrThrow();
    }

    /** Read one recorded delta back; state that cannot be read any more (an effect whose mod is gone) does not take the items with it. */
    public static Delta read(MinecraftServer server, CompoundTag tag) {
        RegistryOps<Tag> ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        return Delta.CODEC.parse(ops, tag).result().orElseGet(() -> {
            CompoundTag items = tag.copy();
            items.remove("state");
            Delta d = Delta.CODEC.parse(ops, items).getOrThrow();
            com.mojang.logging.LogUtils.getLogger().warn("Almighty journal: {}'s state in a change cannot be read; their items can", d.name());
            return d;
        });
    }

    /**
     * What one restore did for one player: slots and values put back, and those left because they changed since; which
     * values ({@link PlayerState}) are named.
     */
    public record Restored(UUID player, String name, boolean online, int restored, int conflicts, int held, List<String> back, List<String> kept) {
        public JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("player", name);
            if (!online) o.addProperty("offline", true);
            o.addProperty("restored", restored);
            if (conflicts > 0) o.addProperty("conflicts", conflicts);
            // Items and amounts not given back because what the change gave cannot be taken back (part of the conflicts).
            if (held > 0) o.addProperty("held", held);
            if (!back.isEmpty()) o.add("back", names(back));
            if (!kept.isEmpty()) o.add("kept", names(kept));
            return o;
        }
    }

    static com.google.gson.JsonArray names(List<String> of) {
        com.google.gson.JsonArray out = new com.google.gson.JsonArray();
        of.forEach(out::add);
        return out;
    }

    /**
     * One player's deltas of one change merged into one (oldest first in, earliest before and latest after per slot),
     * so a slot written twice in a change is restored once. A slot the player changed between two of the change's writes
     * (a long rule's two clears with dirt put in between) keeps only the latest write: undo goes back to what the player
     * left there, never to an earlier item the player has since replaced.
     */
    public static Delta merge(List<Delta> ds) {
        Delta first = ds.get(0);
        if (ds.size() == 1) return first;
        Map<String, Slot> slots = new java.util.LinkedHashMap<>();
        for (Delta d : ds) {
            for (Slot sl : d.slots()) {
                Slot old = slots.get(sl.key());
                boolean chained = old != null && ItemStack.matches(old.after(), sl.before());
                slots.put(sl.key(), chained ? new Slot(sl.slot(), old.before(), sl.after(), sl.dropped()) : sl);
            }
        }
        List<Slot> ss = new ArrayList<>();
        for (Slot sl : slots.values()) if (!ItemStack.matches(sl.before(), sl.after())) ss.add(sl);
        return new Delta(first.player(), ds.get(ds.size() - 1).name(), ss,
                PlayerState.merge(ds.stream().<PlayerState.Part<?>>flatMap(d -> d.state().stream()).toList()));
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
     * What a restore did: per player; what is settled for good and no later restore of the change looks at again ({@code taken}:
     * the slots it took back from others than the victim, {@code "<player>:<slot>"}, and the amounts, {@code "<player>:<name>"}, and {@link #GONE});
     * {@code waits}: whose part is not settled, as something they gave for it waits for a player who is away: a later undo looks again;
     * {@code fallen}: the gifts it took from the ground, which no look at the players' slots shows: its own change records them;
     * {@code later}: by player the state that goes back once their place is ready ({@link PlacesBack}).
     */
    public record Outcome(List<Restored> players, List<String> taken, List<Delta> fallen, Map<UUID, List<PlayerState.Part<?>>> later, Set<UUID> waits) {}

    /**
     * Beside the slots a change's undo took back ({@code Journal.takenSlots}): something the change gave could not be taken back for good, so what it
     * took stays where it went in every undo of it to come, too.
     */
    static final String GONE = "gone";

    /** Beside the slots a change's undo took back ({@code Journal.takenSlots}): this player's state is back, whatever their items wait for. */
    static String stateOf(UUID player) {
        return player + ":state";
    }

    /** The same of one of their amounts ({@link PlayerState.Part#amount}). */
    static String amountOf(UUID player, PlayerState.Part<?> amount) {
        return player + ":" + amount.name();
    }

    /** What of {@code d}'s state is still to go back: not what {@code taken} holds. */
    static List<PlayerState.Part<?>> left(Delta d, Set<String> taken) {
        boolean state = taken.contains(stateOf(d.player()));
        return d.state().stream().<PlayerState.Part<?>>filter(x -> x.amount() ? !taken.contains(amountOf(d.player(), x)) : !state).toList();
    }

    /**
     * Put back what one change did to players (server thread), each slot and value only where it still holds what
     * the change left. {@code deltas}: the change's deltas in record order. {@code victim} null: every player wholly (an undo);
     * otherwise that player wholly (their restore) and, from the others, only the items the change gave them, so
     * what was taken from the victim comes back only if it is taken back where it went; of the victim's state, only the amounts it
     * gave them in return. {@code blocksDone}: no block of the change is still being put back, so a player may go back to
     * where they were at once. {@code creative}: see {@link PlayerState#restore}.
     *
     * <p>Items and amounts (experience, health, food) are one plan for the whole change: what the change took from someone comes
     * back only if everything it gave (to anyone involved) can be taken back, so undoing half a trade never duplicates (the
     * elytra stashed in a chest, or the levels spent, keep the diamonds away too). An offline or dead player is left as is and
     * reported; what they were given counts as not taken back, and what is held for it waits with them.
     */
    public static Outcome restore(MinecraftServer server, List<Delta> deltas, UUID victim, Set<String> skip, boolean blocksDone,
                                  java.util.function.Predicate<UUID> creative) {
        Map<UUID, List<Delta>> by = new java.util.LinkedHashMap<>();
        for (Delta d : deltas) by.computeIfAbsent(d.player(), k -> new ArrayList<>()).add(d);
        // What the change took from the victim: from others, only items of those kinds are taken back with it.
        List<ItemStack> lost = new ArrayList<>();
        if (victim != null && by.containsKey(victim)) {
            for (Slot sl : merge(by.get(victim)).slots()) if (gives(sl)) lost.add(sl.before());
        }
        boolean victimGets = !lost.isEmpty();
        record Plan(ServerPlayer player, Slot slot, ItemStack back, boolean full, Fallen gift) {}
        List<Plan> plans = new ArrayList<>();
        Map<UUID, int[]> counts = new java.util.LinkedHashMap<>();
        List<Restored> offline = new ArrayList<>();
        // gone: not to be had back, now or later; takesOk: that, or with somebody who is away.
        boolean gone = skip.contains(GONE), takesOk = !gone;
        record Sum(ServerPlayer player, PlayerState.Part<?> part) {}
        List<Sum> sums = new ArrayList<>();
        Map<UUID, List<String>> back = new java.util.HashMap<>(), kept = new java.util.HashMap<>();
        Map<UUID, List<PlayerState.Part<?>>> later = new java.util.LinkedHashMap<>();
        for (var en : by.entrySet()) {
            Delta d = merge(en.getValue());
            boolean full = victim == null || victim.equals(en.getKey());
            if (!full && !victimGets) continue;
            ServerPlayer p = server.getPlayerList().getPlayer(d.player());
            // A victim's own restore gives back things, never a state: that could undo what an owner decided about them.
            List<PlayerState.Part<?>> state = !full ? List.of() : left(d, skip).stream()
                    .<PlayerState.Part<?>>filter(x -> victim == null || victimGets && x.gave()).toList();
            if (p == null || p.isDeadOrDying()) {
                if (state.stream().anyMatch(PlayerState.Part::gave)) takesOk = false;
                for (Slot sl : d.slots()) {
                    if (takes(sl) && !skip.contains(d.player() + ":" + sl.key()) && (full || lost.stream().anyMatch(l -> ItemStack.isSameItemSameComponents(l, sl.after())))) takesOk = false;
                }
                if (full) offline.add(new Restored(d.player(), d.name(), false, 0, 0, 0, List.of(), List.of()));
                continue;
            }
            Map<String, Fallen> gifts = fallen(server, d, skip);
            for (Slot sl : d.slots()) {
                if (!full && (!takes(sl) || lost.stream().noneMatch(l -> ItemStack.isSameItemSameComponents(l, sl.after())))) continue;
                // Already taken back by a victim's restore.
                if (skip.contains(d.player() + ":" + sl.key())) continue;
                ItemStack stack = sl.dropped().isEmpty() ? slotBack(get(p, sl.slot()), sl.before(), sl.after())
                        // What an undo took from the ground (a redo) comes back.
                        : !takes(sl) ? sl.before().copy() : gifts.get(sl.key()).whole() ? ItemStack.EMPTY : null;
                if (stack == null && takes(sl)) takesOk = !(gone = true);
                plans.add(new Plan(p, sl, stack, full, gifts.get(sl.key())));
            }
            int[] c = new int[3];
            counts.put(d.player(), c);
            for (var part : state) {
                if (!part.amount()) continue;
                if (part.gave() && !part.can(p)) takesOk = !(gone = true);
                sums.add(new Sum(p, part));
            }
            List<PlayerState.Part<?>> rest = state.stream().<PlayerState.Part<?>>filter(x -> !x.amount()).toList();
            if (rest.isEmpty()) continue;
            Map<PlayerState.Part<?>, PlayerState.Back> done = PlayerState.restore(p, rest, blocksDone, creative);
            if (done.isEmpty()) later.put(d.player(), rest);
            done.forEach((part, how) -> {
                boolean ok = how == PlayerState.Back.DONE;
                c[ok ? 0 : 1]++;
                (ok ? back : kept).computeIfAbsent(d.player(), k -> new ArrayList<>()).add(part.name());
            });
        }
        Set<ServerPlayer> touched = new java.util.HashSet<>();
        List<Plan> hands = new ArrayList<>();
        List<Delta> fallen = new ArrayList<>();
        List<String> taken = new ArrayList<>(), settled = new ArrayList<>();
        Set<UUID> waits = new java.util.HashSet<>();
        for (Plan pl : plans) {
            int[] c = counts.get(pl.player().getUUID());
            // Held for somebody who is away: it waits. All else of a full undo is settled, whatever became of it.
            if (victim == null) {
                if (pl.back() != null && gives(pl.slot()) && !takesOk && !gone) waits.add(pl.player().getUUID());
                else settled.add(pl.player().getUUID() + ":" + pl.slot().key());
            }
            // A gift that cannot be taken back keeps everything this change took (from anyone) where it went.
            if (pl.back() == null || gives(pl.slot()) && !takesOk) {
                c[1]++;
                if (pl.back() != null) c[2]++;
                continue;
            }
            Slot slot = pl.slot();
            if (pl.gift() != null) {
                pl.gift().take(slot.after().getCount());
                fallen.add(new Delta(pl.player().getUUID(), Mc.name(pl.player().getGameProfile()),
                        List.of(new Slot(DROPPED, slot.after(), ItemStack.EMPTY, slot.dropped()))));
            } else if (slot.dropped().isPresent() || slot.slot() >= CURSOR && get(pl.player(), slot.slot()).isEmpty()) {
                // The cursor and the crafting grid hold things only while their screen is open, and what lay there is gone.
                hands.add(pl);
            } else if (slot.slot() < pl.player().getInventory().getContainerSize()) {
                pl.player().getInventory().setItem(slot.slot(), pl.back());
            } else {
                pl.player().getSlot(slot.slot()).set(pl.back());
            }
            touched.add(pl.player());
            if (!pl.full()) taken.add(pl.player().getUUID() + ":" + pl.slot().key());
            c[0]++;
        }
        // After the effects, which may cap their health.
        for (Sum s : sums) {
            UUID id = s.player().getUUID();
            int[] c = counts.get(id);
            boolean held = s.part().took() && !takesOk, done = !held && s.part().restore(s.player(), true) == PlayerState.Back.DONE;
            c[done ? 0 : 1]++;
            if (held) c[2]++;
            (done ? back : kept).computeIfAbsent(id, k -> new ArrayList<>()).add(s.part().name());
            if (held && !gone && victim == null) waits.add(id);
            // A victim's restore may be asked for again while something is held.
            else if (done || victim == null) taken.add(amountOf(id, s.part()));
        }
        if (victim == null) {
            // Of whoever waits, slot by slot; the others are settled whole ({@code Journal.markRestored}).
            for (String s : settled) if (waits.contains(UUID.fromString(s.substring(0, 36)))) taken.add(s);
            if (gone && !skip.contains(GONE)) taken.add(GONE);
        }
        // Once every slot has its own back: into any free one, as closing the screen does.
        for (Plan pl : hands) give(pl.player(), pl.back());
        for (ServerPlayer p : touched) p.getInventory().setChanged();
        List<Restored> out = new ArrayList<>(offline);
        for (var en : counts.entrySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(en.getKey());
            int[] c = en.getValue();
            out.add(new Restored(en.getKey(), Mc.name(p.getGameProfile()), true, c[0], c[1], c[2],
                    back.getOrDefault(en.getKey(), List.of()), kept.getOrDefault(en.getKey(), List.of())));
        }
        return new Outcome(out, taken, fallen, later, waits);
    }

    /** The change's fallen gifts of one item: how many it gave, and what of them still lies there (vanilla merges two into one). */
    private record Fallen(ItemStack kind, int[] given, List<ItemEntity> lies) {
        boolean whole() {
            return lies.stream().mapToInt(e -> e.getItem().getCount()).sum() >= given[0];
        }

        /** Takes one gift of them away. */
        void take(int count) {
            for (ItemEntity e : lies) {
                if (!e.isAlive()) continue;
                int n = Math.min(count, e.getItem().getCount());
                count -= n;
                if (n == e.getItem().getCount()) e.discard();
                else e.setItem(e.getItem().copyWithCount(e.getItem().getCount() - n));
                if (count == 0) return;
            }
        }
    }

    /**
     * The fallen gifts of {@code d} by {@link Slot#key}, but those taken back already ({@code skip}). They go while all the change gave of
     * their item still lies there; else somebody has some of it, or its chunk is not loaded.
     */
    private static Map<String, Fallen> fallen(MinecraftServer server, Delta d, Set<String> skip) {
        Map<String, Fallen> out = new java.util.HashMap<>();
        List<Fallen> kinds = new ArrayList<>();
        for (Slot sl : d.slots()) {
            if (sl.dropped().isEmpty() || !takes(sl) || skip.contains(d.player() + ":" + sl.key())) continue;
            Fallen f = null;
            for (Fallen k : kinds) if (ItemStack.isSameItemSameComponents(k.kind(), sl.after())) f = k;
            if (f == null) kinds.add(f = new Fallen(sl.after(), new int[1], new ArrayList<>()));
            f.given()[0] += sl.after().getCount();
            for (ServerLevel level : server.getAllLevels()) {
                if (level.getEntity(sl.dropped().get()) instanceof ItemEntity e && e.isAlive() && ItemStack.isSameItemSameComponents(e.getItem(), f.kind())) f.lies().add(e);
            }
            out.put(sl.key(), f);
        }
        return out;
    }

    /** Into their inventory, else beside them and theirs alone, as {@code /give} does: so what falls here is recorded as a gift that fell. */
    private static void give(ServerPlayer p, ItemStack stack) {
        // In creative the inventory takes what it has no room for, and it is gone.
        boolean room = !p.getAbilities().instabuild || p.getInventory().getFreeSlot() >= 0;
        if (room && p.getInventory().add(stack) && stack.isEmpty()) return;
        ItemEntity e = Mc.drop(p, stack);
        if (e == null) return;
        e.setNoPickUpDelay();
        e.setTarget(p.getUUID());
    }

    /** Whether {@code e} is what one of {@code players} had no room for: their slot ({@link Slot#dropped}), not an entity of the command's. */
    static boolean gift(net.minecraft.world.entity.Entity e, java.util.Collection<Live> players) {
        return e instanceof ItemEntity item && item.getAge() == 0 && ((ItemEntityAccess) (Object) item).almighty$target() instanceof UUID whose
                && players.stream().anyMatch(l -> l.player().getUUID().equals(whose));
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
