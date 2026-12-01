package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.Wolf;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.audit.SpikeUndo;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.rules.Rules;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/** SPIKE (vision plan Q5): what undo cannot restore today, journaled in memory, with costs. Logs lines "SPIKE Q5". */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmSpikeUndoGameTests {
    private GmSpikeUndoGameTests() {}

    private static final Logger LOG = LogUtils.getLogger();
    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static CompletableFuture<JsonElement> invoke(GmServer gm, String method, JsonObject p) {
        try {
            return gm.dispatch().invoke(GM, method, p);
        } catch (Exception e) {
            throw new GameTestAssertException(method + ": " + e);
        }
    }

    private static CompletableFuture<JsonElement> commands(GmServer gm, String... commands) {
        JsonArray a = new JsonArray();
        for (String c : commands) a.add(c);
        JsonObject p = new JsonObject();
        p.add("commands", a);
        return invoke(gm, "command", p);
    }

    private static long newest(GmServer gm) {
        return gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
    }

    private static String rule(MinecraftServer s, String id) {
        GameRules rules = s.overworld().getGameRules();
        String[] out = new String[1];
        GameRules.visitGameRuleTypes(new GameRules.GameRuleTypeVisitor() {
            @Override
            public <T extends GameRules.Value<T>> void visit(GameRules.Key<T> key, GameRules.Type<T> type) {
                if (key.getId().equals(id)) out[0] = rules.getRule(key).serialize();
            }
        });
        return out[0];
    }

    /** (a) Globals: time, weather, game rules, difficulty, world border, a scoreboard objective; one undo puts them back. */
    @GameTest(template = "floor", batch = "spike_q5a", timeoutTicks = 400)
    public static void q5aGlobalsRevert(GameTestHelper h) {
        GmServer gm = gm(h);
        MinecraftServer s = h.getLevel().getServer();
        SpikeUndo.GLOBALS = true;
        var level = s.overworld();
        var data = (net.minecraft.world.level.storage.ServerLevelData) level.getLevelData();
        boolean rain = data.isRaining(), thunder = data.isThundering();
        String cycle = rule(s, "doDaylightCycle"), tick = rule(s, "randomTickSpeed"), mob = rule(s, "mobGriefing");
        Difficulty diff = s.getWorldData().getDifficulty();
        double border = level.getWorldBorder().getSize();
        long day = level.getDayTime();
        Difficulty other = diff == Difficulty.HARD ? Difficulty.EASY : Difficulty.HARD;
        int newTick = Integer.parseInt(tick) + 7;
        long[] id = new long[1];
        AtomicReference<CompletableFuture<JsonElement>> call = new AtomicReference<>(), undo = new AtomicReference<>();
        call.set(commands(gm, "time set " + ((day + 12000) % 24000), "weather thunder", "gamerule doDaylightCycle " + !Boolean.parseBoolean(cycle),
                "gamerule randomTickSpeed " + newTick, "gamerule mobGriefing " + !Boolean.parseBoolean(mob),
                "difficulty " + other.getKey(), "worldborder set 12345", "scoreboard objectives add spikeq5 dummy"));
        h.startSequence()
                .thenWaitUntil(() -> check(call.get() != null && call.get().isDone(), "command not done"))
                .thenExecute(() -> {
                    JsonArray r = call.get().join().getAsJsonArray();
                    LOG.info("SPIKE Q5a command result: {}", r);
                    for (var e : r) check(e.getAsJsonObject().get("ok").getAsBoolean(), "ran: " + r);
                    check(((net.minecraft.world.level.storage.ServerLevelData) level.getLevelData()).isThundering() && s.getWorldData().getDifficulty() == other && level.getWorldBorder().getSize() == 12345
                            && rule(s, "randomTickSpeed").equals(String.valueOf(newTick)), "changed");
                    id[0] = newest(gm);
                    LOG.info("SPIKE Q5a change {}: {}", id[0], gm.journal().describe(id[0]));
                    undo.set(invoke(gm, "undo", params("{\"change\":%d,\"wait\":0}", id[0])));
                })
                .thenWaitUntil(() -> check(undo.get() != null && undo.get().isDone(), "undo not done"))
                .thenExecute(() -> {
                    JsonObject r = undo.get().join().getAsJsonObject();
                    LOG.info("SPIKE Q5a undo: {}", r);
                    List<String> wrong = new java.util.ArrayList<>();
                    if (data.isRaining() != rain || data.isThundering() != thunder) wrong.add("weather");
                    if (!rule(s, "doDaylightCycle").equals(cycle)) wrong.add("doDaylightCycle");
                    if (!rule(s, "randomTickSpeed").equals(tick)) wrong.add("randomTickSpeed");
                    if (!rule(s, "mobGriefing").equals(mob)) wrong.add("mobGriefing");
                    if (s.getWorldData().getDifficulty() != diff) wrong.add("difficulty");
                    if (level.getWorldBorder().getSize() != border) wrong.add("border " + level.getWorldBorder().getSize());
                    if (s.getScoreboard().getObjective("spikeq5") != null) wrong.add("objective");
                    long drift = Math.floorMod(level.getDayTime() - day, 24000);
                    LOG.info("SPIKE Q5a: day time after undo is {} ticks from before (the ticks that elapsed run on)", drift);
                    if (drift > 200) wrong.add("time " + drift);
                    LOG.info("SPIKE Q5a captures {} avg {} ns", SpikeUndo.captures, SpikeUndo.captures == 0 ? 0 : SpikeUndo.captureNanos / SpikeUndo.captures);
                    SpikeUndo.GLOBALS = false;
                    check(wrong.isEmpty(), "not restored: " + wrong + " " + r);
                })
                .thenSucceed();
    }

    /** Capture cost alone: every global, measured over many captures (warm). */
    @GameTest(template = "floor", batch = "spike_q5a_cost", timeoutTicks = 100)
    public static void q5aCaptureCost(GameTestHelper h) {
        MinecraftServer s = h.getLevel().getServer();
        for (int i = 0; i < 2000; i++) SpikeUndo.capture(s);
        long t0 = System.nanoTime();
        int n = 20000;
        for (int i = 0; i < n; i++) SpikeUndo.capture(s);
        LOG.info("SPIKE Q5a capture of all globals: {} ns each (warm, {} runs)", (System.nanoTime() - t0) / n, n);
        h.succeed();
    }

    /** (b) A script rule firing every tick and writing a block: cost per fire with and without its journal change. */
    @GameTest(template = "floor", batch = "spike_q5b_rule", timeoutTicks = 700)
    public static void q5bRuleFireCost(GameTestHelper h) {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        // Micro: one block write, bare and inside a change; Journal.with alone.
        var level = h.getLevel();
        Journal.Change c = gm.journal().begin("gm", "spike micro", null);
        int n = 20000;
        for (int i = 0; i < 2000; i++) level.setBlock(at, i % 2 == 0 ? Blocks.STONE.defaultBlockState() : Blocks.DIRT.defaultBlockState(), 3);
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) level.setBlock(at, i % 2 == 0 ? Blocks.STONE.defaultBlockState() : Blocks.DIRT.defaultBlockState(), 3);
        long bare = (System.nanoTime() - t0) / n;
        Journal.with(c, () -> {
            for (int i = 0; i < 2000; i++) level.setBlock(at, i % 2 == 0 ? Blocks.STONE.defaultBlockState() : Blocks.DIRT.defaultBlockState(), 3);
            return null;
        });
        long t1 = System.nanoTime();
        Journal.with(c, () -> {
            for (int i = 0; i < n; i++) level.setBlock(at, i % 2 == 0 ? Blocks.STONE.defaultBlockState() : Blocks.DIRT.defaultBlockState(), 3);
            return null;
        });
        long recorded = (System.nanoTime() - t1) / n;
        long t2 = System.nanoTime();
        for (int i = 0; i < 1_000_000; i++) Journal.with(c, () -> null);
        long with = (System.nanoTime() - t2) / 1_000_000;
        c.release();
        LOG.info("SPIKE Q5b micro: setBlock bare {} ns, recorded {} ns, Journal.with alone {} ns", bare, recorded, with);
        String script = String.format(Locale.ROOT,
                "def p = new BlockPos(%d, %d, %d); server.overworld().setBlock(p, (state.spikeN = (state.spikeN ?: 0) + 1) %% 2 == 0 ? Blocks.STONE.defaultBlockState() : Blocks.DIRT.defaultBlockState(), 3)",
                at.getX(), at.getY() + 1, at.getZ());
        JsonObject p = new JsonObject();
        p.addProperty("event", "tick");
        p.addProperty("name", "spike-q5b");
        p.addProperty("script", script);
        p.addProperty("budget_ms", 5);
        invoke(gm, "rule.add", p).join();
        long[] mark = new long[4];
        h.startSequence()
                .thenIdle(40)
                .thenExecute(() -> {
                    mark[0] = Rules.SPIKE_FIRES;
                    mark[1] = Rules.SPIKE_NANOS;
                })
                .thenIdle(200)
                .thenExecute(() -> {
                    long fires = Rules.SPIKE_FIRES - mark[0], ns = Rules.SPIKE_NANOS - mark[1];
                    LOG.info("SPIKE Q5b rule without journal: {} fires, {} ns per fire", fires, fires == 0 ? 0 : ns / fires);
                    Rules.SPIKE_JOURNAL = true;
                })
                .thenIdle(40)
                .thenExecute(() -> {
                    mark[2] = Rules.SPIKE_FIRES;
                    mark[3] = Rules.SPIKE_NANOS;
                })
                .thenIdle(200)
                .thenExecute(() -> {
                    long fires = Rules.SPIKE_FIRES - mark[2], ns = Rules.SPIKE_NANOS - mark[3];
                    LOG.info("SPIKE Q5b rule with journal: {} fires, {} ns per fire", fires, fires == 0 ? 0 : ns / fires);
                    Rules.SPIKE_JOURNAL = false;
                    JsonObject ch = null;
                    for (var e : gm.journal().list(20)) {
                        if (e.getAsJsonObject().get("method").getAsString().equals("rule spike-q5b")) ch = e.getAsJsonObject();
                    }
                    LOG.info("SPIKE Q5b rule change: {}", ch);
                    JsonObject rm = new JsonObject();
                    rm.addProperty("name", "spike-q5b");
                    invoke(gm, "rule.remove", rm).join();
                    check(ch != null, "the script rule's writes went into a change");
                })
                .thenSucceed();
    }

    /** (c) Container edits by command, undone; and the cost of the before-hook on container writes. */
    @GameTest(template = "floor", batch = "spike_q5c", timeoutTicks = 200)
    public static void q5cBlockEntityEdits(GameTestHelper h) {
        GmServer gm = gm(h);
        BlockPos c1 = new BlockPos(2, 2, 2), c2 = new BlockPos(4, 2, 2);
        h.setBlock(c1, Blocks.CHEST);
        h.setBlock(c2, Blocks.CHEST);
        ChestBlockEntity a = Gt.blockEntity(h, c1, ChestBlockEntity.class), b = Gt.blockEntity(h, c2, ChestBlockEntity.class);
        a.setItem(0, new ItemStack(Items.DIAMOND, 4));
        // Cost: setItem on one chest, 1M times, in four modes.
        int n = 1_000_000;
        ItemStack s1 = new ItemStack(Items.DIRT), s2 = new ItemStack(Items.STONE);
        for (int i = 0; i < n; i++) b.setItem(1, i % 2 == 0 ? s1 : s2);
        long off = time(() -> { for (int i = 0; i < n; i++) b.setItem(1, i % 2 == 0 ? s1 : s2); }) / n;
        SpikeUndo.BLOCK_ENTITIES = true;
        long noChange = time(() -> { for (int i = 0; i < n; i++) b.setItem(1, i % 2 == 0 ? s1 : s2); }) / n;
        Journal.Change c = gm.journal().begin("gm", "spike be", null);
        long inChange = time(() -> Journal.with(c, () -> { for (int i = 0; i < n; i++) b.setItem(1, i % 2 == 0 ? s1 : s2); return null; })) / n;
        LOG.info("SPIKE Q5c setItem: hook off {} ns, on without change {} ns, in a change (one position, snapshot once) {} ns", off, noChange, inChange);
        LOG.info("SPIKE Q5c snapshots {} avg {} ns each (a chest with 2 stacks)", SpikeUndo.beSnapshots,
                SpikeUndo.beSnapshots == 0 ? 0 : SpikeUndo.beSnapshotNanos / SpikeUndo.beSnapshots);
        for (int i = 0; i < 2000; i++) b.saveWithFullMetadata(h.getLevel().registryAccess());
        long snap = time(() -> { for (int i = 0; i < 10000; i++) b.saveWithFullMetadata(h.getLevel().registryAccess()); }) / 10000;
        LOG.info("SPIKE Q5c warm snapshot of a chest with 2 stacks: {} ns", snap);
        c.release();
        BlockPos at = h.absolutePos(c1);
        CompletableFuture<JsonElement> call = commands(gm,
                String.format(Locale.ROOT, "item replace block %d %d %d container.0 with minecraft:emerald 5", at.getX(), at.getY(), at.getZ()),
                String.format(Locale.ROOT, "data merge block %d %d %d {CustomName:'\"Spike\"'}", at.getX(), at.getY(), at.getZ()));
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>();
        long[] id = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> check(call.isDone(), "command"))
                .thenExecute(() -> {
                    JsonArray r = call.join().getAsJsonArray();
                    for (var e : r) check(e.getAsJsonObject().get("ok").getAsBoolean(), "ran: " + r);
                    check(a.getItem(0).is(Items.EMERALD), "replaced");
                    id[0] = newest(gm);
                    LOG.info("SPIKE Q5c change {} uncovered setChanged edits {}", gm.journal().describe(id[0]), SpikeUndo.UNCOVERED.get(id[0]));
                    undo.set(invoke(gm, "undo", params("{\"change\":%d,\"wait\":0}", id[0])));
                })
                .thenWaitUntil(() -> check(undo.get() != null && undo.get().isDone(), "undo"))
                .thenExecute(() -> {
                    JsonObject r = undo.get().join().getAsJsonObject();
                    LOG.info("SPIKE Q5c undo {}", r);
                    ChestBlockEntity now = Gt.blockEntity(h, c1, ChestBlockEntity.class);
                    SpikeUndo.BLOCK_ENTITIES = false;
                    check(now.getItem(0).is(Items.DIAMOND) && now.getItem(0).getCount() == 4 && !now.hasCustomName(),
                            "chest back: " + now.getItem(0) + " name " + now.getCustomName());
                })
                .thenSucceed();
    }

    private static long time(Runnable r) {
        long t = System.nanoTime();
        r.run();
        return System.nanoTime() - t;
    }

    /** (d) Killed mobs come back: a named cow and a tamed wolf; their drops stay (duplication). */
    @GameTest(template = "floor", batch = "spike_q5d", timeoutTicks = 300)
    public static void q5dKilledEntities(GameTestHelper h) {
        GmServer gm = gm(h);
        SpikeUndo.KILLS = true;
        Cow cow = h.spawn(EntityType.COW, new BlockPos(3, 2, 3));
        cow.setCustomName(Component.literal("Bessie"));
        cow.addTag("spikekill");
        Wolf wolf = h.spawn(EntityType.WOLF, new BlockPos(5, 2, 3));
        UUID owner = UUID.randomUUID();
        wolf.setTame(true, false);
        wolf.setOwnerUUID(owner);
        wolf.addTag("spikekill");
        AABB box = new AABB(h.absolutePos(new BlockPos(0, 0, 0))).inflate(12);
        for (int i = 0; i < 2000; i++) wolf.saveWithoutId(new net.minecraft.nbt.CompoundTag());
        long save = time(() -> { for (int i = 0; i < 10000; i++) wolf.saveWithoutId(new net.minecraft.nbt.CompoundTag()); }) / 10000;
        LOG.info("SPIKE Q5d warm full NBT of a tamed wolf: {} ns", save);
        CompletableFuture<JsonElement> call = commands(gm, "kill @e[tag=spikekill]");
        AtomicReference<CompletableFuture<JsonElement>> undo = new AtomicReference<>();
        int[] drops = new int[1];
        h.startSequence()
                .thenWaitUntil(() -> check(call.isDone(), "command"))
                .thenIdle(30)
                .thenExecute(() -> {
                    long id = newest(gm);
                    check(h.getLevel().getEntities((Entity) null, box, e -> e.getTags().contains("spikekill") && !e.isRemoved()).isEmpty(), "dead");
                    drops[0] = h.getLevel().getEntitiesOfClass(ItemEntity.class, box).size();
                    LOG.info("SPIKE Q5d change {} kills saved {} avg {} ns, drops on the ground {}", gm.journal().describe(id), SpikeUndo.killSaves,
                            SpikeUndo.killSaves == 0 ? 0 : SpikeUndo.killSaveNanos / SpikeUndo.killSaves, drops[0]);
                    undo.set(invoke(gm, "undo", params("{\"change\":%d,\"wait\":0}", id)));
                })
                .thenWaitUntil(() -> check(undo.get() != null && undo.get().isDone(), "undo"))
                .thenExecute(() -> {
                    JsonObject r = undo.get().join().getAsJsonObject();
                    LOG.info("SPIKE Q5d undo {}", r);
                    var back = h.getLevel().getEntities((Entity) null, box, e -> e.getTags().contains("spikekill") && !e.isRemoved());
                    boolean bessie = back.stream().anyMatch(e -> e instanceof Cow && e.hasCustomName() && e.getCustomName().getString().equals("Bessie"));
                    boolean pet = back.stream().anyMatch(e -> e instanceof Wolf w && w.isTame() && owner.equals(w.getOwnerUUID()) && w.getHealth() > 0);
                    int after = h.getLevel().getEntitiesOfClass(ItemEntity.class, box).size();
                    LOG.info("SPIKE Q5d back {} bessie {} pet {} drops still on the ground {}", back.size(), bessie, pet, after);
                    SpikeUndo.KILLS = false;
                    for (Entity e : back) e.discard();
                    check(bessie && pet, "back: " + back);
                })
                .thenSucceed();
    }

    /** (e) The journal at scale: 1000 changes of rule-minute size (20–200 positions), then 1000 × 4000 (the budget). */
    @GameTest(template = "floor", batch = "spike_q5e", timeoutTicks = 2000)
    public static void q5eJournalAtScale(GameTestHelper h) throws Exception {
        for (int[] size : new int[][]{{20, 200}, {4000, 4000}}) {
            Path dir = Files.createTempDirectory("spike-journal");
            Journal j = new Journal(dir);
            Random rnd = new Random(42);
            long positions = 0, t0 = System.nanoTime();
            var states = new net.minecraft.world.level.block.state.BlockState[]{Blocks.STONE.defaultBlockState(), Blocks.AIR.defaultBlockState(),
                    Blocks.OAK_PLANKS.defaultBlockState(), Blocks.REDSTONE_WIRE.defaultBlockState()};
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            for (int c = 0; c < 1000; c++) {
                Journal.Change ch = j.begin("gm", "rule spike", null);
                int n = size[0] + rnd.nextInt(size[1] - size[0] + 1);
                int bx = rnd.nextInt(2000) - 1000, bz = rnd.nextInt(2000) - 1000;
                for (int i = 0; i < n; i++) {
                    p.set(bx + rnd.nextInt(16), 64 + rnd.nextInt(8), bz + rnd.nextInt(16));
                    ch.record("minecraft:overworld", p, states[rnd.nextInt(4)], states[rnd.nextInt(4)], null);
                }
                positions += n;
                ch.release();
                if (c % 20 == 0) j.flush();
            }
            j.stop();
            long write = System.nanoTime() - t0;
            long bytes;
            int files;
            try (var s = Files.list(dir)) {
                var all = s.toList();
                files = all.size();
                bytes = all.stream().mapToLong(f -> f.toFile().length()).sum();
            }
            long index = dir.resolve("index.json").toFile().length();
            long t1 = System.nanoTime();
            Journal again = new Journal(dir);
            long load = System.nanoTime() - t1;
            JsonArray list = again.list(1000);
            var blocks = h.getLevel().registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
            long id = list.get(list.size() / 2).getAsJsonObject().get("id").getAsLong();
            long t2 = System.nanoTime();
            var rec = again.read(id, tag -> net.minecraft.nbt.NbtUtils.readBlockState(blocks, tag));
            long read = System.nanoTime() - t2;
            LOG.info(String.format(Locale.ROOT,
                    "SPIKE Q5e sizes %d-%d: %d changes kept of 1000, %d positions written, %.1f ns per record (with flushes), dir %d files %.2f MB (%.1f bytes/position), index %.1f KB, reopen %.1f ms, read one change (%d positions) %.2f ms",
                    size[0], size[1], list.size(), positions, write / (double) positions, files, bytes / 1e6, bytes / (double) positions, index / 1e3,
                    load / 1e6, rec.size(), read / 1e6));
            again.stop();
            try (var s = Files.walk(dir)) {
                s.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
            }
        }
        h.succeed();
    }
}
