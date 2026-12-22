package ua.zentix.almighty.gametest;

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

    private static final int LONG = 1_000_000;

    /** Asks again until the logger has written what the test did ({@code done}), then checks the answer. */
    private static final class Asking {
        private final GmServer gm;
        private final Caller caller;
        private final String params;
        private CompletableFuture<JsonElement> asked;
        private String last = "nothing yet";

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
            if (asked == null) {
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
}
