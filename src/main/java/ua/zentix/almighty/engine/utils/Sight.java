package ua.zentix.almighty.engine.utils;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The places from which a body can click one of some points (written for Almighty): its eyes within reach of the point, on the side its face
 * looks to, and nothing on the line between. Geometry over the blocks it is given and no call into the world, so a search on the worker may
 * ask it. Creatures in the line and where the body really comes to rest are for the crosshair to tell, once it is there.
 *
 * @param spots what can be clicked: any one will do
 * @param eye height of the eyes over the feet
 * @param reach how far the hand reaches from the eyes
 * @param half,height of the body
 * @param out a cell the body may not be in; null for none
 * @param not cells of the feet that were tried and did not do
 */
public record Sight(List<Spot> spots, double eye, double reach, double half, double height, BlockPos out, Set<BlockPos> not) {
    /** A body comes to rest up to this far from where it was sent, blocks. */
    private static final double OFF = 0.35;
    /** So far in front of a face the eyes have to be. */
    private static final double FRONT = 0.1;
    /** Degrees kept from the border between two looks. */
    private static final double BORDER = 4;

    /** Looks from which the click does what is wanted: {@code half} degrees to each side of {@code yaw}, the pitch between two. */
    public record Look(float yaw, float half, float from, float to) {
        private boolean has(double yaw, double pitch) {
            double off = Math.abs(Mth.wrapDegrees(yaw - this.yaw));
            return off <= half - (half > 4 * BORDER ? BORDER : 0) && pitch >= from && pitch <= to;
        }
    }

    /** A point on a face of a block; {@code looks} null: from any side. */
    public record Spot(BlockPos on, Direction face, Vec3 at, List<Look> looks) {}

    /** The same without this cell. */
    public Sight without(BlockPos feet) {
        Set<BlockPos> more = new HashSet<>(not);
        more.add(feet.immutable());
        return new Sight(spots, eye, reach, half, height, out, more);
    }

    /** From here on no place can be nearer than this to a point it is to click. */
    public double within() {
        return reach + Math.abs(eye) + 1;
    }

    /** Whether one of the points can be clicked by a body with its feet here. */
    public boolean from(BlockStateInterface blocks, Vec3 feet) {
        if (not.contains(BlockPos.containing(feet.x, feet.y + 0.001, feet.z))) return false;
        if (out != null && new AABB(feet.x - half, feet.y, feet.z - half, feet.x + half, feet.y + height, feet.z + half).intersects(new AABB(out))) return false;
        Vec3 eyes = feet.add(0, eye, 0);
        for (Spot spot : spots) {
            Vec3 to = spot.at.subtract(eyes);
            if (to.length() > reach - OFF) continue;
            if (-(to.x * spot.face.getStepX() + to.y * spot.face.getStepY() + to.z * spot.face.getStepZ()) < FRONT) continue;
            if (spot.looks != null) {
                double yaw = Mth.atan2(to.z, to.x) * Mth.RAD_TO_DEG - 90, pitch = -Mth.atan2(to.y, to.horizontalDistance()) * Mth.RAD_TO_DEG;
                if (spot.looks.stream().noneMatch(l -> l.has(yaw, pitch))) continue;
            }
            if (sees(blocks, eyes, spot)) return true;
        }
        return false;
    }

    private static boolean sees(BlockStateInterface blocks, Vec3 eyes, Spot spot) {
        // A hair past the face, or rounding may end the line in front of it.
        Vec3 end = spot.at.add(spot.at.subtract(eyes).normalize().scale(0.01));
        BlockHitResult hit = BlockGetter.traverseBlocks(eyes, end, blocks, (b, pos) -> {
            BlockState state = b.get0(pos);
            return state.isAir() ? null : BlockStateInterface.outline(state).clip(eyes, end, pos);
        }, b -> null);
        return hit != null && hit.getBlockPos().equals(spot.on) && hit.getDirection() == spot.face;
    }
}
