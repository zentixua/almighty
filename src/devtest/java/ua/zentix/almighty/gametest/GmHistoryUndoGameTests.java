package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.block.state.properties.Half;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Fingerprints;
import ua.zentix.almighty.audit.HistoryPlan;
import ua.zentix.almighty.audit.HistoryUndo;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.WorldHistory;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;

import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * Rolling back what a logging mod recorded (#744, {@code audit/HistoryUndo}) with a log of the tests' own, so that a mark
 * can come late, fail or be counted; {@code GmLedgerGameTests} does it with the real mod. Each test's rows lie in its own
 * box, and one stand-in for all of them passes every other question on to the server's real logger: tests run side by side.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmHistoryUndoGameTests {
    private GmHistoryUndoGameTests() {}

    private static final int LONG = 20_000_000;

    /** One logged row: a block ({@code step}) or items ({@code count} above 0: taken out by Thief, below: put in). */
    private static final class Logged {
        final BlockPos pos;
        final WorldHistory.BlockStep step;
        final int count;
        boolean marked;
        /** How often it was marked as rolled back. */
        int marks;
        /** Whether the chunk was loaded whenever the row's items were moved. */
        boolean loaded = true;

        Logged(BlockPos pos, WorldHistory.BlockStep step, int count) {
            this.pos = pos;
            this.step = step;
            this.count = count;
        }
    }

    /** A test's log. {@code gate}: a mark waits for it, as the real one does while saving is off. */
    private static final class Log {
        final List<Logged> rows = new ArrayList<>();
        final BlockPos lo, hi;
        CompletableFuture<Void> gate = CompletableFuture.completedFuture(null);
        long extra;
        /** Rows it has still to write: its other rows are only a part. */
        volatile int unwritten;
        /** The next rows to be given back are not: the logger fails. */
        boolean failOnce;
        /** The next rows to be marked are, but the logger fails before it says so. */
        boolean failTake;
        int takes;

        /** With another corner its box begins at. */
        Log(BlockPos lo) {
            this.lo = lo;
            this.hi = lo;
        }

        Log(GameTestHelper h) {
            BlockPos a = h.absolutePos(BlockPos.ZERO), b = h.absolutePos(new BlockPos(15, 11, 15));
            lo = new BlockPos(Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()));
            hi = new BlockPos(Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()));
        }

        Logged block(BlockPos p, BlockState before, BlockState after, CompoundTag data) {
            return add(new Logged(p, new WorldHistory.BlockStep(rows.size(), p, before, after, data), 0));
        }

        Logged taken(BlockPos p, int diamonds) {
            return add(new Logged(p, null, diamonds));
        }

        private Logged add(Logged r) {
            rows.add(r);
            return r;
        }

        private static boolean in(WorldHistory.Query q, BlockPos p) {
            return p.getX() >= q.from().getX() && p.getX() <= q.to().getX() && p.getY() >= q.from().getY() && p.getY() <= q.to().getY()
                    && p.getZ() >= q.from().getZ() && p.getZ() <= q.to().getZ();
        }

        /** The rows of {@code q} whose mark is {@code marked}, with the mark turned. */
        synchronized List<Logged> turn(WorldHistory.Query q, boolean marked) {
            List<Logged> out = new ArrayList<>();
            for (Logged r : rows) {
                if (r.marked != marked || !in(q, r.pos)) continue;
                r.marked = !marked;
                if (r.marked) r.marks++;
                out.add(r);
            }
            return out;
        }

        synchronized long standing() {
            return rows.stream().filter(r -> !r.marked).count();
        }
    }

    private static final List<Log> LOGS = new CopyOnWriteArrayList<>();

    /** Every test's log by its box; the rest goes to the logger the server really has. */
    private static final class Standing implements WorldHistory.Source {
        private volatile WorldHistory.Source real;

        private static Log of(WorldHistory.Query q) {
            // By where the box begins: a box that reaches over the neighbouring tests is still its own test's.
            for (Log l : LOGS) if (Log.in(new WorldHistory.Query(q.dim(), l.lo, l.hi, q.since(), q.until(), null, null), q.from())) return l;
            return null;
        }

        @Override
        public String name() {
            return real == null ? "Test logger" : real.name();
        }

        @Override
        public CompletableFuture<WorldHistory.Page> read(WorldHistory.Query q, int page) {
            return real.read(q, page);
        }

        @Override
        public CompletableFuture<Integer> unwritten(WorldHistory.Query q) {
            Log l = of(q);
            return l == null ? real.unwritten(q) : CompletableFuture.completedFuture(l.unwritten);
        }

        @Override
        public CompletableFuture<Long> count(WorldHistory.Query q, boolean rolledBack) {
            Log l = of(q);
            if (l == null) return real.count(q, rolledBack);
            synchronized (l) {
                return CompletableFuture.completedFuture((rolledBack ? 0 : l.extra) + l.rows.stream().filter(r -> r.marked == rolledBack && Log.in(q, r.pos)).count());
            }
        }

        @Override
        public CompletableFuture<WorldHistory.Taken> take(WorldHistory.Query q) {
            Log l = of(q);
            if (l == null) return real.take(q);
            l.takes++;
            if (l.failTake) {
                l.failTake = false;
                l.turn(q, false);
                return CompletableFuture.failedFuture(new IllegalStateException("database is locked"));
            }
            return l.gate.thenApply(v -> {
                List<WorldHistory.BlockStep> blocks = new ArrayList<>();
                List<WorldHistory.ItemStep> items = new ArrayList<>();
                for (Logged r : l.turn(q, false)) {
                    if (r.step != null) blocks.add(r.step);
                    else items.add(new Diamonds(l.rows.indexOf(r), r));
                }
                return new WorldHistory.Taken(blocks, items, 2, 0);
            });
        }

        @Override
        public CompletableFuture<Void> giveBack(WorldHistory.Query q) {
            Log l = of(q);
            if (l == null) return real.giveBack(q);
            if (l.failOnce) {
                l.failOnce = false;
                return CompletableFuture.failedFuture(new IllegalStateException("database is locked"));
            }
            l.turn(q, true);
            return CompletableFuture.completedFuture(null);
        }
    }

    private static final Standing STANDING = new Standing();

    /** Puts diamonds back the way the loggers do: into the joined container of a double chest, from its first slot. */
    private record Diamonds(long order, Logged row) implements WorldHistory.ItemStep {
        @Override
        public BlockPos pos() {
            return row.pos;
        }

        @Override
        public String item() {
            return "minecraft:diamond";
        }

        @Override
        public int count() {
            return row.count;
        }

        @Override
        public String takenBy() {
            return "Thief";
        }

        @Override
        public boolean apply(MinecraftServer server) {
            ServerLevel level = server.overworld();
            if (level.getChunkSource().getChunkNow(row.pos.getX() >> 4, row.pos.getZ() >> 4) == null) {
                row.loaded = false;
                return false;
            }
            BlockState s = level.getBlockState(row.pos);
            Container c = ChestBlock.getContainer((ChestBlock) s.getBlock(), s, level, row.pos, true);
            for (int i = 0; i < c.getContainerSize(); i++) {
                ItemStack in = c.getItem(i);
                if (!in.isEmpty() && !in.is(Items.DIAMOND)) continue;
                c.setItem(i, new ItemStack(Items.DIAMOND, in.getCount() + row.count));
                return true;
            }
            return false;
        }
    }

    private static Log log(GameTestHelper h) {
        GmServer gm = gm(h);
        synchronized (LOGS) {
            // Never a moment without a source: a rollback of a test beside this one asks from a pool thread meanwhile.
            WorldHistory.Source before = gm.history().swap(STANDING);
            if (before != STANDING) STANDING.real = before;
        }
        Log l = new Log(h);
        LOGS.add(l);
        return l;
    }

    private static String box(BlockPos lo, BlockPos hi) {
        return String.format(Locale.ROOT, "{\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"since\":600}", lo.getX(), lo.getY(), lo.getZ(),
                hi.getX(), hi.getY(), hi.getZ());
    }

    private static CompletableFuture<JsonElement> undo(GmServer gm, String params) {
        try {
            return gm.dispatch().invoke(Caller.INTERNAL, "undo", params(params));
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static CompletableFuture<JsonElement> rollback(GmServer gm, BlockPos lo, BlockPos hi, int wait) {
        return undo(gm, "{\"history\":" + box(lo, hi) + ",\"wait\":" + wait + "}");
    }

    private static CompletableFuture<JsonElement> undoChange(GmServer gm, long id) {
        return undo(gm, "{\"change\":" + id + ",\"wait\":50}");
    }

    private static JsonObject done(CompletableFuture<JsonElement> f) {
        check(f != null && f.isDone(), "still running");
        return f.join().getAsJsonObject();
    }

    /** The one call of {@code f}; a step before that failed has not made it. */
    private static JsonObject done(List<CompletableFuture<JsonElement>> f) {
        check(!f.isEmpty(), "not asked: an earlier step failed");
        return done(f.getFirst());
    }

    private static RpcException refused(CompletableFuture<JsonElement> f) {
        check(f.isDone(), "still running");
        try {
            throw new GameTestAssertException("allowed: " + f.join());
        } catch (CompletionException e) {
            Throwable why = e;
            while (why instanceof CompletionException && why.getCause() != null) why = why.getCause();
            if (why instanceof RpcException r) return r;
            throw new GameTestAssertException("not a refusal: " + why);
        }
    }

    private static int diamonds(ServerLevel level, BlockPos... at) {
        int n = 0;
        for (BlockPos p : at) {
            if (!(level.getBlockEntity(p) instanceof Container c)) continue;
            for (int i = 0; i < c.getContainerSize(); i++) if (c.getItem(i).is(Items.DIAMOND)) n += c.getItem(i).getCount();
        }
        return n;
    }

    /** docs/features/building.md: the griefed house stands again with its chest full, what was built since stays, and undo returns all. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void theHouseComesBackAndTheUndoTakesItAway(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos stairs = h.absolutePos(new BlockPos(2, 2, 2)), chest = h.absolutePos(new BlockPos(4, 2, 2)), wall = h.absolutePos(new BlockPos(6, 2, 2));
        BlockState air = Blocks.AIR.defaultBlockState(), full = Blocks.CHEST.defaultBlockState();
        BlockState top = Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.HALF, Half.TOP).setValue(StairBlock.FACING, Direction.WEST);
        // The chest as it was broken: 2 of its 7 diamonds left in it.
        level.setBlock(chest, full, Block.UPDATE_CLIENTS);
        ((Container) level.getBlockEntity(chest)).setItem(4, new ItemStack(Items.DIAMOND, 2));
        CompoundTag held = level.getBlockEntity(chest).saveWithFullMetadata(level.registryAccess());
        ((Container) level.getBlockEntity(chest)).clearContent();
        level.setBlock(chest, air, Block.UPDATE_CLIENTS);
        log.taken(chest, 5);
        log.block(chest, full, air, held);
        log.block(stairs, top, air, null);
        log.block(wall, Blocks.OAK_PLANKS.defaultBlockState(), air, null);
        level.setBlock(wall, Blocks.BRICKS.defaultBlockState(), Block.UPDATE_CLIENTS);
        CompletableFuture<JsonElement> back = rollback(gm, log.lo, log.hi, 50);
        List<CompletableFuture<JsonElement>> undone = new ArrayList<>();
        h.startSequence().thenWaitUntil(() -> done(back)).thenExecute(() -> {
            JsonObject o = done(back);
            check(o.get("state").getAsString().equals("done"), "the rollback: " + o);
            check(level.getBlockState(stairs) == top, "the stairs as they stood: " + level.getBlockState(stairs));
            check(diamonds(level, chest) == 7, "2 kept and 5 stolen diamonds: " + diamonds(level, chest));
            check(level.getBlockState(wall).is(Blocks.BRICKS), "what was built since stays");
            check(o.getAsJsonObject("blocks").get("changed_since").getAsInt() == 1, "and is counted: " + o);
            // Rule 11: whom to ask for it, and what a log never brings back.
            JsonObject took = o.getAsJsonArray("returned_though_taken_by").get(0).getAsJsonObject();
            check(took.get("player").getAsString().equals("Thief") && took.get("count").getAsInt() == 5, "who still has them: " + o);
            check(o.get("dropped").getAsString().contains("dropped items, not taken back"), "drops: " + o);
            check(log.standing() == 0, "the log's rows are marked");
            undone.add(undoChange(gm, o.get("change").getAsLong()));
        }).thenWaitUntil(() -> done(undone)).thenExecute(() -> {
            check(level.getBlockState(stairs).isAir() && level.getBlockState(chest).isAir(), "the undo: " + undone.getFirst().join());
            check(level.getBlockState(wall).is(Blocks.BRICKS), "the bricks still stand");
            check(log.standing() == 4, "the rows stand in the log again: " + log.standing() + " " + undone.getFirst().join());
        }).thenSucceed();
    }

    /**
     * #817: what a later piece of the same undo has still to write hears nothing from the earlier ones. The floor goes in
     * the first piece, the torch on it in the last: it stands until its own turn, drops nothing and is no conflict.
     */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aTorchInALaterPieceWaitsForItsTurn(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos floor = h.absolutePos(new BlockPos(3, 3, 3)), torch = floor.above(), far = floor.offset(300, 0, 0);
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) level.getChunk((far.getX() >> 4) + i, (far.getZ() >> 4) + j);
        BlockState air = Blocks.AIR.defaultBlockState(), planks = Blocks.OAK_PLANKS.defaultBlockState(), rubble = Blocks.COBBLESTONE.defaultBlockState();
        level.setBlock(torch, rubble, Block.UPDATE_CLIENTS);
        // Oldest first: the rollback runs from the last row's piece back, its undo the other way.
        log.block(floor, planks, air, null);
        log.block(far, planks, air, null);
        log.block(torch, Blocks.TORCH.defaultBlockState(), rubble, null);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, new BlockPos(far.getX(), log.hi.getY(), log.hi.getZ()), 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(level.getBlockState(floor) == planks && level.getBlockState(torch).is(Blocks.TORCH) && level.getBlockState(far) == planks,
                    "rolled back: " + f.getLast().join());
            f.add(undoChange(gm, done(f.getLast()).get("change").getAsLong()));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(level.getBlockState(floor).isAir() && level.getBlockState(far).isAir() && level.getBlockState(torch) == rubble,
                    "undone, the torch's place too: " + level.getBlockState(torch) + " " + f.getLast().join());
            var items = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new net.minecraft.world.phys.AABB(torch).inflate(3));
            check(items.isEmpty(), "no torch from nothing: " + items);
        }).thenSucceed();
    }

    /**
     * #859: the pieces of one undo wait for each other. The vine is back with the first piece, the wall it hangs on with the
     * last: it hears nothing of the block written beside it until the wall stands.
     */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aVineWaitsForItsWallInALaterPiece(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos wall = h.absolutePos(new BlockPos(3, 3, 3)), vine = wall.west(), beside = vine.north(), far = wall.offset(300, 0, 0);
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) level.getChunk((far.getX() >> 4) + i, (far.getZ() >> 4) + j);
        BlockState air = Blocks.AIR.defaultBlockState(), planks = Blocks.OAK_PLANKS.defaultBlockState();
        BlockState hung = Blocks.VINE.defaultBlockState().setValue(net.minecraft.world.level.block.VineBlock.EAST, true);
        // Oldest first: the rollback goes from the last row back.
        log.block(wall, planks, air, null);
        log.block(far, planks, air, null);
        log.block(beside, planks, air, null);
        log.block(vine, hung, air, null);
        CompletableFuture<JsonElement> back = rollback(gm, log.lo, new BlockPos(far.getX(), log.hi.getY(), log.hi.getZ()), 50);
        h.startSequence().thenWaitUntil(() -> done(back)).thenExecute(() -> check(level.getBlockState(wall) == planks && level.getBlockState(beside) == planks
                && level.getBlockState(far) == planks && level.getBlockState(vine) == hung, "the vine hangs on its wall: " + level.getBlockState(vine) + " " + back.join()))
                .thenSucceed();
    }

    /** An unopened chest in one piece and a vine whose wall is in another: rolled back, undone and rolled back again, whole each time. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void lootAndVinesGoBackAndForthAcrossPieces(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos wall = h.absolutePos(new BlockPos(3, 3, 3)), vine = wall.west(), chest = wall.south(3), far = wall.offset(300, 0, 0);
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) level.getChunk((far.getX() >> 4) + i, (far.getZ() >> 4) + j);
        BlockState air = Blocks.AIR.defaultBlockState(), planks = Blocks.OAK_PLANKS.defaultBlockState(), box = Blocks.CHEST.defaultBlockState();
        BlockState hung = Blocks.VINE.defaultBlockState().setValue(net.minecraft.world.level.block.VineBlock.EAST, true);
        CompoundTag loot = new CompoundTag();
        loot.putString("id", "minecraft:chest");
        loot.putString("LootTable", "minecraft:chests/simple_dungeon");
        loot.putLong("LootTableSeed", 7);
        log.block(wall, planks, air, null);
        log.block(far, planks, air, null);
        log.block(chest, box, air, loot);
        log.block(vine, hung, air, null);
        BlockPos hi = new BlockPos(far.getX(), log.hi.getY(), log.hi.getZ());
        Runnable stands = () -> check(level.getBlockState(wall) == planks && level.getBlockState(vine) == hung && level.getBlockEntity(chest) != null
                && level.getBlockEntity(chest).saveWithFullMetadata(level.registryAccess()).toString().contains("simple_dungeon"),
                "whole and unopened: " + level.getBlockState(vine) + (level.getBlockEntity(chest) == null ? "no chest" : level.getBlockEntity(chest).saveWithFullMetadata(level.registryAccess())));
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, hi, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            stands.run();
            f.add(undoChange(gm, done(f.getLast()).get("change").getAsLong()));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(level.getBlockState(wall).isAir() && level.getBlockState(vine).isAir() && level.getBlockState(chest).isAir() && level.getBlockState(far).isAir(), "undone: " + f.getLast().join());
            check(log.standing() == 4, "the rows stand again: " + log.standing());
            var items = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new net.minecraft.world.phys.AABB(wall).inflate(5));
            check(items.isEmpty(), "nothing spilled: " + items);
            f.add(rollback(gm, log.lo, hi, 50));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(stands).thenSucceed();
    }

    /** Rule 7: the logger fills a double chest from its first slot, so the undo must know both halves. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void bothHalvesOfADoubleChestAreUndone(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos a = h.absolutePos(new BlockPos(3, 2, 3));
        BlockState left = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.TYPE, ChestType.LEFT);
        BlockPos b = a.relative(ChestBlock.getConnectedDirection(left));
        level.setBlock(a, left, Block.UPDATE_CLIENTS);
        level.setBlock(b, left.setValue(ChestBlock.TYPE, ChestType.RIGHT), Block.UPDATE_CLIENTS);
        // The row names one half, and the joined chest begins with the other: that one takes the items.
        Logged row = log.taken(a, 5);
        CompletableFuture<JsonElement> back = rollback(gm, log.lo, log.hi, 50);
        List<CompletableFuture<JsonElement>> undone = new ArrayList<>();
        h.startSequence().thenWaitUntil(() -> done(back)).thenExecute(() -> {
            check(diamonds(level, a) == 0 && diamonds(level, b) == 5, "in the half the row does not name: " + back.join());
            undone.add(undoChange(gm, done(back).get("change").getAsLong()));
        }).thenWaitUntil(() -> done(undone)).thenExecute(() -> {
            check(diamonds(level, a, b) == 0, "nothing is left of it: " + diamonds(level, a, b));
            check(!row.marked, "the row stands again");
        }).thenSucceed();
    }

    /**
     * A chest someone took from after the rollback stays as it is when that is undone, and its rows stay rolled back: a new
     * rollback would put the same diamonds in again. The row names the half its diamonds did not land in.
     */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aContainerTheUndoLeavesIsNotFilledTwice(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos a = h.absolutePos(new BlockPos(3, 2, 3)), other = h.absolutePos(new BlockPos(8, 2, 3));
        BlockState left = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.TYPE, ChestType.LEFT);
        BlockPos b = a.relative(ChestBlock.getConnectedDirection(left));
        level.setBlock(a, left, Block.UPDATE_CLIENTS);
        level.setBlock(b, left.setValue(ChestBlock.TYPE, ChestType.RIGHT), Block.UPDATE_CLIENTS);
        level.setBlock(other, Blocks.CHEST.defaultBlockState(), Block.UPDATE_CLIENTS);
        Logged one = log.taken(a, 5), two = log.taken(b, 3), free = log.taken(other, 4);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, log.hi, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            BlockPos full = diamonds(level, a) > 0 ? a : b;
            Container c = (Container) level.getBlockEntity(full);
            for (int i = 0; i < c.getContainerSize(); i++) if (c.getItem(i).is(Items.DIAMOND)) c.setItem(i, new ItemStack(Items.DIAMOND, 6));
            f.add(undoChange(gm, done(f.getLast()).get("change").getAsLong()));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(diamonds(level, a, b) == 6 && diamonds(level, other) == 0, "the changed chest stays, the other is emptied: " + f.getLast().join());
            check(one.marked && two.marked && !free.marked, "so do its rows: " + f.getLast().join());
            check(done(f.getLast()).get("log").getAsString().contains("but not those at 2 places"), "said: " + f.getLast().join());
            f.add(rollback(gm, log.lo, log.hi, 50));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> check(diamonds(level, a, b) == 6 && diamonds(level, other) == 4,
                "nothing twice: " + diamonds(level, a, b))).thenSucceed();
    }

    /** Rule 8: while saving is off the logger would mark later than anyone waits, so nothing starts. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void nothingStartsWhileSavingIsOff(GameTestHelper h) {
        GmServer gm = gm(h);
        Log log = log(h);
        log.block(h.absolutePos(new BlockPos(2, 2, 2)), Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        ServerLevel level = h.getLevel();
        boolean was = level.noSave;
        CompletableFuture<JsonElement> f;
        level.noSave = true;
        try {
            f = rollback(gm, log.lo, log.hi, 0);
        } finally {
            level.noSave = was;
        }
        RpcException e = refused(f);
        check(e.status() == 409 && e.getMessage().contains("saving is off"), "why: " + e.getMessage());
        check(log.takes == 0 && log.standing() == 1, "the log was not touched");
        h.succeed();
    }

    /** docs/features/building.md: rows the logger has not written yet are waited for, or the place would stay as they left it. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void rowsStillBeingWrittenAreWaitedFor(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos p = h.absolutePos(new BlockPos(2, 2, 2));
        // Broken, then rubble fell there: the log holds only the first row yet.
        level.setBlock(p, Blocks.COBBLESTONE.defaultBlockState(), 2);
        log.block(p, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        log.unwritten = 1;
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, log.hi, 50));
        h.startSequence().thenIdle(20).thenExecute(() -> {
            check(!f.getFirst().isDone() && log.takes == 0, "it waits: " + f.getFirst());
            log.block(p, Blocks.AIR.defaultBlockState(), Blocks.COBBLESTONE.defaultBlockState(), null);
            log.unwritten = 0;
        }).thenWaitUntil(() -> done(f)).thenExecute(() -> {
            JsonObject blocks = done(f).getAsJsonObject("blocks");
            check(level.getBlockState(p).is(Blocks.OAK_PLANKS) && !blocks.has("changed_since"), "back, and nobody changed it since: " + done(f));
        }).thenSucceed();
    }

    /** A logger that does not catch up in time: refused with what to do, and nothing was marked. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aLoggerFarBehindIsSaid(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Log log = log(h);
        log.block(h.absolutePos(new BlockPos(2, 2, 2)), Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        log.unwritten = 345_000;
        Journal.Change change = gm.journal().begin("internal", "undo", null);
        WorldHistory.Query q = new WorldHistory.Query(Dims.id(h.getLevel()), log.lo, log.hi, Instant.now().minusSeconds(600), Instant.now(), null, null);
        CompletableFuture<JsonElement> f = Journal.with(change, () -> new HistoryUndo(gm, 300).rollback(Caller.INTERNAL, new JsonObject(), q, 50));
        h.startSequence().thenWaitUntil(() -> check(f.isDone(), "it gives up")).thenExecute(() -> {
            change.release();
            RpcException no = refused(f);
            check(no.status() == 409 && no.getMessage().contains("345000") && no.getMessage().contains("ask again"), "said so: " + no.getMessage());
            check(log.takes == 0 && gm.journal().describe(change.id) == null, "nothing marked, nothing to undo");
        }).thenSucceed();
    }

    /** Rule 8: a mark that comes after the call gave up is given back, and nothing was written. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aLateMarkIsGivenBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos p = h.absolutePos(new BlockPos(2, 2, 2));
        log.block(p, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        log.gate = new CompletableFuture<>();
        Journal.Change change = gm.journal().begin("internal", "undo", null);
        WorldHistory.Query q = new WorldHistory.Query(Dims.id(level), log.lo, log.hi, Instant.now().minusSeconds(600), Instant.now(), null, null);
        CompletableFuture<JsonElement> f = Journal.with(change, () -> new HistoryUndo(gm, 300).rollback(Caller.INTERNAL, new JsonObject(), q, 50));
        h.startSequence().thenWaitUntil(() -> check(f.isDone(), "it gives up")).thenExecute(() -> {
            check(refused(f).status() == 503, "said so: " + refused(f).getMessage());
            change.release();
            // Its query is in the journal before the rows are marked: a crash here would leave them named.
            check(gm.journal().describe(change.id).getAsJsonObject("history").get("state").getAsString().equals("taking"), "kept: "
                    + gm.journal().describe(change.id));
            log.gate.complete(null);
        }).thenWaitUntil(() -> {
            check(log.takes == 1 && log.standing() == 1, "the late rows stand again");
            check(gm.journal().describe(change.id) == null, "and nothing is left to undo: " + gm.journal().describe(change.id));
        }).thenExecute(() -> check(level.getBlockState(p).isAir(), "nothing was written")).thenSucceed();
    }

    /** Rule 8: stopped before its first write, a rollback gives its rows back by itself. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void stoppedBeforeTheFirstWriteItGivesTheRowsBack(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos p = h.absolutePos(new BlockPos(2, 2, 2));
        log.block(p, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        // Answered on the server thread, before the jobs' first step.
        CompletableFuture<JsonElement> f = rollback(gm, log.lo, log.hi, 0).thenApply(o -> {
            check(gm.jobs().cancel(o.getAsJsonObject().get("id").getAsLong()), "stopped");
            return o;
        });
        h.startSequence().thenWaitUntil(() -> {
            JsonObject o = done(f);
            check(log.takes == 1 && log.standing() == 1, "the rows stand again");
            check(gm.journal().describe(o.get("change").getAsLong()) == null, "no change is left");
        }).thenExecute(() -> check(level.getBlockState(p).isAir(), "nothing was written")).thenSucceed();
    }

    /**
     * Rules 8 and 10: stopped half way, a rollback is listed as half done, and its undo takes back what it wrote and gives
     * the rows back. It is stopped while the container job waits for its own chunks.
     */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void stoppedHalfWayItSaysSoAndItsUndoEndsIt(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos p = h.absolutePos(new BlockPos(2, 2, 2)), far = p.offset(3000, 0, 0);
        log.taken(far, 5);
        log.block(p, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        CompletableFuture<JsonElement> back = rollback(gm, log.lo, new BlockPos(far.getX(), log.hi.getY(), log.hi.getZ()), 0);
        List<CompletableFuture<JsonElement>> undone = new ArrayList<>();
        h.startSequence().thenWaitUntil(() -> {
            JsonObject o = done(back);
            check(level.getBlockState(p).is(Blocks.OAK_PLANKS), "the blocks first");
            check(gm.jobs().cancel(o.get("id").getAsLong()), "the containers wait: " + gm.jobs().get(o.get("id").getAsLong()).describe());
        }).thenWaitUntil(() -> {
            long id = done(back).get("change").getAsLong();
            JsonObject e = gm.journal().describe(id);
            check(e.getAsJsonObject("history").get("half_done").getAsString().contains("undo change " + id), "listed: " + e);
            check(log.standing() == 0, "its rows are still marked");
            check(!e.has("open"), "it ended");
            undone.add(undoChange(gm, id));
        }).thenWaitUntil(() -> done(undone)).thenExecute(() -> {
            check(level.getBlockState(p).isAir(), "what it wrote is taken back");
            check(log.standing() == 2, "the rows stand again: " + undone.getFirst().join());
        }).thenSucceed();
    }

    /** Rule 9: A, then B over the same place, undo B, and a new rollback: 7 stolen diamonds stay 7. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void overlappingRollbacksNeverDoubleItems(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos chest = h.absolutePos(new BlockPos(2, 2, 2)), other = h.absolutePos(new BlockPos(6, 2, 2));
        level.setBlock(chest, Blocks.CHEST.defaultBlockState(), Block.UPDATE_CLIENTS);
        log.taken(chest, 7);
        log.block(other, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, chest, chest, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> f.add(rollback(gm, log.lo, log.hi, 50)))
                .thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> f.add(undoChange(gm, done(f.getLast()).get("change").getAsLong())))
                .thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
                    check(level.getBlockState(other).isAir() && diamonds(level, chest) == 7, "B is undone, A stands");
                    f.add(rollback(gm, log.lo, log.hi, 50));
                }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
                    check(level.getBlockState(other).is(Blocks.OAK_PLANKS), "B's row could be taken again: " + f.getLast().join());
                    check(diamonds(level, chest) == 7, "and A's was not: " + diamonds(level, chest));
                }).thenSucceed();
    }

    /** Rule 10: a container in a chunk nobody has loaded gets its own lease, and is touched only once the chunk is there. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aFarContainerWaitsForItsChunk(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos near = h.absolutePos(new BlockPos(2, 2, 2)), far = near.offset(0, 0, 3000);
        level.setBlock(near, Blocks.CHEST.defaultBlockState(), Block.UPDATE_CLIENTS);
        log.taken(near, 2);
        Logged row = log.taken(far, 5);
        check(level.getChunkSource().getChunkNow(far.getX() >> 4, far.getZ() >> 4) == null, "the far chunk is not loaded");
        CompletableFuture<JsonElement> back = rollback(gm, log.lo, new BlockPos(log.hi.getX(), log.hi.getY(), far.getZ()), 50);
        h.startSequence().thenWaitUntil(() -> done(back)).thenExecute(() -> {
            JsonObject items = done(back).getAsJsonObject("container_items");
            check(row.loaded && !items.has("chunk_not_loaded"), "never asked for in an unloaded chunk: " + items);
            check(items.has("container_gone") && items.get("moved").getAsInt() == 2 && diamonds(level, near) == 2, "no chest there, the near one filled: " + items);
        }).thenSucceed();
    }

    /**
     * docs/features/building.md "Undo": a change is undone after a restart too. What a container was left with is known by a
     * hash that must not depend on the run: vanilla's own hash of a stack does, and every filled chest then stayed.
     */
    @GameTest(template = "floor", batch = "gm_history_undo")
    public static void aContainersFingerprintIsTheSameAfterARestart(GameTestHelper h) {
        var registries = h.getLevel().registryAccess();
        net.minecraft.world.SimpleContainer box = new net.minecraft.world.SimpleContainer(2);
        check(Fingerprints.contents(registries, box) == 0, "empty");
        box.setItem(0, new ItemStack(Items.DIAMOND, 5));
        // Over two slots, the second empty.
        int diamond = 31 * 31 * "minecraft:diamond".hashCode() + 5;
        check(Fingerprints.contents(registries, box) == 31 * (31 + diamond), "from the id and the count alone: " + Fingerprints.contents(registries, box));
        ItemStack named = new ItemStack(Items.DIAMOND, 5);
        named.set(net.minecraft.core.component.DataComponents.REPAIR_COST, 7);
        box.setItem(0, named);
        int seven = Fingerprints.contents(registries, box);
        named.set(net.minecraft.core.component.DataComponents.REPAIR_COST, 8);
        check(seven != 31 * (31 + diamond) && seven != Fingerprints.contents(registries, box), "and the components");
        // {repair_cost: 7} as saved: a map's hash of its one entry.
        check(seven == 31 * (31 + 31 * (31 * "minecraft:diamond".hashCode() + ("minecraft:repair_cost".hashCode() ^ 7)) + 5), "from their saved form: " + seven);
        h.succeed();
    }

    /** docs/features/building.md: more rows than build_max_blocks, or none, are refused with nothing marked. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void tooManyRowsMarkNothing(GameTestHelper h) {
        GmServer gm = gm(h);
        Log log = log(h);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, log.hi, 0));
        h.startSequence().thenWaitUntil(() -> refused(f.getLast())).thenExecute(() -> {
            check(refused(f.getLast()).status() == 404, "nothing logged: " + refused(f.getLast()).getMessage());
            log.extra = 100_000_000;
            f.add(rollback(gm, log.lo, log.hi, 0));
        }).thenWaitUntil(() -> refused(f.getLast())).thenExecute(() -> {
            RpcException many = refused(f.getLast());
            check(many.status() == 409 && many.getMessage().contains("100000000"), "how many: " + many.getMessage());
            check(log.takes == 0, "nothing marked");
        }).thenSucceed();
    }

    /** Below the owner no fire, fluid, explosive or block never built for others comes back, but what stood before the fire does. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void fireStaysOutAndTheHouseUnderItComesBack(GameTestHelper h) {
        BlockPos a = BlockPos.ZERO, b = a.above(), c = b.above(), d = c.above(), e = d.above();
        BlockState planks = Blocks.OAK_PLANKS.defaultBlockState(), fire = Blocks.FIRE.defaultBlockState(), air = Blocks.AIR.defaultBlockState();
        BlockState slab = Blocks.OAK_SLAB.defaultBlockState(), wet = slab.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true);
        WorldHistory.Taken rows = new WorldHistory.Taken(List.of(new WorldHistory.BlockStep(1, a, planks, fire, null),
                new WorldHistory.BlockStep(2, b, Blocks.TNT.defaultBlockState(), air, null), new WorldHistory.BlockStep(3, a, fire, air, null),
                new WorldHistory.BlockStep(4, c, null, air, null), new WorldHistory.BlockStep(5, d, wet, air, null),
                new WorldHistory.BlockStep(6, e, Blocks.COMMAND_BLOCK.defaultBlockState(), air, new CompoundTag())), List.of(), 0, 0);
        HistoryPlan below = HistoryPlan.of(rows, true), owner = HistoryPlan.of(rows, false);
        check(below.blocks().equals(List.of(new WorldHistory.BlockStep(3, a, planks, air, null), new WorldHistory.BlockStep(5, d, slab, air, null))),
                "planks past the fire, the slab without its water: " + below);
        check(below.leftOut() == 2 && below.gone() == 1, "the TNT, the command block and the unknown block are counted: " + below);
        check(owner.blocks().size() == 4 && owner.leftOut() == 0 && owner.gone() == 1 && owner.blocks().get(2).before() == wet, "the owner's: " + owner);
        // Somebody outside these rows built at a in between: only what came after is taken back.
        HistoryPlan gap = HistoryPlan.of(new WorldHistory.Taken(List.of(new WorldHistory.BlockStep(1, a, planks, air, null),
                new WorldHistory.BlockStep(2, a, slab, air, null)), List.of(), 0, 0), false);
        check(gap.between() == 1 && gap.blocks().equals(List.of(new WorldHistory.BlockStep(2, a, slab, air, null))), "past a gap: " + gap);
        h.succeed();
    }

    private static CompoundTag chestWith(ServerLevel level, BlockPos p, int diamonds) {
        level.setBlock(p, Blocks.CHEST.defaultBlockState(), Block.UPDATE_CLIENTS);
        Container c = (Container) level.getBlockEntity(p);
        c.setItem(0, new ItemStack(Items.DIAMOND, diamonds));
        CompoundTag tag = level.getBlockEntity(p).saveWithFullMetadata(level.registryAccess());
        c.clearContent();
        level.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
        return tag;
    }

    /** docs/features/building.md: a place goes back to what stood there before, so a griefer's own chest, placed, filled and broken in that time, never comes back full. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aChestPlacedAndBrokenInBetweenStaysAway(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos theirs = h.absolutePos(new BlockPos(2, 2, 2)), owners = h.absolutePos(new BlockPos(6, 2, 2)), filled = h.absolutePos(new BlockPos(10, 2, 2));
        BlockState air = Blocks.AIR.defaultBlockState(), chest = Blocks.CHEST.defaultBlockState();
        CompoundTag nine = chestWith(level, theirs, 9), three = chestWith(level, owners, 3);
        log.block(theirs, air, chest, null);
        log.taken(theirs, -9);
        log.block(theirs, chest, air, nine);
        log.taken(owners, 4);
        log.block(owners, chest, air, three);
        log.block(owners, air, chest, null);
        log.taken(owners, -9);
        log.block(owners, chest, air, nine);
        // Replaced and refilled, and still there: what a griefer keeps in it is left alone.
        log.block(filled, air, chest, null);
        log.taken(filled, -5);
        level.setBlock(filled, chest, Block.UPDATE_CLIENTS);
        ((Container) level.getBlockEntity(filled)).setItem(0, new ItemStack(Items.DIAMOND, 5));
        CompletableFuture<JsonElement> back = rollback(gm, log.lo, log.hi, 50);
        List<CompletableFuture<JsonElement>> undone = new ArrayList<>();
        h.startSequence().thenWaitUntil(() -> done(back)).thenExecute(() -> {
            check(level.getBlockState(theirs).isAir(), "nothing stood there before: " + back.join());
            check(diamonds(level, owners) == 7, "the owner's chest with what was theirs, 3 left and 4 stolen: " + diamonds(level, owners) + " " + back.join());
            check(diamonds(level, filled) == 5 && done(back).getAsJsonObject("blocks").get("changed_since").getAsInt() == 1, "the full one stays: " + back.join());
            check(done(back).getAsJsonObject("container_items").get("of_a_container_since_gone").getAsInt() == 3, "counted: " + back.join());
            undone.add(undoChange(gm, done(back).get("change").getAsLong()));
        }).thenWaitUntil(() -> done(undone)).thenExecute(() -> {
            check(level.getBlockState(owners).isAir() && diamonds(level, filled) == 5, "the undo: " + undone.getFirst().join());
            check(log.standing() == log.rows.size(), "every row stands again: " + log.standing());
        }).thenSucceed();
    }

    /**
     * What a rollback put into a chest and someone took out since, or carried off with the chest, is with them: the undo
     * keeps those rows rolled back, or the next rollback would put the same items in a second time.
     */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void anEmptiedOrBrokenChestIsNotFilledTwice(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockState air = Blocks.AIR.defaultBlockState(), chest = Blocks.CHEST.defaultBlockState();
        // Put back full by the rollback: emptied, broken. Only filled by it: emptied, broken.
        BlockPos[] at = {h.absolutePos(new BlockPos(2, 2, 2)), h.absolutePos(new BlockPos(5, 2, 2)), h.absolutePos(new BlockPos(8, 2, 2)), h.absolutePos(new BlockPos(11, 2, 2))};
        for (int i = 0; i < 2; i++) log.block(at[i], chest, air, chestWith(level, at[i], 5));
        for (int i = 2; i < 4; i++) {
            level.setBlock(at[i], chest, Block.UPDATE_CLIENTS);
            log.taken(at[i], 5);
        }
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, log.hi, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(diamonds(level, at) == 20, "all four full: " + f.getLast().join());
            for (BlockPos p : at) ((Container) level.getBlockEntity(p)).clearContent();
            level.setBlock(at[1], air, Block.UPDATE_CLIENTS);
            level.setBlock(at[3], air, Block.UPDATE_CLIENTS);
            f.add(undoChange(gm, done(f.getLast()).get("change").getAsLong()));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(log.standing() == 0, "their rows stay rolled back: " + log.standing() + " " + f.getLast().join());
            level.setBlock(at[3], chest, Block.UPDATE_CLIENTS);
            f.add(rollback(gm, log.lo, log.hi, 0));
        }).thenWaitUntil(() -> refused(f.getLast())).thenExecute(() -> {
            RpcException none = refused(f.getLast());
            check(none.status() == 404 && diamonds(level, at) == 0, "nothing twice: " + none.getMessage());
        }).thenSucceed();
    }

    /** The undo loads the place itself: what it cannot reach would otherwise stay filled while its rows stand again. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void theUndoReachesAChestNobodyIsNear(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos far = h.absolutePos(new BlockPos(2, 2, 2)).offset(-3000, 0, 0), lo = new BlockPos(far.getX(), log.lo.getY(), log.lo.getZ());
        level.getChunk(far);
        level.setBlock(far, Blocks.CHEST.defaultBlockState(), Block.UPDATE_CLIENTS);
        Logged row = log.taken(far, 5);
        // The stand-in knows a test by the corner its box begins at.
        LOGS.remove(log);
        Log mine = new Log(lo);
        mine.rows.add(row);
        LOGS.add(mine);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, lo, log.hi, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> check(row.marked, "rolled back: " + f.getLast().join()))
                .thenWaitUntil(() -> check(level.getChunkSource().getChunkNow(far.getX() >> 4, far.getZ() >> 4) == null, "the chunk is let go"))
                .thenExecute(() -> f.add(undoChange(gm, done(f.getLast()).get("change").getAsLong())))
                .thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
                    level.getChunk(far);
                    check(diamonds(level, far) == 0 && !row.marked, "emptied, and its row stands again: " + diamonds(level, far) + " " + f.getLast().join());
                }).thenSucceed();
    }

    /** Rows the server's own rollback command turned are not ours: undoing ours would make them stand again. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void rowsRolledBackByTheLoggersOwnCommandAreNotTouched(GameTestHelper h) {
        GmServer gm = gm(h);
        LOGS.remove(log(h));
        // Above every other test's box: some reach far over their neighbours, and a rollback of ours there would explain these rows.
        BlockPos lo = h.absolutePos(new BlockPos(0, 40, 0)), a = lo.offset(2, 0, 2), b = lo.offset(6, 0, 2), hi = lo.offset(8, 0, 8);
        Log log = new Log(lo), alone = new Log(b);
        LOGS.add(log);
        LOGS.add(alone);
        log.block(a, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null).marked = true;
        alone.block(b, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, lo, hi, 0));
        h.startSequence().thenWaitUntil(() -> refused(f.getLast())).thenExecute(() -> {
            RpcException e = refused(f.getLast());
            check(e.status() == 409 && e.getMessage().contains("take a smaller box") && log.takes == 0, "why, and what to do: " + e.getMessage());
            f.add(rollback(gm, b, b, 50));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> check(h.getLevel().getBlockState(b).is(Blocks.OAK_PLANKS), "the box without them")).thenSucceed();
    }

    /** A rollback the journal holds only in part cannot be taken back whole, so its rows stay rolled back. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aPartlyRecordedRollbackKeepsItsRowsMarked(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos p = h.absolutePos(new BlockPos(2, 2, 2));
        log.block(p, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        Journal.Change change = gm.journal().begin("internal", "undo", null);
        change.unrecorded();
        WorldHistory.Query q = new WorldHistory.Query(Dims.id(level), log.lo, log.hi, Instant.now().minusSeconds(600), Instant.now(), null, null);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(Journal.with(change, () -> new HistoryUndo(gm).rollback(Caller.INTERNAL, new JsonObject(), q, 50)));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            change.release();
            f.add(undoChange(gm, change.id));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(level.getBlockState(p).isAir() && log.standing() == 0, "put back, the rows still marked: " + f.getLast().join());
            check(done(f.getLast()).get("log").getAsString().contains("still count as rolled back"), "said: " + f.getLast().join());
        }).thenSucceed();
    }

    /** The log could not be written at the undo's end: the next undo gives the rows back, and blames nobody for the chests it emptied itself. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void anUndoTheLogMissedIsEndedByTheNext(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos full = h.absolutePos(new BlockPos(2, 2, 2)), filled = h.absolutePos(new BlockPos(6, 2, 2));
        BlockState air = Blocks.AIR.defaultBlockState(), chest = Blocks.CHEST.defaultBlockState();
        log.block(full, chest, air, chestWith(level, full, 5));
        level.setBlock(filled, chest, Block.UPDATE_CLIENTS);
        log.taken(filled, 4);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        long[] id = {0};
        f.add(rollback(gm, log.lo, log.hi, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            id[0] = done(f.getLast()).get("change").getAsLong();
            log.failOnce = true;
            f.add(undoChange(gm, id[0]));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(done(f.getLast()).get("log").getAsString().contains("undo it again"), "said: " + f.getLast().join());
            check(log.standing() == 0 && level.getBlockState(full).isAir() && diamonds(level, filled) == 0, "the world is back, the rows are not");
            JsonObject e = gm.journal().describe(id[0]);
            check(!e.has("undone_by") && e.getAsJsonObject("history").has("half_done"), "listed as half done: " + e);
            f.add(undoChange(gm, id[0]));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(log.standing() == 2, "both rows stand again: " + f.getLast().join());
            JsonObject e = gm.journal().describe(id[0]);
            check(e.has("undone_by") && !e.getAsJsonObject("history").has("half_done"), "and it is undone: " + e);
        }).thenSucceed();
    }

    /** docs/features/building.md: the admin who asked for a rollback can undo it, by its number and as their latest change. */
    @GameTest(template = "floor", batch = "gm_history_undo_admin", timeoutTicks = LONG)
    public static void anAdminUndoesTheirRollback(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos p = h.absolutePos(new BlockPos(2, 2, 2));
        log.block(p, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        var admin = GmGameTests.player(h, "undo-admin", java.util.UUID.randomUUID());
        var before = gm.policies().current();
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"public\"\nidentity = \"proxy\""));
        check(gm.roles().set(admin.getUUID(), "undo-admin", ua.zentix.almighty.policy.Role.ADMIN, null, ua.zentix.almighty.policy.Role.OWNER, "test") == null, "an admin");
        String as = ",\"wait\":50,\"for\":\"" + GmHistoryGameTests.ticket(h, gm, admin) + "\"}";
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(asGm(gm, "{\"history\":" + box(log.lo, log.hi) + as));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            long id = done(f.getLast()).get("change").getAsLong();
            JsonObject latest = gm.journal().latestFor(admin.getUUID());
            check(latest != null && latest.get("id").getAsLong() == id, "their latest change: " + latest);
            f.add(asGm(gm, "{\"change\":" + id + as));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(level.getBlockState(p).isAir() && log.standing() == 1, "undone: " + f.getLast().join());
            gm.roles().set(admin.getUUID(), "undo-admin", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            level.getServer().getPlayerList().remove(admin);
        }).thenSucceed();
    }

    private static CompletableFuture<JsonElement> asGm(GmServer gm, String params) {
        try {
            return gm.dispatch().invoke(GmHistoryGameTests.GM, "undo", params(params));
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** An empty chest somebody put where a full one was broken is what was built since: counted so, and not half filled. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void anEmptyChestInPlaceOfAFullOneIsSaid(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos p = h.absolutePos(new BlockPos(2, 2, 2));
        log.taken(p, 4);
        log.block(p, Blocks.CHEST.defaultBlockState(), Blocks.AIR.defaultBlockState(), chestWith(level, p, 5));
        level.setBlock(p, Blocks.CHEST.defaultBlockState(), Block.UPDATE_CLIENTS);
        CompletableFuture<JsonElement> back = rollback(gm, log.lo, log.hi, 50);
        h.startSequence().thenWaitUntil(() -> done(back)).thenExecute(() -> {
            JsonObject blocks = done(back).getAsJsonObject("blocks");
            check(blocks.has("changed_since") && !blocks.has("already_so"), "not taken for the old one: " + back.join());
            check(diamonds(level, p) == 0, "left as it is: " + diamonds(level, p));
        }).thenSucceed();
    }

    /** A block the rollback brought back and someone mined is with them: no second one after the undo and a new rollback. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aMinedBlockIsNotPutBackTwice(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos p = h.absolutePos(new BlockPos(2, 2, 2));
        Logged row = log.block(p, Blocks.DIAMOND_BLOCK.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        // The rollback removes this one and the miner leaves it: its row comes back.
        BlockPos other = h.absolutePos(new BlockPos(6, 2, 2));
        level.setBlock(other, Blocks.DIRT.defaultBlockState(), Block.UPDATE_CLIENTS);
        Logged dirt = log.block(other, Blocks.AIR.defaultBlockState(), Blocks.DIRT.defaultBlockState(), null);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, log.hi, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(level.getBlockState(p).is(Blocks.DIAMOND_BLOCK), "back: " + f.getLast().join());
            level.setBlock(p, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            f.add(undoChange(gm, done(f.getLast()).get("change").getAsLong()));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> check(row.marked && !dirt.marked, "its row alone stays: " + f.getLast().join())).thenSucceed();
    }

    /** Undoing the undo rolls back again, except where someone used the chest meanwhile: that row stands, since nothing was put back. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void theUndoOfTheUndoMarksOnlyWhatItPutBack(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos used = h.absolutePos(new BlockPos(2, 2, 2)), free = h.absolutePos(new BlockPos(6, 2, 2));
        for (BlockPos p : List.of(used, free)) level.setBlock(p, Blocks.CHEST.defaultBlockState(), Block.UPDATE_CLIENTS);
        Logged one = log.taken(used, 5), two = log.taken(free, 4);
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, log.hi, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            long id = done(f.getLast()).get("change").getAsLong();
            f.add(undoChange(gm, id).thenApply(o -> gm.journal().describe(id)));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            ((Container) level.getBlockEntity(used)).setItem(5, new ItemStack(Items.DIRT));
            f.add(undoChange(gm, done(f.getLast()).get("undone_by").getAsLong()));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(diamonds(level, used) == 0 && diamonds(level, free) == 4, "the used chest is left: " + f.getLast().join());
            check(!one.marked && two.marked, "and its row stands: " + f.getLast().join());
            check(done(f.getLast()).get("log").getAsString().contains("rolled back in the server's log again, but not those at 1 place"), "said: " + f.getLast().join());
        }).thenSucceed();
    }

    /**
     * The row an undo of an undo left standing, because its chest was used meanwhile, is any later rollback's: undoing
     * another one near by neither takes it from the rollback that has put its items back since, nor marks it for nobody.
     */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aRowLeftStandingStaysSo(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos used = h.absolutePos(new BlockPos(2, 2, 2)), free = h.absolutePos(new BlockPos(6, 2, 2)), third = h.absolutePos(new BlockPos(10, 2, 2));
        for (BlockPos p : List.of(used, free, third)) level.setBlock(p, Blocks.CHEST.defaultBlockState(), Block.UPDATE_CLIENTS);
        Logged one = log.taken(used, 5), two = log.taken(free, 4);
        long[] later = new long[2];
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, log.hi, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            long id = done(f.getLast()).get("change").getAsLong();
            f.add(undoChange(gm, id).thenApply(o -> gm.journal().describe(id)));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            ((Container) level.getBlockEntity(used)).setItem(5, new ItemStack(Items.DIRT));
            f.add(undoChange(gm, done(f.getLast()).get("undone_by").getAsLong()));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(!one.marked && two.marked, "the used chest's row stands: " + f.getLast().join());
            f.add(rollback(gm, used, used, 50));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            later[0] = done(f.getLast()).get("change").getAsLong();
            check(one.marked && diamonds(level, used) == 5, "the next rollback puts its items back: " + f.getLast().join());
            log.taken(third, 3);
            f.add(rollback(gm, third, third, 50));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            later[1] = done(f.getLast()).get("change").getAsLong();
            f.add(undoChange(gm, later[1]));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(one.marked && diamonds(level, used) == 5, "still that rollback's, with one beside it undone: " + f.getLast().join());
            f.add(undoChange(gm, later[0]));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() ->
                check(!one.marked && two.marked && diamonds(level, used) == 0 && diamonds(level, free) == 4, "stands again once that is undone: " + f.getLast().join())
        ).thenSucceed();
    }

    /** The logger failed while the undo of the undo marked its rows: the next try gives back those where it now puts nothing back. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aRowMarkedByAFailedTryStandsWhereTheNextLeavesThePlace(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos built = h.absolutePos(new BlockPos(2, 2, 2)), free = h.absolutePos(new BlockPos(6, 2, 2));
        Logged one = log.block(built, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        Logged two = log.block(free, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        long[] undo = {0};
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, log.hi, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            long id = done(f.getLast()).get("change").getAsLong();
            f.add(undoChange(gm, id).thenApply(o -> gm.journal().describe(id)));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            undo[0] = done(f.getLast()).get("undone_by").getAsLong();
            log.failTake = true;
            f.add(undoChange(gm, undo[0]));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(one.marked && done(f.getLast()).get("log").getAsString().contains("undo it again"), "marked, and said to have failed: " + f.getLast().join());
            level.setBlock(built, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
            f.add(undoChange(gm, undo[0]));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(done(f.getLast()).get("log").getAsString().contains("but not those at 1 place"), "said: " + f.getLast().join());
            check(!one.marked && two.marked, "the row of the place it left stands: " + f.getLast().join());
        }).thenSucceed();
    }

    /**
     * Two more rollbacks reach over a row an undo of an undo left standing, neither holding it (another player's, so a log
     * of their own here), and one of them is undone: the row is not marked, not even for a moment, or nobody could put its
     * items back any more.
     */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aRowLeftStandingIsNotMarkedByAnUndoOverIt(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos used = h.absolutePos(new BlockPos(2, 2, 2)), free = h.absolutePos(new BlockPos(6, 2, 2));
        for (BlockPos p : List.of(used, free)) level.setBlock(p, Blocks.CHEST.defaultBlockState(), Block.UPDATE_CLIENTS);
        Logged one = log.taken(used, 5), two = log.taken(free, 4);
        // The stand-in knows a log by the corner its box begins at.
        Log stays = new Log(log.lo.west(1)), undone = new Log(log.lo.west(2));
        LOGS.add(stays);
        LOGS.add(undone);
        stays.block(h.absolutePos(new BlockPos(10, 2, 2)), Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        Logged back = undone.block(h.absolutePos(new BlockPos(12, 2, 2)), Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        int[] marks = {0};
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(rollback(gm, log.lo, log.hi, 50));
        h.startSequence().thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            long id = done(f.getLast()).get("change").getAsLong();
            f.add(undoChange(gm, id).thenApply(o -> gm.journal().describe(id)));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            ((Container) level.getBlockEntity(used)).setItem(5, new ItemStack(Items.DIRT));
            f.add(undoChange(gm, done(f.getLast()).get("undone_by").getAsLong()));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(!one.marked && two.marked, "the used chest's row stands: " + f.getLast().join());
            marks[0] = one.marks;
            f.add(rollback(gm, stays.lo, log.hi, 50));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> f.add(rollback(gm, undone.lo, log.hi, 50)))
        .thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(back.marked, "rolled back: " + f.getLast().join());
            f.add(undoChange(gm, done(f.getLast()).get("change").getAsLong()));
        }).thenWaitUntil(() -> done(f.getLast())).thenExecute(() -> {
            check(!back.marked && two.marked, "undone, and the row beside is still rolled back: " + f.getLast().join());
            check(!one.marked && one.marks == marks[0], "the row left standing was marked " + (one.marks - marks[0]) + " times, now " + one.marked);
        }).thenSucceed();
    }

    /** A script's calls share one change, whose undo could not tell its own container edits from the rollback's. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void noRollbackInsideAScript(GameTestHelper h) {
        GmServer gm = gm(h);
        Log log = log(h);
        log.block(h.absolutePos(new BlockPos(2, 2, 2)), Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        Journal.Change script = gm.journal().begin("internal", "script", null);
        script.joinsCalls = true;
        CompletableFuture<JsonElement> f = Journal.with(script, () -> rollback(gm, log.lo, log.hi, 0));
        script.release();
        check(refused(f).status() == 409 && refused(f).getMessage().contains("not part of a script") && log.takes == 0, "refused: " + refused(f).getMessage());
        h.succeed();
    }

    /** The logger's marks are written one rollback after another: a second one waits its turn instead of being refused. */
    @GameTest(template = "floor", batch = "gm_history_undo", timeoutTicks = LONG)
    public static void aSecondRollbackWaitsItsTurn(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        Log log = log(h);
        BlockPos a = h.absolutePos(new BlockPos(2, 2, 2)), b = h.absolutePos(new BlockPos(6, 2, 2));
        LOGS.remove(log);
        Log one = new Log(a), two = new Log(b);
        LOGS.add(one);
        LOGS.add(two);
        for (Log l : List.of(one, two)) l.block(l.lo, Blocks.OAK_PLANKS.defaultBlockState(), Blocks.AIR.defaultBlockState(), null);
        one.gate = new CompletableFuture<>();
        HistoryUndo turns = new HistoryUndo(gm);
        List<Journal.Change> changes = new ArrayList<>();
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        java.util.function.Consumer<BlockPos> ask = p -> {
            Journal.Change change = gm.journal().begin("internal", "undo", null);
            changes.add(change);
            WorldHistory.Query q = new WorldHistory.Query(Dims.id(level), p, p, Instant.now().minusSeconds(600), Instant.now(), null, null);
            try {
                f.add(Journal.with(change, () -> turns.rollback(Caller.INTERNAL, new JsonObject(), q, 50)));
            } catch (RpcException e) {
                f.add(CompletableFuture.failedFuture(e));
            }
        };
        ask.accept(a);
        h.startSequence().thenWaitUntil(() -> check(one.takes == 1, "the first is marking")).thenExecute(() -> ask.accept(b)).thenIdle(5).thenExecute(() -> {
            check(!f.getLast().isDone() && two.takes == 0, "the second waits: " + f.getLast());
            one.gate.complete(null);
        }).thenWaitUntil(() -> f.forEach(GmHistoryUndoGameTests::done)).thenExecute(() -> {
            changes.forEach(Journal.Change::release);
            check(level.getBlockState(a).is(Blocks.OAK_PLANKS) && level.getBlockState(b).is(Blocks.OAK_PLANKS), "both are back");
        }).thenSucceed();
    }
}
