package ua.zentix.almighty.compat.ledger;

import com.github.quiltservertools.ledger.Ledger;
import com.github.quiltservertools.ledger.actions.ActionType;
import com.github.quiltservertools.ledger.actionutils.ActionSearchParams;
import com.github.quiltservertools.ledger.utility.Negatable;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import ua.zentix.almighty.world.WorldHistory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Ledger (Fabric) and Neo-Ledger (its NeoForge port, the same mod id and API): through {@code LedgerApi} only. */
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

    @Override
    public CompletableFuture<Long> count(WorldHistory.Query q) {
        return Ledger.getApi().countActions(params(q, false));
    }

    @Override
    public CompletableFuture<WorldHistory.Taken> take(WorldHistory.Query q) {
        return Ledger.getApi().rollbackActions(params(q, false)).thenCompose(rows -> spilled(q, rows, true)).thenApply(actions -> {
            List<WorldHistory.Row> blocks = new ArrayList<>();
            List<WorldHistory.ItemStep> items = new ArrayList<>();
            Set<BlockPos> emptied = new HashSet<>();
            for (ActionType a : actions) if (brokenEmpty(a)) emptied.add(a.getPos());
            int unsupported = 0;
            for (ActionType a : actions) {
                switch (a.getIdentifier()) {
                    case "block-place", "block-break", "block-change" -> {
                        WorldHistory.Row r = row(a);
                        if (r.before() == null || r.after() == null) unsupported++;
                        else blocks.add(0, r);
                    }
                    case "item-insert", "item-remove" -> {
                        // What spilled from a broken container is either in that block row's data or, saved after the
                        // drop (Ledger on 26.x, broken by a player), only here.
                        if (!a.getSourceName().equals(BROKE) || emptied.contains(a.getPos())) items.add(new Step(a));
                    }
                    default -> unsupported++;
                }
            }
            return new WorldHistory.Taken(blocks, items, unsupported);
        });
    }

    @Override
    public CompletableFuture<Void> giveBack(WorldHistory.Query q) {
        return Ledger.getApi().restoreActions(params(q, true)).thenCompose(rows -> spilled(q, rows, false)).thenAccept(l -> {});
    }

    private static final String BROKE = "broke";

    /** A container's break whose saved data holds no items: what it held is in {@code broke} rows, if it held any. */
    private static boolean brokenEmpty(ActionType a) {
        if (!a.getIdentifier().equals("block-break")) return false;
        CompoundTag data = tag(a.getExtraData());
        return data != null && data.get("Items") instanceof net.minecraft.nbt.ListTag l && l.isEmpty();
    }

    /** {@code broke} rows name no player: for one player's or source's rows, those of the containers they broke are fetched too. */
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

    private record Step(ActionType action) implements WorldHistory.ItemStep {
        @Override
        public BlockPos pos() {
            return action.getPos();
        }

        @Override
        public boolean apply(MinecraftServer server) {
            return action.rollback(server);
        }
    }

    private static ActionSearchParams params(WorldHistory.Query q, Boolean rolledBack) {
        Set<Negatable<ResourceLocation>> worlds = new HashSet<>(Set.of(Negatable.allow(ResourceLocation.parse(q.dim()))));
        Set<Negatable<UUID>> players = q.player() == null ? null : new HashSet<>(Set.of(Negatable.allow(q.player())));
        Set<Negatable<String>> sources = q.source() == null ? null : new HashSet<>(Set.of(Negatable.allow(q.source())));
        return new ActionSearchParams(BoundingBox.fromCorners(q.from(), q.to()), q.until(), q.since(), rolledBack, null, null, sources, players, worlds);
    }

    private static WorldHistory.Row row(ActionType a) {
        boolean block = a.getIdentifier().startsWith("block-");
        CompoundTag data = tag(a.getExtraData());
        UUID player = null;
        String name = null;
        if (a.getSourceProfile() != null) {
            //? if >=26.1 {
            /*player = a.getSourceProfile().id();
            name = a.getSourceProfile().name();
            *///?} else {
            player = a.getSourceProfile().getId();
            name = a.getSourceProfile().getName();
            //?}
        }
        return new WorldHistory.Row(a.getId(), a.getTimestamp(), a.getIdentifier(), player, name, a.getSourceName(), a.getPos(),
                (a.getIdentifier().equals("block-break") ? a.getOldObjectIdentifier() : a.getObjectIdentifier()).toString(),
                block || data == null || !data.contains("count") ? 1 : count(data),
                block ? state(a.getOldObjectIdentifier(), a.getOldObjectState()) : null,
                block ? state(a.getObjectIdentifier(), a.getObjectState()) : null, data, a.getRolledBack());
    }

    private static int count(CompoundTag tag) {
        //? if >=26.1 {
        /*return tag.getIntOr("count", 1);
        *///?} else {
        return tag.getInt("count");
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

    /** The logger keeps the block id and its properties as SNBT (null: the default state); a gone mod's block reads as null. */
    private static BlockState state(ResourceLocation block, String properties) {
        if (!BuiltInRegistries.BLOCK.containsKey(block)) return null;
        CompoundTag t = new CompoundTag();
        t.putString("Name", block.toString());
        CompoundTag p = tag(properties);
        if (p != null) t.put("Properties", p);
        // 26.3 reads "id" and "properties": the one helper that renames them, else every state reads as air.
        ua.zentix.almighty.platform.Mc.blockStateName(t);
        //? if >=26.1 {
        /*return NbtUtils.readBlockState(BuiltInRegistries.BLOCK, t);
        *///?} else {
        return NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), t);
        //?}
    }
}
