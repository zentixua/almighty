package baritone.api.utils;
import baritone.cache.WorldData;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
/** Upstream's context of the same name with the bot's ServerPlayer behind it (a new entity after respawn). */
public final class IPlayerContext {
    private final Supplier<ServerPlayer> player;
    public IPlayerContext(Supplier<ServerPlayer> player) { this.player = player; }
    public ServerPlayer player() { return player.get(); }
    public Level world() { return player().level(); }
    public ServerLevel level() { return (ServerLevel) player().level(); }
    public IPlayerController playerController() { return new IPlayerController(player()); }
    public WorldData worldData() { return null; }
    public Stream<Entity> entitiesStream() { return StreamSupport.stream(level().getAllEntities().spliterator(), false); }
    public HitResult objectMouseOver() { return RayTraceUtils.rayTraceTowards(player(), playerRotations(), playerController().getBlockReachDistance()); }
    public BetterBlockPos playerFeet() {
        Vec3 p = player().position();
        BetterBlockPos feet = new BetterBlockPos(p.x, p.y + 0.1251, p.z);
        return ua.zentix.almighty.engine.utils.BlockStateInterface.ready(world(), feet).getBlock() instanceof SlabBlock ? feet.above() : feet;
    }
    public Vec3 playerFeetAsVec() { return player().position(); }
    public Vec3 playerHead() { return player().getEyePosition(); }
    public Vec3 playerMotion() { return player().getDeltaMovement(); }
    public Rotation playerRotations() { return new Rotation(player().getYRot(), player().getXRot()); }
    public Optional<BlockPos> getSelectedBlock() {
        return objectMouseOver() instanceof BlockHitResult b && b.getType() == HitResult.Type.BLOCK ? Optional.of(b.getBlockPos()) : Optional.empty();
    }
    public boolean isLookingAt(BlockPos pos) { return getSelectedBlock().equals(Optional.of(pos)); }
}
