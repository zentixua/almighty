package ua.zentix.almighty.engine.api.utils;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.engine.cache.WorldData;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.platform.Mc;

import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/** Written for Almighty: upstream's context of the same name with the bot's {@link ServerPlayer} behind it. Server thread. */
public final class IPlayerContext {
    private final Supplier<ServerPlayer> player;
    /** The copy the next search reads ({@link BlockStateInterface}). */
    public BlockStateInterface.Copy copy;

    public IPlayerContext(Supplier<ServerPlayer> player) {
        this.player = player;
    }

    public ServerPlayer player() {
        return player.get();
    }

    public Level world() {
        return player().level();
    }

    public ServerLevel level() {
        return Mc.level(player());
    }

    public IPlayerController playerController() {
        return new IPlayerController(player());
    }

    /** A server has no cache of its world. */
    public WorldData worldData() {
        return null;
    }

    public Stream<Entity> entitiesStream() {
        return StreamSupport.stream(level().getAllEntities().spliterator(), false);
    }

    public HitResult objectMouseOver() {
        return RayTraceUtils.rayTraceTowards(player(), playerRotations(), playerController().getBlockReachDistance());
    }

    /** The cell the bot's feet are in as the core counts it: on a slab, a bed or another low block, the one above. */
    public BetterBlockPos playerFeet() {
        Vec3 p = player().position();
        BetterBlockPos feet = new BetterBlockPos(p.x, p.y + BlockStateInterface.FEET, p.z);
        // On the floor beside a narrow one (a lantern) the body is in the cell itself.
        return p.y > feet.y + 0.01 && BlockStateInterface.low(BlockStateInterface.ready(world(), feet)) ? feet.above() : feet;
    }

    public Vec3 playerFeetAsVec() {
        return player().position();
    }

    public Vec3 playerHead() {
        return player().getEyePosition();
    }

    public Vec3 playerMotion() {
        return player().getDeltaMovement();
    }

    public Rotation playerRotations() {
        return new Rotation(player().getYRot(), player().getXRot());
    }

    public Optional<BlockPos> getSelectedBlock() {
        return objectMouseOver() instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK ? Optional.of(hit.getBlockPos()) : Optional.empty();
    }

    public boolean isLookingAt(BlockPos pos) {
        return getSelectedBlock().equals(Optional.of(pos));
    }
}
