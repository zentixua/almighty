package ua.zentix.almighty.gametest;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * Explosions and fire of GM sources are journaled (feedback F8): TNT the GM summoned blows a crater that undo puts
 * back (a chest full again, nothing dropped to duplicate), positions changed since stay, and fire the GM lit records
 * what it burns as it spreads.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmBlastGameTests {
    private GmBlastGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static long newest(GmServer gm) {
        return gm.journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
    }

    private static long command(GmServer gm, String command) throws Exception {
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        a.add(command);
        p.add("commands", a);
        var r = gm.dispatch().invoke(GM, "command", p).join();
        check(r.getAsJsonArray().get(0).getAsJsonObject().get("ok").getAsBoolean(), "ran: " + r);
        return newest(gm);
    }

    /** A hand-built (not journaled) stone block, a chest with 5 diamonds in it, around {@code c}. */
    private static List<BlockPos> base(ServerLevel level, BlockPos c) {
        List<BlockPos> stone = new ArrayList<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                for (int y = 0; y <= 1; y++) {
                    BlockPos p = c.offset(x, y, z);
                    if (x == 0 && z == 0) continue;
                    level.setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
                    stone.add(p);
                }
            }
        }
        level.setBlockAndUpdate(c, Blocks.CHEST.defaultBlockState());
        ((Container) level.getBlockEntity(c)).setItem(0, new ItemStack(Items.DIAMOND, 5));
        return stone;
    }

    private static int diamonds(ServerLevel level, BlockPos c) {
        return level.getBlockEntity(c) instanceof Container box ? box.countItem(Items.DIAMOND) : -1;
    }

    private static String tnt(BlockPos p) {
        return String.format(Locale.ROOT, "summon minecraft:tnt %d %d %d {fuse:1}", p.getX(), p.getY(), p.getZ());
    }

    /** TNT the GM summoned blows up a hand-built base: one undo puts the stone and the full chest back. */
    // world.explosive is partial (a blast's harm to players is not undone), so no @UndoCase: the blocks still come back here.
    @GameTest(template = "floor", batch = "gm_blast_tnt", timeoutTicks = 400)
    public static void tntUndo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos c = h.absolutePos(new BlockPos(5, 3, 5));
        List<BlockPos> stone = base(level, c);
        long id = command(gm, tnt(c.above(2)));
        h.startSequence()
                .thenWaitUntil(() -> check(!level.getBlockState(c).is(Blocks.CHEST), "the chest still stands"))
                .thenExecute(() -> {
                    AABB box = new AABB(c).inflate(8);
                    check(level.getEntitiesOfClass(ItemEntity.class, box).isEmpty() && level.getEntitiesOfClass(ExperienceOrb.class, box).isEmpty(),
                            "the blast dropped nothing (undo puts the chest back full)");
                    long gone = stone.stream().filter(p -> !level.getBlockState(p).is(Blocks.STONE)).count();
                    check(gone > 0, "a crater");
                    try {
                        JsonObject r = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
                        check(r.get("positions").getAsInt() >= gone, "the blast's writes are in the change: " + r + " (crater " + gone + ")");
                    } catch (Exception e) {
                        throw new GameTestAssertException(e.toString());
                    }
                })
                .thenWaitUntil(() -> {
                    check(level.getBlockState(c).is(Blocks.CHEST) && diamonds(level, c) == 5, "the chest is back with 5 diamonds: " + diamonds(level, c));
                    for (BlockPos p : stone) check(level.getBlockState(p).is(Blocks.STONE), "stone back at " + p);
                })
                .thenSucceed();
    }

    /**
     * A delayed strike (feedback F8, a mod's projectile its own tick spawns): the GM's explosive command opens a strike
     * window, its result says the damage can be undone (F8a), and a later blast with no GM tag nearby is part of the
     * change, so one undo puts both bases back.
     */
    @GameTest(template = "floor", batch = "gm_blast_window", timeoutTicks = 400)
    public static void delayedStrikeInWindowUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos a = h.absolutePos(new BlockPos(3, 3, 3));
        BlockPos b = h.absolutePos(new BlockPos(11, 3, 11));
        List<BlockPos> stone = new ArrayList<>(base(level, a));
        stone.addAll(base(level, b));
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray cmds = new com.google.gson.JsonArray();
        cmds.add(tnt(a.above(2)));
        p.add("commands", cmds);
        var r = gm.dispatch().invoke(GM, "command", p).join().getAsJsonArray().get(0).getAsJsonObject();
        check(r.has("explosions") && r.getAsJsonObject("explosions").get("undo").getAsBoolean(), "the result says the blast can be undone: " + r);
        long id = newest(gm);
        h.startSequence()
                .thenWaitUntil(() -> check(!level.getBlockState(a).is(Blocks.CHEST), "the first chest still stands"))
                .thenExecute(() -> level.explode(null, b.getX() + 0.5, b.getY() + 2.5, b.getZ() + 0.5, 4.0F, net.minecraft.world.level.Level.ExplosionInteraction.TNT))
                .thenExecute(() -> {
                    check(!level.getBlockState(b).is(Blocks.CHEST), "the untagged blast hit the second base");
                    check(level.getEntitiesOfClass(ItemEntity.class, new AABB(b).inflate(8)).isEmpty(), "the recorded blast dropped nothing");
                    try {
                        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join();
                    } catch (Exception e) {
                        throw new GameTestAssertException(e.toString());
                    }
                })
                .thenWaitUntil(() -> {
                    check(diamonds(level, a) == 5 && diamonds(level, b) == 5, "both chests back with 5 diamonds: " + diamonds(level, a) + ", " + diamonds(level, b));
                    for (BlockPos q : stone) check(level.getBlockState(q).is(Blocks.STONE), "stone back at " + q);
                })
                .thenSucceed();
    }

    /**
     * Only the blocks' drops are held back: a creature the GM's blast kills drops its loot as usual (F8 review: on
     * 26.x a blast hurts entities inside {@code explode()}, so the bracket must not cover that, or a killed player's
     * items would vanish).
     */
    @GameTest(template = "floor", batch = "gm_blast_loot", timeoutTicks = 200)
    public static void blastKillDropsLoot(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos c = h.absolutePos(new BlockPos(5, 2, 5));
        var pig = h.spawn(Gt.PIG, new BlockPos(5, 2, 5));
        pig.setHealth(1.0F);
        command(gm, tnt(c));
        h.startSequence()
                .thenWaitUntil(() -> check(!pig.isAlive(), "the pig still lives"))
                .thenWaitUntil(() -> check(level.getEntitiesOfClass(ItemEntity.class, new AABB(c).inflate(8),
                        i -> i.getItem().is(Items.PORKCHOP) || i.getItem().is(Items.COOKED_PORKCHOP)).size() > 0, "the pig dropped its loot"))
                .thenSucceed();
    }

    /**
     * A strike that breaks blocks without any {@code Explosion} (feedback F8b: Incoming's nuclear ruins write chunk
     * sections directly and swap in new section objects): the GM's explosive command copies its box, so one undo puts the
     * base and the full chest back from the copy, while a block a player set on air meanwhile stays.
     */
    @GameTest(template = "floor", batch = "gm_blast_sections", timeoutTicks = 400)
    public static void strikeWithoutExplosionUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos c = h.absolutePos(new BlockPos(24, 3, 24));
        List<BlockPos> stone = base(level, c);
        BlockPos far = h.absolutePos(new BlockPos(4, 3, 4));
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray cmds = new com.google.gson.JsonArray();
        cmds.add(String.format(Locale.ROOT, "summon minecraft:tnt %d %d %d {fuse:32000}", far.getX(), far.getY(), far.getZ()));
        p.add("commands", cmds);
        var r = gm.dispatch().invoke(GM, "command", p).join().getAsJsonArray().get(0).getAsJsonObject();
        check(r.has("explosions"), "the explosive command opened a window: " + r);
        long id = newest(gm);
        level.getEntitiesOfClass(net.minecraft.world.entity.item.PrimedTnt.class, new AABB(far).inflate(4)).forEach(net.minecraft.world.entity.Entity::discard);
        // A player mines one stone block in the window (review): their drop is theirs, so the undo leaves it mined.
        var miner = GmGameTests.player(h, "f8bminer", java.util.UUID.randomUUID());
        BlockPos mined = stone.get(stone.size() - 1);
        miner.gameMode.destroyBlock(mined);
        level.getServer().getPlayerList().remove(miner);
        check(level.getBlockState(mined).isAir(), "the player mined " + mined);
        // The "mod": every stone block and the chest set to air straight in the sections, the chest's section swapped first.
        var chunk = level.getChunkAt(c);
        int ci = chunk.getSectionIndex(c.getY());
        var old = chunk.getSections()[ci];
        chunk.getSections()[ci] = new net.minecraft.world.level.chunk.LevelChunkSection(old.getStates().copy(), old.getBiomes());
        level.removeBlockEntity(c);
        List<BlockPos> gone = new ArrayList<>(stone);
        gone.add(c);
        for (BlockPos q : gone) {
            var ch = level.getChunkAt(q);
            ch.getSections()[ch.getSectionIndex(q.getY())].setBlockState(q.getX() & 15, q.getY() & 15, q.getZ() & 15, Blocks.AIR.defaultBlockState(), false);
        }
        check(level.getBlockState(c).isAir() && level.getBlockState(stone.get(0)).isAir(), "the base is gone");
        // A player sets a block on air in the box meanwhile: never the strike's.
        BlockPos glass = c.above(4);
        level.setBlockAndUpdate(glass, Blocks.GLASS.defaultBlockState());
        JsonObject u = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
        check(u.get("positions").getAsInt() >= gone.size() - 1, "the copy's differences are in the change: " + u);
        h.startSequence()
                .thenWaitUntil(() -> {
                    check(level.getBlockState(c).is(Blocks.CHEST) && diamonds(level, c) == 5, "the chest is back with 5 diamonds: " + diamonds(level, c));
                    for (BlockPos q : stone) if (!q.equals(mined)) check(level.getBlockState(q).is(Blocks.STONE), "stone back at " + q);
                    check(level.getBlockState(mined).isAir(), "the block the player mined stays mined");
                    check(level.getBlockState(glass).is(Blocks.GLASS), "the block set on air stays");
                })
                .thenSucceed();
    }

    /**
     * E3.10: any effect-table entry with a {@code reach} opens the area snapshot, not only {@code world.explosive}.
     * A datapack (the devtest's {@code effects/gametest.json}) declares a mod's terraform command as {@code blocks}
     * with reach 16; the "mod" erases a hand-built base straight in the sections (no write hook sees it), and one undo
     * of the call's change puts the stone and the full chest back.
     */
    @GameTest(template = "floor", batch = "gm_blast_reach", timeoutTicks = 400)
    public static void reachKindGetsSnapshot(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos c = h.absolutePos(new BlockPos(10, 3, 10));
        List<BlockPos> stone = base(level, c);
        List<BlockPos> gone = new ArrayList<>(stone);
        gone.add(c);
        level.getServer().getCommands().getDispatcher().register(net.minecraft.commands.Commands.literal("almightytestterraform")
                .then(net.minecraft.commands.Commands.argument("at", net.minecraft.commands.arguments.coordinates.BlockPosArgument.blockPos())
                        .executes(ctx -> {
                            level.removeBlockEntity(c);
                            for (BlockPos q : gone) {
                                var ch = level.getChunkAt(q);
                                ch.getSections()[ch.getSectionIndex(q.getY())].setBlockState(q.getX() & 15, q.getY() & 15, q.getZ() & 15,
                                        Blocks.AIR.defaultBlockState(), false);
                            }
                            return 1;
                        })));
        var match = gm.effects().table().lookup(List.of("almightytestterraform"));
        check(match != null && match.entry().reach() == 16, "the datapack's entry is read: " + match);
        var r = gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"almightytestterraform %d %d %d\"]}", c.getX(), c.getY(), c.getZ()))
                .join().getAsJsonArray().get(0).getAsJsonObject();
        check(r.get("ok").getAsBoolean(), "ran: " + r);
        check(!r.has("explosions"), "not explosive, so no explosion line: " + r);
        check(level.getBlockState(c).isAir() && level.getBlockState(stone.get(0)).isAir(), "the base is gone");
        long id = newest(gm);
        JsonObject u = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
        check(u.get("positions").getAsInt() >= gone.size(), "the snapshot's differences are in the change: " + u);
        h.startSequence()
                .thenWaitUntil(() -> {
                    check(level.getBlockState(c).is(Blocks.CHEST) && diamonds(level, c) == 5, "the chest is back with 5 diamonds: " + diamonds(level, c));
                    for (BlockPos q : stone) check(level.getBlockState(q).is(Blocks.STONE), "stone back at " + q);
                })
                .thenSucceed();
    }

    /** A block someone placed in the crater after the blast stays when the blast is undone. */
    @GameTest(template = "floor", batch = "gm_blast_conflict", timeoutTicks = 400)
    public static void tntUndoConflictAware(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos c = h.absolutePos(new BlockPos(5, 3, 5));
        List<BlockPos> stone = base(level, c);
        long id = command(gm, tnt(c.above(2)));
        BlockPos[] mine = new BlockPos[1];
        h.startSequence()
                .thenWaitUntil(() -> check(!level.getBlockState(c).is(Blocks.CHEST), "the chest still stands"))
                .thenExecute(() -> {
                    mine[0] = stone.stream().filter(p -> level.getBlockState(p).isAir()).findFirst().orElseThrow();
                    level.setBlockAndUpdate(mine[0], Blocks.GOLD_BLOCK.defaultBlockState());
                    try {
                        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join();
                    } catch (Exception e) {
                        throw new GameTestAssertException(e.toString());
                    }
                })
                .thenWaitUntil(() -> {
                    check(level.getBlockState(c).is(Blocks.CHEST), "the chest is back");
                    check(level.getBlockState(mine[0]).is(Blocks.GOLD_BLOCK), "the block placed since stays");
                    for (BlockPos p : stone) if (!p.equals(mine[0])) check(level.getBlockState(p).is(Blocks.STONE), "stone back at " + p);
                })
                .thenSucceed();
    }

    /**
     * Fire the GM lit spreads over planks and burns them: the burnt planks and the spread fire are in the change, and
     * one undo puts the planks back with no fire left.
     */
    @GameTest(template = "floor", batch = "gm_blast_fire", timeoutTicks = 600)
    public static void fireSpreadFromGmFireUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        List<BlockPos> planks = new ArrayList<>();
        for (int x = 1; x <= 7; x++) {
            for (int z = 4; z <= 5; z++) {
                BlockPos p = h.absolutePos(new BlockPos(x, 2, z));
                level.setBlockAndUpdate(p, Blocks.OAK_PLANKS.defaultBlockState());
                planks.add(p);
            }
        }
        // The GM lights the first row (one fire alone may die out before it burns anything: CI saw 1 plank in 600 ticks).
        BlockPos from = planks.get(0).above(), to = planks.get(planks.size() - 2).above();
        long id = command(gm, String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:fire", from.getX(), from.getY(), from.getZ(),
                to.getX(), to.getY(), to.getZ()));
        Gt.fireTick(level, true);
        h.startSequence()
                .thenWaitUntil(() -> {
                    // Each tick, every fire in the area ticks 20 times: the spread a few minutes of game time would make.
                    for (int i = 0; i < 20; i++) {
                        for (BlockPos p : BlockPos.betweenClosed(planks.get(0).offset(-1, 0, -1), planks.get(planks.size() - 1).offset(1, 3, 1))) {
                            var st = level.getBlockState(p);
                            if (st.getBlock() instanceof BaseFireBlock) st.tick(level, p.immutable(), level.getRandom());
                        }
                    }
                    long burnt = planks.stream().filter(p -> !level.getBlockState(p).is(Blocks.OAK_PLANKS)).count();
                    check(burnt >= 3, "planks burnt so far: " + burnt);
                })
                .thenExecute(() -> {
                    Gt.fireTick(level, false);
                    try {
                        JsonObject r = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
                        check(r.get("positions").getAsInt() > 1, "the fire's spread is in the change: " + r);
                    } catch (Exception e) {
                        throw new GameTestAssertException(e.toString());
                    }
                })
                .thenWaitUntil(() -> {
                    for (BlockPos p : planks) check(level.getBlockState(p).is(Blocks.OAK_PLANKS), "planks back at " + p + ": " + level.getBlockState(p));
                    for (BlockPos p : BlockPos.betweenClosed(planks.get(0).offset(-1, 0, -1), planks.get(planks.size() - 1).offset(1, 3, 1))) {
                        check(!(level.getBlockState(p).getBlock() instanceof BaseFireBlock), "no fire left at " + p);
                    }
                })
                .thenSucceed();
    }

    /**
     * G54: lava the GM pours lights fire on its random tick, and that fire burns planks: the lava, the fire it lit and
     * the burnt planks are all in the change, so one undo takes the lava and the fire away and puts the planks back.
     */
    @GameTest(template = "floor", batch = "gm_blast_lava", timeoutTicks = 600)
    public static void fireLitByGmLavaUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos lava = h.absolutePos(new BlockPos(4, 2, 4));
        List<BlockPos> planks = new ArrayList<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                if (x == 0 && z == 0) continue;
                BlockPos p = lava.offset(x, 0, z);
                level.setBlockAndUpdate(p, Blocks.OAK_PLANKS.defaultBlockState());
                planks.add(p);
            }
        }
        long id = command(gm, String.format(Locale.ROOT, "setblock %d %d %d minecraft:lava", lava.getX(), lava.getY(), lava.getZ()));
        Gt.fireTick(level, true);
        BlockPos lo = lava.offset(-3, 0, -3), hi = lava.offset(3, 3, 3);
        h.startSequence()
                .thenWaitUntil(() -> {
                    // The lava's random ticks a few minutes of game time would bring, then the fire's own ticks.
                    for (int i = 0; i < 20; i++) level.getFluidState(lava).randomTick(level, lava, level.getRandom());
                    for (int i = 0; i < 20; i++) {
                        for (BlockPos p : BlockPos.betweenClosed(lo, hi)) {
                            var st = level.getBlockState(p);
                            if (st.getBlock() instanceof BaseFireBlock) st.tick(level, p.immutable(), level.getRandom());
                        }
                    }
                    long burnt = planks.stream().filter(p -> !level.getBlockState(p).is(Blocks.OAK_PLANKS)).count();
                    check(burnt >= 1, "planks burnt so far: " + burnt);
                })
                .thenExecute(() -> {
                    Gt.fireTick(level, false);
                    try {
                        JsonObject r = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
                        check(r.get("positions").getAsInt() > 2, "the lava's fire and what it burnt are in the change: " + r);
                    } catch (Exception e) {
                        throw new GameTestAssertException(e.toString());
                    }
                })
                .thenWaitUntil(() -> {
                    check(level.getBlockState(lava).isAir(), "the lava is gone: " + level.getBlockState(lava));
                    for (BlockPos p : planks) check(level.getBlockState(p).is(Blocks.OAK_PLANKS), "planks back at " + p + ": " + level.getBlockState(p));
                    for (BlockPos p : BlockPos.betweenClosed(lo, hi)) {
                        check(!(level.getBlockState(p).getBlock() instanceof BaseFireBlock), "no fire left at " + p);
                    }
                })
                .thenSucceed();
    }

    /**
     * G67: water the GM pours flows over torches and washes them away; the flow and the washed torches are in the
     * change (no torch item lies free), so one undo takes the water away and puts every torch back.
     */
    @GameTest(template = "floor", batch = "gm_blast_water", timeoutTicks = 600)
    public static void waterFlowIsUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos water = h.absolutePos(new BlockPos(4, 2, 4));
        List<BlockPos> torches = new ArrayList<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                if (Math.abs(x) + Math.abs(z) != 2) continue;
                BlockPos p = water.offset(x, 0, z);
                level.setBlockAndUpdate(p, Blocks.TORCH.defaultBlockState());
                torches.add(p);
            }
        }
        long id = command(gm, String.format(Locale.ROOT, "setblock %d %d %d minecraft:water", water.getX(), water.getY(), water.getZ()));
        AABB box = new AABB(water).inflate(4);
        h.startSequence()
                .thenWaitUntil(() -> {
                    long washed = torches.stream().filter(p -> !level.getBlockState(p).is(Blocks.TORCH)).count();
                    check(washed == torches.size(), "torches washed away so far: " + washed);
                })
                .thenExecute(() -> {
                    check(level.getEntitiesOfClass(ItemEntity.class, box).isEmpty(), "a washed torch drops nothing while recorded");
                    try {
                        JsonObject r = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
                        check(r.get("positions").getAsInt() > torches.size(), "the flow and the torches are in the change: " + r);
                    } catch (Exception e) {
                        throw new GameTestAssertException(e.toString());
                    }
                })
                .thenWaitUntil(() -> {
                    for (BlockPos p : torches) check(level.getBlockState(p).is(Blocks.TORCH), "torch back at " + p + ": " + level.getBlockState(p));
                    for (BlockPos p : BlockPos.betweenClosed(water.offset(-4, 0, -4), water.offset(4, 1, 4))) {
                        check(level.getFluidState(p).isEmpty(), "no water left at " + p);
                    }
                })
                .thenSucceed();
    }
}
