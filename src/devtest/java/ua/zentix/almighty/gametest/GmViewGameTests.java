package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Eye;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.building.BuildPlan;
import ua.zentix.almighty.view.BlockCount;
import ua.zentix.almighty.view.EyeView;
import ua.zentix.almighty.view.Png;
import ua.zentix.almighty.world.Observe;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static ua.zentix.almighty.gametest.GmGameTests.inRealTime;
import static ua.zentix.almighty.gametest.GmGameTests.now;
import static ua.zentix.almighty.gametest.GmGameTests.params;

import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * What the eye view shows of vanilla content a player sees (game 07.12): a filled map on an item frame is drawn as its
 * picture, also on an invisible frame (a screen of maps on invisible, fixed frames once looked black); a frame holding
 * any other item keeps today's look (a box when visible, nothing when invisible); the picture is oriented as vanilla
 * draws it (not mirrored, turned by the frame's rotation). A box of blocks as text.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmViewGameTests {
    private GmViewGameTests() {}

    /** A map whose every texel is bright red. */
    private static ItemStack redMap(ServerLevel level) {
        ItemStack map = MapItem.create(level, 0, 0, (byte) 0, false, false);
        MapItemSavedData data = MapItem.getSavedData(map, level);
        Arrays.fill(data.colors, (byte) (MapColor.COLOR_RED.id * 4 + 2));
        return map;
    }

    /** A map whose left half (u below 64) is red and right half blue: a mirrored or turned picture shows. */
    private static ItemStack halvesMap(ServerLevel level) {
        ItemStack map = MapItem.create(level, 0, 0, (byte) 0, false, false);
        MapItemSavedData data = MapItem.getSavedData(map, level);
        for (int i = 0; i < data.colors.length; i++) {
            data.colors[i] = (byte) ((i % 128 < 64 ? MapColor.COLOR_RED.id : MapColor.COLOR_BLUE.id) * 4 + 2);
        }
        return map;
    }

    private static ItemFrame frame(GameTestHelper h, BlockPos at, ItemStack item, boolean invisible) {
        ItemFrame f = new ItemFrame(h.getLevel(), h.absolutePos(at), Direction.NORTH);
        f.setItem(item);
        f.setInvisible(invisible);
        h.getLevel().addFreshEntity(f);
        return f;
    }

    /** The colour at a pixel beside the crosshair, looking south at the frame's centre from 3 blocks. */
    private static int seen(GameTestHelper h, int x) {
        return seen(h, x, 14);
    }

    /** The colour at column {@code px} of 32 (the map spans about 14 to 18 from there: the field of view is vertical), on the frame's middle row. */
    private static int seen(GameTestHelper h, int x, int px) {
        Vec3 eye = Vec3.atCenterOf(h.absolutePos(new BlockPos(x, 3, 4)));
        Eye.Camera cam = Eye.Camera.of(eye, 0, 0, 70, 32.0 / 18);
        Png png = new EyeView(h.getLevel(), cam, 32, 18, 32, null, new JsonObject()).drawAll();
        return png.get(px, 8);
    }

    private static boolean blue(int c) {
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        return b > 24 && b > 2 * r && b > g;
    }

    private static boolean red(int c) {
        int r = c >> 16 & 255, g = c >> 8 & 255, b = c & 255;
        // The hue, not the brightness: a map takes the light where it hangs, which differs between test worlds.
        return r > 24 && r > 2 * g && r > 2 * b;
    }

    @GameTest(template = "floor", batch = "gm_view_maps", timeoutTicks = 200, skyAccess = true)
    public static void eyeViewDrawsMapsOnFramesInvisibleOnesToo(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        // Three walls of stone, a frame on the north face of each.
        for (int x : new int[] {2, 6, 10}) {
            for (int y = 2; y <= 4; y++) h.setBlock(new BlockPos(x, y, 8), Blocks.STONE);
        }
        check(!red(seen(h, 2)), "the bare wall is not red");
        ItemFrame invisible = frame(h, new BlockPos(2, 3, 7), redMap(level), true);
        ItemFrame visible = frame(h, new BlockPos(6, 3, 7), redMap(level), false);
        ItemFrame other = frame(h, new BlockPos(10, 3, 7), new ItemStack(Items.DIAMOND), false);
        try {
            int a = seen(h, 2), b = seen(h, 6), c = seen(h, 10);
            check(red(a), "a map on an invisible frame is drawn: " + Integer.toHexString(a));
            check(red(b), "a map on a visible frame is drawn: " + Integer.toHexString(b));
            check(!red(c), "a frame with another item keeps its box: " + Integer.toHexString(c));
            // Orientation: at rotation 0 the map's left half is on the viewer's left, as a player sees it (not mirrored);
            // two steps (180 degrees) put it on the right.
            visible.setItem(halvesMap(level));
            int left = seen(h, 6, 15), right = seen(h, 6, 17);
            check(red(left) && blue(right), "rotation 0: red left, blue right: " + Integer.toHexString(left) + " " + Integer.toHexString(right));
            visible.setRotation(2);
            left = seen(h, 6, 15);
            right = seen(h, 6, 17);
            check(blue(left) && red(right), "rotation 2: blue left, red right: " + Integer.toHexString(left) + " " + Integer.toHexString(right));
            h.succeed();
        } finally {
            invisible.discard();
            visible.discard();
            other.discard();
        }
    }

    /**
     * A picture hung on a wall is what a player there sees, the right way round, kept by the world, and gone with its
     * undo; where a block would hide it nothing is hung and the answer says so.
     */
    @GameTest(template = "floor", batch = "gm_view_picture", timeoutTicks = 30_000, skyAccess = true)
    public static void aPictureHangsAsItsViewerSeesIt(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        for (int x = 4; x <= 8; x++) for (int y = 2; y <= 4; y++) h.setBlock(new BlockPos(x, y, 8), Blocks.STONE);
        // Two maps of one colour each, red left and blue right for who looks south at it: the east is on their left.
        Png picture = new Png(64, 32);
        for (int y = 0; y < 32; y++) for (int x = 0; x < 64; x++) picture.set(x, y, x < 32 ? 0xFF0000 : 0x0000FF);
        now(GmGameTests.call(h, "file", params("{\"action\":\"write\",\"path\":\"media/test/halves.png\",\"text\":{\"base64\":\"%s\"}}",
                java.util.Base64.getEncoder().encodeToString(picture.encode()))));
        CompletableFuture<JsonElement> hidden = hang(h, new BlockPos(6, 3, 8)), hung = hang(h, new BlockPos(6, 3, 7));
        h.startSequence().thenWaitUntil(() -> inRealTime(hidden.isDone() && hung.isDone(), "the picture is hung")).thenExecute(() -> {
            String refused = hidden.handle((v, e) -> e == null ? "hung" : String.valueOf(e.getCause() == null ? e : e.getCause())).join();
            check(refused.contains("Not hung") && refused.contains("inside Stone"), "in a wall: " + refused);
            JsonObject out = hung.join().getAsJsonObject();
            check(out.get("hung").getAsInt() == 2 && !out.has("failed") && out.get("high").getAsInt() == 1, "two maps: " + out);
            check(red(seen(h, 6)) && blue(seen(h, 5)), "red on the viewer's left, blue on the right: "
                    + Integer.toHexString(seen(h, 6)) + " " + Integer.toHexString(seen(h, 5)));
            int id = out.getAsJsonArray("maps").get(0).getAsJsonArray().get(0).getAsInt();
            MapItemSavedData map = level.getMapData(new net.minecraft.world.level.saveddata.maps.MapId(id));
            check(map != null && map.locked && map.isDirty(), "the world keeps the map, and no hand redraws it");
            now(GmGameTests.call(h, "undo", params("{\"change\":%d}", out.get("change").getAsLong())));
            check(level.getEntitiesOfClass(ItemFrame.class, new net.minecraft.world.phys.AABB(h.absolutePos(new BlockPos(6, 3, 7))).inflate(2)).isEmpty(),
                    "its undo takes the frames down");
        }).thenSucceed();
    }

    private static CompletableFuture<JsonElement> hang(GameTestHelper h, BlockPos at) {
        return GmGameTests.call(h, "picture", params("{\"picture\":\"media/test/halves.png\",\"at\":%s,\"facing\":\"north\",\"wide\":2}",
                GmGameTests.json(h.absolutePos(at))));
    }

    private static CompletableFuture<JsonElement> blocks(GameTestHelper h, BlockPos a, BlockPos b, String more) {
        BlockPos lo = h.absolutePos(a), hi = h.absolutePos(b);
        return GmGameTests.call(h, "blocks", params("{\"from\":[%d,%d,%d],\"to\":[%d,%d,%d]%s}",
                lo.getX(), lo.getY(), lo.getZ(), hi.getX(), hi.getY(), hi.getZ(), more));
    }

    /**
     * A box as text is what stands there, and {@code build} takes it back: layers alike are written once ({@code times}),
     * and a box of more kinds of blocks than ASCII has signs for is read all the same.
     */
    @GameTest(template = "floor", batch = "gm_view_blocks", timeoutTicks = 200, skyAccess = true)
    public static void aBoxAsTextIsBuiltBackAsItWas(GameTestHelper h) {
        BlockPos lo = new BlockPos(1, 2, 1), hi = new BlockPos(12, 7, 10);
        List<BlockState> kinds = BuiltInRegistries.BLOCK.stream().map(Block::defaultBlockState)
                .filter(s -> !s.isAir() && !s.hasBlockEntity() && s.getFluidState().isEmpty() && s.isCollisionShapeFullBlock(h.getLevel(), BlockPos.ZERO)
                        && !(s.getBlock() instanceof FallingBlock)).limit(120).toList();
        check(kinds.size() == 120, "blocks to choose from: " + kinds.size());
        for (int n = 0; n < 120; n++) h.setBlock(lo.offset(n % 12, 0, n / 12), kinds.get(n));
        for (int y = 1; y <= 4; y++) h.setBlock(lo.offset(3, y, 4), Blocks.STONE);
        JsonObject read = now(blocks(h, lo, hi, "")).getAsJsonObject();
        check(read.getAsJsonObject("palette").size() == 120, "every kind has a sign of its own: " + read.getAsJsonObject("palette").size());
        JsonArray layers = read.getAsJsonArray("layers");
        check(layers.size() == 3 && !layers.get(0).getAsJsonObject().has("times") && layers.get(1).getAsJsonObject().get("times").getAsInt() == 4
                && layers.get(2).getAsJsonObject().get("y").getAsInt() == h.absolutePos(hi).getY(), "the floor, the post, the air above: " + layers);
        try {
            BuildPlan<String> plan = BuildPlan.parse(JsonParser.parseString("[{\"op\":\"layers\",\"origin\":" + read.get("origin") + ",\"palette\":" + read.get("palette")
                    + ",\"layers\":" + layers + "}]").getAsJsonArray(), s -> s, -64, 319, 1000);
            check(plan.size() == 124, "the build of it: " + plan.size());
            BuildPlan.Placement<String> at = new BuildPlan.Placement<>();
            while (plan.next(at)) {
                String there = BlockStateParser.serialize(h.getLevel().getBlockState(new BlockPos(at.x, at.y, at.z)));
                check(there.equals(at.block), "at " + at.x + " " + at.y + " " + at.z + " stands " + there + ", read as " + at.block);
            }
        } catch (RpcException e) {
            throw new GameTestAssertException("the text is no plan: " + e.getMessage());
        }
        h.succeed();
    }

    /**
     * {@code find} says how many of the blocks it names stand in a box and where, by id, state or tag, beyond a text's size
     * and across chunks; the box's edges count, what is outside does not, and a chunk that is not loaded is told, not loaded.
     */
    @GameTest(template = "floor", batch = "gm_view_find", timeoutTicks = 30_000, skyAccess = true)
    public static void blocksAreFoundInALargeBox(GameTestHelper h) {
        BlockPos lo = new BlockPos(0, 3, 0), hi = new BlockPos(20, 12, 20);
        h.setBlock(lo, Blocks.GOLD_BLOCK);
        h.setBlock(hi, Blocks.GOLD_BLOCK);
        h.setBlock(hi.above(), Blocks.GOLD_BLOCK);
        h.setBlock(new BlockPos(18, 5, 3), Blocks.OAK_LOG.defaultBlockState().setValue(BlockStateProperties.AXIS, Direction.Axis.X));
        h.setBlock(new BlockPos(18, 6, 3), Blocks.OAK_LOG);
        ServerLevel level = h.getLevel();
        BlockPos far = new BlockPos(100_000, 3, 0);
        CompletableFuture<JsonElement> named = blocks(h, lo, hi, ",\"find\":[\"gold_block\",\"oak_log[axis=x]\"]"), tagged = blocks(h, lo, hi, ",\"find\":[\"#minecraft:logs\"]"),
                // 160 blocks wide: too large for a text.
                counted = blocks(h, lo, hi.offset(139, 0, 0), ""), unloaded = blocks(h, far, far.offset(159, 0, 0), "");
        h.startSequence().thenWaitUntil(() -> inRealTime(named.isDone() && tagged.isDone() && counted.isDone() && unloaded.isDone(), "the counts are ready")).thenExecute(() -> {
            JsonObject found = found(named), gold = found.getAsJsonObject("minecraft:gold_block");
            check(gold.get("count").getAsInt() == 2 && gold.getAsJsonArray("at").contains(Observe.pos(h.absolutePos(lo))) && gold.getAsJsonArray("at").contains(Observe.pos(h.absolutePos(hi)))
                    && !gold.has("more"), "both ends of the box: " + found);
            check(found.getAsJsonObject("minecraft:oak_log").get("count").getAsInt() == 1, "one log lies along x: " + found);
            check(found(tagged).getAsJsonObject("minecraft:oak_log").get("count").getAsInt() == 2, "a tag takes both: " + tagged.join());
            check(found(counted).get("minecraft:gold_block").getAsInt() >= 2 && !found(counted).has("minecraft:air"), "counted by block: " + counted.join());
            check(unloaded.join().getAsJsonObject().get("chunks_not_loaded").getAsInt() >= 10 && found(unloaded).isEmpty(), "what is not loaded is told: " + unloaded.join());
            BlockPos there = h.absolutePos(far);
            check(level.getChunkSource().getChunkNow(there.getX() >> 4, there.getZ() >> 4) == null, "and not loaded for it");
            try {
                BlockCount.wanted(level.registryAccess().lookupOrThrow(Registries.BLOCK), List.of("no_such_block"));
                throw new GameTestAssertException("an unknown block is refused");
            } catch (RpcException e) {
                check(e.getMessage().contains("no_such_block"), e.getMessage());
            }
        }).thenSucceed();
    }

    private static JsonObject found(CompletableFuture<JsonElement> count) {
        return count.join().getAsJsonObject().getAsJsonObject("blocks");
    }

    /** Only the water on the way colours what is behind it: from just under the surface a ceiling high above it is hardly blue. */
    @GameTest(template = "floor", batch = "gm_view_water", timeoutTicks = 200, skyAccess = true)
    public static void airAboveWaterIsNotWater(GameTestHelper h) {
        h.setBlock(new BlockPos(6, 2, 6), Blocks.WATER);
        for (int x = 4; x <= 8; x++) for (int z = 4; z <= 8; z++) h.setBlock(new BlockPos(x, 13, z), Blocks.QUARTZ_BLOCK);
        h.setBlock(new BlockPos(6, 12, 7), Blocks.GLOWSTONE);
        Vec3 eye = Vec3.atCenterOf(h.absolutePos(new BlockPos(6, 2, 6)));
        int c = new EyeView(h.getLevel(), Eye.Camera.of(eye, 0, -90, 30, 1), 16, 16, 32, null, new JsonObject()).drawAll().get(3, 8);
        check((c & 255) - (c >> 16 & 255) < 90, "the white ceiling is seen, not the sea: " + Integer.toHexString(c));
        h.succeed();
    }
}
