package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.world.Observe;

import java.util.Arrays;
import java.util.Set;

/**
 * {@code walk_to}: the way of going is chosen as the step starts: in creative flight ({@link FlyTo}), in a vehicle or on a
 * mount that does not walk ({@link Ride}), else on the bot's own feet or its mount's ({@link Walk}). Each names, tick by tick, the movement keys it wants held.
 * On foot and in flight it owns them all ({@link Controls#steer}), or one left down by an earlier step would carry the bot
 * off; in a saddle such a key stays down: a pilot may hold the climb while the step steers.
 */
final class WalkTo implements Steps.Walking {
    /**
     * What was asked.
     *
     * @param point where to; its height is NaN when none was named. Null: to {@code whom}
     * @param whom a player or an entity, wherever they go meanwhile
     * @param follow stay with them until {@code maxTicks}
     */
    record Order(Vec3 point, Steps.Target whom, boolean follow, boolean sprint, double within, int maxTicks) {}

    private Order order;
    private Steps.Walking way;

    WalkTo(Order order) {
        this.order = order;
    }

    static Steps.Walking parse(Args a) throws RpcException {
        boolean follow = a.bool("follow", false), sprint = a.bool("sprint", false);
        int maxTicks = a.integer("max_ticks", 1200, 1, Steps.MAX_WAIT);
        JsonElement goal = a.raw().get("walk_to");
        if (goal instanceof JsonObject o && o.has("reach")) {
            Args of = new Args(o);
            Steps.Target point = Steps.Target.parse(of, "reach");
            of.has("reach");
            of.nothingElse("walk_to: ", "{\"reach\": [x, y, z]} is all");
            if (point.point() == null) throw RpcException.badRequest("walk_to: reach is a point: [x, y, z], whole numbers for a block; to somebody walk_to goes by name");
            if (follow) throw RpcException.badRequest("follow: walk_to names whom, a player's name or an entity's UUID");
            return new Reach(point, sprint, maxTicks);
        }
        if (goal.isJsonObject() || goal.isJsonPrimitive() && goal.getAsJsonPrimitive().isString()) {
            return new WalkTo(new Order(null, Steps.Target.parse(a, "walk_to"), follow, sprint, a.number("within", 2, 1, 8), maxTicks));
        }
        if (follow) throw RpcException.badRequest("follow: walk_to names whom, a player's name or an entity's UUID");
        JsonArray to = a.array("walk_to");
        if (to.size() != 2 && to.size() != 3) throw RpcException.badRequest("walk_to: [x, z], [x, y, z], a player's name, an entity's UUID, {\"nearest\": condition} or {\"reach\": [x, y, z]}");
        double[] v = Steps.numbers(a, "walk_to", to.size());
        // All whole numbers name a block: its middle is meant, as in the other steps.
        double half = Arrays.stream(v).allMatch(n -> n == Math.rint(n)) ? 0.5 : 0;
        Vec3 point = new Vec3(v[0] + half, v.length == 3 ? v[1] : Double.NaN, v[v.length - 1] + half);
        return new WalkTo(new Order(point, null, false, sprint, a.number("within", 0.6, 0.1, 8), maxTicks));
    }

    @Override
    public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
        if (way == null) {
            if (order.whom() != null && order.whom().nearest() != null) {
                // Whoever is nearest as it sets out: another one coming nearer on the way does not turn it round.
                try {
                    order = new Order(null, Steps.Target.entity(order.whom().find(bot, p).getUUID().toString()), order.follow(), order.sprint(), order.within(), order.maxTicks());
                } catch (Steps.Nobody nobody) {
                    return end(p, out, nobody.getMessage(), Double.NaN, 0);
                }
            }
            way = FlyTo.flying(p) ? new FlyTo(order) : p.isPassenger() && order.whom() == null && !Vehicles.walks(p) ? new Ride(order) : new Walk(order, bot);
            // In a saddle a key held before stays down.
            if (!p.isPassenger()) bot.controls.steer(p, Set.of());
        }
        return way.tick(bot, p, out);
    }

    @Override
    public void cancel(Bot bot, ServerPlayer p) {
        if (way != null) way.cancel(bot, p);
    }

    /** For a bot that does not get on: what it is pressed against, the block or the one standing there; empty when nothing is. */
    static String against(ServerPlayer p) {
        Entity body = p.getVehicle() == null ? p : p.getVehicle();
        Vec3 look = Vec3.directionFromRotation(0, p.getYRot()).scale(0.2);
        AABB here = body.getBoundingBox().deflate(0.01), there = here.expandTowards(look);
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(there.minX, there.minY - 0.5, there.minZ), BlockPos.containing(there.maxX, there.maxY, there.maxZ))) {
            BlockState state = BlockStateInterface.ready(p.level(), pos);
            for (AABB box : BlockStateInterface.shape(state).toAabbs()) {
                if (box.move(pos.getX(), pos.getY(), pos.getZ()).intersects(there)) {
                    return ", against " + BuiltInRegistries.BLOCK.getKey(state.getBlock()) + " at " + pos.getX() + " " + pos.getY() + " " + pos.getZ();
                }
            }
        }
        for (Entity e : p.level().getEntities(p, there, e -> e != body && !e.isSpectator())) return ", against " + BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()) + " (" + e.getName().getString() + ")";
        return "";
    }

    /** What came of any of the ways; {@code reason} null: arrived, {@code left} NaN: nobody was found to measure to. */
    static boolean end(ServerPlayer p, JsonObject out, String reason, double left, int ticks) {
        out.addProperty("do", "walk_to");
        out.addProperty("reached", reason == null);
        if (reason != null) out.addProperty("reason", reason);
        if (!Double.isNaN(left)) out.addProperty("distance_left", Math.round(left * 100) / 100.0);
        out.add("pos", Observe.vec(p.position()));
        out.addProperty("ticks", ticks);
        return true;
    }
}
