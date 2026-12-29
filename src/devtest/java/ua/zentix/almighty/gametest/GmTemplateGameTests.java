package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.inRealTime;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/** A place saved as a vanilla structure template and put back by a build (ops {@code save} and {@code template}). */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmTemplateGameTests {
    private GmTemplateGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static CompletableFuture<JsonElement> build(GameTestHelper h, Caller by, String ops) {
        try {
            return gm(h).dispatch().invoke(by, "build", params("{\"ops\":[%s],\"wait\":50}", ops));
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static JsonObject done(CompletableFuture<JsonElement> f) {
        inRealTime(f.isDone(), "the build is still running");
        JsonObject r = f.join().getAsJsonObject();
        check(r.get("state").getAsString().equals("done"), "build: " + r);
        return r;
    }

    private static RpcException refusal(CompletableFuture<JsonElement> f) {
        check(f.isCompletedExceptionally(), "it was allowed");
        return (RpcException) f.exceptionNow();
    }

    private static String xyz(BlockPos p) {
        return "[" + p.getX() + "," + p.getY() + "," + p.getZ() + "]";
    }

    private static String save(GameTestHelper h, BlockPos a, BlockPos b, String name) {
        return "{\"op\":\"save\",\"from\":" + xyz(h.absolutePos(a)) + ",\"to\":" + xyz(h.absolutePos(b)) + ",\"template\":\"" + name + "\"}";
    }

    private static String template(GameTestHelper h, BlockPos origin, String name) {
        return "{\"op\":\"template\",\"origin\":" + xyz(h.absolutePos(origin)) + ",\"template\":\"" + name + "\"}";
    }

    private static String name(String of) {
        return String.format(Locale.ROOT, "almighty:test/%s_%x", of, System.nanoTime());
    }

    private static void delete(GameTestHelper h, String name) {
        var server = h.getLevel().getServer();
        ResourceLocation id = ResourceLocation.parse(name);
        try {
            java.nio.file.Files.deleteIfExists(Mc.templateFile(server, id));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        Mc.templates(server).remove(id);
    }

    /** The build's chunks and their ring, loaded by the test (tests.md: background loading cannot keep up). */
    private static void load(GameTestHelper h) {
        BlockPos a = h.absolutePos(new BlockPos(0, 0, 0)), b = h.absolutePos(new BlockPos(16, 0, 16));
        for (int x = (Math.min(a.getX(), b.getX()) >> 4) - 1; x <= (Math.max(a.getX(), b.getX()) >> 4) + 1; x++) {
            for (int z = (Math.min(a.getZ(), b.getZ()) >> 4) - 1; z <= (Math.max(a.getZ(), b.getZ()) >> 4) + 1; z++) h.getLevel().getChunk(x, z);
        }
    }

    private static List<BlockState> states(GameTestHelper h, BlockPos a, BlockPos b) {
        List<BlockState> out = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(a, b)) out.add(h.getBlockState(p));
        return out;
    }

    private static List<ItemEntity> items(GameTestHelper h, BlockPos a) {
        return h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(h.absolutePos(a)).inflate(12));
    }

    /**
     * A room is saved, wrecked and put back: exactly the blocks that differ are written, a full chest full again and a
     * torch and a vine back though they are written before the blocks they hang on; nothing drops. It is one change like
     * any build's, so an undo brings the wreck back. What the template leaves out (an entity) is said.
     */
    @GameTest(template = "floor", batch = "gm_template", timeoutTicks = 30_000, skyAccess = true)
    public static void aSavedPlaceComesBackWhereItDiffers(GameTestHelper h) {
        load(h);
        BlockPos lo = new BlockPos(2, 2, 2), hi = new BlockPos(6, 4, 6);
        BlockPos wall = new BlockPos(3, 3, 3), post = new BlockPos(3, 2, 5), robbed = new BlockPos(4, 2, 5), kept = new BlockPos(5, 2, 5),
                gold = new BlockPos(5, 4, 5), door = new BlockPos(6, 2, 6);
        String name = name("room");
        String p = "{\"op\":\"set\",\"pos\":%s,\"block\":\"%s\"}";
        String room = String.join(",", List.of(
                String.format(p, xyz(h.absolutePos(wall)), "stone"), String.format(p, xyz(h.absolutePos(wall.west())), "wall_torch[facing=west]"),
                String.format(p, xyz(h.absolutePos(post)), "stone"), String.format(p, xyz(h.absolutePos(post.west())), "vine[east=true]"),
                String.format(p, xyz(h.absolutePos(robbed)), "chest"), String.format(p, xyz(h.absolutePos(kept)), "barrel"),
                String.format(p, xyz(h.absolutePos(door)), "oak_door[half=lower]"), String.format(p, xyz(h.absolutePos(door.above())), "oak_door[half=upper]")));
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(build(h, Caller.INTERNAL, room));
        AtomicReference<List<BlockState>> before = new AtomicReference<>(), wreck = new AtomicReference<>();
        var marker = h.spawn(Gt.MARKER, 5, 3, 3);
        h.startSequence()
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    Gt.blockEntity(h, robbed, ChestBlockEntity.class).setItem(0, new ItemStack(Items.DIAMOND, 3));
                    before.set(states(h, lo, hi));
                    check(h.getBlockState(wall.west()).is(Blocks.WALL_TORCH) && h.getBlockState(post.west()).is(Blocks.VINE), "the room stands");
                    f.set(build(h, Caller.INTERNAL, save(h, hi, lo, name)));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    JsonObject r = done(f.get());
                    JsonObject saved = r.getAsJsonArray("saved").get(0).getAsJsonObject();
                    check(saved.get("template").getAsString().equals(name) && saved.get("origin").toString().equals(xyz(h.absolutePos(lo)))
                            && saved.has("entities_left_out") && saved.get("entities_left_out").getAsInt() == 1, "what was saved: " + r);
                    check(r.get("changed").getAsInt() == 0 && states(h, lo, hi).equals(before.get()), "a save writes nothing: " + r);
                    check(java.nio.file.Files.exists(Mc.templateFile(h.getLevel().getServer(), ResourceLocation.parse(name))), "it is vanilla's file");
                    // Never over a template that is there: nothing would bring that one back.
                    check(refusal(build(h, Caller.INTERNAL, save(h, lo, hi, name))).status() == 409, "the same name again");
                    marker.discard();
                    Gt.blockEntity(h, robbed, ChestBlockEntity.class).clearContent();
                    for (BlockPos gone : List.of(wall, post, door)) h.setBlock(gone, Blocks.AIR);
                    h.setBlock(gold, Blocks.GOLD_BLOCK);
                    check(h.getBlockState(wall.west()).isAir() && h.getBlockState(post.west()).isAir() && h.getBlockState(door.above()).isAir(), "wrecked");
                    items(h, robbed).forEach(net.minecraft.world.entity.Entity::discard);
                    wreck.set(states(h, lo, hi));
                    f.set(build(h, Caller.INTERNAL, template(h, lo, name)));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    JsonObject r = done(f.get());
                    check(states(h, lo, hi).equals(before.get()), "every block is as it was saved: " + states(h, lo, hi));
                    // Wall, torch, post, vine, chest, gold and both halves of the door; the barrel and the air stay untouched.
                    check(r.get("changed").getAsInt() == 8 && r.has("unchanged") && r.get("unchanged").getAsInt() == 5 * 3 * 5 - 8, "only what differs: " + r);
                    ItemStack back = Gt.blockEntity(h, robbed, ChestBlockEntity.class).getItem(0);
                    check(back.is(Items.DIAMOND) && back.getCount() == 3, "the chest is full again: " + back);
                    check(items(h, robbed).isEmpty(), "nothing dropped: " + items(h, robbed));
                    f.set(GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":50}", r.get("change").getAsLong())));
                })
                .thenWaitUntil(() -> inRealTime(f.get().isDone(), "the undo is still running"))
                .thenExecute(() -> {
                    JsonObject r = f.get().join().getAsJsonObject().getAsJsonObject("job");
                    check(r.get("state").getAsString().equals("done") && !r.has("conflicts") && states(h, lo, hi).equals(wreck.get()), "the undo brings the wreck back: " + r);
                    check(Gt.blockEntity(h, robbed, ChestBlockEntity.class).isEmpty(), "with the chest empty");
                    delete(h, name);
                })
                .thenSucceed();
    }

    /**
     * Below the owner a template lays down blocks without the data they were saved with (a chest's items would be made
     * twice), and says so; a block nobody but the owner builds refuses it whole, as in any build. A name nobody saved and
     * one no file may have are said.
     */
    @GameTest(template = "floor", batch = "gm_template_rights", timeoutTicks = 30_000, skyAccess = true)
    public static void belowTheOwnerATemplateBringsNoData(GameTestHelper h) throws Exception {
        load(h);
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        BlockPos chest = new BlockPos(3, 2, 3), command = new BlockPos(3, 2, 5);
        h.setBlock(chest, Blocks.CHEST);
        Gt.blockEntity(h, chest, ChestBlockEntity.class).setItem(0, new ItemStack(Items.DIAMOND, 3));
        h.setBlock(command, Blocks.COMMAND_BLOCK);
        String chests = name("chest"), commands = name("command");
        check(refusal(build(h, Caller.INTERNAL, template(h, chest, chests))).status() == 404, "nothing saved yet");
        check(refusal(build(h, Caller.INTERNAL, save(h, chest, chest, "No Name"))).status() == 400, "not a name");
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(
                build(h, Caller.INTERNAL, save(h, chest, chest, chests) + "," + save(h, command, command, commands)));
        h.startSequence()
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    try {
                        gm.policies().set(Policy.parse("preset = \"friends\""));
                        check(refusal(build(h, GM, template(h, command, commands))).code().equals("policy"), "a command block is the owner's to build");
                        f.set(build(h, GM, template(h, chest, chests) + "," + template(h, chest.above(), chests)));
                    } catch (Policy.Invalid e) {
                        throw new GameTestAssertException(e.getMessage());
                    }
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    gm.policies().set(before);
                    JsonObject r = done(f.get());
                    check(r.get("changed").getAsInt() == 1 && r.has("data_left_out") && r.get("data_left_out").getAsInt() == 1, "one new chest, without its data: " + r);
                    check(Gt.blockEntity(h, chest, ChestBlockEntity.class).getItem(0).getCount() == 3, "the chest that stands keeps its items");
                    check(Gt.blockEntity(h, chest.above(), ChestBlockEntity.class).isEmpty(), "the new one is empty");
                    delete(h, chests);
                    delete(h, commands);
                })
                .thenSucceed();
    }
}
