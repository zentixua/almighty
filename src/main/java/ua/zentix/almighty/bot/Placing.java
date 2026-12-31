package ua.zentix.almighty.bot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.engine.utils.Sight;
import ua.zentix.almighty.mixin.BlockItemAccess;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Which clicks put a block into a cell as it is wanted ({@link Cell}): the game itself is asked what each would place, point by point and
 * look by look, and only plain data is kept, so no list of blocks is needed and a mod's block is as good as vanilla's. The asking stands the
 * bot's look and its sneak key as they would be and puts them back; nothing is placed. Server thread.
 */
final class Placing {
    /** Where on a face to click: its quarters, which tell upper from lower half and left from right. */
    private static final double[] QUARTERS = {0.25, 0.75};
    /** Boxes of one block's shape looked at. */
    private static final int BOXES = 4;
    /** Four ways and up, level, down: what nearly every block looks at. The rest ask for sixteen ways (a sign, a head). */
    private static final int WAYS = 4, FINE = 16;
    private static final float STEEP = 45;

    /** A click asked about. */
    private record Question(Sight.Spot spot, Sight.Look look, boolean sneak, boolean imagined) {}

    private record Answer(Question asked, BlockState state) {}

    private final BlockPos cell;
    private final BlockState want;
    /** The properties that were named. */
    private final Set<Property<?>> named;
    private final ArrayDeque<Question> open = new ArrayDeque<>();
    private final List<Answer> answers = new ArrayList<>();
    private final List<Sight.Spot> spots;
    private final List<Answer> imagined = new ArrayList<>();
    private boolean upright, fine, all;

    /** Named, but every click leaves it the same: the neighbours or the game decide it. */
    final Set<Property<?>> given = new HashSet<>();
    /** Named, and only a further click on the block itself brings it. */
    private final Set<Property<?>> later = new HashSet<>();

    Placing(ServerPlayer p, BlockPos cell, BlockState want, Set<Property<?>> named, Set<BlockPos> barred) {
        this.cell = cell;
        this.want = want;
        this.named = named;
        spots = spots(p, cell, want.getBlock(), barred);
        ask(WAYS, true);
    }

    /** Every point on the faces that border on the cell, and on what the cell itself holds: grass is replaced, a slab added to. */
    static List<Sight.Spot> spots(ServerPlayer p, BlockPos cell, Block block, Set<BlockPos> barred) {
        List<Sight.Spot> out = new ArrayList<>();
        for (Direction side : Direction.values()) {
            BlockPos on = cell.relative(side);
            BlockState there = BlockStateInterface.ready(p.level(), on);
            // What gives way to a block is no hold for one.
            if (barred.contains(on) || there.isAir() || there.canBeReplaced() && !there.is(block)) continue;
            spots(p, on, there, side.getOpposite(), out);
        }
        BlockState own = BlockStateInterface.ready(p.level(), cell);
        if (!own.isAir()) for (Direction face : Direction.values()) spots(p, cell, own, face, out);
        return out;
    }

    private static void spots(ServerPlayer p, BlockPos on, BlockState state, Direction face, List<Sight.Spot> out) {
        List<AABB> boxes = state.getShape(p.level(), on, CollisionContext.of(p)).toAabbs();
        for (AABB box : boxes.subList(0, Math.min(BOXES, boxes.size()))) {
            for (double u : QUARTERS) for (double v : QUARTERS) {
                Vec3 at = switch (face.getAxis()) {
                    case X -> new Vec3(face.getStepX() > 0 ? box.maxX : box.minX, Mth.lerp(u, box.minY, box.maxY), Mth.lerp(v, box.minZ, box.maxZ));
                    case Y -> new Vec3(Mth.lerp(u, box.minX, box.maxX), face.getStepY() > 0 ? box.maxY : box.minY, Mth.lerp(v, box.minZ, box.maxZ));
                    case Z -> new Vec3(Mth.lerp(u, box.minX, box.maxX), Mth.lerp(v, box.minY, box.maxY), face.getStepZ() > 0 ? box.maxZ : box.minZ);
                };
                out.add(new Sight.Spot(on.immutable(), face, at.add(on.getX(), on.getY(), on.getZ()), null));
            }
        }
    }

    private void ask(int ways, boolean sneak) {
        for (Sight.Spot spot : spots) for (Sight.Look look : looks(ways)) if (sees(look, spot.face())) open.add(new Question(spot, look, sneak, false));
    }

    /** The same clicks as if every side of the cell had something to hold a block: they tell what is the placer's choice at all. */
    private void imagine() {
        for (Direction face : Direction.values()) for (double q : QUARTERS) {
            Vec3 at = Vec3.atCenterOf(cell).add((q - 0.5) * (1 - Math.abs(face.getStepX())) + face.getStepX() / 2.0, (q - 0.5) * (1 - Math.abs(face.getStepY())) + face.getStepY() / 2.0,
                    (q - 0.5) * (1 - Math.abs(face.getStepZ())) + face.getStepZ() / 2.0);
            for (Sight.Look look : looks(WAYS)) if (sees(look, face)) open.add(new Question(new Sight.Spot(cell, face, at, null), look, true, true));
        }
    }

    private static List<Sight.Look> looks(int ways) {
        List<Sight.Look> out = new ArrayList<>();
        for (int i = 0; i < ways; i++) {
            float yaw = Mth.wrapDegrees(360F / ways * i), half = 180F / ways;
            if (ways == FINE) out.add(new Sight.Look(yaw, half, -90, 90));
            else for (float from : new float[] {-90, -STEEP, STEEP}) out.add(new Sight.Look(yaw, half, from, from == -STEEP ? STEEP : from + STEEP));
        }
        return out;
    }

    /** Whether somebody who looks so can see this face at all. */
    private static boolean sees(Sight.Look look, Direction face) {
        if (face == Direction.UP) return look.to() > 0;
        if (face == Direction.DOWN) return look.from() < 0;
        return Math.abs(Mth.wrapDegrees(look.yaw() - face.toYRot())) + look.half() > 90;
    }

    /** The clicks that bring a block that stands there already nearer to what is wanted; empty: the game adds nothing to it. */
    static List<Sight.Spot> further(ServerPlayer p, BlockPos cell, BlockState now, BlockState want, Set<Property<?>> named, boolean sneak) {
        List<Sight.Spot> out = new ArrayList<>();
        for (Sight.Spot spot : spots(p, cell, want.getBlock(), Set.of())) {
            // The look says nothing about how much there is: at the face will do.
            float yaw = spot.face().getAxis().isVertical() ? 0 : spot.face().getOpposite().toYRot(), pitch = spot.face() == Direction.UP ? 90 : spot.face() == Direction.DOWN ? -90 : 0;
            if (nearer(now, outcome(p, cell, new BlockHitResult(spot.at(), spot.face(), spot.on(), false), yaw, pitch, sneak), want, named)) out.add(spot);
        }
        return out;
    }

    /** Asks some more; true once every answer is there and {@link #clicks} can tell. */
    boolean asked(ServerPlayer p, int count) {
        for (; count > 0; count--) {
            Question q = open.poll();
            if (q == null) {
                if (!more()) return true;
                continue;
            }
            Vec3 at = q.spot.at();
            (q.imagined ? imagined : answers).add(new Answer(q, outcome(p, cell, new BlockHitResult(at, q.spot.face(), q.spot.on(), false), q.look.yaw(), (q.look.from() + q.look.to()) / 2, q.sneak)));
        }
        return false;
    }

    /** Whether to ask on: not sneaking (a chest joins its neighbour only so), then what is a choice at all, then for sixteen ways. */
    private boolean more() {
        if (settle()) return false;
        if (!upright) {
            upright = true;
            ask(WAYS, false);
            return !open.isEmpty();
        }
        if (!all) {
            all = true;
            imagine();
            return true;
        }
        if (!fine && !missed().isEmpty()) {
            fine = true;
            ask(FINE, true);
            return !open.isEmpty();
        }
        return false;
    }

    /** What the game would place for a click from here with this look and the sneak key so; null for nothing into this cell. */
    static BlockState outcome(ServerPlayer p, BlockPos cell, BlockHitResult hit, float yaw, float pitch, boolean sneak) {
        if (!(p.getMainHandItem().getItem() instanceof BlockItem item)) return null;
        float wasYaw = p.getYRot(), wasPitch = p.getXRot();
        boolean wasSneaking = p.isShiftKeyDown(), wasBlocking = p.blocksBuilding;
        try {
            Steps.rotate(p, yaw, pitch);
            if (wasSneaking != sneak) p.setShiftKeyDown(sneak);
            // The bot itself may be in the cell now: it will not be when it clicks.
            p.blocksBuilding = false;
            BlockPlaceContext context = new BlockPlaceContext(p, InteractionHand.MAIN_HAND, p.getMainHandItem(), hit);
            if (!context.canPlace()) return null;
            context = item.updatePlacementContext(context);
            return context == null || !context.getClickedPos().equals(cell) ? null : ((BlockItemAccess) item).almighty$placement(context);
        } finally {
            p.blocksBuilding = wasBlocking;
            if (wasSneaking != sneak) p.setShiftKeyDown(wasSneaking);
            Steps.rotate(p, wasYaw, wasPitch);
        }
    }

    private static boolean brings(List<Answer> of, BlockState want, Property<?> n) {
        return of.stream().anyMatch(a -> a.state != null && a.state.is(want.getBlock()) && a.state.getValue(n).equals(want.getValue(n)));
    }

    /**
     * Named properties no click brings as wanted, but that clicks do decide: they differ from click to click although all else is as wanted. The
     * rest is not the placer's: a fence's sides, the shape of stairs, a lamp's light.
     */
    private Set<Property<?>> missed() {
        Set<Property<?>> none = new HashSet<>(), out = new HashSet<>();
        for (Property<?> n : named) if (!brings(answers, want, n)) none.add(n);
        for (Property<?> n : none) {
            Set<Object> values = new HashSet<>();
            for (List<Answer> some : List.of(answers, imagined)) for (Answer a : some) {
                if (a.state != null && a.state.is(want.getBlock()) && named.stream().allMatch(o -> none.contains(o) || a.state.getValue(o).equals(want.getValue(o)))) values.add(a.state.getValue(n));
            }
            if (values.size() > 1 && !later.contains(n)) out.add(n);
        }
        given.clear();
        for (Property<?> n : none) if (!out.contains(n) && !later.contains(n)) given.add(n);
        return out;
    }

    /** Whether some click brings all that was named. */
    private boolean settle() {
        given.clear();
        return answers.stream().anyMatch(this::does);
    }

    /** The further clicks bring what they can (a double slab): asked of the block that a first click would leave. */
    void later(ServerPlayer p) {
        Set<Property<?>> missed = missed();
        if (missed.isEmpty()) return;
        for (Answer a : answers) {
            if (a.state != null && a.state.is(want.getBlock()) && a.state.canBeReplaced(new BlockPlaceContext(p, InteractionHand.MAIN_HAND, p.getMainHandItem(),
                    new BlockHitResult(a.asked.spot.at(), a.asked.spot.face(), a.asked.spot.on(), false)))) {
                later.addAll(missed);
                return;
            }
        }
    }

    private boolean does(Answer a) {
        return a.state != null && fits(a.state);
    }

    /** As wanted in all that a click decides. */
    boolean fits(BlockState state) {
        if (!state.is(want.getBlock())) return false;
        for (Property<?> n : named) if (!given.contains(n) && !later.contains(n) && !state.getValue(n).equals(want.getValue(n))) return false;
        return true;
    }

    /** The clicks that do it, all sneaking or, where only that brings it, none; with the looks that do. */
    List<Sight.Spot> clicks(boolean sneak) {
        Map<Sight.Spot, List<Sight.Look>> looks = new java.util.LinkedHashMap<>();
        for (Answer a : answers) if (a.asked.sneak == sneak && does(a)) looks.computeIfAbsent(a.asked.spot, s -> new ArrayList<>()).add(a.asked.look);
        List<Sight.Spot> out = new ArrayList<>();
        looks.forEach((s, l) -> out.add(new Sight.Spot(s.on(), s.face(), s.at(), l)));
        return out;
    }

    boolean nothingToHold() {
        return spots.isEmpty();
    }

    /** What the clicks would leave there instead, the first of them; null: nothing at all. */
    BlockState instead() {
        return answers.stream().map(Answer::state).filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    /** Whether one state is nearer to the wanted one than another of the same block: a slab more, a candle more. */
    static boolean nearer(BlockState now, BlockState then, BlockState want, Set<Property<?>> named) {
        if (then == null || !then.is(want.getBlock())) return false;
        boolean nearer = false;
        for (Property<?> n : named) {
            Object a = now.getValue(n), b = then.getValue(n), w = want.getValue(n);
            if (a.equals(b)) continue;
            if (a.equals(w)) return false;
            if (b.equals(w)) nearer = true;
            else if (n instanceof IntegerProperty && Math.abs((Integer) b - (Integer) w) < Math.abs((Integer) a - (Integer) w)) nearer = true;
        }
        return nearer;
    }
}
