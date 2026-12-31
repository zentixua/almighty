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
 * Player inventory slots for undo: an item command the GM runs ({@code give}, {@code clear},
 * {@code item … entity}, {@code loot give}, {@code enchant}: kind {@code ITEMS} in the effect tables) has the slots of
 * the players it targets copied before and after it ({@code CommandRecord}); what it changed is written into its journal
 * change as one delta per player, and an undo's own slot changes likewise. Undo restores each slot only where it still
 * holds what the change left (conflict-aware, as blocks): a slot that holds more of the same item since keeps the later
 * items. Every slot such a command reaches is copied: the inventory, the ender chest, and the cursor and the crafting grid,
 * which {@code clear} empties too; and what did not fit and fell beside them ({@link Slot#dropped}). Only items are
 * recorded: the GM gives and takes them, and nothing else about a player is the GM's to put back. Cost: one copy of each
 * targeted player's slots and one query for what lies beside them, before and after ({@code
 * GmUndoGameTests.snapshotCostPerPlayer}).
 * Bots (the agents' own players) are left out.
 *
 * <p>Not covered: effects, experience, game mode, place, attributes, advancements, a script's own Java
 * edits of a player, and what bot programs do.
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

    /** What one call changed in one player's inventory. */
    public record Delta(UUID player, String name, List<Slot> slots) {
        public static final Codec<Delta> CODEC = RecordCodecBuilder.create(i -> i.group(
                UUIDUtil.STRING_CODEC.fieldOf("player").forGetter(Delta::player),
                Codec.STRING.fieldOf("name").forGetter(Delta::name),
                Slot.CODEC.listOf().optionalFieldOf("slots", List.of()).forGetter(Delta::slots)).apply(i, Delta::new));
    }

    /** A player as they are now: copies, so later changes to the live stacks do not show here; {@code lying}: what fell beside them, {@code level} and {@code around}: where. */
    record Live(ServerPlayer player, ServerLevel level, AABB around, Map<Integer, ItemStack> slots, Map<UUID, ItemStack> lying) {}

    static Live capture(ServerPlayer p) {
        Map<Integer, ItemStack> slots = new java.util.TreeMap<>();
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) copy(slots, p, i);
        for (int i = 0; i < p.getEnderChestInventory().getContainerSize(); i++) copy(slots, p, ENDER_CHEST + i);
        for (int i = CURSOR; i < CRAFTING + CRAFTING_SLOTS; i++) copy(slots, p, i);
        Map<UUID, ItemStack> lying = new java.util.LinkedHashMap<>();
        ServerLevel level = Mc.level(p);
        AABB around = p.getBoundingBox().inflate(DROP_REACH);
        lying(p, level, around, lying);
        return new Live(p, level, around, slots, lying);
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
        if (slots.isEmpty()) return null;
        return new Delta(b.player.getUUID(), Mc.name(b.player.getGameProfile()), slots);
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
                if (d != null) change.player(d, encoded(server, d));
            } catch (RuntimeException e) {
                com.mojang.logging.LogUtils.getLogger().warn("Almighty journal: could not record {}'s inventory: {}",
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

    /** Read one recorded delta back. */
    public static Delta read(MinecraftServer server, CompoundTag tag) {
        return Delta.CODEC.parse(server.registryAccess().createSerializationContext(NbtOps.INSTANCE), tag).getOrThrow();
    }

    /** What one restore did for one player: slots put back and slots left because they changed since. */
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
        return new Delta(first.player(), ds.get(ds.size() - 1).name(), ss);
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
     * What a restore did: per player, and the slots ({@code "<player>:<slot>"}) it took back from others than the victim.
     * {@code fallen}: the gifts it took from the ground, which no look at the players' slots shows: its own change records them.
     */
    public record Outcome(List<Restored> players, List<String> taken, List<Delta> fallen) {}

    /**
     * Put back what one change did to players' inventories (server thread), each slot only where it still holds what
     * the change left. {@code deltas}: the change's deltas in record order. {@code victim} null: every player wholly (an undo);
     * otherwise that player wholly (their restore) and, from the others, only the items the change gave them, so
     * what was taken from the victim comes back only if it is taken back where it went.
     *
     * <p>Items are one plan for the whole change: an item the change took from someone comes back only if every item
     * it gave (to anyone involved) can be taken back, so undoing half a trade never duplicates (the elytra stashed in
     * a chest keeps the diamonds away too). An offline or dead player is left as is and reported; their items count as
     * not taken back.
     */
    public static Outcome restore(MinecraftServer server, List<Delta> deltas, UUID victim, Set<String> skip) {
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
            Map<String, Fallen> gifts = fallen(server, d, skip);
            for (Slot sl : d.slots()) {
                if (!full && (!takes(sl) || lost.stream().noneMatch(l -> ItemStack.isSameItemSameComponents(l, sl.after())))) continue;
                // Already taken back by a victim's restore.
                if (skip.contains(d.player() + ":" + sl.key())) continue;
                ItemStack back = sl.dropped().isEmpty() ? slotBack(get(p, sl.slot()), sl.before(), sl.after())
                        // What an undo took from the ground (a redo) comes back.
                        : !takes(sl) ? sl.before().copy() : gifts.get(sl.key()).whole() ? ItemStack.EMPTY : null;
                if (back == null && takes(sl)) takesOk = false;
                plans.add(new Plan(p, sl, back, full, gifts.get(sl.key())));
            }
            counts.put(d.player(), new int[3]);
        }
        Set<ServerPlayer> touched = new java.util.HashSet<>();
        List<Plan> hands = new ArrayList<>();
        List<Delta> fallen = new ArrayList<>();
        List<String> taken = new ArrayList<>();
        for (Plan pl : plans) {
            int[] c = counts.get(pl.player().getUUID());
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
        // Once every slot has its own back: into any free one, as closing the screen does.
        for (Plan pl : hands) give(pl.player(), pl.back());
        for (ServerPlayer p : touched) p.getInventory().setChanged();
        List<Restored> out = new ArrayList<>(offline);
        for (var en : counts.entrySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(en.getKey());
            int[] c = en.getValue();
            out.add(new Restored(en.getKey(), Mc.name(p.getGameProfile()), true, c[0], c[1], c[2]));
        }
        return new Outcome(out, taken, fallen);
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
