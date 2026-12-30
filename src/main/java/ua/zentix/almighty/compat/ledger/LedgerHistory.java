package ua.zentix.almighty.compat.ledger;

import com.github.quiltservertools.ledger.Ledger;
import com.github.quiltservertools.ledger.actions.ActionType;
import com.github.quiltservertools.ledger.actionutils.ActionSearchParams;
import com.github.quiltservertools.ledger.database.ActionQueueService;
import com.github.quiltservertools.ledger.utility.Negatable;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.WorldHistory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Ledger (Fabric) and Neo-Ledger, its NeoForge port with the same mod id and the same {@code LedgerApi}. Beside it this
 * class uses only the length of the logger's queue, as {@code /ledger status} says it: the API has no word for it.
 */
public final class LedgerHistory implements WorldHistory.Source {
    public static final String MOD_ID = "ledger";

    @Override
    public String name() {
        return "Ledger";
    }

    @Override
    public CompletableFuture<WorldHistory.Page> read(WorldHistory.Query q, int page) {
        return Ledger.getApi().searchActions(params(q, null), page).thenApply(r ->
                new WorldHistory.Page(r.getActions().stream().map(LedgerHistory::row).toList(), r.getPage(), r.getPages()));
    }

    /**
     * The batch the logger took from its queue last may still be on its way into the database. No version says when it is there
     * (#814): the API has no word for it, and the queue has let go of it. It writes one batch at a time.
     */
    private static final long BATCH_MS = 1000;
    /** What a container spilled when it was broken; such a row names no player. */
    private static final String BROKE = "broke";

    /** The queue is written in its order, so a later row in the log means that all before it are there: a busy log never empties it. */
    @Override
    public CompletableFuture<Integer> unwritten(WorldHistory.Query q) {
        int queued = ActionQueueService.INSTANCE.getSize();
        if (queued == 0) return CompletableFuture.completedFuture(0);
        return Ledger.getApi().countActions(new ActionSearchParams(null, null, q.until().plusMillis(1), null, null, null, null, null, null))
                .thenApply(later -> later > 0 ? 0 : queued);
    }

    @Override
    public CompletableFuture<Long> count(WorldHistory.Query q, boolean rolledBack) {
        return CompletableFuture.supplyAsync(() -> null, CompletableFuture.delayedExecutor(BATCH_MS, TimeUnit.MILLISECONDS))
                .thenCompose(v -> Ledger.getApi().countActions(params(q, rolledBack)));
    }

    @Override
    public CompletableFuture<WorldHistory.Taken> take(WorldHistory.Query q) {
        return Ledger.getApi().rollbackActions(params(q, false)).thenCompose(rows -> spilled(q, rows, true)).thenApply(LedgerHistory::taken);
    }

    @Override
    public CompletableFuture<Void> giveBack(WorldHistory.Query q) {
        return Ledger.getApi().restoreActions(params(q, true)).thenCompose(rows -> spilled(q, rows, false)).thenAccept(l -> {});
    }

    private static WorldHistory.Taken taken(List<ActionType> actions) {
        Map<BlockPos, List<ActionType>> broken = new HashMap<>();
        for (ActionType a : actions) if (a.getIdentifier().equals("block-break")) broken.computeIfAbsent(a.getPos(), k -> new ArrayList<>()).add(a);
        List<WorldHistory.BlockStep> blocks = new ArrayList<>();
        List<WorldHistory.ItemStep> items = new ArrayList<>();
        int drops = 0, other = 0;
        // The logger answers in no promised order: its ids grow with time.
        for (ActionType a : actions.stream().sorted(Comparator.comparingInt(ActionType::getId)).toList()) {
            switch (a.getIdentifier()) {
                case "block-place", "block-break", "block-change" -> {
                    // A placed block's data is its own, not that of what stood before it.
                    blocks.add(new WorldHistory.BlockStep(a.getId(), a.getPos(), state(a.getOldObjectIdentifier(), a.getOldObjectState()),
                            state(a.getObjectIdentifier(), a.getObjectState()), a.getIdentifier().equals("block-place") ? null : tag(a.getExtraData())));
                }
                case "item-insert", "item-remove" -> {
                    // What spilled from a broken container is in that block row's data, or, where the data was saved after
                    // the drop (Ledger on 26.x, broken by a player), only here.
                    if (!a.getSourceName().equals(BROKE)) {
                        items.add(new Step(a, a.getId()));
                    } else {
                        // Its own break: the one nearest in time, since the spill may be written before or after it.
                        ActionType of = broken.getOrDefault(a.getPos(), List.of()).stream().min(Comparator.comparing(
                                (ActionType b) -> Duration.between(b.getTimestamp(), a.getTimestamp()).abs())).orElse(null);
                        if (of != null && brokenEmpty(of)) items.add(new Step(a, of.getId()));
                    }
                }
                case "item-drop", "item-pick-up" -> drops++;
                default -> other++;
            }
        }
        return new WorldHistory.Taken(blocks, items, drops, other);
    }

    /** A container's break whose saved data holds no items: what it held is in {@code broke} rows, if it held any. */
    private static boolean brokenEmpty(ActionType a) {
        if (!a.getIdentifier().equals("block-break")) return false;
        CompoundTag data = tag(a.getExtraData());
        return data != null && data.get("Items") instanceof ListTag l && l.isEmpty();
    }

    /** One player's or source's rows do not hold what the containers they broke spilled: those are marked and fetched too. */
    private static CompletableFuture<List<ActionType>> spilled(WorldHistory.Query q, List<ActionType> rows, boolean take) {
        CompletableFuture<List<ActionType>> all = CompletableFuture.completedFuture(new ArrayList<>(rows));
        if (q.player() == null && q.source() == null) return all;
        for (ActionType a : rows) {
            if (!brokenEmpty(a)) continue;
            ActionSearchParams at = params(new WorldHistory.Query(q.dim(), a.getPos(), a.getPos(), a.getTimestamp().minusSeconds(1),
                    a.getTimestamp().plusSeconds(1), null, BROKE), !take);
            all = all.thenCompose(l -> (take ? Ledger.getApi().rollbackActions(at) : Ledger.getApi().restoreActions(at)).thenApply(more -> {
                l.addAll(more);
                return l;
            }));
        }
        return all;
    }

    private record Step(ActionType action, long order) implements WorldHistory.ItemStep {
        @Override
        public BlockPos pos() {
            return action.getPos();
        }

        @Override
        public String item() {
            return action.getObjectIdentifier().toString();
        }

        @Override
        public int count() {
            return LedgerHistory.count(action.getExtraData());
        }

        @Override
        public String takenBy() {
            var who = action.getSourceProfile();
            return who == null || !action.getIdentifier().equals("item-remove") ? null : Mc.name(who);
        }

        @Override
        public boolean apply(MinecraftServer server) {
            return action.rollback(server);
        }
    }

    /** No filter on action kinds: the logger answers nothing at all when one of them was never logged yet. {@code rolledBack} null: either. */
    private static ActionSearchParams params(WorldHistory.Query q, Boolean rolledBack) {
        Set<Negatable<ResourceLocation>> worlds = new HashSet<>(Set.of(Negatable.allow(ResourceLocation.parse(q.dim()))));
        Set<Negatable<UUID>> players = q.player() == null ? null : new HashSet<>(Set.of(Negatable.allow(q.player())));
        Set<Negatable<String>> sources = q.source() == null ? null : new HashSet<>(Set.of(Negatable.allow(q.source())));
        return new ActionSearchParams(BoundingBox.fromCorners(q.from(), q.to()), q.until(), q.since(), rolledBack, null, null, sources, players, worlds);
    }

    private static WorldHistory.Row row(ActionType a) {
        String action = a.getIdentifier();
        String object = a.getObjectIdentifier().toString(), old = a.getOldObjectIdentifier().toString();
        boolean broken = action.equals("block-break");
        var who = a.getSourceProfile();
        return new WorldHistory.Row(a.getTimestamp(), action, who == null ? null : Mc.id(who), who == null ? null : Mc.name(who),
                a.getSourceName(), a.getPos(), broken ? old : object,
                action.startsWith("block-") && !broken && !old.equals(object) && !old.equals("minecraft:air") ? old : null,
                action.startsWith("item-") ? count(a.getExtraData()) : 1, a.getRolledBack());
    }

    /** How many items a row moved: its data is the item stack as SNBT. */
    private static int count(String snbt) {
        CompoundTag stack = tag(snbt);
        if (stack == null) return 1;
        //? if >=26.1 {
        /*return stack.getIntOr("count", 1);
        *///?} else {
        return stack.contains("count") ? stack.getInt("count") : 1;
        //?}
    }

    private static CompoundTag tag(String snbt) {
        if (snbt == null || snbt.isEmpty()) return null;
        try {
            //? if >=26.1 {
            /*return TagParser.parseCompoundFully(snbt);
            *///?} else {
            return TagParser.parseTag(snbt);
            //?}
        } catch (CommandSyntaxException e) {
            return null;
        }
    }

    /** The logger keeps a block's id, and its properties as SNBT (none: the default state); null: its mod is gone. */
    private static BlockState state(ResourceLocation block, String properties) {
        if (!BuiltInRegistries.BLOCK.containsKey(block)) return null;
        CompoundTag t = new CompoundTag();
        t.putString("Name", block.toString());
        CompoundTag p = tag(properties);
        if (p != null) t.put("Properties", p);
        // 26.3 reads "id" and "properties": with the old names every state reads as air.
        Mc.blockStateName(t);
        //? if >=26.1 {
        /*return NbtUtils.readBlockState(BuiltInRegistries.BLOCK, t);
        *///?} else {
        return NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), t);
        //?}
    }
}
