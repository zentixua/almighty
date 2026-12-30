package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.AABB;
import ua.zentix.almighty.act.Begun;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Decisions;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.view.MapPicture;
import ua.zentix.almighty.world.Dims;

import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * The {@code picture} method of {@link Api}: a picture on a wall for every player, with nothing installed, as maps in item
 * frames. The maps are the world's own (locked, so nobody's hand redraws them), so it outlives a restart; the frames go up
 * by ordinary {@code summon} lines through {@code command}, whose rights, quotas and undo are theirs.
 */
final class ApiPicture {
    private ApiPicture() {}

    static CompletableFuture<JsonElement> hang(GmServer gm, Args a) throws RpcException {
        MinecraftServer server = gm.server();
        ServerLevel level = Dims.level(server, a);
        int[] at = a.ints("at", 3);
        BlockPos corner = new BlockPos(at[0], at[1], at[2]);
        Direction facing = Direction.byName(a.string("facing"));
        if (facing == null || facing.getAxis().isVertical()) throw RpcException.badRequest("facing: north, south, east or west, the way the picture looks");
        int wide = a.integer("wide", 1, 1, MapPicture.MAX_MAPS);
        // As its viewer sees it: they look against its facing, so to their right is a quarter turn back from it.
        Direction right = facing.getCounterClockWise();
        var who = gm.asker().of(a);
        String path = a.string("picture");
        // The steps after the reading run as the call itself: its caller, change, scope and the approval it runs by.
        Begun begun = Begun.here(server);
        return CompletableFuture.supplyAsync(() -> {
            try {
                MapPicture p = MapPicture.read(gm.fileTree().bytes(path, who), wide);
                return new Read(p, Base64.getEncoder().encodeToString(p.shown().encode()));
            } catch (RpcException e) {
                throw new CompletionException(e);
            }
        }, Mc.ioPool()).thenComposeAsync(read -> gm.onMain(() -> ids(gm, a, level, corner, right, facing, read.picture()))
                .thenComposeAsync(ids -> frames(gm, a, begun, level, corner, right, facing, read, ids), begun), begun);
    }

    /** The picture in map colours and, made off the server thread too, as the answer shows it. */
    private record Read(MapPicture picture, String shown) {}

    /** The maps' ids, row by row; refused where somebody would not see the picture, before anything is made. */
    private static int[][] ids(GmServer gm, Args a, ServerLevel level, BlockPos corner, Direction right, Direction facing, MapPicture p) throws RpcException {
        BlockPos end = corner.relative(right, p.wide - 1).below(p.high - 1);
        gm.gate().zone(a.caller(), a.raw(), Node.BUILD, Dims.id(level),
                new int[]{Math.min(corner.getX(), end.getX()), end.getY(), Math.min(corner.getZ(), end.getZ())},
                new int[]{Math.max(corner.getX(), end.getX()), corner.getY(), Math.max(corner.getZ(), end.getZ())});
        for (int y = 0; y < p.high; y++) {
            for (int x = 0; x < p.wide; x++) {
                BlockPos pos = corner.relative(right, x).below(y);
                LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
                if (chunk == null) throw RpcException.badRequest("Not hung: " + pos.toShortString() + " is not loaded; area prepare it first");
                BlockState state = chunk.getBlockState(pos);
                if (state.canOcclude() && state.isCollisionShapeFullBlock(level, pos)) {
                    throw RpcException.badRequest("Not hung: " + pos.toShortString() + " is inside " + state.getBlock().getName().getString()
                            + ", nobody would see it. at is the free place before the wall; the picture is " + p.wide + " wide and " + p.high + " high");
                }
                if (!level.getEntitiesOfClass(ItemFrame.class, new AABB(pos), f -> f.getDirection() == facing).isEmpty()) {
                    throw RpcException.badRequest("Not hung: at " + pos.toShortString() + " hangs an item frame already; take it down first or pick another place");
                }
            }
        }
        int[][] ids = new int[p.high][p.wide];
        for (int y = 0; y < p.high; y++) {
            for (int x = 0; x < p.wide; x++) {
                MapItemSavedData map = MapItemSavedData.createForClient((byte) 0, true, level.dimension());
                System.arraycopy(p.map(x, y), 0, map.colors, 0, map.colors.length);
                MapId id = level.getFreeMapId();
                level.setMapData(id, map);
                // In memory alone until its frame may go up: only what is dirty reaches the disk.
                map.setDirty(false);
                ids[y][x] = id.id();
            }
        }
        return ids;
    }

    /**
     * The frames, whose {@code command} decides rights, claims and quotas; the maps are the world's to keep only then, so a
     * refusal leaves none. Frames that wait for somebody's yes (202) go up by themselves later, so their maps are kept too.
     */
    private static CompletableFuture<JsonElement> frames(GmServer gm, Args a, Begun begun, ServerLevel level, BlockPos corner, Direction right,
                                                         Direction facing, Read read, int[][] ids) {
        Journal.Change change = begun.change();
        String tag = "picture_" + ids[0][0];
        if (change != null) change.joinsCalls = true;
        CompletableFuture<JsonElement> summoned;
        try {
            summoned = gm.dispatch().invoke(a.caller(), "command", lines(a, level, corner, right, facing, ids, tag));
        } catch (RpcException e) {
            summoned = CompletableFuture.failedFuture(e);
        }
        return summoned.handleAsync((done, e) -> {
            Throwable why = e instanceof CompletionException c && c.getCause() != null ? c.getCause() : e;
            boolean kept = why == null ? Decisions.ranAny(done) : why instanceof RpcException r && r.status() == 202;
            CompletableFuture<Void> settled = CompletableFuture.runAsync(() -> settle(level, ids, kept), gm.server());
            if (why != null) return settled.<JsonElement>thenCompose(v -> CompletableFuture.failedFuture(why));
            if (!kept) {
                return settled.<JsonElement>thenCompose(v -> CompletableFuture.failedFuture(
                        new RpcException(409, "not_hung", "Not hung: " + done.getAsJsonArray().get(0))));
            }
            return settled.<JsonElement>thenApply(v -> answer(read, corner, right, ids, tag, change, done));
        }, begun).thenCompose(out -> out);
    }

    /** The maps become the world's own, kept over a restart, or their colours are let go of. */
    private static void settle(ServerLevel level, int[][] ids, boolean kept) {
        MapItemSavedData blank = MapItemSavedData.createForClient((byte) 0, true, level.dimension());
        for (int[] row : ids) {
            for (int id : row) {
                MapId map = new MapId(id);
                if (!kept) level.setMapData(map, blank);
                MapItemSavedData data = level.getMapData(map);
                if (data != null) data.setDirty(kept);
            }
        }
    }

    private static JsonObject lines(Args a, ServerLevel level, BlockPos corner, Direction right, Direction facing, int[][] ids, String tag) {
        JsonArray lines = new JsonArray();
        for (int y = 0; y < ids.length; y++) {
            for (int x = 0; x < ids[y].length; x++) {
                BlockPos pos = corner.relative(right, x).below(y);
                lines.add("summon glow_item_frame " + pos.getX() + " " + pos.getY() + " " + pos.getZ()
                        + " {block_pos:[I;" + pos.getX() + "," + pos.getY() + "," + pos.getZ() + "],Facing:" + facing.get3DDataValue() + "b,Fixed:1b,Invisible:1b,Tags:[\"" + tag
                        + "\"],Item:{id:\"minecraft:filled_map\",count:1,components:{\"minecraft:map_id\":" + ids[y][x] + "}}}");
            }
        }
        JsonObject out = new JsonObject();
        out.add("commands", lines);
        // Not execute in: below the owner a command that moves is refused where zones or claims guard places.
        out.addProperty("dimension", Dims.id(level));
        for (String k : List.of("for", "ticket", "scope")) if (a.has(k)) out.add(k, a.raw().get(k));
        return out;
    }

    private static JsonObject answer(Read read, BlockPos corner, Direction right, int[][] ids, String tag, Journal.Change change, JsonElement done) {
        MapPicture p = read.picture();
        JsonObject out = new JsonObject();
        int hung = 0;
        for (JsonElement line : done.getAsJsonArray()) {
            JsonObject o = line.getAsJsonObject();
            if (o.get("ok").getAsBoolean()) hung++;
            else if (!out.has("failed")) out.add("failed", o.has("errors") ? o.get("errors") : o);
        }
        out.addProperty("hung", hung);
        out.addProperty("wide", p.wide);
        out.addProperty("high", p.high);
        out.add("from", point(corner));
        out.add("to", point(corner.relative(right, p.wide - 1).below(p.high - 1)));
        JsonArray maps = new JsonArray();
        for (int[] row : ids) {
            JsonArray r = new JsonArray();
            for (int id : row) r.add(id);
            maps.add(r);
        }
        out.add("maps", maps);
        out.addProperty("tag", tag);
        if (change != null) out.addProperty("change", change.id);
        out.addProperty("png_base64", read.shown());
        return out;
    }

    private static JsonArray point(BlockPos p) {
        JsonArray out = new JsonArray();
        out.add(p.getX());
        out.add(p.getY());
        out.add(p.getZ());
        return out;
    }
}
