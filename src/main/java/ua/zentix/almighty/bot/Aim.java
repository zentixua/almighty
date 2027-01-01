package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.PlaceOnWaterBlockItem;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import ua.zentix.almighty.engine.utils.Sight;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.world.Rays;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Aiming a click ({@code click} and {@code pick} with {@code at}): turn the bot so that its crosshair ({@link Controls#pick},
 * the client's own) is on what the step names, or say why it cannot be. A crosshair always lands on something: a point out
 * of reach, on a face turned away, behind another block or in empty air sends the click on to whatever the line of sight
 * meets, and a look angle (a float, through the game's sine table) misses a point exactly on an edge by up to a
 * thousandth of a block. So the crosshair is checked before the button is pressed (#689). Server thread.
 */
final class Aim {
    /** A point this close to a surface is on it (coordinates sent with four decimals). */
    private static final double ON = 1e-4;
    /** How far a named point may be from the surface it means when it is on none (agents round), and how far inside an edge to look. */
    private static final double NEAR = 0.01;
    /**
     * Look points tried at most, best first (a modded block's shape can have hundreds of boxes). Measured over 14,000
     * clicks: 1.2 crosshair reads a click, 9 at most (stairs), about 5 microseconds a read; so the worst tick of one bot,
     * {@link Program#MAX_INSTANT} clicks that all try every point, is about 10 ms, the default budget of all bots.
     */
    private static final int MAX_TRIES = 32;

    /** How far a mob's parts may stick out of its own box. */
    private static final double PARTS = 4;

    private Aim() {}

    /** What a click may be for: a use may also land in front of a face (what is placed there) or on a fluid. */
    enum Click { ATTACK, USE, PICK }

    /** A block the named point touches; {@code faces}: the sides of {@code box} it lies on, none when inside the box. */
    private record Touch(BlockPos pos, AABB box, Set<Direction> faces) {}

    /**
     * Turn toward {@code target}; true when the click should be made. Otherwise {@code ignored} in {@code out} says why.
     * A use with nothing at all within reach under the crosshair is made too, with {@code missed}: an item in hand may be
     * thrown or shot that way, and no block or entity is touched.
     */
    static boolean at(Bot bot, ServerPlayer p, Steps.Target target, Click click, JsonObject out) {
        String why;
        try {
            why = target.point() == null ? entity(p, target.find(bot, p)) : block(p, target.point(), target.block(), click);
        } catch (Steps.Nobody nobody) {
            // Not a throw into the air: it was meant for somebody.
            out.addProperty("ignored", nobody.getMessage());
            return false;
        }
        if (why == null) return true;
        boolean nothing = click == Click.USE && Controls.pick(p).getType() == HitResult.Type.MISS;
        out.addProperty(nothing ? "missed" : "ignored", why);
        return nothing;
    }

    private static String entity(ServerPlayer p, Entity target) {
        Vec3 eye = p.getEyePosition();
        // A mob made of parts (an ender dragon) is clicked by its parts; the nearest first.
        List<Entity> bodies = new ArrayList<>(Mc.level(p).getEntities(p, target.getBoundingBox().inflate(PARTS),
                e -> Rays.PICKABLE.test(e) && Platform.get().whole(e) == target));
        bodies.sort(Comparator.comparingDouble(e -> e.getBoundingBox().distanceToSqr(eye)));
        for (Entity body : bodies) {
            Vec3 middle = body.getBoundingBox().getCenter();
            double up = body.getBoundingBox().getYsize() * 0.4;
            for (Vec3 at : List.of(middle, middle.add(0, up, 0), middle.add(0, -up, 0))) {
                Steps.lookAt(p, at);
                if (Controls.pick(p) instanceof EntityHitResult hit && Platform.get().whole(hit.getEntity()) == target) return null;
            }
        }
        AABB box = (bodies.isEmpty() ? target : bodies.get(0)).getBoundingBox();
        Steps.lookAt(p, box.getCenter());
        String name = EntityType.getKey(target.getType()).toString();
        if (bodies.isEmpty()) return name + " cannot be clicked (the crosshair passes through it)";
        if (target.getRootVehicle() == p.getRootVehicle()) return name + " and the bot ride together: the crosshair passes through it";
        double distance = Math.sqrt(box.distanceToSqr(eye)), range = p.entityInteractionRange();
        if (distance >= range) return tooFar(name, distance, range);
        return hidden(name, under(p));
    }

    private static String block(ServerPlayer p, Vec3 at, BlockPos named, Click click) {
        ServerLevel level = Mc.level(p);
        Vec3 eye = p.getEyePosition();
        List<Touch> touches = named != null ? shape(p, named, null, 0) : touching(p, at, ON);
        if (touches.isEmpty() && named == null) touches = touching(p, at, NEAR);
        if (touches.isEmpty()) return empty(p, level, at, click);
        for (Vec3 look : looks(touches, at, eye)) {
            Steps.lookAt(p, look);
            if (Controls.pick(p) instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK && lands(hit, at, touches)) return null;
        }
        Steps.lookAt(p, at);
        BlockPos pos = touches.get(0).pos();
        String what = name(level, pos);
        // Turned away first: stepping closer would not help.
        if (touches.stream().noneMatch(t -> t.faces().isEmpty() || t.faces().stream().anyMatch(f -> turned(f, t.box(), eye)))) {
            Direction face = touches.get(0).faces().iterator().next();
            return "the point is on the " + face.getSerializedName() + " face of " + what + ", turned away from the bot: move to that side";
        }
        double range = p.blockInteractionRange();
        double distance = named != null ? touches.stream().mapToDouble(t -> Math.sqrt(t.box().distanceToSqr(eye))).min().orElseThrow() : at.distanceTo(eye);
        if (distance >= range - NEAR) return tooFar(named != null ? what : "the point on " + what, distance, range);
        return hidden(what, under(p));
    }

    /** The points of a block, or the one point named, at which a click lands on what is meant: for the search of a place to click it from. */
    static List<Sight.Spot> spots(ServerPlayer p, Steps.Target target) {
        List<Touch> touches = target.block() != null ? shape(p, target.block(), null, 0) : touching(p, target.point(), ON);
        if (touches.isEmpty() && target.block() == null) touches = touching(p, target.point(), NEAR);
        List<Sight.Spot> out = new ArrayList<>();
        for (Touch t : touches) {
            boolean on = !t.faces().isEmpty();
            for (Direction f : on ? t.faces() : EnumSet.allOf(Direction.class)) {
                if (out.size() < MAX_TRIES) out.add(new Sight.Spot(t.pos(), f, onFace(t.box(), f, on ? target.point() : t.box().getCenter()), null));
            }
        }
        return out;
    }

    private static String hidden(String what, String under) {
        return what + (under == null ? " is only partly within reach: move closer" : " is behind something: " + under + " is in the way");
    }

    /**
     * Nothing to click at the point itself. A use still does what the caller means when what it places lands in that very
     * cell, or when the item in hand works on the fluid there (a bucket's own ray); anything else would act elsewhere.
     */
    private static String empty(ServerPlayer p, ServerLevel level, Vec3 at, Click click) {
        BlockPos cell = BlockPos.containing(at);
        LevelChunk chunk = level.getChunkSource().getChunkNow(cell.getX() >> 4, cell.getZ() >> 4);
        BlockState in = chunk == null ? null : chunk.getBlockState(cell);
        var item = p.getMainHandItem().getItem();
        if (click == Click.USE && in != null && !in.getFluidState().isEmpty() && (!(item instanceof BlockItem) || item instanceof PlaceOnWaterBlockItem)) {
            // At the surface of the fluid in that cell: a ray to the middle enters it a cell nearer.
            Steps.lookAt(p, new Vec3(at.x, cell.getY() + in.getFluidState().getHeight(level, cell) - NEAR, at.z));
            Vec3 eye = p.getEyePosition();
            BlockHitResult wet = Rays.clip(level, eye, eye.add(p.getViewVector(1.0F).scale(p.blockInteractionRange())), ClipContext.Block.OUTLINE, ClipContext.Fluid.ANY, p).block();
            if (wet.getType() == HitResult.Type.BLOCK && wet.getBlockPos().equals(cell)) return null;
        }
        Steps.lookAt(p, at);
        HitResult hit = Controls.pick(p);
        // The middle of a door's or a lever's cell is beside its thin shape; the crosshair on that very block is what was meant.
        if (hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK && b.getBlockPos().equals(cell)) return null;
        // Seen edge on, the thin shape is not on that line at all: then anything but placing a block (whose side matters) means the block.
        if ((click != Click.USE || !(item instanceof BlockItem)) && !shape(p, cell, null, 0).isEmpty()) return block(p, Vec3.atCenterOf(cell), cell, click);
        if (click == Click.USE && in != null && in.canBeReplaced()) {
            if (hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK) {
                BlockState on = level.getBlockState(b.getBlockPos());
                if ((on.canBeReplaced() ? b.getBlockPos() : b.getBlockPos().relative(b.getDirection())).equals(cell)) return null;
            }
        }
        String under = under(p);
        return "nothing to click at the point: " + name(level, cell) + (under == null ? "" : "; the crosshair goes on to " + under)
                + ". Name a block by whole numbers, or a point on the face of one";
    }

    /** The boxes of the block at {@code pos} ({@code at} null: all of them; else those the point is on or in, within {@code near}). */
    private static List<Touch> shape(ServerPlayer p, BlockPos pos, Vec3 at, double near) {
        // Never loads: an unloaded chunk has nothing to click, as for the ray itself.
        LevelChunk chunk = Mc.level(p).getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        if (chunk == null) return List.of();
        List<Touch> out = new ArrayList<>();
        for (AABB local : chunk.getBlockState(pos).getShape(chunk, pos, CollisionContext.of(p)).toAabbs()) {
            AABB box = local.move(pos);
            Set<Direction> faces = EnumSet.noneOf(Direction.class);
            if (at != null) {
                if (!box.inflate(near).contains(at)) continue;
                for (Direction f : Direction.values()) if (Math.abs(f.getAxis().choose(at.x, at.y, at.z) - plane(box, f)) <= near) faces.add(f);
            }
            out.add(new Touch(pos.immutable(), box, faces));
        }
        return out;
    }

    /** Every block the point is on or in: up to eight meet at a corner. */
    private static List<Touch> touching(ServerPlayer p, Vec3 at, double near) {
        List<Touch> out = new ArrayList<>();
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(at.x - near, at.y - near, at.z - near), BlockPos.containing(at.x + near, at.y + near, at.z + near))) {
            out.addAll(shape(p, pos, at, near));
        }
        return out;
    }

    /**
     * Where to look, best first: the point itself moved just inside each face it lies on (the face most turned to the bot
     * first, so an edge is no coin toss), or, for a whole block, its middle and then the middles of its shape's faces.
     */
    private static List<Vec3> looks(List<Touch> touches, Vec3 at, Vec3 eye) {
        record Look(Vec3 at, double facing) {}
        List<Look> faces = new ArrayList<>();
        List<Vec3> out = new ArrayList<>();
        for (Touch t : touches) {
            boolean on = !t.faces().isEmpty();
            if (!on && !out.contains(at)) out.add(at);
            for (Direction f : on ? t.faces() : EnumSet.allOf(Direction.class)) {
                if (!turned(f, t.box(), eye)) continue;
                Vec3 look = onFace(t.box(), f, on ? at : t.box().getCenter());
                Vec3 to = eye.subtract(look).normalize();
                faces.add(new Look(look, to.x * f.getStepX() + to.y * f.getStepY() + to.z * f.getStepZ()));
            }
        }
        faces.sort(Comparator.comparingDouble(l -> -l.facing()));
        faces.forEach(l -> out.add(l.at()));
        return out.size() > MAX_TRIES ? out.subList(0, MAX_TRIES) : out;
    }

    /** The crosshair is on one of the touched blocks and, for a point on a face, on that very face. */
    private static boolean lands(BlockHitResult hit, Vec3 at, List<Touch> touches) {
        Direction f = hit.getDirection();
        Vec3 l = hit.getLocation();
        for (Touch t : touches) {
            if (!t.pos().equals(hit.getBlockPos())) continue;
            if (t.faces().isEmpty()) return true;
            if (t.faces().contains(f) && Math.abs(f.getAxis().choose(l.x, l.y, l.z) - f.getAxis().choose(at.x, at.y, at.z)) <= 2 * NEAR) return true;
        }
        return false;
    }

    private static boolean turned(Direction f, AABB box, Vec3 eye) {
        return (f.getAxis().choose(eye.x, eye.y, eye.z) - plane(box, f)) * f.getAxisDirection().getStep() > 0;
    }

    private static double plane(AABB box, Direction f) {
        return f.getAxisDirection() == Direction.AxisDirection.POSITIVE ? box.max(f.getAxis()) : box.min(f.getAxis());
    }

    private static Vec3 onFace(AABB box, Direction f, Vec3 at) {
        return new Vec3(along(box, f, Direction.Axis.X, at.x), along(box, f, Direction.Axis.Y, at.y), along(box, f, Direction.Axis.Z, at.z));
    }

    private static double along(AABB box, Direction f, Direction.Axis axis, double v) {
        if (f.getAxis() == axis) return plane(box, f);
        double min = box.min(axis), max = box.max(axis), in = Math.min(NEAR, (max - min) / 2);
        return Math.max(min + in, Math.min(max - in, v));
    }

    private static String tooFar(String what, double distance, double range) {
        return String.format(Locale.ROOT, "%s is %.2f blocks from the bot's eyes and it reaches %.2f: move closer", what, distance, range);
    }

    /** What the crosshair is on now, or null for nothing within reach. */
    private static String under(ServerPlayer p) {
        HitResult hit = Controls.pick(p);
        if (hit instanceof EntityHitResult e) return EntityType.getKey(e.getEntity().getType()).toString();
        if (hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK) return name(Mc.level(p), b.getBlockPos()) + " (" + b.getDirection().getSerializedName() + " face)";
        return null;
    }

    private static String name(ServerLevel level, BlockPos pos) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        String at = " at [" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ() + "]";
        return chunk == null ? "an unloaded chunk" + at : BuiltInRegistries.BLOCK.getKey(chunk.getBlockState(pos).getBlock()) + at;
    }
}
