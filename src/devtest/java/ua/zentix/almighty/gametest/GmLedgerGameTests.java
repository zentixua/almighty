package ua.zentix.almighty.gametest;

import com.github.quiltservertools.ledger.Ledger;
import com.github.quiltservertools.ledger.actions.BlockChangeActionType;
import com.github.quiltservertools.ledger.database.ActionQueueService;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * {@code compat/ledger} against the real mod (nodes with {@code test_ledger}: Neo-Ledger on 1.21.1 NeoForge, Ledger on
 * 26.3 Fabric): what the docs and the note say it logs, with the names it logs it under. It writes and reads on its own
 * threads while the GameTest server ticks without pauses, so the tests wait for its answers, not for ticks.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmLedgerGameTests {
    private GmLedgerGameTests() {}

    private static final int LONG = 20_000_000;

    /** Asks again until the logger has written what the test did ({@code done}), then checks the answer. */
    private static final class Asking {
        private final GmServer gm;
        private final Caller caller;
        private final String params;
        private CompletableFuture<JsonElement> asked;
        private String last = "nothing yet";
        private long askedAt;

        Asking(GmServer gm, String agent, BlockPos a, BlockPos b, String extra) {
            this.gm = gm;
            caller = new Caller(Agents.of(Map.of(agent, "l".repeat(32))).get(agent), "test");
            params = String.format(Locale.ROOT, "{\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"since\":600%s}",
                    a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ(), extra);
        }

        /** The answer once it holds an entry with each of {@code parts}; fails (to be tried again) until then. */
        JsonObject answer(String... parts) {
            if (asked != null && asked.isDone()) {
                CompletableFuture<JsonElement> done = asked;
                asked = null;
                JsonObject o = done.join().getAsJsonObject();
                last = o.toString();
                boolean all = true;
                for (String part : parts) all &= last.contains(part);
                if (all) return o;
            }
            // An agent has 1200 calls a minute, and ticks here do not wait.
            if (asked == null && System.nanoTime() - askedAt > 50_000_000L) {
                askedAt = System.nanoTime();
                try {
                    asked = gm.dispatch().invoke(caller, "history", params(params));
                } catch (RpcException e) {
                    throw new GameTestAssertException("history: " + e.getMessage());
                }
            }
            throw new GameTestAssertException("not logged yet: " + String.join(", ", parts) + " in " + last);
        }
    }

    private static JsonObject entry(JsonObject answer, String action, String object) {
        for (JsonElement e : answer.getAsJsonArray("entries")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("action").getAsString().equals(action) && o.get("object").getAsString().equals(object)) return o;
        }
        throw new GameTestAssertException("no " + action + " of " + object + " in " + answer);
    }

    /** A player takes 5 diamonds from a chest and breaks a block, a command places one: who, what, how many, where. */
    @GameTest(template = "floor", batch = "gm_ledger", timeoutTicks = LONG)
    public static void whoTookBrokeAndPlaced(GameTestHelper h) {
        GmServer gm = gm(h);
        check("Ledger".equals(gm.history().name()), "the logger is found: " + gm.history().name());
        ServerLevel level = h.getLevel();
        BlockPos chest = h.absolutePos(new BlockPos(2, 2, 2)), wood = h.absolutePos(new BlockPos(4, 2, 2)), gold = h.absolutePos(new BlockPos(4, 2, 4));
        h.setBlock(new BlockPos(2, 2, 2), Blocks.CHEST);
        h.setBlock(new BlockPos(4, 2, 2), Blocks.OAK_PLANKS);
        ServerPlayer thief = player(h, "LedgerThief", UUID.randomUUID());
        thief.setGameMode(GameType.SURVIVAL);
        thief.setPos(Vec3.atBottomCenterOf(chest.above()));
        ChestBlockEntity box = (ChestBlockEntity) level.getBlockEntity(chest);
        box.setItem(3, new ItemStack(Items.DIAMOND, 5));
        thief.openMenu(box);
        thief.containerMenu.clicked(3, 0, ClickType.QUICK_MOVE, thief);
        thief.closeContainer();
        check(box.isEmpty(), "the diamonds are taken");
        check(thief.gameMode.destroyBlock(wood), "the planks are broken");
        var console = level.getServer().createCommandSourceStack();
        level.getServer().getCommands().performPrefixedCommand(console,
                String.format(Locale.ROOT, "setblock %d %d %d minecraft:gold_block", gold.getX(), gold.getY(), gold.getZ()));
        Asking all = new Asking(gm, "ledger-all", chest, gold, ""), byName = new Asking(gm, "ledger-name", chest, gold, ",\"by\":\"LedgerThief\"");
        // On Fabric the test server's Ledger leaves commands out (build.fabric.gradle).
        String[] logged = {"minecraft:diamond", "minecraft:oak_planks"/*? if neoforge {*/, "minecraft:gold_block"/*?}*/};
        h.startSequence().thenWaitUntil(() -> {
            JsonObject a = all.answer(logged);
            JsonObject took = entry(a, "item-remove", "minecraft:diamond");
            check(took.get("who").getAsString().equals("LedgerThief") && took.get("count").getAsInt() == 5, "the theft: " + took);
            check(took.getAsJsonArray("at").toString().equals("[" + chest.getX() + "," + chest.getY() + "," + chest.getZ() + "]"), "where: " + took);
            JsonObject broke = entry(a, "block-break", "minecraft:oak_planks");
            check(broke.get("who").getAsString().equals("LedgerThief"), "the break: " + broke);
            //? if neoforge {
            JsonObject placed = entry(a, "block-place", "minecraft:gold_block");
            check(placed.get("who").getAsString().startsWith("@command"), "the command: " + placed);
            //?}
        }).thenWaitUntil(() -> {
            JsonObject a = byName.answer("minecraft:diamond", "minecraft:oak_planks");
            check(!a.toString().contains("gold_block"), "one player's rows only: " + a);
        }).thenExecute(() -> level.getServer().getPlayerList().remove(thief)).thenSucceed();
    }

    /** The note's rule: TNT a player lit names them, {@code @tnt (LedgerBomber)}. In an obsidian shell, beside other tests. */
    @GameTest(template = "floor", batch = "gm_ledger", timeoutTicks = LONG)
    public static void litTntNamesThePlayer(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos lo = new BlockPos(1, 1, 1), hi = new BlockPos(5, 5, 5), mid = new BlockPos(3, 2, 3);
        for (BlockPos p : BlockPos.betweenClosed(lo, hi)) {
            boolean shell = p.getX() == 1 || p.getX() == 5 || p.getY() == 1 || p.getY() == 5 || p.getZ() == 1 || p.getZ() == 5;
            h.setBlock(p.immutable(), shell ? Blocks.OBSIDIAN : p.getY() == 2 && !p.equals(mid) ? Blocks.DIRT : Blocks.AIR);
        }
        h.setBlock(mid, Blocks.TNT);
        ServerPlayer bomber = player(h, "LedgerBomber", UUID.randomUUID());
        bomber.setGameMode(GameType.CREATIVE);
        BlockPos tnt = h.absolutePos(mid);
        ItemStack flint = new ItemStack(Items.FLINT_AND_STEEL);
        bomber.setItemInHand(InteractionHand.MAIN_HAND, flint);
        bomber.gameMode.useItemOn(bomber, level, flint, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(tnt), Direction.UP, tnt, false));
        h.assertBlockNotPresent(Blocks.TNT, mid);
        Asking boom = new Asking(gm, "ledger-tnt", h.absolutePos(lo), h.absolutePos(hi), "");
        h.startSequence().thenWaitUntil(() -> {
            JsonObject dirt = entry(boom.answer("@tnt", "minecraft:dirt"), "block-break", "minecraft:dirt");
            check(dirt.get("who").getAsString().equals("@tnt (LedgerBomber)"), "who lit it: " + dirt);
            check(dirt.get("count").getAsInt() > 1 && dirt.has("from"), "one blast is one entry: " + dirt);
        }).thenExecute(() -> level.getServer().getPlayerList().remove(bomber)).thenSucceed();
    }

    /**
     * docs/features/building.md: a collapse another mod logs through Ledger's API comes back whole, asked for while Ledger
     * still has most of it to write. A batch of its own: whoever asks Ledger meanwhile waits behind these rows, past the call's
     * 10 seconds on a slow machine.
     */
    @GameTest(template = "floor", batch = "gm_ledger_backlog", timeoutTicks = LONG)
    public static void aCollapseStillBeingWrittenComesBackWhole(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos lo = h.absolutePos(new BlockPos(1, 2, 1)), hi = h.absolutePos(new BlockPos(5, 5, 5));
        List<BlockPos> places = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(lo, hi)) places.add(p.immutable());
        // Rubble falls on each place and is broken again, over and over: 150,000 rows in one tick.
        var stood = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(Blocks.OAK_PLANKS);
        var air = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(Blocks.AIR);
        var rubble = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(Blocks.COBBLESTONE);
        var last = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(Blocks.ANDESITE);
        int rounds = 1500;
        for (int k = 0; k < rounds; k++) {
            for (BlockPos p : places) {
                var row = new BlockChangeActionType();
                row.setTimestamp(java.time.Instant.now());
                row.setPos(p);
                row.setWorld(net.minecraft.resources.ResourceLocation.parse(ua.zentix.almighty.world.Dims.id(level)));
                row.setOldObjectIdentifier(k == 0 ? stood : k % 2 == 0 ? rubble : air);
                // What lies there at the end is in no earlier row: a part of the rows never fits the world.
                row.setObjectIdentifier(k == rounds - 1 ? last : k % 2 == 0 ? air : rubble);
                row.setSourceName("collapse");
                Ledger.getApi().logAction(row);
            }
        }
        for (BlockPos p : places) level.setBlock(p, Blocks.ANDESITE.defaultBlockState(), 2);
        check(ActionQueueService.INSTANCE.getSize() > 100_000, "still to be written: " + ActionQueueService.INSTANCE.getSize());
        CompletableFuture<JsonElement> f = undo(gm, String.format(Locale.ROOT, "{\"history\":{\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"since\":600},\"wait\":50}",
                lo.getX(), lo.getY(), lo.getZ(), hi.getX(), hi.getY(), hi.getZ()));
        h.startSequence().thenWaitUntil(() -> GmGameTests.inRealTime(f.isDone(), "rolling back")).thenExecute(() -> {
            for (BlockPos p : places) check(level.getBlockState(p).is(Blocks.OAK_PLANKS), "as it stood at " + p + ": " + f.join());
        }).thenSucceed();
    }

    /** One row of a collapse, through Ledger's API as the mod that made it would log it. */
    private static void collapsed(ServerLevel level, BlockPos p, net.minecraft.world.level.block.Block before, net.minecraft.world.level.block.Block after) {
        var row = new BlockChangeActionType();
        row.setTimestamp(java.time.Instant.now());
        row.setPos(p);
        row.setWorld(net.minecraft.resources.ResourceLocation.parse(ua.zentix.almighty.world.Dims.id(level)));
        row.setOldObjectIdentifier(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(before));
        row.setObjectIdentifier(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(after));
        row.setSourceName("collapse");
        Ledger.getApi().logAction(row);
    }

    /**
     * #817, docs/features/building.md: undoing a rollback takes the floor from under the torches it put back. Ledger logs a
     * block that loses its support ("gravity"), and one the undo was still to write would stand in its log as broken by
     * the world: the next rollback then took that place for changed since. Rolled back, undone, rolled back: all is there.
     */
    @GameTest(template = "floor", batch = "gm_ledger", timeoutTicks = LONG)
    public static void aSecondRollbackAfterAnUndoLeavesNothingOut(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos lo = h.absolutePos(new BlockPos(1, 3, 1)), hi = lo.offset(4, 1, 4);
        List<BlockPos> floor = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(lo, hi.below())) floor.add(p.immutable());
        for (BlockPos p : floor) {
            level.setBlock(p, Blocks.AIR.defaultBlockState(), 2);
            level.setBlock(p.above(), Blocks.COBBLESTONE.defaultBlockState(), 2);
            collapsed(level, p.above(), Blocks.TORCH, Blocks.AIR);
            collapsed(level, p, Blocks.OAK_PLANKS, Blocks.AIR);
            collapsed(level, p.above(), Blocks.AIR, Blocks.COBBLESTONE);
        }
        String back = String.format(Locale.ROOT, "{\"history\":{\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"since\":600},\"wait\":50}",
                lo.getX(), lo.getY(), lo.getZ(), hi.getX(), hi.getY(), hi.getZ());
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        f.add(undo(gm, back));
        Runnable stands = () -> {
            JsonObject o = f.getLast().join().getAsJsonObject();
            for (BlockPos p : floor) {
                check(level.getBlockState(p).is(Blocks.OAK_PLANKS) && level.getBlockState(p.above()).is(Blocks.TORCH),
                        "as it stood at " + p + ": " + level.getBlockState(p.above()) + " " + o);
            }
            check(!o.getAsJsonObject("blocks").has("changed_since"), "nothing left out: " + o);
        };
        h.startSequence().thenWaitUntil(() -> GmGameTests.inRealTime(f.getLast().isDone(), "rolling back")).thenExecute(() -> {
            stands.run();
            f.add(undo(gm, "{\"change\":" + f.getLast().join().getAsJsonObject().get("change").getAsLong() + ",\"wait\":50}"));
        }).thenWaitUntil(() -> GmGameTests.inRealTime(f.getLast().isDone(), "undoing")).thenExecute(() -> {
            for (BlockPos p : floor) {
                check(level.getBlockState(p).isAir() && level.getBlockState(p.above()).is(Blocks.COBBLESTONE), "as the collapse left it: " + f.getLast().join());
            }
            f.add(undo(gm, back));
        }).thenWaitUntil(() -> GmGameTests.inRealTime(f.getLast().isDone(), "rolling back again")).thenExecute(stands).thenSucceed();
    }

    private static int count(ServerLevel level, net.minecraft.world.item.Item item, BlockPos... at) {
        int n = 0;
        for (BlockPos p : at) if (level.getBlockEntity(p) instanceof net.minecraft.world.Container c) n += c.countItem(item);
        return n;
    }

    private static CompletableFuture<JsonElement> undo(GmServer gm, String params) {
        try {
            return gm.dispatch().invoke(Caller.INTERNAL, "undo", params(params));
        } catch (RpcException e) {
            throw new GameTestAssertException("undo: " + e.getMessage());
        }
    }

    /**
     * docs/features/building.md, with the real mod: a thief takes diamonds from a double chest, breaks one half of it and a
     * barrel with a named sword; rolling back brings each item back exactly once, and our undo takes them away again.
     */
    @GameTest(template = "floor", batch = "gm_ledger", timeoutTicks = LONG)
    public static void theRobberyIsRolledBackAndTheUndoReturnsIt(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerLevel level = h.getLevel();
        BlockPos a = h.absolutePos(new BlockPos(2, 2, 2)), barrel = h.absolutePos(new BlockPos(6, 2, 2)), brick = h.absolutePos(new BlockPos(4, 2, 4));
        var left = Blocks.CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                net.minecraft.world.level.block.state.properties.ChestType.LEFT);
        BlockPos b = a.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(left));
        level.setBlock(a, left, 2);
        level.setBlock(b, left.setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                net.minecraft.world.level.block.state.properties.ChestType.RIGHT), 2);
        level.setBlock(barrel, Blocks.BARREL.defaultBlockState(), 2);
        level.setBlock(brick, Blocks.OAK_PLANKS.defaultBlockState(), 2);
        ((net.minecraft.world.Container) level.getBlockEntity(a)).setItem(3, new ItemStack(Items.DIAMOND, 5));
        ((net.minecraft.world.Container) level.getBlockEntity(b)).setItem(7, new ItemStack(Items.EMERALD, 9));
        ItemStack sword = new ItemStack(Items.IRON_SWORD);
        sword.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("Dawn"));
        ((net.minecraft.world.Container) level.getBlockEntity(barrel)).setItem(5, sword);
        ServerPlayer thief = player(h, "LedgerRobber", UUID.randomUUID());
        thief.setGameMode(GameType.SURVIVAL);
        thief.setPos(Vec3.atBottomCenterOf(a.above()));
        var chest = level.getBlockState(a);
        thief.openMenu(chest.getMenuProvider(level, a));
        for (int slot = 0; slot < 54; slot++) {
            if (thief.containerMenu.getSlot(slot).getItem().is(Items.DIAMOND)) thief.containerMenu.clicked(slot, 0, ClickType.QUICK_MOVE, thief);
        }
        thief.closeContainer();
        check(count(level, Items.DIAMOND, a, b) == 0, "the diamonds are taken");
        check(thief.gameMode.destroyBlock(b) && thief.gameMode.destroyBlock(barrel) && thief.gameMode.destroyBlock(brick), "broken");
        level.setBlock(brick, Blocks.BRICKS.defaultBlockState(), 2);
        String box = String.format(Locale.ROOT, "\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"since\":600", a.getX() - 1, a.getY() - 1, a.getZ() - 1,
                barrel.getX() + 1, barrel.getY() + 1, barrel.getZ() + 3);
        Asking all = new Asking(gm, "ledger-rob", new BlockPos(a.getX() - 1, a.getY() - 1, a.getZ() - 1),
                new BlockPos(barrel.getX() + 1, barrel.getY() + 1, barrel.getZ() + 3), "");
        java.util.List<CompletableFuture<JsonElement>> f = new java.util.ArrayList<>();
        h.startSequence().thenWaitUntil(() -> {
            JsonObject o = all.answer("minecraft:diamond", "minecraft:barrel", "minecraft:chest", "minecraft:oak_planks");
            entry(o, "block-break", "minecraft:barrel");
        }).thenExecute(() -> f.add(undo(gm, "{\"history\":{" + box + ",\"by\":\"LedgerRobber\"},\"wait\":50}")))
                .thenWaitUntil(() -> check(f.getLast().isDone(), "rolling back")).thenExecute(() -> {
                    JsonObject o = f.getLast().join().getAsJsonObject();
                    check(o.get("state").getAsString().equals("done"), "the rollback: " + o);
                    check(count(level, Items.DIAMOND, a, b) == 5, "the diamonds, once: " + count(level, Items.DIAMOND, a, b) + " " + o);
                    check(count(level, Items.EMERALD, a, b) == 9, "what the broken half held, once: " + count(level, Items.EMERALD, a, b) + " " + o);
                    check(count(level, Items.IRON_SWORD, barrel) == 1, "the sword, once: " + o);
                    var back = (net.minecraft.world.Container) level.getBlockEntity(barrel);
                    boolean named = false;
                    for (int i = 0; i < back.getContainerSize(); i++) named |= back.getItem(i).getHoverName().getString().equals("Dawn");
                    check(named, "with its name");
                    check(level.getBlockState(brick).is(Blocks.BRICKS), "what was built since stays: " + o);
                    check(o.getAsJsonArray("returned_though_taken_by").toString().contains("LedgerRobber"), "who took them: " + o);
                    f.add(undo(gm, "{\"change\":" + o.get("change").getAsLong() + ",\"wait\":50}"));
                }).thenWaitUntil(() -> check(f.getLast().isDone(), "undoing")).thenExecute(() -> {
                    check(level.getBlockState(b).isAir() && level.getBlockState(barrel).isAir(), "broken again: " + f.getLast().join());
                    check(count(level, Items.DIAMOND, a, b) == 0, "the first half empty again: " + count(level, Items.DIAMOND, a, b) + " " + f.getLast().join());
                    f.add(undo(gm, "{\"history\":{" + box + ",\"by\":\"LedgerRobber\"},\"wait\":50}"));
                }).thenWaitUntil(() -> check(f.getLast().isDone(), "rolling back again")).thenExecute(() -> check(
                        count(level, Items.DIAMOND, a, b) == 5 && count(level, Items.EMERALD, a, b) == 9 && count(level, Items.IRON_SWORD, barrel) == 1,
                        "the rows were given back, so it works again: " + f.getLast().join()))
                .thenExecute(() -> level.getServer().getPlayerList().remove(thief)).thenSucceed();
    }
}
