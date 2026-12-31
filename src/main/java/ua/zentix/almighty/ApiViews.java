package ua.zentix.almighty;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bot.Eye;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.view.BlockCount;
import ua.zentix.almighty.view.BlockText;
import ua.zentix.almighty.view.EyeView;
import ua.zentix.almighty.view.MapView;
import ua.zentix.almighty.view.View;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.EntityList;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The views of {@link Api}: {@code see}, {@code look} and {@code map} snapshots (encoded off the server thread).
 */
final class ApiViews {
    private ApiViews() {}

    /**
     * Vision: a bot or player's eyes ({@code name}), any entity ({@code uuid}), or a free camera ({@code at} +
     * {@code yaw}/{@code pitch}). Without an image ({@code image: false}), return immediately; with one, use a snapshot job.
     */
    static CompletableFuture<JsonElement> see(GmServer gm, Args a) throws RpcException {
        MinecraftServer server = gm.server();
        boolean image = a.bool("image", true);
        int width = a.integer("width", 224, 16, EyeView.MAX_WIDTH), height = a.integer("height", 126, 16, EyeView.MAX_HEIGHT);
        double fov = a.number("fov", 70, 10, 150);
        double distance = a.number("distance", 96, 4, EyeView.MAX_DISTANCE);
        int radius = a.integer("radius", 48, 1, 128);
        int sounds = a.integer("sounds_ticks", 100, 0, 20 * 60);
        String name = a.string("name", null), uuid = a.string("uuid", null);
        double[] at = a.has("at") ? numbers(a, "at") : null;
        float yaw = (float) a.number("yaw", 0, -360, 360), pitch = (float) a.number("pitch", 0, -90, 90);
        if ((name != null ? 1 : 0) + (uuid != null ? 1 : 0) + (at != null ? 1 : 0) != 1) throw RpcException.badRequest("see: exactly one of name, uuid or at");
        // A free camera (at) is no one's eyes: without observe.players it lists no players but bots.
        // A player's own eyes (observe.self) see around corners and behind them (the 48-block box): other players
        // there are observe.players too. A bot's eyes are the agent's own, as before.
        boolean ownEyes = name != null ? !gm.bots().isBotName(name) : uuid != null;
        boolean hide = (at != null || ownEyes) && !Api.seesPlayers(gm, a, at != null ? "players seen from a free camera" : "players seen through a player's eyes");
        GmServer.MainCall<Object[]> look = () -> {
            Entity viewer = null;
            ServerLevel level;
            Vec3 eye;
            float y = yaw, p = pitch;
            if (at != null) {
                level = Dims.level(server, a);
                eye = new Vec3(at[0], at[1], at[2]);
            } else {
                if (name != null) {
                    viewer = ua.zentix.almighty.policy.Logins.byName(server, name);
                    if (viewer == null) throw RpcException.notFound("Not online: " + name);
                } else {
                    UUID id = ua.zentix.almighty.platform.Uuids.parse(uuid);
                    if (id == null) throw RpcException.badRequest("uuid: not a UUID: " + uuid);
                    for (ServerLevel l : server.getAllLevels()) if (viewer == null) viewer = l.getEntity(id);
                    if (viewer == null || viewer instanceof ServerPlayer sp && !ua.zentix.almighty.policy.Logins.here(sp)) {
                        throw RpcException.notFound("No loaded entity " + uuid);
                    }
                }
                level = (ServerLevel) viewer.level();
                eye = viewer.getEyePosition();
                y = viewer.getViewYRot(1.0F);
                p = viewer.getViewXRot(1.0F);
            }
            Eye.Camera cam = Eye.Camera.of(eye, y, p, fov, (double) width / height);
            Bot bot = viewer instanceof ServerPlayer sp ? gm.bots().of(sp) : null;
            JsonObject seen = Eye.observe(level, cam, viewer, bot, radius, distance, sounds);
            if (hide) {
                java.util.function.Predicate<JsonObject> player = o -> "minecraft:player".equals(o.has("type") ? o.get("type").getAsString() : null)
                        && !(o.has("name") && gm.bots().isBotName(o.get("name").getAsString()));
                if (seen.get("entities") instanceof com.google.gson.JsonArray list) {
                    com.google.gson.JsonArray kept = new com.google.gson.JsonArray();
                    for (JsonElement e : list) if (!player.test(e.getAsJsonObject())) kept.add(e);
                    seen.add("entities", kept);
                }
                // The first thing on the view ray, too.
                if (seen.get("aim_far") instanceof JsonObject far && far.get("entity") instanceof JsonObject hit && player.test(hit)) {
                    seen.remove("aim_far");
                }
            }
            return new Object[] {level, cam, viewer, seen};
        };
        if (!image) return gm.onMain(() -> (JsonObject) look.run()[3]);
        return view(gm, a, () -> {
            Object[] l = look.run();
            // The picture hides players as the text does (boxes drew every entity).
            return new EyeView((ServerLevel) l[0], (Eye.Camera) l[1], width, height, distance, (Entity) l[2], (JsonObject) l[3],
                    hide ? e -> !(e instanceof ServerPlayer sp) || gm.bots().of(sp) != null : e -> true);
        });
    }

    /** Entities by type and any field ({@link EntityList}): at once, or, where there is much to read, in portions as a job. */
    static CompletableFuture<JsonElement> entities(GmServer gm, Args a) throws RpcException {
        EntityList.Asked asked = EntityList.Asked.of(a);
        if (asked.data()) gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS, "what entities save (data), which names players");
        if (asked.byPlayers()) {
            gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS, "choosing by vehicle, passengers, owner or team, which may be another player's");
        }
        boolean players = Api.seesPlayers(gm, a, "other players among the entities");
        int wait = Api.waitSeconds(a);
        return gm.onMain(() -> {
            // No place and no dimension: everywhere.
            ServerLevel in = asked.box() == null && !a.has("dimension") ? null : Dims.level(gm.server(), a);
            EntityList list = new EntityList(gm.server(), asked, in, players, a.caller().requester(), gm.bots()::isBotName);
            // A rule goes by the answer alone, with nobody to read that some were left out: it would clear a place people stand in.
            if (a.caller().standing() && list.leavesPlayersOut()) {
                gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS, "players among what a rule asks for; name a type without them, such as #minecraft:undead, and no riders or owners");
            }
            if (list.small()) return CompletableFuture.<JsonElement>completedFuture(list.now());
            gm.jobs().admit();
            return gm.await(gm.jobs().submit(list), wait);
        }).thenCompose(answer -> answer);
    }

    /** A box as text ({@link BlockText}), or, where it is too large for that or {@code find} asks for some blocks only, counted as a job ({@link BlockCount}). */
    static CompletableFuture<JsonElement> blocks(GmServer gm, Args a) throws RpcException {
        MinecraftServer server = gm.server();
        int[] from = a.ints("from", 3), to = a.ints("to", 3);
        boolean properties = a.bool("properties", true);
        if (!a.has("find") && BlockText.fits(from, to)) return gm.onMain(() -> BlockText.read(Dims.level(server, a), from, to, properties));
        var wanted = a.has("find") ? BlockCount.wanted(server.registryAccess().lookupOrThrow(Registries.BLOCK), a.strings("find")) : null;
        int wait = Api.waitSeconds(a);
        return gm.onMain(() -> {
            gm.jobs().admit();
            return gm.await(gm.jobs().submit(new BlockCount(Dims.level(server, a), from, to, wanted)), wait);
        }).thenCompose(answer -> answer);
    }

    static double[] numbers(Args a, String name) throws RpcException {
        JsonElement e = a.raw().get(name);
        if (!e.isJsonArray() || e.getAsJsonArray().size() != 3) throw RpcException.badRequest(name + ": [x, y, z]");
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            JsonElement v = e.getAsJsonArray().get(i);
            if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) throw RpcException.badRequest(name + ": [x, y, z] as numbers");
            out[i] = v.getAsDouble();
        }
        return out;
    }

    /** Snapshot job; the image is encoded as PNG off the server thread. */
    static CompletableFuture<JsonElement> view(GmServer gm, Args a, GmServer.MainCall<View> factory) throws RpcException {
        int wait = Api.waitSeconds(a);
        // image: false (map, look) returns the legend and markers only; the picture is dropped, never sent.
        boolean image = a.bool("image", true);
        return gm.onMain(() -> {
            gm.jobs().admit();
            View view = gm.jobs().submit(factory.run());
            if (!image) view.withoutImage();
            return gm.await(view, wait).<JsonElement>thenApplyAsync(result -> view.attach(result.getAsJsonObject()));
        }).thenCompose(answer -> answer);
    }

    /** {@code center} [x, z] and {@code size} (default 128), or {@code from}/{@code to} [x, z]. */
    static MapView map(MinecraftServer server, Args a) throws RpcException {
        ServerLevel level = Dims.level(server, a);
        int x0, z0, sx, sz;
        if (a.has("center")) {
            int[] c = a.ints("center", 2);
            int size = a.integer("size", 128, 1, MapView.MAX_SIDE);
            x0 = c[0] - size / 2;
            z0 = c[1] - size / 2;
            sx = sz = size;
        } else {
            int[] from = a.ints("from", 2), to = a.ints("to", 2);
            x0 = Math.min(from[0], to[0]);
            z0 = Math.min(from[1], to[1]);
            sx = Math.abs(from[0] - to[0]) + 1;
            sz = Math.abs(from[1] - to[1]) + 1;
            if (sx > MapView.MAX_SIDE || sz > MapView.MAX_SIDE) throw RpcException.badRequest("Map: at most " + MapView.MAX_SIDE + " blocks per side");
        }
        Integer below = a.has("below") ? a.integer("below", -2048, 4096) : null;
        return new MapView(level, x0, z0, sx, sz, below);
    }
}
