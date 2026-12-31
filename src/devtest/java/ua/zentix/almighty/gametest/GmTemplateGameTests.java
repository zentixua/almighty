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
import net.minecraft.world.level.block.Block;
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
import static ua.zentix.almighty.gametest.GmGameTests.json;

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

    private static String save(GameTestHelper h, BlockPos a, BlockPos b, String name) {
        return "{\"op\":\"save\",\"from\":" + json(h.absolutePos(a)) + ",\"to\":" + json(h.absolutePos(b)) + ",\"template\":\"" + name + "\"}";
    }

    private static String template(GameTestHelper h, BlockPos origin, String name) {
        return "{\"op\":\"template\",\"origin\":" + json(h.absolutePos(origin)) + ",\"template\":\"" + name + "\"}";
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
                String.format(p, json(h.absolutePos(wall)), "stone"), String.format(p, json(h.absolutePos(wall.west())), "wall_torch[facing=west]"),
                String.format(p, json(h.absolutePos(post)), "stone"), String.format(p, json(h.absolutePos(post.west())), "vine[east=true]"),
                String.format(p, json(h.absolutePos(robbed)), "chest"), String.format(p, json(h.absolutePos(kept)), "barrel"),
                String.format(p, json(h.absolutePos(door)), "oak_door[half=lower]"), String.format(p, json(h.absolutePos(door.above())), "oak_door[half=upper]")));
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(build(h, Caller.INTERNAL, room));
        // Beside the saved box: a player's torch, hung since on a block the template takes away.
        BlockPos since = new BlockPos(2, 4, 3), torch = since.west();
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
                    check(saved.get("template").getAsString().equals(name) && saved.get("origin").toString().equals(json(h.absolutePos(lo)))
                            && saved.has("entities_left_out") && saved.get("entities_left_out").getAsInt() == 1, "what was saved: " + r);
                    check(r.get("changed").getAsInt() == 0 && states(h, lo, hi).equals(before.get()), "a save writes nothing: " + r);
                    check(java.nio.file.Files.exists(Mc.templateFile(h.getLevel().getServer(), ResourceLocation.parse(name))), "it is vanilla's file");
                    // Never over a template that is there: nothing would bring that one back.
                    check(refusal(build(h, Caller.INTERNAL, save(h, lo, hi, name))).status() == 409, "the same name again");
                    marker.discard();
                    Gt.blockEntity(h, robbed, ChestBlockEntity.class).clearContent();
                    for (BlockPos gone : List.of(wall, post, door)) h.setBlock(gone, Blocks.AIR);
                    h.setBlock(gold, Blocks.GOLD_BLOCK);
                    h.setBlock(since, Blocks.STONE);
                    h.setBlock(torch, Blocks.WALL_TORCH.defaultBlockState().setValue(net.minecraft.world.level.block.WallTorchBlock.FACING, net.minecraft.core.Direction.WEST));
                    check(h.getBlockState(wall.west()).isAir() && h.getBlockState(post.west()).isAir() && h.getBlockState(door.above()).isAir(), "wrecked");
                    items(h, robbed).forEach(net.minecraft.world.entity.Entity::discard);
                    wreck.set(states(h, lo, hi));
                    f.set(build(h, Caller.INTERNAL, template(h, lo, name)));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    JsonObject r = done(f.get());
                    check(states(h, lo, hi).equals(before.get()), "every block is as it was saved: " + states(h, lo, hi));
                    // Wall, torch, post, vine, chest, gold, the stone since and both halves of the door; the barrel and the air stay untouched.
                    check(r.get("changed").getAsInt() == 9 && r.has("unchanged") && r.get("unchanged").getAsInt() == 5 * 3 * 5 - 9, "only what differs: " + r);
                    ItemStack back = Gt.blockEntity(h, robbed, ChestBlockEntity.class).getItem(0);
                    check(back.is(Items.DIAMOND) && back.getCount() == 3, "the chest is full again: " + back);
                    // Only the torch beside the box, as when its wall is mined: no undo of this build would bring it back.
                    check(h.getBlockState(torch).isAir() && items(h, robbed).size() == 1 && items(h, robbed).get(0).getItem().is(Items.TORCH),
                            "what dropped: " + items(h, robbed));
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
     * A template mirrored and turned stands as vanilla's own {@code /place template} lays it down, its lowest corner at the origin,
     * and holds together: no stair, chest or door in it would take another shape from its neighbours.
     */
    @GameTest(template = "floor", batch = "gm_template_turned", timeoutTicks = 30_000, skyAccess = true)
    public static void aTemplateIsTurnedAsVanillaTurnsIt(GameTestHelper h) {
        load(h);
        String name = name("turned"), p = "{\"op\":\"set\",\"pos\":%s,\"block\":\"%s\"}";
        BlockPos lo = new BlockPos(6, 2, 6), far = new BlockPos(3, 1, 3);
        List<String> room = new ArrayList<>();
        java.util.function.BiConsumer<BlockPos, String> set = (at, block) -> room.add(String.format(p, json(h.absolutePos(lo.offset(at))), block));
        // A ring of stairs looking in and one looking out: outer and inner corners, each side of them, facing every way.
        for (int i = 0; i < 4; i++) for (int y = 0; y < 2; y++) {
            boolean in = y == 0;
            if (i < 3) {
                set.accept(new BlockPos(i, y, 0), "oak_stairs[facing=" + (in ? "south" : "north") + "]");
                set.accept(new BlockPos(3, y, i), "oak_stairs[facing=" + (in ? "west" : "east") + "]");
                set.accept(new BlockPos(3 - i, y, 3), "oak_stairs[facing=" + (in ? "north" : "south") + "]");
                set.accept(new BlockPos(0, y, 3 - i), "oak_stairs[facing=" + (in ? "east" : "west") + "]");
            }
        }
        set.accept(new BlockPos(1, 0, 1), "chest[facing=north,type=left]");
        set.accept(new BlockPos(2, 0, 1), "chest[facing=north,type=right]");
        set.accept(new BlockPos(1, 0, 2), "oak_door[facing=south,half=lower,hinge=right]");
        set.accept(new BlockPos(1, 1, 2), "oak_door[facing=south,half=upper,hinge=right]");
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(build(h, Caller.INTERNAL, String.join(",", room)));
        var shape = net.minecraft.world.level.block.state.properties.BlockStateProperties.STAIRS_SHAPE;
        var half = net.minecraft.world.level.block.state.properties.BlockStateProperties.CHEST_TYPE;
        var seq = h.startSequence()
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    check(states(h, lo, lo.offset(far)).stream().filter(b -> b.hasProperty(shape)).map(b -> b.getValue(shape)).distinct().count() >= 3, "corners in it: " + states(h, lo, lo.offset(far)));
                    check(states(h, lo, lo.offset(far)).stream().filter(b -> b.hasProperty(half) && b.getValue(half) != net.minecraft.world.level.block.state.properties.ChestType.SINGLE).count() == 2,
                            "a double chest in it: " + states(h, lo, lo.offset(far)));
                    f.set(build(h, Caller.INTERNAL, save(h, lo, lo.offset(far), name)));
                })
                .thenWaitUntil(() -> done(f.get()));
        BlockPos ours = new BlockPos(1, 2, 1), theirs = new BlockPos(11, 2, 11);
        for (var way : List.of(List.of("none", "none"), List.of("clockwise_90", "none"), List.of("none", "front_back"), List.of("none", "left_right"),
                List.of("180", "front_back"), List.of("counterclockwise_90", "left_right"))) {
            seq = seq.thenExecute(() -> {
                String laid = template(h, ours, name);
                f.set(build(h, Caller.INTERNAL, laid.substring(0, laid.length() - 1) + ",\"rotation\":\"" + way.get(0) + "\",\"mirror\":\"" + way.get(1) + "\"}"));
            }).thenWaitUntil(() -> done(f.get())).thenExecute(() -> {
                var server = h.getLevel().getServer();
                var settings = new net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings()
                        .setRotation(java.util.Arrays.stream(net.minecraft.world.level.block.Rotation.values()).filter(r -> r.getSerializedName().equals(way.get(0))).findFirst().orElseThrow())
                        .setMirror(java.util.Arrays.stream(net.minecraft.world.level.block.Mirror.values()).filter(m -> m.getSerializedName().equals(way.get(1))).findFirst().orElseThrow());
                var box = Mc.templates(server).get(ResourceLocation.parse(name)).orElseThrow().getBoundingBox(settings, BlockPos.ZERO);
                BlockPos at = h.absolutePos(theirs).offset(-box.minX(), 0, -box.minZ());
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withLevel(h.getLevel()).withSuppressedOutput(),
                        String.format(Locale.ROOT, "place template %s %d %d %d %s %s", name, at.getX(), at.getY(), at.getZ(), way.get(0), way.get(1)));
                int blocks = 0;
                for (BlockPos b : BlockPos.betweenClosed(BlockPos.ZERO, far)) {
                    BlockState mine = h.getBlockState(ours.offset(b)), vanilla = h.getBlockState(theirs.offset(b));
                    // Vanilla's own mirror breaks a double chest apart on Fabric (MC-134110).
                    check(mine.equals(vanilla) || mine.is(Blocks.CHEST) && vanilla.is(Blocks.CHEST), way + " at " + b + ": " + mine + " but vanilla " + vanilla);
                    check(Block.updateFromNeighbourShapes(mine, h.getLevel(), h.absolutePos(ours.offset(b))).equals(mine), way + " at " + b + ": " + mine + " does not fit its neighbours");
                    if (!mine.isAir()) blocks++;
                }
                check(blocks == 28, "all of it: " + blocks);
                for (BlockPos corner : List.of(ours, theirs)) for (BlockPos b : BlockPos.betweenClosed(corner, corner.offset(far))) {
                    h.getLevel().setBlock(h.absolutePos(b), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS);
                }
            });
        }
        seq.thenExecute(() -> {
            check(refusal(build(h, Caller.INTERNAL, template(h, ours, name).replace("}", ",\"rotation\":\"left\"}"))).status() == 400, "a rotation vanilla has no name for");
            delete(h, name);
        }).thenSucceed();
    }

    /** A save or template op that asks for the entities too. */
    private static String withEntities(String op) {
        return op.substring(0, op.length() - 1) + ",\"entities\":true}";
    }

    private static List<net.minecraft.world.entity.Entity> entities(GameTestHelper h, BlockPos corner, int size) {
        BlockPos at = h.absolutePos(corner);
        return h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, AABB.encapsulatingFullBlocks(at, at.offset(size, 3, size)),
                e -> e.isAlive() && !(e instanceof ItemEntity) && !(e instanceof net.minecraft.world.entity.player.Player));
    }

    /**
     * A place saved with its entities comes back with them, mirrored and turned as its blocks are: a frame looks the way of the
     * torch beside it, with its item, a stand wears what it wore. What stands there already gets no twin, and the undo takes
     * away what was laid.
     */
    @GameTest(template = "floor", batch = "gm_template_with_entities", timeoutTicks = 30_000, skyAccess = true)
    public static void entitiesComeBackWithTheirPlace(GameTestHelper h) {
        load(h);
        String name = name("gallery");
        BlockPos lo = new BlockPos(1, 2, 1), wall = lo.offset(2, 1, 0), to = new BlockPos(9, 2, 9);
        h.setBlock(wall, Blocks.STONE);
        h.setBlock(wall.below(), Blocks.STONE);
        var facing = net.minecraft.world.level.block.WallTorchBlock.FACING;
        h.setBlock(wall.west().below(), Blocks.WALL_TORCH.defaultBlockState().setValue(facing, net.minecraft.core.Direction.WEST));
        var frame = new net.minecraft.world.entity.decoration.ItemFrame(h.getLevel(), h.absolutePos(wall.west()), net.minecraft.core.Direction.WEST);
        frame.setItem(new ItemStack(Items.DIAMOND));
        h.getLevel().addFreshEntity(frame);
        var stand = h.spawn(net.minecraft.world.entity.EntityType.ARMOR_STAND, lo.offset(0, 0, 2));
        stand.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        stand.addTag("almighty.c1");
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(build(h, Caller.INTERNAL, withEntities(save(h, lo, lo.offset(2, 1, 2), name))));
        String laid = withEntities(template(h, to, name)), turned = laid.substring(0, laid.length() - 1) + ",\"rotation\":\"clockwise_90\",\"mirror\":\"front_back\"}";
        long[] change = {0};
        h.startSequence()
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    JsonObject saved = done(f.get()).getAsJsonArray("saved").get(0).getAsJsonObject();
                    check(saved.toString().contains("\"entities\":2") && !saved.has("entities_left_out"), "both are saved: " + saved);
                    f.set(build(h, Caller.INTERNAL, turned));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    JsonObject r = done(f.get());
                    change[0] = r.get("change").getAsLong();
                    var there = entities(h, to, 3);
                    check(r.toString().contains("\"entities\":2") && there.size() == 2, "both are laid: " + r + " " + there);
                    BlockPos torch = null;
                    for (BlockPos b : BlockPos.betweenClosed(to, to.offset(2, 1, 2))) if (h.getBlockState(b).is(Blocks.WALL_TORCH)) torch = b.immutable();
                    for (var e : there) {
                        if (e instanceof net.minecraft.world.entity.decoration.ItemFrame hung) {
                            check(torch != null && hung.getDirection() == h.getBlockState(torch).getValue(facing) && hung.getPos().equals(h.absolutePos(torch.above())) && hung.survives()
                                    && hung.getItem().is(Items.DIAMOND), "the frame hangs over the torch: " + hung + " " + hung.getDirection() + " torch " + torch);
                        } else if (e instanceof net.minecraft.world.entity.LivingEntity worn) {
                            check(worn.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).is(Items.IRON_HELMET) && !Mc.tags(worn).contains("almighty.c1"), "the stand: " + worn);
                        }
                    }
                    check(entities(h, lo, 3).size() == 2, "the place saved keeps its own");
                    f.set(build(h, Caller.INTERNAL, turned));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    JsonObject r = done(f.get());
                    check(!r.has("entities") && r.toString().contains("\"entities_standing\":2") && entities(h, to, 3).size() == 2, "no twins: " + r);
                    f.set(GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":50}", change[0])));
                })
                .thenWaitUntil(() -> inRealTime(f.get().isDone(), "the undo is still running"))
                .thenExecute(() -> {
                    check(entities(h, to, 3).isEmpty() && entities(h, lo, 3).size() == 2 && h.getBlockState(to).isAir(), "undone: " + f.get().join() + " " + entities(h, to, 3));
                    check(items(h, to).isEmpty(), "and nothing dropped: " + items(h, to));
                    delete(h, name);
                })
                .thenSucceed();
    }

    /** Laying an entity down is summoning it: below the owner what a summon may not bring, a template may not either. */
    @GameTest(template = "floor", batch = "gm_template_entity_rights", timeoutTicks = 30_000, skyAccess = true)
    public static void aTemplatesEntitiesAreSummonsToTheRights(GameTestHelper h) throws Exception {
        load(h);
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        String armed = name("armed"), plain = name("plain");
        BlockPos one = new BlockPos(3, 2, 3), two = new BlockPos(6, 2, 3), to = new BlockPos(10, 2, 10);
        h.spawn(net.minecraft.world.entity.EntityType.COMMAND_BLOCK_MINECART, one);
        h.spawn(net.minecraft.world.entity.EntityType.ARMOR_STAND, two);
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(
                build(h, Caller.INTERNAL, withEntities(save(h, one, one, armed)) + "," + withEntities(save(h, two, two, plain))));
        h.startSequence()
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    try {
                        gm.policies().set(Policy.parse("preset = \"friends\""));
                        f.set(build(h, GM, withEntities(template(h, to, armed))));
                    } catch (Policy.Invalid e) {
                        throw new GameTestAssertException(e.getMessage());
                    }
                })
                .thenWaitUntil(() -> check(f.get().isDone(), "not answered yet"))
                .thenExecute(() -> {
                    RpcException why = refusal(f.get());
                    check(why.code().equals("policy") && entities(h, to, 1).isEmpty(), "a command block on wheels: " + why.getMessage());
                    f.set(build(h, GM, withEntities(template(h, to, plain))));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    gm.policies().set(before);
                    check(done(f.get()).has("entities") && entities(h, to, 1).size() == 1, "a bare stand is fine: " + done(f.get()));
                    delete(h, armed);
                    delete(h, plain);
                })
                .thenSucceed();
    }

    /** A place far from everyone: its entities come with their riders, and the undo takes them once their chunks are loaded again. */
    @GameTest(template = "floor", batch = "gm_template_entities_far", timeoutTicks = 200_000, skyAccess = true)
    public static void entitiesFarAwayComeAndGoWithTheirRiders(GameTestHelper h) {
        load(h);
        String name = name("riders");
        BlockPos one = new BlockPos(3, 2, 3), far = new BlockPos(6003, 2, 6003);
        var cart = h.spawn(net.minecraft.world.entity.EntityType.MINECART, one);
        var stand = h.spawn(net.minecraft.world.entity.EntityType.ARMOR_STAND, one);
        check(stand.startRiding(cart, true), "it rides");
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(build(h, Caller.INTERNAL, withEntities(save(h, one, one, name))));
        long[] change = {0};
        h.startSequence()
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    check(done(f.get()).toString().contains("\"entities\":1"), "the rider is its mount's: " + done(f.get()));
                    f.set(build(h, Caller.INTERNAL, withEntities(template(h, far, name))));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    check(done(f.get()).toString().contains("\"entities\":1"), "laid: " + done(f.get()));
                    change[0] = done(f.get()).get("change").getAsLong();
                })
                .thenWaitUntil(() -> inRealTime(entities(h, far, 2).isEmpty(), "its chunk is still loaded"))
                .thenExecute(() -> f.set(GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":50}", change[0]))))
                .thenWaitUntil(() -> inRealTime(f.get().isDone(), "the undo is still running"))
                .thenExecute(() -> {
                    JsonObject en = f.get().join().getAsJsonObject().getAsJsonObject("entities");
                    check(en.get("removed").getAsInt() == 2 && !en.has("missing"), "the cart and its rider: " + f.get().join());
                    delete(h, name);
                })
                .thenSucceed();
    }

    /** #856: a saved box's entities are counted in the portion that ends it, not with every other box's in one tick at the end. */
    @GameTest(template = "floor", batch = "gm_template_entities", timeoutTicks = 30_000, skyAccess = true)
    public static void eachSavedBoxIsCountedAsItEnds(GameTestHelper h) {
        load(h);
        // 1 ms per job clock reading: a few portions a tick.
        ua.zentix.almighty.work.Ticks.testClock(true);
        BlockPos one = new BlockPos(3, 2, 3);
        String first = name("one"), second = name("many");
        var marker = h.spawn(Gt.MARKER, 3, 3, 3);
        CompletableFuture<JsonElement> f = build(h, Caller.INTERNAL, save(h, one, one.above(), first) + "," + save(h, new BlockPos(6, 2, 0), new BlockPos(15, 11, 15), second));
        h.startSequence()
                .thenWaitUntil(() -> check(gm(h).jobs().describe().get(0).getAsJsonObject().get("done").getAsLong() > 2, "nothing read yet"))
                .thenExecute(() -> {
                    check(!f.isDone(), "the second box is still being read");
                    marker.discard();
                    ua.zentix.almighty.work.Ticks.testClock(false);
                })
                .thenWaitUntil(() -> done(f))
                .thenExecute(() -> {
                    var saved = done(f).getAsJsonArray("saved");
                    delete(h, first);
                    delete(h, second);
                    check(saved.get(0).getAsJsonObject().has("entities_left_out"), "counted while it was there: " + saved);
                })
                .thenSucceed();
    }

    /**
     * Chunks load by the clock: ticks that race past (/tick sprint, this very test server) do not end a build's wait for them.
     * Here thousands go by before the first chunk can come, since it needs the server thread.
     */
    @GameTest(template = "floor", batch = "gm_build_ticks_race", timeoutTicks = 200_000, skyAccess = true)
    public static void racingTicksDoNotEndAWaitForChunks(GameTestHelper h) {
        BlockPos far = h.absolutePos(new BlockPos(3, 2, 3)).offset(3000, 0, 3000);
        CompletableFuture<JsonElement> f = build(h, Caller.INTERNAL, "{\"op\":\"set\",\"pos\":" + json(far) + ",\"block\":\"stone\"}");
        for (int i = 0; i < 3000; i++) gm(h).jobs().tick(0);
        h.startSequence()
                .thenWaitUntil(() -> done(f))
                .thenExecute(() -> check(done(f).get("changed").getAsInt() == 1, "built once its chunks were there: " + done(f)))
                .thenSucceed();
    }

    private static final long SEED = 42;

    private static void unopened(GameTestHelper h, BlockPos p, String what) {
        ChestBlockEntity chest = Gt.blockEntity(h, p, ChestBlockEntity.class);
        check(net.minecraft.world.level.storage.loot.BuiltInLootTables.SIMPLE_DUNGEON.equals(chest.getLootTable()) && chest.getLootTableSeed() == SEED,
                what + ": the loot is still to be rolled, not " + chest.getLootTable() + " " + chest.getLootTableSeed());
    }

    /**
     * The loot of a chest nobody has opened stays unrolled, with its table and its seed: when the place is saved, laid down
     * again, and when a build or a command over the chest is undone. Laid down by a change, such a chest is the change's until
     * somebody opens it.
     */
    @GameTest(template = "floor", batch = "gm_template_loot", timeoutTicks = 30_000, skyAccess = true)
    public static void anUnopenedChestKeepsItsLootUnrolled(GameTestHelper h) {
        load(h);
        BlockPos chest = new BlockPos(3, 2, 3), copy = new BlockPos(6, 2, 3), opened = new BlockPos(9, 2, 3);
        String name = name("loot");
        h.setBlock(chest, Blocks.CHEST);
        Gt.blockEntity(h, chest, ChestBlockEntity.class).setLootTable(net.minecraft.world.level.storage.loot.BuiltInLootTables.SIMPLE_DUNGEON, SEED);
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(build(h, Caller.INTERNAL, save(h, chest, chest, name)));
        Runnable undo = () -> f.set(GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":50}", f.get().join().getAsJsonObject().get("change").getAsLong())));
        java.util.function.Supplier<JsonObject> undone = () -> {
            inRealTime(f.get().isDone(), "the undo is still running");
            JsonObject r = f.get().join().getAsJsonObject().getAsJsonObject("job");
            check(r != null && r.get("state").getAsString().equals("done"), "undo: " + f.get().join());
            return r;
        };
        h.startSequence()
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    unopened(h, chest, "saved");
                    f.set(build(h, Caller.INTERNAL, template(h, copy, name) + "," + template(h, opened, name)));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    unopened(h, copy, "laid down");
                    check(!Gt.blockEntity(h, opened, ChestBlockEntity.class).isEmpty(), "somebody looks into the other one");
                    undo.run();
                })
                .thenWaitUntil(undone::get)
                .thenExecute(() -> {
                    JsonObject r = undone.get();
                    check(h.getBlockState(copy).isAir() && r.get("conflicts").getAsInt() == 1 && h.getBlockState(opened).is(Blocks.CHEST),
                            "the unopened one goes, the opened one stays: " + r);
                    f.set(build(h, Caller.INTERNAL, "{\"op\":\"set\",\"pos\":" + json(h.absolutePos(chest)) + ",\"block\":\"stone\"}"));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    check(h.getBlockState(chest).is(Blocks.STONE), "built over");
                    undo.run();
                })
                .thenWaitUntil(undone::get)
                .thenExecute(() -> {
                    unopened(h, chest, "a build over it undone");
                    BlockPos at = h.absolutePos(chest);
                    f.set(GmGameTests.call(h, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\"]}", at.getX(), at.getY(), at.getZ())));
                })
                .thenWaitUntil(() -> inRealTime(f.get().isDone(), "the command is still running"))
                .thenExecute(() -> {
                    check(h.getBlockState(chest).is(Blocks.STONE), "a command over it");
                    long change = gm(h).journal().list(1).get(0).getAsJsonObject().get("id").getAsLong();
                    f.set(GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":50}", change)));
                })
                .thenWaitUntil(undone::get)
                .thenExecute(() -> {
                    unopened(h, chest, "a command over it undone");
                    check(items(h, chest).isEmpty(), "no loot spilt: " + items(h, chest));
                    delete(h, name);
                })
                .thenSucceed();
    }

    /**
     * A template's rails on a slope stay while the rest is laid: each holds on to a block at its own height, on either side,
     * so one of them is laid before it (#859, as an undo's), and a powered rail looks for it as it is laid. Vines too, which
     * hear only what changes their shape: a template's own writes never do.
     */
    @GameTest(template = "floor", batch = "gm_template_slope", timeoutTicks = 30_000, skyAccess = true)
    public static void aTemplatesRailWaitsForItsSlope(GameTestHelper h) {
        load(h);
        BlockPos lo = new BlockPos(2, 2, 2), hi = new BlockPos(9, 4, 5), slope = new BlockPos(4, 3, 3), wall = new BlockPos(7, 3, 3);
        String name = name("slope");
        var shape = net.minecraft.world.level.block.PoweredRailBlock.SHAPE;
        for (BlockPos p : BlockPos.betweenClosed(lo, new BlockPos(9, 2, 5))) h.getLevel().setBlock(h.absolutePos(p), Blocks.STONE.defaultBlockState(), 2);
        for (BlockPos p : List.of(slope, wall)) h.getLevel().setBlock(h.absolutePos(p), Blocks.STONE.defaultBlockState(), 2);
        h.getLevel().setBlock(h.absolutePos(slope.above()), Blocks.POWERED_RAIL.defaultBlockState().setValue(shape, net.minecraft.world.level.block.state.properties.RailShape.EAST_WEST), 2);
        h.getLevel().setBlock(h.absolutePos(slope.west()), Blocks.POWERED_RAIL.defaultBlockState().setValue(shape, net.minecraft.world.level.block.state.properties.RailShape.ASCENDING_EAST), 2);
        h.getLevel().setBlock(h.absolutePos(slope.east()), Blocks.POWERED_RAIL.defaultBlockState().setValue(shape, net.minecraft.world.level.block.state.properties.RailShape.ASCENDING_WEST), 2);
        h.getLevel().setBlock(h.absolutePos(wall.west()), Blocks.VINE.defaultBlockState().setValue(net.minecraft.world.level.block.VineBlock.EAST, true), 2);
        h.getLevel().setBlock(h.absolutePos(wall.east()), Blocks.VINE.defaultBlockState().setValue(net.minecraft.world.level.block.VineBlock.WEST, true), 2);
        List<BlockState> before = states(h, lo, hi);
        check(h.getBlockState(slope.west()).getValue(shape).getSerializedName().equals("ascending_east")
                && h.getBlockState(slope.east()).getValue(shape).getSerializedName().equals("ascending_west"), "the slope stands: " + before);
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(build(h, Caller.INTERNAL, save(h, lo, hi, name)));
        h.startSequence()
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    for (BlockPos p : BlockPos.betweenClosed(lo, hi)) h.getLevel().setBlock(h.absolutePos(p), Blocks.AIR.defaultBlockState(), 2 | 16 | 32);
                    items(h, slope).forEach(net.minecraft.world.entity.Entity::discard);
                    f.set(build(h, Caller.INTERNAL, template(h, lo, name)));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    check(states(h, lo, hi).equals(before), "as it was saved: " + states(h, lo, hi) + ", was " + before);
                    check(items(h, slope).isEmpty(), "nothing dropped: " + items(h, slope));
                    delete(h, name);
                })
                .thenSucceed();
    }

    /**
     * What a template laid has heard its neighbours before the build's next operation is done: a fence joins the one set
     * beside it, and a save in the same build finds it joined.
     */
    @GameTest(template = "floor", batch = "gm_template_then", timeoutTicks = 30_000, skyAccess = true)
    public static void aSaveFindsATemplateSettled(GameTestHelper h) {
        load(h);
        BlockPos post = new BlockPos(2, 2, 2), laid = new BlockPos(2, 2, 6), copy = new BlockPos(2, 2, 10);
        String one = name("post"), both = name("joined");
        var east = net.minecraft.world.level.block.FenceBlock.EAST;
        h.setBlock(post, Blocks.OAK_FENCE);
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(build(h, Caller.INTERNAL, save(h, post, post, one)));
        h.startSequence()
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> f.set(build(h, Caller.INTERNAL, template(h, laid, one)
                        + ",{\"op\":\"set\",\"pos\":" + json(h.absolutePos(laid.east())) + ",\"block\":\"oak_fence[west=true]\"},"
                        + save(h, laid, laid.east(), both))))
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    check(h.getBlockState(laid).getValue(east), "joined: " + h.getBlockState(laid));
                    f.set(build(h, Caller.INTERNAL, template(h, copy, both)));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    check(h.getBlockState(copy).getValue(east), "saved as it stood, joined: " + h.getBlockState(copy));
                    delete(h, one);
                    delete(h, both);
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
        BlockPos furnace = new BlockPos(5, 2, 3);
        h.setBlock(furnace, Blocks.FURNACE);
        String furnaces = name("furnace");
        String chests = name("chest"), commands = name("command");
        check(refusal(build(h, Caller.INTERNAL, template(h, chest, chests))).status() == 404, "nothing saved yet");
        check(refusal(build(h, Caller.INTERNAL, save(h, chest, chest, "No Name"))).status() == 400, "not a name");
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>(
                build(h, Caller.INTERNAL, save(h, chest, chest, chests) + "," + save(h, command, command, commands) + "," + save(h, furnace, furnace, furnaces)));
        h.startSequence()
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    // Smelting since: the same block in another state, with something in it.
                    h.setBlock(furnace, Blocks.FURNACE.defaultBlockState().setValue(net.minecraft.world.level.block.FurnaceBlock.LIT, true));
                    Gt.blockEntity(h, furnace, net.minecraft.world.level.block.entity.FurnaceBlockEntity.class).setItem(2, new ItemStack(Items.IRON_INGOT, 5));
                    try {
                        gm.policies().set(Policy.parse("preset = \"friends\""));
                        check(refusal(build(h, GM, template(h, command, commands))).code().equals("policy"), "a command block is the owner's to build");
                        f.set(build(h, GM, template(h, chest, chests) + "," + template(h, chest.above(), chests) + "," + template(h, furnace, furnaces)));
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
                    check(Gt.blockEntity(h, furnace, net.minecraft.world.level.block.entity.FurnaceBlockEntity.class).getItem(2).getCount() == 5, "a furnace lit since is not emptied");
                    delete(h, commands);
                    delete(h, furnaces);
                })
                .thenSucceed();
    }

    /** A cancelled save leaves no template, and its name is free: the place is saved under it by the next call. */
    @GameTest(template = "floor", batch = "gm_template_cancel", timeoutTicks = 30_000, skyAccess = true)
    public static void aCancelledSaveLeavesItsNameFree(GameTestHelper h) {
        load(h);
        BlockPos lo = new BlockPos(1, 1, 1), hi = new BlockPos(12, 8, 12);
        String name = name("cancel");
        var server = h.getLevel().getServer();
        JsonObject started = GmGameTests.call(h, "build", params("{\"ops\":[%s],\"wait\":0}", save(h, lo, hi, name))).join().getAsJsonObject();
        JsonObject cancelled = GmGameTests.call(h, "cancel", params("{\"id\":%d}", started.get("id").getAsLong())).join().getAsJsonObject();
        check(cancelled.get("state").getAsString().equals("cancelled") && !cancelled.has("saved"), "cancelled: " + cancelled);
        AtomicReference<CompletableFuture<JsonElement>> f = new AtomicReference<>();
        h.startSequence()
                .thenIdle(20)
                .thenExecute(() -> {
                    check(!java.nio.file.Files.exists(Mc.templateFile(server, ResourceLocation.parse(name))), "no file");
                    f.set(build(h, Caller.INTERNAL, save(h, lo, hi, name)));
                })
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> f.set(build(h, Caller.INTERNAL, template(h, lo, name))))
                .thenWaitUntil(() -> done(f.get()))
                .thenExecute(() -> {
                    check(done(f.get()).get("changed").getAsInt() == 0, "found, and nothing differs: " + done(f.get()));
                    delete(h, name);
                })
                .thenSucceed();
    }
}
