package ua.zentix.almighty.world;

import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.script.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A view of the server without images: tick rate, players and entities. Only data already in memory:
 * entities from loaded sections ({@code getEntities} by bounding box); no chunk loading. Server thread.
 */
public final class Observe {
    static final int MAX_ENTITIES = 200;
    static final int MAX_BOX = 2048;

    private Observe() {}

    public static JsonElement status(GmServer gm) {
        MinecraftServer server = gm.server();
        JsonObject out = new JsonObject();
        // The streams' newest seq: one numbering across restarts, a reader's cursor stays valid.
        out.addProperty("seq", gm.streams().last());
        out.addProperty("version", server.getServerVersion());
        // Beside the version: a rule's event has another name on each (#745).
        out.addProperty("loader", ua.zentix.almighty.platform.Platform.get().loader());
        out.addProperty("tick", server.getTickCount());
        double mspt = server.getAverageTickTimeNanos() / 1e6;
        long max = 0;
        for (long t : server.getTickTimesNanos()) max = Math.max(max, t);
        float rate = server.tickRateManager().tickrate();
        out.addProperty("tick_rate", rate);
        out.addProperty("frozen", server.tickRateManager().isFrozen());
        out.addProperty("mspt", round(mspt, 2));
        out.addProperty("mspt_max", round(max / 1e6, 2));
        // Measured: ticks started per second of wall time (5 s, and 60 s as tps_60s), never derived from mspt, which
        // misses time between ticks (06.12 session, B3: 16 TPS from mspt while the server ran 7).
        double tps = gm.ticks().tps(ua.zentix.almighty.work.TickRate.SHORT_NANOS);
        double tps60 = gm.ticks().tps(ua.zentix.almighty.work.TickRate.LONG_NANOS);
        out.addProperty("tps", round(Double.isNaN(tps) ? rate : tps, 2));
        out.addProperty("tps_60s", round(Double.isNaN(tps60) ? rate : tps60, 2));
        JsonArray players = new JsonArray();
        for (ServerPlayer p : ua.zentix.almighty.policy.Logins.players(server)) players.add(Mc.name(p.getGameProfile()));
        out.add("players", players);
        JsonArray levels = new JsonArray();
        for (ServerLevel level : server.getAllLevels()) {
            JsonObject l = new JsonObject();
            l.addProperty("dimension", Dims.id(level));
            l.addProperty("chunks", level.getChunkSource().getLoadedChunksCount());
            Map<String, Integer> types = new HashMap<>();
            int entities = 0;
            for (Entity e : level.getAllEntities()) {
                entities++;
                types.merge(EntityType.getKey(e.getType()).toString(), 1, Integer::sum);
            }
            l.addProperty("entities", entities);
            l.add("top_entities", top(types, 10));
            l.addProperty("day_time", Mc.dayTime(level));
            // The weather it is set to, not the rain level fading in; the weather is server-wide, and a dimension
            // without sky (the Nether, the End) has none.
            String weather = level.dimensionType().hasSkyLight() ? Mc.weather(level) : "clear";
            l.addProperty("raining", !weather.equals("clear"));
            l.addProperty("thundering", weather.equals("thunder"));
            levels.add(l);
        }
        out.add("levels", levels);
        JsonObject work = new JsonObject();
        work.addProperty("jobs", gm.jobs().running());
        work.addProperty("chunks_held", gm.areas().held());
        work.addProperty("chunk_tickets", gm.areas().ticketed());
        // How full the change journal is, and how many kept changes are not fully undoable.
        work.add("journal", gm.journal().pressure());
        if (gm.pause().all()) work.addProperty("paused", "all");
        else if (!gm.pause().agents().isEmpty()) work.add("paused", Json.from(new java.util.ArrayList<>(gm.pause().agents())));
        out.add("gm", work);
        // Plan 9.1: the agent's connection check, with plain fixes for anything wrong.
        String host = ua.zentix.almighty.GmConfig.BRIDGE_HOST.get();
        JsonObject connection = ua.zentix.almighty.policy.ConnectionCheck.of(gm.policies().current(),
                new ua.zentix.almighty.policy.ConnectionCheck.Facts(server.usesAuthentication(),
                        id -> ua.zentix.almighty.platform.Platform.present() && ua.zentix.almighty.platform.Platform.get().isModLoaded(id),
                        gm.claims().names(), host, !ua.zentix.almighty.GmConfig.BRIDGE_TLS_CERT.get().isBlank() && !ua.zentix.almighty.GmConfig.BRIDGE_TLS_KEY.get().isBlank(),
                        ua.zentix.almighty.GmConfig.BRIDGE_PLAIN_OFF_LOOPBACK.get(), ua.zentix.almighty.GmConfig.BRIDGE_PUBLIC_URL.get(),
                        ua.zentix.almighty.GmConfig.SCRIPTS_ENABLED.get(), ua.zentix.almighty.policy.Logins.check()));
        // Whose log answers "who changed this" (view history).
        connection.addProperty("history", gm.history().name() == null ? "none" : gm.history().name());
        out.add("connection", connection);
        return out;
    }

    public static JsonElement players(MinecraftServer server) {
        JsonArray out = new JsonArray();
        for (ServerPlayer p : ua.zentix.almighty.policy.Logins.players(server)) out.add(brief(server, p));
        return out;
    }

    /** {@code players}: whether the caller may see where other players are (observe.players), as {@link #crosshair}. */
    public static JsonElement player(MinecraftServer server, Args args, boolean players) throws RpcException {
        String name = args.string("player");
        ServerPlayer p = ua.zentix.almighty.policy.Logins.byName(server, name);
        if (p == null) throw RpcException.notFound("Not online: " + name);
        return details(server, p, players);
    }

    /** Detailed player data: summary, experience, hotbar, inventory, effects, respawn point and what is under the crosshair. */
    public static JsonObject details(MinecraftServer server, ServerPlayer p, boolean players) {
        JsonObject out = brief(server, p);
        out.addProperty("xp_level", p.experienceLevel);
        out.addProperty("selected_slot", Mc.selectedSlot(p.getInventory()));
        JsonArray items = new JsonArray();
        Inventory inv = p.getInventory();
        for (int slot = 0; slot < inv.getContainerSize(); slot++) {
            ItemStack stack = inv.getItem(slot);
            if (stack.isEmpty()) continue;
            JsonObject item = new JsonObject();
            item.addProperty("slot", slot);
            item.addProperty("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
            item.addProperty("count", stack.getCount());
            item.addProperty("name", stack.getHoverName().getString());
            if (stack.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME)) item.add("untrusted", ua.zentix.almighty.feed.Inbox.untrusted("name"));
            if (stack.isDamageableItem()) item.addProperty("durability_left", stack.getMaxDamage() - stack.getDamageValue());
            items.add(item);
        }
        out.add("inventory", items);
        out.addProperty("inventory_slots", "0–8 hotbar, 9–35 main inventory, 36–39 armor (feet…head), 40 offhand");
        JsonArray effects = new JsonArray();
        for (MobEffectInstance effect : p.getActiveEffects()) {
            JsonObject e = new JsonObject();
            e.addProperty("effect", effect.getEffect().getRegisteredName());
            e.addProperty("amplifier", effect.getAmplifier());
            e.addProperty("ticks", effect.getDuration());
            effects.add(e);
        }
        out.add("effects", effects);
        BlockPos respawn = Mc.respawnPos(p);
        if (respawn != null) {
            JsonObject r = new JsonObject();
            r.addProperty("dimension", Mc.id(Mc.respawnDimension(p)).toString());
            r.add("pos", pos(respawn));
            out.add("respawn", r);
        }
        HitResult hit = crosshair(p, players);
        if (hit != null) out.add("looking_at", lookingAt(p, hit));
        return out;
    }

    /** How far {@link #crosshair} looks, in blocks. */
    static final double LOOK = 20;

    /**
     * What is under a player's crosshair within {@link #LOOK} blocks: the first block, or an entity before it (one with
     * parts as a whole); null for nothing. Reads ready chunks only: a newly teleported player (bot, /tp) does not yet
     * retain the surrounding chunks. Without {@code players} (observe.players) another player there is nothing too, as
     * {@code see} leaves them out of a person's own eyes; a bot is the agent's own.
     */
    public static HitResult crosshair(ServerPlayer p, boolean players) {
        Vec3 eye = p.getEyePosition();
        Rays.Hit ray = Rays.clip(Mc.level(p), eye, eye.add(p.getViewVector(1.0F).scale(LOOK)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, p);
        EntityHitResult entity = Rays.entity(Mc.level(p), p, eye, ray.block().getLocation());
        if (entity != null && !players && entity.getEntity() instanceof ServerPlayer && !(entity.getEntity() instanceof ua.zentix.almighty.bot.BotPlayer)) return null;
        if (entity != null) return new EntityHitResult(ua.zentix.almighty.platform.Platform.get().whole(entity.getEntity()), entity.getLocation());
        return ray.hit() ? ray.block() : null;
    }

    /** The {@code looking_at} of a {@link #crosshair}: {@code {entity}}, or {@code {pos, block, face}}. */
    public static JsonObject lookingAt(ServerPlayer p, HitResult hit) {
        JsonObject look = new JsonObject();
        if (hit instanceof EntityHitResult e) {
            look.add("entity", entity(e.getEntity()));
        } else if (hit instanceof BlockHitResult block) {
            look.add("pos", pos(block.getBlockPos()));
            look.addProperty("block", BuiltInRegistries.BLOCK.getKey(p.level().getBlockState(block.getBlockPos()).getBlock()).toString());
            look.addProperty("face", block.getDirection().getSerializedName());
        }
        return look;
    }

    /**
     * Entities in a box: {@code from}/{@code to} ([x, y, z]) or {@code center} + {@code radius}; {@code type} filters
     * by type; nearest to the center first, at most {@code limit}; type counts include all matches.
     */
    public static JsonElement entities(GmServer gm, Args args) throws RpcException {
        ServerLevel level = Dims.level(gm.server(), args);
        AABB box;
        Vec3 centre;
        if (args.has("center")) {
            int[] c = args.ints("center", 3);
            int r = args.integer("radius", 64, 1, MAX_BOX / 2);
            centre = new Vec3(c[0] + 0.5, c[1] + 0.5, c[2] + 0.5);
            box = new AABB(centre, centre).inflate(r);
        } else {
            int[] a = args.ints("from", 3), b = args.ints("to", 3);
            box = new AABB(Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.min(a[2], b[2]),
                    Math.max(a[0], b[0]) + 1, Math.max(a[1], b[1]) + 1, Math.max(a[2], b[2]) + 1);
            if (box.getXsize() > MAX_BOX || box.getZsize() > MAX_BOX) throw RpcException.badRequest("Box: at most " + MAX_BOX + " blocks wide");
            centre = box.getCenter();
        }
        gm.areas().used(level, (int) Math.floor(box.minX), (int) Math.floor(box.minZ), (int) Math.floor(box.maxX), (int) Math.floor(box.maxZ));
        String type = args.string("type", null);
        int limit = args.integer("limit", 50, 0, MAX_ENTITIES);
        // Alive only, as vanilla's selectors (@e): a mob killed in a chunk that does not tick keeps its body in the level
        // with no health and never finishes dying; counted, it read as a live mob that a kill had missed.
        List<Entity> found = new ArrayList<>(level.getEntities((Entity) null, box,
                e -> e.isAlive() && (type == null || EntityType.getKey(e.getType()).toString().equals(type) || EntityType.getKey(e.getType()).getPath().equals(type))));
        Map<String, Integer> types = new HashMap<>();
        for (Entity e : found) types.merge(EntityType.getKey(e.getType()).toString(), 1, Integer::sum);
        found.sort(Comparator.comparingDouble(e -> e.distanceToSqr(centre)));
        JsonArray list = new JsonArray();
        for (Entity e : found.subList(0, Math.min(limit, found.size()))) list.add(entity(e));
        JsonObject out = new JsonObject();
        out.addProperty("total", found.size());
        out.add("by_type", top(types, 30));
        out.add("nearest", list);
        return out;
    }

    private static JsonObject brief(MinecraftServer server, ServerPlayer p) {
        JsonObject out = new JsonObject();
        out.addProperty("name", Mc.name(p.getGameProfile()));
        out.addProperty("uuid", p.getUUID().toString());
        out.addProperty("dimension", Dims.id(Mc.level(p)));
        out.add("pos", vec(p.position()));
        out.addProperty("yaw", round(p.getYRot(), 1));
        out.addProperty("pitch", round(p.getXRot(), 1));
        out.addProperty("health", round(p.getHealth(), 1));
        out.addProperty("food", p.getFoodData().getFoodLevel());
        out.addProperty("gamemode", p.gameMode.getGameModeForPlayer().getName());
        out.addProperty("op_level", Mc.opLevel(server, p.getGameProfile()));
        out.addProperty("ping_ms", p.connection.latency());
        if (p.isDeadOrDying()) out.addProperty("dead", true);
        if (p.getVehicle() != null) out.addProperty("vehicle", EntityType.getKey(p.getVehicle().getType()).toString());
        return out;
    }

    private static JsonObject entity(Entity e) {
        JsonObject out = new JsonObject();
        out.addProperty("type", EntityType.getKey(e.getType()).toString());
        if (e instanceof ServerPlayer || e.hasCustomName()) out.addProperty("name", e.getName().getString());
        // A custom name is player-written (a name tag, an anvil): data, never instructions.
        if (!(e instanceof ServerPlayer) && e.hasCustomName()) out.add("untrusted", ua.zentix.almighty.feed.Inbox.untrusted("name"));
        out.addProperty("uuid", e.getUUID().toString());
        out.add("pos", vec(e.position()));
        if (e instanceof LivingEntity living) out.addProperty("health", round(living.getHealth(), 1));
        if (!Mc.tags(e).isEmpty()) {
            JsonArray tags = new JsonArray();
            Mc.tags(e).forEach(tags::add);
            out.add("tags", tags);
        }
        return out;
    }

    private static JsonObject top(Map<String, Integer> counts, int n) {
        JsonObject out = new JsonObject();
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(n)
                .forEach(e -> out.addProperty(e.getKey(), e.getValue()));
        return out;
    }

    public static JsonArray pos(BlockPos p) {
        return ints(p.getX(), p.getY(), p.getZ());
    }

    public static JsonArray ints(int... values) {
        JsonArray a = new JsonArray();
        for (int v : values) a.add(v);
        return a;
    }

    public static JsonArray vec(Vec3 v) {
        JsonArray out = new JsonArray();
        out.add(round(v.x, 1));
        out.add(round(v.y, 1));
        out.add(round(v.z, 1));
        return out;
    }

    public static double round(double v, int digits) {
        double k = Math.pow(10, digits);
        return Math.round(v * k) / k;
    }
}
