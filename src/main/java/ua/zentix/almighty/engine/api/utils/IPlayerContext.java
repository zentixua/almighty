package ua.zentix.almighty.engine.api.utils;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.bot.BotPlayer;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.engine.utils.Body;
import ua.zentix.almighty.engine.utils.Room;
import ua.zentix.almighty.platform.Mc;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/** Written for Almighty: upstream's context of the same name with the bot's {@link ServerPlayer} behind it. Server thread. */
public final class IPlayerContext {
    private final Supplier<ServerPlayer> player;
    /** The copy the next search reads ({@link BlockStateInterface}). */
    public BlockStateInterface.Copy copy;
    private final Body.Gauge gauge = new Body.Gauge();
    private Body body;
    /** Moves that did not work on this walk; a search on the worker keeps the set it began with. */
    private Set<Room.Step> avoided = Set.of();
    /** Where the present way began, when that is no cell's own place. */
    private Room.Start start;
    /** Bodies the next search takes for obstacles, as they stand when it begins. */
    private List<AABB> others = List.of();
    /** Blocks around the body in which others are gone round. */
    private static final double NEAR = 8;

    public IPlayerContext(Supplier<ServerPlayer> player) {
        this.player = player;
    }

    public ServerPlayer player() {
        return player.get();
    }

    /** What moves: the bot, or the mount it steers. */
    public LivingEntity mover() {
        ServerPlayer p = player();
        return p.getVehicle() instanceof LivingEntity mount && mount.getControllingPassenger() == p ? mount : p;
    }

    /** The body as this tick found it. */
    public Body body() {
        return body != null ? body : measure();
    }

    /** Measures the body anew; the first thing of each tick. */
    public Body measure() {
        return body = gauge.measure(player(), mover());
    }

    /** Where the body stands and what it gets through; null for a player's, which the core's own moves know. */
    public Room room(BlockStateInterface bsi) {
        return body().ordinary() ? null : new Room(bsi, body(), avoided, start, copy == null ? List.of() : others);
    }

    /** The next search goes round whoever stands around the body; see {@link #others}. */
    public void goRound(boolean round) {
        others = round ? level().getEntities(mover(), mover().getBoundingBox().inflate(NEAR), this::inTheWay).stream().map(Entity::getBoundingBox).toList() : List.of();
    }

    /** Whether the search under way was told to. */
    public boolean goesRound() {
        return !others.isEmpty();
    }

    /** Living things push each other off; what the body rides or carries does not, nor does another bot ({@link BotPlayer#push}). */
    public boolean inTheWay(Entity other) {
        return other instanceof LivingEntity && !(other instanceof BotPlayer) && other.isPushable() && !other.isPassengerOfSameVehicle(mover());
    }

    public void startAt(Room.Start start) {
        this.start = start;
    }

    /** Not this move again on this walk. */
    public void avoid(BetterBlockPos from, BetterBlockPos to) {
        Set<Room.Step> more = new HashSet<>(avoided);
        more.add(new Room.Step(from, to));
        avoided = more;
    }

    public int avoidedMoves() {
        return avoided.size();
    }

    public void avoidNothing() {
        avoided = Set.of();
    }

    /** Why no way can be planned for the body at all; null when one can. */
    public String unable() {
        return gauge.unable(player());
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

    public HitResult objectMouseOver() {
        return RayTraceUtils.rayTraceTowards(player(), playerRotations(), playerController().getBlockReachDistance());
    }

    /** The cell the bot's feet are in as the core counts it: on a slab, a bed or another low block, the one above. */
    public BetterBlockPos playerFeet() {
        Vec3 p = mover().position();
        BetterBlockPos feet = new BetterBlockPos(p.x, p.y + BlockStateInterface.FEET, p.z);
        // On the floor beside a narrow one (a lantern) the body is in the cell itself.
        return p.y > feet.y + 0.01 && BlockStateInterface.low(BlockStateInterface.ready(world(), feet)) ? feet.above() : feet;
    }

    public Vec3 playerHead() {
        return player().getEyePosition();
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
