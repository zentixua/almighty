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
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * What an undo keeps of players: a command the GM runs that acts on players ({@code EffectTable.Recorded.PLAYERS}) has the
 * players it targets copied before and after it ({@code CommandRecord}), their slots (inventory and ender chest) and the
 * rest of their state ({@link PlayerState}: place, game mode, effects, experience, health, food); what differs is written
 * into its journal change as one delta per player, and an undo's own changes likewise. Undo restores each slot and value
 * only where it still holds what the change left (conflict-aware, as blocks): a slot that holds more of the same item since
 * keeps the later items.
 * Cost: one copy of each targeted player's slots and values before and after ({@code GmUndoGameTests.snapshotCostPerPlayer}).
 * Bots (the agents' own players) are left out.
 *
 * <p>Not covered: a player who died of it, what {@link PlayerState} names, a script's own Java edits of a player, and what
 * bot programs do.
 */
public final class PlayerSnapshot {
    private PlayerSnapshot() {}

    /** The first slot of the ender chest, as vanilla's own slot numbers have it ({@code enderchest.0}). */
    public static final int ENDER = 200;
    public static final int ENDER_SLOTS = 27;

    /** One slot the call changed (the inventory's own numbers: 0–35 main, 36–39 armour, 40 off hand; from {@link #ENDER} the ender chest). */
    public record Slot(int slot, ItemStack before, ItemStack after) {
        static final Codec<Slot> CODEC = RecordCodecBuilder.create(i -> i.group(
                Codec.INT.fieldOf("slot").forGetter(Slot::slot),
                ItemStack.OPTIONAL_CODEC.fieldOf("before").forGetter(Slot::before),
                ItemStack.OPTIONAL_CODEC.fieldOf("after").forGetter(Slot::after)).apply(i, Slot::new));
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

    /** A player as they are now: copies, so later changes to the live stacks do not show here. */
    record Live(ServerPlayer player, Map<Integer, ItemStack> slots, Map<PlayerState.Field<?>, Map<String, Object>> state) {}

    static Live capture(ServerPlayer p) {
        Map<Integer, ItemStack> slots = new java.util.LinkedHashMap<>();
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) slots.put(i, item(p, i).copy());
        for (int i = ENDER; i < ENDER + ENDER_SLOTS; i++) slots.put(i, item(p, i).copy());
        return new Live(p, slots, PlayerState.read(p));
    }

    private static Container box(ServerPlayer p, int slot) {
        return slot >= ENDER ? p.getEnderChestInventory() : p.getInventory();
    }

    private static int index(int slot) {
        return slot >= ENDER ? slot - ENDER : slot;
    }

    /** What a player holds in a slot by its number here; empty for a number they have no slot for. */
    private static ItemStack item(ServerPlayer p, int slot) {
        return has(p, slot) ? box(p, slot).getItem(index(slot)) : ItemStack.EMPTY;
    }

    private static boolean has(ServerPlayer p, int slot) {
        return slot >= 0 && index(slot) < box(p, slot).getContainerSize();
    }

    /** What changed between two captures of one player, or null if nothing did. */
    static Delta diff(Live a, Live b) {
        List<Slot> slots = new ArrayList<>();
        a.slots.forEach((i, was) -> {
            if (!ItemStack.matches(was, b.slots.get(i))) slots.add(new Slot(i, was, b.slots.get(i)));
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
        RegistryOps<Tag> ops = server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        for (Live b : before) {
            try {
                if (b.player.isRemoved() || b.player.isDeadOrDying()) continue;
                Delta d = diff(b, capture(b.player));
                if (d != null) change.player(d, (CompoundTag) Delta.CODEC.encodeStart(ops, d).getOrThrow());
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
            // Items not given back because what the change gave cannot be taken back (part of the conflicts).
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
        Map<Integer, Slot> slots = new java.util.TreeMap<>();
        for (Delta d : ds) {
            for (Slot sl : d.slots()) {
                Slot old = slots.get(sl.slot());
                boolean chained = old != null && ItemStack.matches(old.after(), sl.before());
                slots.put(sl.slot(), chained ? new Slot(sl.slot(), old.before(), sl.after()) : sl);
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
     * What a restore did: per player, the slots ({@code "<player>:<slot>"}) it took back from others than the victim, and by
     * player the state that goes back once their place is ready ({@link PlacesBack}).
     */
    public record Outcome(List<Restored> players, List<String> taken, Map<UUID, List<PlayerState.Part<?>>> later) {}

    /** Beside the slots a change's undo took back ({@code Journal.takenSlots}): this player's state is back, whatever their items wait for. */
    static String stateOf(UUID player) {
        return player + ":state";
    }

    /**
     * Put back what one change did to players (server thread), each slot and value only where it still holds what
     * the change left. {@code deltas}: the change's deltas in record order. {@code victim} null: every player wholly (an undo);
     * otherwise that player wholly (their restore) and, from the others, only the items the change gave them, and nobody's state, so
     * what was taken from the victim comes back only if it is taken back where it went. {@code blocksDone}: no block of the
     * change is still being put back, so a player may go back to where they were at once. {@code creative}: see {@link PlayerState#restore}.
     *
     * <p>Items are one plan for the whole change: an item the change took from someone comes back only if every item
     * it gave (to anyone involved) can be taken back, so undoing half a trade never duplicates (the elytra stashed in
     * a chest keeps the diamonds away too). An offline or dead player is left as is and reported; their items count as
     * not taken back.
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
        record Plan(ServerPlayer player, Slot slot, ItemStack back, boolean full) {}
        List<Plan> plans = new ArrayList<>();
        Map<UUID, int[]> counts = new java.util.LinkedHashMap<>();
        List<Restored> offline = new ArrayList<>();
        boolean takesOk = true;
        Map<UUID, List<String>> back = new java.util.HashMap<>(), kept = new java.util.HashMap<>();
        Map<UUID, List<PlayerState.Part<?>>> later = new java.util.LinkedHashMap<>();
        for (var en : by.entrySet()) {
            Delta d = merge(en.getValue());
            boolean full = victim == null || victim.equals(en.getKey());
            if (!full && !victimGets) continue;
            ServerPlayer p = server.getPlayerList().getPlayer(d.player());
            if (p == null || p.isDeadOrDying()) {
                for (Slot sl : d.slots()) {
                    if (takes(sl) && (full || lost.stream().anyMatch(l -> ItemStack.isSameItemSameComponents(l, sl.after())))) takesOk = false;
                }
                if (full) offline.add(new Restored(d.player(), d.name(), false, 0, 0, 0, List.of(), List.of()));
                continue;
            }
            for (Slot sl : d.slots()) {
                if (!full && (!takes(sl) || lost.stream().noneMatch(l -> ItemStack.isSameItemSameComponents(l, sl.after())))) continue;
                if (!has(p, sl.slot())) continue;
                // Already taken back by a victim's restore.
                if (skip.contains(d.player() + ":" + sl.slot())) continue;
                ItemStack stack = slotBack(item(p, sl.slot()), sl.before(), sl.after());
                if (stack == null && takes(sl)) takesOk = false;
                plans.add(new Plan(p, sl, stack, full));
            }
            int[] c = new int[3];
            counts.put(d.player(), c);
            // A victim's own restore gives back things, never a state: that could undo what an owner decided about them.
            if (victim != null || d.state().isEmpty() || skip.contains(stateOf(d.player()))) continue;
            Map<PlayerState.Part<?>, PlayerState.Back> state = PlayerState.restore(p, d.state(), blocksDone, creative);
            if (state.isEmpty()) later.put(d.player(), d.state());
            state.forEach((part, how) -> {
                boolean done = how == PlayerState.Back.DONE;
                c[done ? 0 : 1]++;
                (done ? back : kept).computeIfAbsent(d.player(), k -> new ArrayList<>()).add(part.name());
            });
        }
        java.util.Set<Container> touched = new java.util.HashSet<>();
        List<String> taken = new ArrayList<>();
        for (Plan pl : plans) {
            int[] c = counts.get(pl.player().getUUID());
            // A gift that cannot be taken back keeps everything this change took (from anyone) where it went.
            if (pl.back() == null || gives(pl.slot()) && !takesOk) {
                c[1]++;
                if (pl.back() != null) c[2]++;
                continue;
            }
            Container box = box(pl.player(), pl.slot().slot());
            box.setItem(index(pl.slot().slot()), pl.back());
            touched.add(box);
            if (!pl.full()) taken.add(pl.player().getUUID() + ":" + pl.slot().slot());
            c[0]++;
        }
        touched.forEach(Container::setChanged);
        List<Restored> out = new ArrayList<>(offline);
        for (var en : counts.entrySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(en.getKey());
            int[] c = en.getValue();
            out.add(new Restored(en.getKey(), Mc.name(p.getGameProfile()), true, c[0], c[1], c[2],
                    back.getOrDefault(en.getKey(), List.of()), kept.getOrDefault(en.getKey(), List.of())));
        }
        return new Outcome(out, taken, later);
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
