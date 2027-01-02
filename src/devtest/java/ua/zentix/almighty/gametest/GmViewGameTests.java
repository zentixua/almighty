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
import ua.zentix.almighty.view.PictureMaps;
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

    /** A picture of four by four squares on two by two maps: turned, mirrored or with maps swapped it reads otherwise. */
    private static final String[] SQUARES = {"rbgr", "ggrb", "brrg", "rgbb"};

    /**
     * A picture's maps, placed as each row of the note's table says ({@code every_client}, "A picture"), are what a player
     * looking as that row says sees, the right way round; the same picture gives the same maps again.
     */
    @GameTest(template = "floor", batch = "gm_view_picture", timeoutTicks = 30_000, skyAccess = true)
    public static void aPicturesMapsAreSeenAsTheNoteSays(GameTestHelper h) throws Exception {
        ServerLevel level = h.getLevel();
        Png picture = new Png(64, 64);
        for (int y = 0; y < 64; y++) {
            for (int x = 0; x < 64; x++) picture.set(x, y, switch (SQUARES[y / 16].charAt(x / 16)) { case 'r' -> 0xFF0000; case 'g' -> 0x00FF00; default -> 0x0000FF; });
        }
        String note;
        try (var in = Almighty.class.getResourceAsStream("/data/almighty/almighty/notes/every_client.md")) {
            note = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String line = note.lines().filter(l -> l.startsWith("summon glow_item_frame ")).findFirst().orElseThrow();
        List<String[]> rows = note.lines().filter(l -> l.matches("\\|.*\\| \\d \\| [xz][+-]1 \\| .*")).map(l -> l.split("\\s*\\|\\s*")).collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new));
        check(rows.size() == 6, "a row for each side: " + rows.size());
        // The note's line for a floor read from another side: ItemRotation, the next map to their right, the next row toward them.
        rows.add(new String[] {"", "floor, facing east", "1b,ItemRotation:1", "z+1", "x-1", "-90, 90"});
        rows.add(new String[] {"", "floor, facing south", "1b,ItemRotation:2", "x-1", "z-1", "0, 90"});
        rows.add(new String[] {"", "floor, facing west", "1b,ItemRotation:3", "z-1", "x+1", "90, 90"});
        CompletableFuture<JsonElement> made = GmGameTests.media(h, "media/test/squares.png", picture.encode()).thenCompose(v -> maps(h)),
                again = made.thenCompose(v -> maps(h));
        h.startSequence().thenWaitUntil(() -> inRealTime(again.isDone(), "the maps are made")).thenExecute(() -> {
            JsonObject out = made.join().getAsJsonObject();
            JsonArray maps = out.getAsJsonArray("maps");
            check(out.get("wide").getAsInt() == 2 && out.get("high").getAsInt() == 2 && maps.size() == 2, "two by two: " + maps);
            check(again.join().getAsJsonObject().get("maps").equals(maps), "the same maps again: " + maps + " " + again.join().getAsJsonObject().get("maps"));
            for (String[] row : rows) {
                BlockPos first = new BlockPos(8, 4, 8);
                Direction facing = Direction.from3DDataValue(row[2].charAt(0) - '0');
                JsonObject call = new JsonObject();
                JsonArray lines = new JsonArray();
                Vec3 middle = Vec3.ZERO;
                for (int y = 0; y < 2; y++) {
                    for (int x = 0; x < 2; x++) {
                        BlockPos at = h.absolutePos(step(step(first, row[3], x), row[4], y));
                        middle = middle.add(Vec3.atCenterOf(at).scale(0.25));
                        lines.add(line.replaceFirst("-?\\d+ -?\\d+ -?\\d+", at.getX() + " " + at.getY() + " " + at.getZ()).replace("Facing:2b", "Facing:" + row[2] + "b")
                                .replace("map_id\":12", "map_id\":" + maps.get(y).getAsJsonArray().get(x).getAsInt()));
                    }
                }
                call.add("commands", lines);
                now(GmGameTests.call(h, "command", call));
                String[] look = row[5].split(", ");
                Eye.Camera cam = Eye.Camera.of(middle.add(new Vec3(facing.getStepX(), facing.getStepY(), facing.getStepZ()).scale(2.5)),
                        Float.parseFloat(look[0]), Float.parseFloat(look[1]), 90, 1);
                Png seen = new EyeView(level, cam, 64, 64, 32, null, new JsonObject()).drawAll();
                StringBuilder read = new StringBuilder();
                // The frame's face lies 3 blocks away less its thickness: a map is about 11 of the 64 pixels.
                for (int y = 0; y < 4; y++) {
                    for (int x = 0; x < 4; x++) {
                        int c = seen.get((int) (32 + (x - 1.5) * 5.5), (int) (32 + (y - 1.5) * 5.5));
                        read.append(red(c) ? 'r' : blue(c) ? 'b' : (c >> 8 & 255) > 2 * (c >> 16 & 255) ? 'g' : '?');
                    }
                }
                List<ItemFrame> frames = level.getEntitiesOfClass(ItemFrame.class, new net.minecraft.world.phys.AABB(h.absolutePos(first)).inflate(3));
                check(frames.size() == 4 && frames.stream().allMatch(f -> f.getDirection() == facing), row[1] + ": four frames: " + frames);
                check(read.toString().equals(String.join("", SQUARES)), row[1] + ": seen as " + read);
                frames.forEach(net.minecraft.world.entity.Entity::discard);
            }
            for (JsonElement r : maps) {
                for (JsonElement id : r.getAsJsonArray()) {
                    MapItemSavedData map = level.getMapData(new net.minecraft.world.level.saveddata.maps.MapId(id.getAsInt()));
                    check(map != null && map.locked, "the world has the map, and no hand redraws it");
                }
            }
        }).thenSucceed();
    }

    /** A picture's maps are known again after a restart, and one whose id is somebody's own map by then is made anew. */
    @GameTest(template = "floor", batch = "gm_view_picture_kept")
    public static void aPicturesMapsAreKnownAfterARestart(GameTestHelper h) throws Exception {
        ServerLevel level = h.getLevel();
        Png picture = new Png(8, 8);
        picture.set(1, 1, 0x00FF00);
        var cut = PictureMaps.Cut.of(ua.zentix.almighty.view.MapPicture.read(picture.encode(), 1));
        java.nio.file.Path file = java.nio.file.Files.createTempDirectory("almighty-maps").resolve("maps.json");
        PictureMaps before = new PictureMaps(file);
        int id = before.ids(level, cut, n -> { })[0][0];
        // In the tick that made it: a save of the world in between would have written it and taken the mark away.
        check(level.getMapData(new net.minecraft.world.level.saveddata.maps.MapId(id)).isDirty(), "the next save writes the map");
        before.close();
        PictureMaps after = new PictureMaps(file);
        int again = after.ids(level, cut, n -> check(false, "nothing new is made"))[0][0];
        check(again == id, "the same map: " + id + ", " + again);
        level.setMapData(new net.minecraft.world.level.saveddata.maps.MapId(id), MapItem.getSavedData(redMap(level), level));
        int[] made = {0};
        int other = after.ids(level, cut, n -> made[0] += n)[0][0];
        after.close();
        check(other != id && made[0] == 1, "somebody's own map is not given out: " + other);
        h.succeed();
    }

    private static BlockPos step(BlockPos from, String axis, int times) {
        int by = axis.charAt(1) == '-' ? -times : times;
        return switch (axis.charAt(0)) { case 'x' -> from.offset(by, 0, 0); case 'y' -> from.offset(0, by, 0); default -> from.offset(0, 0, by); };
    }

    private static CompletableFuture<JsonElement> maps(GameTestHelper h) {
        return CompletableFuture.supplyAsync(() -> GmGameTests.call(h, "picture", params("{\"picture\":\"media/test/squares.png\",\"wide\":2}")).join());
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
            // The answer as it is, whatever else it tells of the box.
            read.addProperty("op", "layers");
            JsonArray ops = new JsonArray();
            ops.add(read);
            BuildPlan<String> plan = BuildPlan.parse(ops, s -> s, -64, 319, 1000);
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

    /**
     * {@code contents} shows what containers and signs of a small box hold, by slot, a chest nobody opened with its loot unrolled. Read as
     * {@code data get block} reads it: below the owner not without commands, and a container in another's claim is left out and counted.
     */
    @GameTest(template = "floor", batch = "gm_view_contents", skyAccess = true)
    public static void contentsStandWithTheirBlocks(GameTestHelper h) throws Exception {
        var gm = GmGameTests.gm(h);
        var before = gm.policies().current();
        BlockPos chest = new BlockPos(3, 2, 3), loot = new BlockPos(6, 2, 3), sign = new BlockPos(9, 2, 3), lo = new BlockPos(2, 2, 2), hi = new BlockPos(10, 3, 4);
        h.setBlock(chest, Blocks.CHEST);
        h.setBlock(loot, Blocks.CHEST);
        h.setBlock(sign, Blocks.OAK_SIGN);
        Gt.blockEntity(h, chest, net.minecraft.world.level.block.entity.ChestBlockEntity.class).setItem(4, new ItemStack(Items.DIAMOND, 7));
        Gt.blockEntity(h, loot, net.minecraft.world.level.block.entity.ChestBlockEntity.class).setLootTable(net.minecraft.world.level.storage.loot.BuiltInLootTables.SIMPLE_DUNGEON, 5);
        var server = h.getLevel().getServer();
        BlockPos s = h.absolutePos(sign);
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                "data modify block " + s.getX() + " " + s.getY() + " " + s.getZ() + " front_text.messages[0] set value '\"Keep out\"'");
        JsonObject all = ended(gm, blocks(h, lo, hi, ",\"contents\":true")).getAsJsonObject();
        String told = all.get("contents").toString();
        check(all.getAsJsonArray("contents").size() == 3 && told.contains("{\"4\":\"minecraft:diamond x7\"}") && told.contains("Keep out") && told.contains("chests/simple_dungeon"), "all three: " + told);
        check(!blocks(h, lo, hi, "").join().getAsJsonObject().has("contents"), "only where asked for");
        // A chunk that never ticked has its chests as saved data only.
        var chunk = h.getLevel().getChunkAt(h.absolutePos(chest));
        var kept = chunk.getBlockEntity(h.absolutePos(chest)).saveWithFullMetadata(h.getLevel().registryAccess());
        chunk.removeBlockEntity(h.absolutePos(chest));
        chunk.setBlockEntityNbt(kept);
        check(ended(gm, blocks(h, lo, hi, ",\"contents\":true")).toString().contains("minecraft:diamond x7"), "a chest of a chunk that never ticked");
        check(ended(gm, blocks(h, loot, loot, ",\"contents\":true")).toString().contains("simple_dungeon"), "looked at, the loot is still not rolled");
        refused(() -> blocks(h, lo, hi, ",\"contents\":true,\"find\":[\"chest\"]"), "small enough to write out");
        var alex = GmGameTests.player(h, "vc-alex", java.util.UUID.randomUUID());
        BlockPos a = h.absolutePos(lo), b = h.absolutePos(hi);
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", java.util.UUID.randomUUID());
            var gmCaller = new ua.zentix.almighty.bridge.Caller(ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");
            JsonObject asked = params("{\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"contents\":true,\"for\":\"%s\"}", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ(), GmDecideGameTests.ticket(h, gm, alex, "what is in it"));
            check(ended(gm, gm.dispatch().invoke(gmCaller, "blocks", asked)).toString().contains("minecraft:diamond x7"), "a member reads what a command would tell them");
            ua.zentix.almighty.world.Claims.testSource(new ua.zentix.almighty.world.Claims.Source() {
                public String name() {
                    return "test claims";
                }

                public boolean mayBuild(java.util.UUID player, ServerLevel level, int cx, int cz) {
                    return false;
                }
            });
            JsonObject r = ended(gm, gm.dispatch().invoke(gmCaller, "blocks", asked)).getAsJsonObject();
            check(!r.toString().contains("x7") && r.get("contents_withheld").toString().contains("test claims") && r.getAsJsonObject("contents_withheld").entrySet().stream().mapToInt(e -> e.getValue().getAsInt()).sum() == 2 && r.toString().contains("Keep out"), "the chests of a claim are its owner's to show, a sign is not: " + r);
            // The one who may build there has it read; an admin who may not reads the job, not the chests.
            boolean[] claimed = {false};
            ua.zentix.almighty.world.Claims.testSource(new ua.zentix.almighty.world.Claims.Source() {
                public String name() {
                    return "test claims";
                }

                public boolean mayBuild(java.util.UUID player, ServerLevel level, int cx, int cz) {
                    return !claimed[0];
                }
            });
            long mine = ended(gm, gm.dispatch().invoke(gmCaller, "blocks", asked)).getAsJsonObject().get("id").getAsLong();
            claimed[0] = true;
            var policyThen = gm.policies().current();
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\n[agents.other]\nceiling = \"admin\"\nfloor = \"admin\""));
            var admin = new ua.zentix.almighty.bridge.Caller(ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("other", "o".repeat(32))).get("other"), "test");
            check(!ended(gm, gm.dispatch().invoke(admin, "job", params("{\"id\":%d}", mine))).toString().contains("x7"), "an admin reads through the job what their own look is refused");
            gm.policies().set(policyThen);
            check(ended(gm, gm.dispatch().invoke(gmCaller, "job", params("{\"id\":%d,\"for\":\"%s\"}", mine, asked.get("for").getAsString()))).toString().contains("x7"), "who asked reads it again");
            // As many as one answer holds, each full of full boxes: more than a tick may take, so read one after another.
            var full = new ItemStack(Items.SHULKER_BOX);
            full.set(net.minecraft.core.component.DataComponents.CONTAINER, net.minecraft.world.item.component.ItemContainerContents.fromItems(java.util.Collections.nCopies(27, new ItemStack(Items.DIAMOND, 64))));
            ua.zentix.almighty.world.Claims.testSource(null);
            for (int i = 0; i < 64; i++) {
                BlockPos p = new BlockPos(2 + i % 8, 5 + i / 64, 2 + i / 8);
                h.setBlock(p, Blocks.BARREL);
                var barrel = Gt.blockEntity(h, p, net.minecraft.world.level.block.entity.BarrelBlockEntity.class);
                for (int slot = 0; slot < 27; slot++) barrel.setItem(slot, full.copy());
            }
            BlockPos c = h.absolutePos(new BlockPos(2, 5, 2)), d = h.absolutePos(new BlockPos(9, 5, 9));
            JsonObject heavy = params("{\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"contents\":true,\"for\":\"%s\"}", c.getX(), c.getY(), c.getZ(), d.getX(), d.getY(), d.getZ(), asked.get("for").getAsString());
            JsonObject r0 = ended(gm, gm.dispatch().invoke(gmCaller, "blocks", heavy)).getAsJsonObject();
            check(r0.getAsJsonArray("contents").size() == 64 && r0.get("contents").toString().contains("too_long"), "each is too long to tell whole");
            // A zone's refusal says its own words, and the blocks are told all the same.
            ua.zentix.almighty.world.Claims.testSource(null);
            var open = gm.policies().current();
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse(String.format(java.util.Locale.ROOT, "preset = \"friends\"\nidentity = \"proxy\"\n[zones.quiet]\nfrom = [%d, -64, %d]\nto = [%d, 300, %d]\ndeny = [\"command\"]",
                    a.getX(), a.getZ(), b.getX(), b.getZ())));
            r = ended(gm, gm.dispatch().invoke(gmCaller, "blocks", asked)).getAsJsonObject();
            check(r.has("layers") && r.getAsJsonArray("contents").isEmpty() && r.get("contents_withheld").toString().contains("quiet"), "a zone says its name: " + r.get("contents_withheld"));
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"public\""));
            JsonObject guest = asked.deepCopy();
            guest.remove("for");
            r = ended(gm, gm.dispatch().invoke(gmCaller, "blocks", guest)).getAsJsonObject();
            check(r.has("layers") && r.getAsJsonArray("contents").isEmpty() && r.has("contents_withheld"), "a guest reads blocks, not what they keep: " + r);
        } finally {
            ua.zentix.almighty.world.Claims.testSource(null);
            GmDecideGameTests.restore(h, gm, before);
            server.getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /** {@code with} compares a place with another one or with a saved one, turned too: only what differs, by what stands here and there. */
    @GameTest(template = "floor", batch = "gm_view_compare", timeoutTicks = 30_000, skyAccess = true)
    public static void aPlaceIsComparedWithAnother(GameTestHelper h) {
        BlockPos one = new BlockPos(2, 2, 2), two = new BlockPos(9, 2, 2), size = new BlockPos(2, 1, 3);
        for (BlockPos at : List.of(one, two)) {
            h.setBlock(at, Blocks.GOLD_BLOCK);
            h.setBlock(at.offset(2, 1, 3), Blocks.OAK_LOG);
            h.setBlock(at.offset(1, 0, 1), Blocks.STONE);
        }
        String name = "almighty:test/compared_" + Long.toHexString(System.nanoTime());
        BlockPos a = h.absolutePos(one), b = h.absolutePos(one.offset(size)), t = h.absolutePos(two);
        String to = "\"from\":[" + t.getX() + "," + t.getY() + "," + t.getZ() + "]";
        java.util.function.Function<String, CompletableFuture<JsonElement>> saved = more -> GmGameTests.call(h, "blocks", params("{\"from\":[%d,%d,%d],\"with\":{\"template\":\"%s\"%s}}",
                a.getX(), a.getY(), a.getZ(), name, more));
        List<CompletableFuture<JsonElement>> f = new java.util.ArrayList<>();
        f.add(GmGameTests.call(h, "build", params("{\"wait\":50,\"ops\":[{\"op\":\"save\",\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"template\":\"%s\"}]}",
                a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ(), name)));
        f.add(blocks(h, one, one.offset(size), ",\"with\":{" + to + "}"));
        h.startSequence().thenWaitUntil(() -> inRealTime(f.stream().allMatch(CompletableFuture::isDone), "saved and compared")).thenExecute(() -> {
            JsonObject same = f.get(1).join().getAsJsonObject();
            check(same.get("different").getAsInt() == 0 && same.get("compared").getAsInt() == 24 && same.getAsJsonArray("changes").isEmpty(), "alike: " + same);
            h.setBlock(one, Blocks.DIRT);
            h.setBlock(one.offset(2, 1, 3), Blocks.OAK_LOG.defaultBlockState().setValue(BlockStateProperties.AXIS, Direction.Axis.X));
            f.clear();
            f.add(blocks(h, one, one.offset(size), ",\"with\":{" + to + "}"));
            f.add(blocks(h, one, one.offset(size), ",\"properties\":false,\"with\":{" + to + "}"));
            f.add(saved.apply(""));
            f.add(saved.apply(",\"rotation\":\"180\""));
            // Laid turned and mirrored elsewhere, it is compared the same way.
            BlockPos laid = h.absolutePos(new BlockPos(2, 2, 12));
            String way = ",\"rotation\":\"clockwise_90\",\"mirror\":\"left_right\"";
            GmGameTests.call(h, "build", params("{\"wait\":0,\"ops\":[{\"op\":\"template\",\"origin\":[%d,%d,%d],\"template\":\"%s\"%s}]}", laid.getX(), laid.getY(), laid.getZ(), name, way))
                    .thenAccept(x -> {});
            BlockPos far = new BlockPos(200_000, 2, 0);
            f.add(blocks(h, one, one.offset(size), ",\"with\":{\"from\":[" + far.getX() + ",2,0],\"dimension\":\"minecraft:the_end\"}"));
        }).thenWaitUntil(() -> inRealTime(f.stream().allMatch(CompletableFuture::isDone), "compared")).thenExecute(() -> {
            JsonObject r = f.get(0).join().getAsJsonObject();
            check(r.get("different").getAsInt() == 2 && r.get("changes").toString().contains("{\"here\":\"minecraft:dirt\",\"there\":\"minecraft:gold_block\",\"count\":1,\"at\":[" + Observe.pos(a) + "]}")
                    && r.toString().contains("oak_log[axis=x]"), "a block and a state: " + r);
            check(f.get(1).join().getAsJsonObject().get("different").getAsInt() == 1, "without states the log is the same: " + f.get(1).join());
            check(f.get(2).join().getAsJsonObject().get("changes").equals(r.get("changes")), "a saved place says the same: " + f.get(2).join());
            JsonObject turned = f.get(3).join().getAsJsonObject();
            check(turned.toString().contains("\"here\":\"minecraft:air\"") && turned.get("different").getAsInt() > 2, "turned it is another: " + turned);
            BlockPos laid = h.absolutePos(new BlockPos(2, 2, 12));
            f.add(GmGameTests.call(h, "blocks", params("{\"from\":[%d,%d,%d],\"with\":{\"template\":\"%s\",\"rotation\":\"clockwise_90\",\"mirror\":\"left_right\"}}", laid.getX(), laid.getY(), laid.getZ(), name)));
            JsonObject away = f.get(4).join().getAsJsonObject();
            check(away.get("not_loaded_there").getAsInt() == 24 && away.get("compared").getAsInt() == 0, "what is not loaded is told, not loaded: " + away);
            refused(() -> blocks(h, one, one, ",\"with\":{\"template\":\"" + name + "\"}"), "its own size is the box");
            // Another agent sees that it ran, not what the template holds.
            long id = f.get(2).join().getAsJsonObject().get("id").getAsLong();
            var gm = GmGameTests.gm(h);
            var before = gm.policies().current();
            var other = new ua.zentix.almighty.bridge.Caller(ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("other", "o".repeat(32))).get("other"), "test");
            try {
                gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"public\""));
                f.add(gm.dispatch().invoke(other, "job", params("{\"id\":%d}", id)));
                f.add(gm.dispatch().invoke(other, "jobs", params("{\"detail\":true}")));
            } catch (Exception e) {
                throw new GameTestAssertException(String.valueOf(e));
            } finally {
                gm.policies().set(before);
            }
        }).thenWaitUntil(() -> inRealTime(f.stream().allMatch(CompletableFuture::isDone), "compared turned")).thenExecute(() -> {
            JsonObject turned = f.get(5).join().getAsJsonObject();
            check(turned.get("different").getAsInt() == 0 && turned.get("compared").getAsInt() == 24, "laid turned and mirrored: " + turned);
            // This test's own job alone: the server lists what the tests before it counted, too.
            long id = f.get(2).join().getAsJsonObject().get("id").getAsLong();
            List<JsonElement> listed = f.get(7).join().getAsJsonArray().asList().stream().filter(o -> o.getAsJsonObject().get("id").getAsLong() == id).toList();
            check(listed.size() == 1, "it is listed: " + f.get(7).join());
            for (JsonElement seen : List.of(f.get(6).join(), listed.getFirst())) check(!seen.toString().contains("gold_block"), "another agent reads what the template holds: " + seen);
        }).thenSucceed();
    }

    /** A map without its picture says each column's height and top block; under a ceiling too, and what is not loaded. */
    @GameTest(template = "floor", batch = "gm_view_numbers", timeoutTicks = 30_000, skyAccess = true)
    public static void aMapIsToldInNumbers(GameTestHelper h) {
        h.setBlock(new BlockPos(3, 5, 2), Blocks.GOLD_BLOCK);
        h.setBlock(new BlockPos(4, 5, 2), Blocks.GLASS);
        BlockPos o = h.absolutePos(new BlockPos(2, 1, 2));
        java.util.function.BiFunction<BlockPos, String, CompletableFuture<JsonElement>> map = (at, more) -> GmGameTests.call(h, "map",
                params("{\"from\":[%d,%d],\"to\":[%d,%d],\"image\":false%s}", at.getX(), at.getZ(), at.getX() + 2, at.getZ() + 1, more));
        // A column with nothing in it, as over the void.
        BlockPos gone = o.offset(8, 0, 8);
        java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> held = new java.util.LinkedHashMap<>();
        for (int y = ua.zentix.almighty.platform.Mc.minBuildHeight(h.getLevel()); y <= o.getY(); y++) {
            BlockPos p = new BlockPos(gone.getX(), y, gone.getZ());
            held.put(p, h.getLevel().getBlockState(p));
            h.getLevel().setBlock(p, Blocks.AIR.defaultBlockState(), 2);
        }
        List<CompletableFuture<JsonElement>> f = List.of(map.apply(o, ""), map.apply(o, ",\"below\":" + (o.getY() + 2)), map.apply(o.offset(100_000, 0, 0), ""),
                GmGameTests.call(h, "map", params("{\"center\":[%d,%d],\"size\":1024,\"image\":false}", o.getX(), o.getZ())), map.apply(gone, ""));
        h.startSequence().thenWaitUntil(() -> inRealTime(f.stream().allMatch(CompletableFuture::isDone), "drawn")).thenExecute(() -> {
            JsonObject l = f.get(0).join().getAsJsonObject().getAsJsonObject("legend");
            int floor = o.getY();
            String row = floor + " " + (floor + 4) + " " + floor;
            check(l.getAsJsonArray("heights").size() == 2 && l.getAsJsonArray("heights").get(0).getAsString().equals(row), "the gold stands four above the floor, glass a map looks through: " + l);
            String top = l.getAsJsonArray("top_blocks").get(0).getAsString();
            check(top.length() == 3 && l.getAsJsonObject("palette").get(top.substring(1, 2)).getAsString().equals("minecraft:gold_block") && top.charAt(0) == top.charAt(2), "top blocks: " + l);
            check(f.get(1).join().getAsJsonObject().getAsJsonObject("legend").getAsJsonArray("heights").get(0).getAsString().equals(floor + " " + floor + " " + floor), "under the gold: " + f.get(1).join());
            held.forEach((p, s) -> h.getLevel().setBlock(p, s, 2));
            JsonObject empty = f.get(4).join().getAsJsonObject().getAsJsonObject("legend");
            check(empty.getAsJsonArray("heights").get(0).getAsString().startsWith("- ") && empty.getAsJsonArray("top_blocks").get(0).getAsString().startsWith(".") && !empty.toString().contains("bedrock"),
                    "nothing there is nothing: " + empty);
            check(f.get(2).join().getAsJsonObject().getAsJsonObject("legend").getAsJsonArray("heights").get(0).getAsString().equals("? ? ?"), "not loaded: " + f.get(2).join());
            JsonObject wide = f.get(3).join().getAsJsonObject().getAsJsonObject("legend");
            check(wide.getAsJsonArray("heights").size() == 64 && wide.get("blocks_per_cell").getAsInt() == 16 && wide.toString().length() < 40_000, "a large map keeps to a length: " + wide.toString().length());
        }).thenSucceed();
    }

    /** The answer of a job, driven to its end here. */
    private static JsonElement ended(ua.zentix.almighty.GmServer gm, CompletableFuture<JsonElement> f) {
        long until = System.nanoTime() + 20_000_000_000L;
        while (!f.isDone() && System.nanoTime() < until) {
            gm.jobs().tick(3);
            Thread.onSpinWait();
        }
        check(f.isDone(), "the job is still running");
        return f.join();
    }

    private static void refused(java.util.function.Supplier<CompletableFuture<JsonElement>> call, String why) {
        try {
            call.get();
        } catch (GameTestAssertException e) {
            check(e.getMessage().contains(why), "refused for another reason: " + e.getMessage());
            return;
        }
        throw new GameTestAssertException("taken, though: " + why);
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
