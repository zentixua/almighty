package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundInteractPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.Observe;
import ua.zentix.almighty.world.Rays;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Bot keyboard and mouse, as on the client: held keys, clicks, mining, use and walking. The same logic as
 * {@code Minecraft.handleKeybinds}, {@code MultiPlayerGameMode} and {@code LocalPlayer.aiStep}; sends the same
 * packets as a client. Where the client needs a result (whether interaction moved to the offhand), use the same
 * server path as the packet handler, including its checks (reach, world border, building permission).
 * The server computes player physics itself ({@code doTick}); only real clients compute it on the client.
 * Server thread.
 */
final class Controls {
    enum Key {
        FORWARD, BACK, LEFT, RIGHT, JUMP, SNEAK, SPRINT, ATTACK, USE;

        static Key parse(String s) {
            try {
                return valueOf(s.toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private static final Set<Key> MOVES = EnumSet.complementOf(EnumSet.of(Key.ATTACK, Key.USE));

    private final Bot bot;
    private final Set<Key> held = EnumSet.noneOf(Key.class);
    /**
     * Timed keys: the tick from which a key releases itself. Rule autopilots hold keys this way and renew them
     * each run: if the rule fails or turns off, controls return to zero instead of holding the last input.
     * A rule's step runs on the next bot tick, after {@link #begin}: renewal every tick needs a duration of at least 2.
     */
    private final EnumMap<Key, Long> until = new EnumMap<>(Key.class);
    private int missTime, rightClickDelay;
    private boolean destroying;
    private BlockPos destroyPos = BlockPos.ZERO;
    private ItemStack destroyingItem = ItemStack.EMPTY;
    private float destroyProgress;
    private int destroyDelay;
    private int sequence;
    private boolean shiftSent, attackedThisTick;
    //? if >=26.1
    /*private net.minecraft.world.entity.player.Input inputSent = net.minecraft.world.entity.player.Input.EMPTY;*/
    /** As of the last {@link #track}. */
    private boolean spectator;
    /** Blocks broken since the last read (step result). */
    private int broken;

    Controls(Bot bot) {
        this.bot = bot;
    }

    Set<Key> held() {
        return held;
    }

    /** Remaining ticks for timed keys; indefinite keys are omitted. */
    EnumMap<Key, Long> leases() {
        EnumMap<Key, Long> left = new EnumMap<>(Key.class);
        long now = bot.ticks();
        until.forEach((k, t) -> left.put(k, Math.max(0, t - now)));
        return left;
    }

    int takeBroken() {
        int b = broken;
        broken = 0;
        return b;
    }

    /** Where the blocks broken since the last take were (the aim may move while attack is held), at most 16. */
    private final java.util.List<BlockPos> brokenAt = new java.util.ArrayList<>();

    java.util.List<BlockPos> takeBrokenAt() {
        java.util.List<BlockPos> out = java.util.List.copyOf(brokenAt);
        brokenAt.clear();
        return out;
    }

    /**
     * A block the server did not take as finished yet: where its own count of the progress is behind (the bot was in the air
     * for a moment), it breaks the block some ticks later by itself ({@code ServerPlayerGameMode.tick}).
     */
    private BlockPos late;
    private net.minecraft.world.level.block.Block lateBlock;
    private long lateUntil;
    private static final int LATE = 200;
    /** Further than this in one tick nobody moves by himself, blocks. */
    private static final double LEAP = 64;

    private void late(ServerPlayer p) {
        if (late == null) return;
        var chunk = ((ServerLevel) p.level()).getChunkSource().getChunkNow(late.getX() >> 4, late.getZ() >> 4);
        if (chunk == null || bot.ticks() > lateUntil) late = null;
        else if (chunk.getBlockState(late).getBlock() != lateBlock) {
            broke(late);
            late = null;
        }
    }

    private void broke(BlockPos pos) {
        broken++;
        if (brokenAt.size() < 16) brokenAt.add(pos.immutable());
    }

    /** Client tick start: counters; releasing use stops item use (a drawn bow fires). */
    void begin(ServerPlayer p) {
        long now = bot.ticks();
        for (Key key : Key.values()) {
            Long t = until.get(key);
            if (t != null && now >= t) release(p, key);
        }
        attackedThisTick = false;
        late(p);
        if (missTime > 0) missTime--;
        if (rightClickDelay > 0) rightClickDelay--;
        if (p.isUsingItem() && !held.contains(Key.USE)) bot.send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.RELEASE_USE_ITEM, BlockPos.ZERO, Direction.DOWN));
    }

    /**
     * Hold a key for {@code ticks} ticks (0 means until released): a timed key releases itself at the start of
     * the tick {@code ticks} later, counted in the bot's own ticks ({@link Bot#ticks}): bots take turns within the
     * tick budget, and a key must not run out between two turns (a rule's autopilot holding with {@code ticks: 2}
     * would click again every turn). An already held key is extended (or held indefinitely) without another click.
     */
    void hold(ServerPlayer p, Key key, int ticks, JsonObject out) {
        press(p, key, out);
        if (ticks > 0) until.put(key, bot.ticks() + ticks);
        else until.remove(key);
    }

    /** Press a key. A mouse button press clicks immediately, as on the client; click result goes in {@code out}. */
    void press(ServerPlayer p, Key key, JsonObject out) {
        if (!held.add(key)) return;
        if (key == Key.ATTACK) out.add("attack", attack(p));
        else if (key == Key.USE) out.add("use", use(p));
    }

    void release(ServerPlayer p, Key key) {
        until.remove(key);
        if (!held.remove(key)) return;
        if (key == Key.ATTACK) stopDestroyBlock();
    }

    /** What was held when its program's scope was paused, with the ticks left of each (0: until released). */
    private final EnumMap<Key, Long> resting = new EnumMap<>(Key.class);

    /** A pause: every key up, to be held again when it goes on. */
    void rest(ServerPlayer p) {
        resting.clear();
        for (Key key : held) resting.put(key, 0L);
        leases().forEach((key, left) -> resting.put(key, Math.max(1, left)));
        EnumMap<Key, Long> keep = new EnumMap<>(resting);
        releaseAll(p);
        resting.putAll(keep);
    }

    /** {@code still}: whether the program they are for is still the bot's (a click of one may end it). */
    void goOn(ServerPlayer p, java.util.function.BooleanSupplier still) {
        EnumMap<Key, Long> keep = new EnumMap<>(resting);
        resting.clear();
        keep.forEach((key, left) -> {
            if (still.getAsBoolean()) hold(p, key, (int) (long) left, new JsonObject());
        });
    }

    void releaseAll(ServerPlayer p) {
        resting.clear();
        for (Key key : Key.values()) release(p, key);
    }

    /** Holds of the movement keys exactly those in {@code want}; the mouse buttons stay as they are. */
    void steer(ServerPlayer p, Set<Key> want) {
        for (Key key : MOVES) {
            if (want.contains(key)) press(p, key, null);
            else release(p, key);
        }
    }

    /** A left click of its own: its result says what broke, so the count of a held key leaves it out. */
    JsonObject click(ServerPlayer p) {
        int before = broken, listed = brokenAt.size();
        JsonObject out = attack(p);
        if (broken > before) out.addProperty("broken", true);
        broken = before;
        while (brokenAt.size() > listed) brokenAt.removeLast();
        return out;
    }

    /** Left click: attack an entity, start mining, or swing at air. */
    JsonObject attack(ServerPlayer p) {
        JsonObject out = new JsonObject();
        if (p.isDeadOrDying()) return note(out, "the bot is dead");
        if (missTime > 0) return note(out, "cooldown after a miss");
        if (p.isUsingItem()) return note(out, "hands busy: an item is in use");
        if (!p.getMainHandItem().isItemEnabled(p.level().enabledFeatures())) return note(out, "the item is disabled on the server");
        HitResult hit = pick(p);
        describe(p, hit, out);
        switch (hit.getType()) {
            //? if >=26.1 {
            /*case ENTITY -> bot.send(new net.minecraft.network.protocol.game.ServerboundAttackPacket(((EntityHitResult) hit).getEntity().getId()));
            *///?} else {
            case ENTITY -> bot.send(ServerboundInteractPacket.createAttackPacket(((EntityHitResult) hit).getEntity(), p.isShiftKeyDown()));
            //?}
            case BLOCK -> {
                BlockHitResult block = (BlockHitResult) hit;
                if (!p.level().getBlockState(block.getBlockPos()).isAir()) {
                    startDestroyBlock(p, block.getBlockPos(), block.getDirection());
                    if (p.level().getBlockState(block.getBlockPos()).isAir()) {
                        attackedThisTick = true;
                    }
                } else miss(p);
            }
            case MISS -> miss(p);
        }
        bot.send(Mc.swingPacket());
        return out;
    }

    private void miss(ServerPlayer p) {
        if (p.gameMode.getGameModeForPlayer().isSurvival()) missTime = 10;
    }

    /** Right click: entity, block, item; main hand, then offhand, as on the client. */
    JsonObject use(ServerPlayer p) {
        return use(p, true);
    }

    /** @param item also use the item in hand where the target does nothing; false for a click meant only for a block */
    JsonObject use(ServerPlayer p, boolean item) {
        JsonObject out = new JsonObject();
        if (p.isDeadOrDying()) return note(out, "the bot is dead");
        if (destroying) return note(out, "already breaking a block");
        rightClickDelay = 4;
        if (p.isUsingItem()) return note(out, "hands busy: an item is in use");
        HitResult hit = pick(p);
        describe(p, hit, out);
        ServerLevel level = Mc.level(p);
        for (InteractionHand hand : InteractionHand.values()) {
            ItemStack stack = p.getItemInHand(hand);
            if (!stack.isItemEnabled(level.enabledFeatures())) return out;
            if (hit instanceof EntityHitResult entityHit) {
                Entity entity = entityHit.getEntity();
                if (!level.getWorldBorder().isWithinBounds(entity.blockPosition())) return out;
                InteractionResult r = interact(p, entity, hand, entityHit.getLocation().subtract(entity.position()));
                //? if <26.1
                if (!r.consumesAction()) r = interact(p, entity, hand, null);
                if (r.consumesAction()) return result(out, hand, r);
            } else if (hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK) {
                InteractionResult r = useOn(p, hand, blockHit);
                if (r.consumesAction() || InteractionResult.FAIL.equals(r)) return result(out, hand, r);
            }
            if (item && !stack.isEmpty()) {
                InteractionResult r = useItem(p, hand);
                if (r.consumesAction()) {
                    out.addProperty("item", BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
                    return result(out, hand, r);
                }
            }
        }
        out.addProperty("result", "pass");
        return out;
    }

    /** Client tick end: held buttons (repeat use, mining) and walking; then player physics. */
    void end(ServerPlayer p) {
        if (held.contains(Key.USE) && rightClickDelay == 0 && !p.isUsingItem()) use(p);
        continueAttack(p, !attackedThisTick && held.contains(Key.ATTACK));
        move(p);
    }

    private void continueAttack(ServerPlayer p, boolean leftClick) {
        if (!leftClick) missTime = 0;
        if (missTime > 0 || p.isUsingItem()) return;
        HitResult hit = leftClick ? pick(p) : null;
        if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK && !p.level().getBlockState(block.getBlockPos()).isAir()) {
            if (continueDestroyBlock(p, block.getBlockPos(), block.getDirection())) bot.send(Mc.swingPacket());
        } else {
            stopDestroyBlock();
        }
    }

    private boolean startDestroyBlock(ServerPlayer p, BlockPos pos, Direction face) {
        GameType mode = p.gameMode.getGameModeForPlayer();
        if (p.blockActionRestricted(p.level(), pos, mode) || !p.level().getWorldBorder().isWithinBounds(pos)) return false;
        if (mode.isCreative()) {
            action(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, face);
            destroyDelay = 5;
        } else if (!destroying || !sameTarget(p, pos)) {
            if (destroying) bot.send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, destroyPos, face));
            BlockState state = p.level().getBlockState(pos);
            // Like the client: compute speed before the packet; the server may break a block immediately on START.
            boolean instant = !state.isAir() && state.getDestroyProgress(p, p.level(), pos) >= 1.0F;
            action(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, face);
            if (!instant) {
                destroying = true;
                destroyPos = pos.immutable();
                destroyingItem = p.getMainHandItem().copy();
                destroyProgress = 0;
            }
        }
        return true;
    }

    private boolean continueDestroyBlock(ServerPlayer p, BlockPos pos, Direction face) {
        if (destroyDelay > 0) {
            destroyDelay--;
            return true;
        }
        if (p.gameMode.getGameModeForPlayer().isCreative() && p.level().getWorldBorder().isWithinBounds(pos)) {
            destroyDelay = 5;
            action(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, face);
            return true;
        }
        if (!sameTarget(p, pos)) return startDestroyBlock(p, pos, face);
        BlockState state = p.level().getBlockState(pos);
        if (state.isAir()) {
            destroying = false;
            return false;
        }
        destroyProgress += state.getDestroyProgress(p, p.level(), pos);
        if (destroyProgress >= 1.0F) {
            destroying = false;
            action(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, face);
            if (p.level().getBlockState(pos).getBlock() == state.getBlock()) {
                late = pos.immutable();
                lateBlock = state.getBlock();
                lateUntil = bot.ticks() + LATE;
            }
            destroyProgress = 0;
            destroyDelay = 5;
        }
        return true;
    }

    private void stopDestroyBlock() {
        if (!destroying) return;
        bot.send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, destroyPos, Direction.DOWN));
        destroying = false;
        destroyProgress = 0;
    }

    private boolean sameTarget(ServerPlayer p, BlockPos pos) {
        //? if neoforge {
        return pos.equals(destroyPos) && !destroyingItem.shouldCauseBlockBreakReset(p.getMainHandItem());
        //?} else {
        /*// Vanilla's client check (MultiPlayerGameMode.sameDestroyTarget); NeoForge lets items refine it.
        return pos.equals(destroyPos) && ItemStack.isSameItemSameComponents(destroyingItem, p.getMainHandItem());
        *///?}
    }

    /**
     * A block is broken when it is another one after the packet: the server may refuse it (a claim, a right, another mod,
     * spawn protection), whatever the client reckoned.
     */
    private void action(ServerboundPlayerActionPacket.Action action, BlockPos pos, Direction face) {
        ServerPlayer p = bot.player();
        BlockState before = p.level().getBlockState(pos);
        bot.send(new ServerboundPlayerActionPacket(action, pos, face, ++sequence));
        if (!before.isAir() && p.level().getBlockState(pos).getBlock() != before.getBlock()) broke(pos);
    }

    /**
     * Entity interaction follows {@code handleInteract}: world border, reach, NeoForge event, entity itself,
     * advancement criterion, swing. {@code at} is a point on the entity (as tried first by the client); null means no point
     * (1.21.1 only: 26.x has one interaction, always with the point).
     */
    private static InteractionResult interact(ServerPlayer p, Entity entity, InteractionHand hand, Vec3 at) {
        ServerLevel level = Mc.level(p);
        //? if >=26.1 {
        /*if (!level.getWorldBorder().isWithinBounds(entity.blockPosition()) || !p.isWithinEntityInteractionRange(entity.getBoundingBox(), 3.0)) return InteractionResult.PASS;
        *///?} else {
        if (!level.getWorldBorder().isWithinBounds(entity.blockPosition()) || !p.canInteractWithEntity(entity.getBoundingBox(), 1.0)) return InteractionResult.PASS;
        //?}
        ItemStack stack = p.getItemInHand(hand);
        if (!stack.isItemEnabled(level.enabledFeatures())) return InteractionResult.PASS;
        ItemStack before = stack.copy();
        InteractionResult r;
        //? if >=26.1 {
        /*r = ua.zentix.almighty.platform.Platform.get().interactEntityAt(p, entity, at, hand);
        if (r == null) r = p.interactOn(entity, hand, at);
        *///?} else {
        if (at != null) {
            r = ua.zentix.almighty.platform.Platform.get().interactEntityAt(p, entity, at, hand);
            if (r == null) r = entity.interactAt(p, at, hand);
        } else {
            r = p.interactOn(entity, hand);
        }
        //?}
        if (r.consumesAction()) {
            CriteriaTriggers.PLAYER_INTERACTED_WITH_ENTITY.trigger(p, Mc.usedItem(r) ? before : ItemStack.EMPTY, entity);
            if (Mc.swings(r)) Mc.swing(p, hand);
        }
        return r;
    }

    /** Use on a block follows {@code handleUseItemOn}: reach, point within the block, height, building permission. */
    private static InteractionResult useOn(ServerPlayer p, InteractionHand hand, BlockHitResult hit) {
        ServerLevel level = Mc.level(p);
        ItemStack stack = p.getItemInHand(hand);
        BlockPos pos = hit.getBlockPos();
        if (!level.getWorldBorder().isWithinBounds(pos)) return InteractionResult.FAIL;
        //? if >=26.1 {
        /*if (!p.isWithinBlockInteractionRange(pos, 1.0)) return InteractionResult.PASS;
        *///?} else {
        if (!p.canInteractWithBlock(pos, 1.0)) return InteractionResult.PASS;
        //?}
        Vec3 inside = hit.getLocation().subtract(Vec3.atCenterOf(pos));
        if (Math.abs(inside.x) >= 1.0000001 || Math.abs(inside.y) >= 1.0000001 || Math.abs(inside.z) >= 1.0000001) return InteractionResult.PASS;
        int top = Mc.maxBuildHeight(level);
        if (pos.getY() >= top) {
            p.sendSystemMessage(Component.translatable("build.tooHigh", top - 1).withStyle(ChatFormatting.RED), true);
            return InteractionResult.PASS;
        }
        if (!level.mayInteract(p, pos)) return InteractionResult.PASS;
        InteractionResult r = p.gameMode.useItemOn(p, level, stack, hand, hit);
        if (r.consumesAction()) CriteriaTriggers.ANY_BLOCK_USE.trigger(p, pos, stack.copy());
        if (hit.getDirection() == Direction.UP && !r.consumesAction() && pos.getY() >= top - 1 && stack.getItem() instanceof BlockItem) {
            p.sendSystemMessage(Component.translatable("build.tooHigh", top - 1).withStyle(ChatFormatting.RED), true);
        } else if (Mc.swings(r)) {
            Mc.swing(p, hand);
        }
        return r;
    }

    /** Use an item in hand follows {@code handleUseItem}. */
    private static InteractionResult useItem(ServerPlayer p, InteractionHand hand) {
        ItemStack stack = p.getItemInHand(hand);
        if (stack.isEmpty() || !stack.isItemEnabled(p.level().enabledFeatures())) return InteractionResult.PASS;
        InteractionResult r = p.gameMode.useItem(p, Mc.level(p), stack, hand);
        if (Mc.swings(r)) Mc.swing(p, hand);
        return r;
    }

    /**
     * Walking as in {@code LocalPlayer.aiStep}: key impulses (sneaking and item use slow movement), sprinting,
     * sneaking, flying up/down; when riding, vehicle input packets and client-side vehicle actions ({@link Vehicles}).
     * Then server player physics ({@code doTick}) and what the server does on a movement packet: surrounding chunks and
     * visible entities ({@link #track}), fall damage, player movement (used by
     * projectiles: {@code getKnownMovement}), walking statistics and hunger. Physics does not move a rider:
     * its position belongs to the vehicle.
     */
    private void move(ServerPlayer p) {
        float forward = impulse(Key.FORWARD, Key.BACK), strafe = impulse(Key.LEFT, Key.RIGHT);
        boolean sneak = held.contains(Key.SNEAK), jump = held.contains(Key.JUMP);
        if (p.isCrouching() || p.isVisuallyCrawling()) {
            float f = (float) p.getAttributeValue(Attributes.SNEAKING_SPEED);
            forward *= f;
            strafe *= f;
        }
        if (p.isUsingItem() && !p.isPassenger()) {
            forward *= 0.2F;
            strafe *= 0.2F;
        }
        //? if >=26.1 {
        /*// The client sends its keys whenever they change, once its level is loaded (LocalPlayer.tick); sneaking and vehicle input come from them.
        net.minecraft.world.entity.player.Input keys = new net.minecraft.world.entity.player.Input(held.contains(Key.FORWARD),
                held.contains(Key.BACK), held.contains(Key.LEFT), held.contains(Key.RIGHT), jump, sneak, held.contains(Key.SPRINT));
        if (!bot.loading() && !keys.equals(inputSent)) {
            bot.send(new ServerboundPlayerInputPacket(keys));
            inputSent = keys;
        }
        *///?} else {
        if (sneak != shiftSent) {
            bot.send(new ServerboundPlayerCommandPacket(p, sneak ? ServerboundPlayerCommandPacket.Action.PRESS_SHIFT_KEY : ServerboundPlayerCommandPacket.Action.RELEASE_SHIFT_KEY));
            shiftSent = sneak;
        }
        //?}
        sprint(p, forward);
        // A client does not tick the player until the chunk below arrives (LocalPlayer.tick); the bot waits for chunks
        // its tick will touch: player physics reads blocks and fluids underfoot, and an unready chunk would load synchronously.
        if (!p.isPassenger() && !ready(p)) {
            // Its tickets are what it waits for: named anew once a second, whatever took them (a game rule, another mod).
            track(p, bot.ticks() % 20 == 0);
            return;
        }
        //? if >=26.1 {
        /*if (p.isPassenger()) {
            // The 1.21.1 input packet set a rider's movement (setPlayerInput); a 26.x client sets it itself (LocalPlayer.aiStep).
            p.xxa = strafe;
            p.zza = forward;
            p.setJumping(jump);
        }
        *///?} else {
        if (p.isPassenger()) bot.send(new ServerboundPlayerInputPacket(strafe, forward, jump, sneak));
        //?}
        bot.vehicles.tick(p, held);
        if (!p.isPassenger()) {
            p.xxa = strafe;
            p.zza = forward;
            p.setJumping(jump);
            if (p.getAbilities().flying) {
                int dir = (jump ? 1 : 0) - (sneak ? 1 : 0);
                if (dir != 0) p.setDeltaMovement(p.getDeltaMovement().add(0, dir * p.getAbilities().getFlyingSpeed() * 3.0F, 0));
            }
        }
        boolean riding = p.isPassenger();
        // Rider: the client starts its tick with zero velocity and seats it (rideTick); after player physics, the server
        // restores its tick-start position (absMoveTo to firstGood...). Otherwise a bot whose vehicle the world did not tick
        // (chunk outside simulation distance) would fall out of place while still riding.
        if (riding) p.setDeltaMovement(Vec3.ZERO);
        Vec3 before = p.position();
        var from = p.level();
        //? if >=26.1
        /*boolean level = p.getAbilities().flying && Math.abs(p.getDeltaMovement().y) < 0.003;*/
        p.doTick();
        if (p.isRemoved()) return;
        // Flying neither up nor down, a client finds itself off the ground (Entity.move). The server leaves that to a player's client, and
        // the bot would go on being slowed by a floor it once touched.
        //? if >=26.1
        /*if (level && !riding) p.setOnGround(false);*/
        if (riding && p.isPassenger()) p.absMoveTo(before.x, before.y, before.z, p.getYRot(), p.getXRot());
        Vec3 d = p.position().subtract(before);
        // A portal took it: a client sends no move for that. The server would count it as flown, and 26.4 looks at every block of such a way, when
        // it leads down, and loads their chunks in this very tick: 3 s for 7000 blocks.
        if (p.level() != from || d.lengthSqr() > LEAP * LEAP) d = Vec3.ZERO;
        track(p, false);
        if (!riding && !p.isPassenger()) {
            //? if >=26.4 {
            /*p.updateFallDistanceAndCheckFallDamageForClientControlledEntity(d, p.onGround());
            *///?} else {
            p.doCheckFallDamage(d.x, d.y, d.z, p.onGround());
            //?}
            p.setKnownMovement(d);
            // 1.21.1 has counted it already, as the server moved the body (ServerPlayer.travel): twice would also make it twice as hungry.
            //? if >=26.1
            /*p.checkMovementStatistics(d.x, d.y, d.z);*/
        }
    }

    /**
     * Moves the player's chunk tickets and works out anew who sees whom, when the bot has come into another section or
     * turned to or from a spectator. A real client's every movement packet does this, and each time it goes over every
     * tracked entity of the world; tickets change only here, and at section borders vanilla sees to mobs too. In between a
     * bot may be paired late with what came into its range: nothing reads that, since it hears by distance and sees the
     * world itself.
     */
    private void track(ServerPlayer p, boolean anyway) {
        if (!anyway && spectator == p.isSpectator() && SectionPos.of(p).equals(p.getLastSectionPos())) return;
        spectator = p.isSpectator();
        Mc.level(p).getChunkSource().move(p);
    }

    /**
     * All chunks around the bot's (vehicle's) box and the way it goes at its present speed are ready ({@code getChunkNow}),
     * with a margin of two blocks: vanilla looks for collisions one block further than a body moves, and the tick itself
     * may speed it up by a key's push or another's.
     */
    static boolean ready(Entity p) {
        AABB box = p.getBoundingBox().expandTowards(p.getDeltaMovement()).inflate(2.0);
        ServerChunkCache chunks = ((ServerLevel) p.level()).getChunkSource();
        for (int cx = Mth.floor(box.minX) >> 4; cx <= Mth.floor(box.maxX) >> 4; cx++) {
            for (int cz = Mth.floor(box.minZ) >> 4; cz <= Mth.floor(box.maxZ) >> 4; cz++) {
                if (chunks.getChunkNow(cx, cz) == null) return false;
            }
        }
        return true;
    }

    private float impulse(Key plus, Key minus) {
        boolean a = held.contains(plus), b = held.contains(minus);
        return a == b ? 0 : a ? 1 : -1;
    }

    /** Sprinting: held while the key is pressed and moving forward, with enough food, no blindness and no wall collision. */
    private void sprint(ServerPlayer p, float forward) {
        //? if neoforge {
        boolean able = (p.getFoodData().getFoodLevel() > 6 || p.mayFly()) && !p.isUsingItem()
        //?} else
        /*boolean able = (p.getFoodData().getFoodLevel() > 6 || p.getAbilities().mayfly) && !p.isUsingItem()*/
                && !p.hasEffect(MobEffects.BLINDNESS) && !p.isFallFlying() && !p.isPassenger();
        boolean want = held.contains(Key.SPRINT) && forward >= 0.8F && !p.isShiftKeyDown() && !(p.horizontalCollision && !p.minorHorizontalCollision);
        if (want && able) {
            if (!p.isSprinting()) bot.send(new ServerboundPlayerCommandPacket(p, ServerboundPlayerCommandPacket.Action.START_SPRINTING));
        } else if (p.isSprinting() && !p.isSwimming()) {
            bot.send(new ServerboundPlayerCommandPacket(p, ServerboundPlayerCommandPacket.Action.STOP_SPRINTING));
        }
    }

    /**
     * Crosshair target as in {@code GameRenderer.pick}: block (shape, ignoring fluids) within block interaction
     * reach, entity within entity reach, whichever is nearer; beyond reach is a miss. No chunk loading.
     */
    static HitResult pick(ServerPlayer p) {
        double blockRange = p.blockInteractionRange(), entityRange = p.entityInteractionRange();
        double range = Math.max(blockRange, entityRange), rangeSqr = range * range;
        Vec3 eye = p.getEyePosition(), look = p.getViewVector(1.0F);
        Rays.Hit ray = Rays.clip(Mc.level(p), eye, eye.add(look.scale(range)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, p);
        HitResult hit = ray.block();
        double blockDistSqr = hit.getLocation().distanceToSqr(eye);
        if (hit.getType() != HitResult.Type.MISS) {
            rangeSqr = blockDistSqr;
            range = Math.sqrt(rangeSqr);
        }
        Vec3 end = eye.add(look.scale(range));
        AABB box = p.getBoundingBox().expandTowards(look.scale(range)).inflate(1.0);
        EntityHitResult entity = ProjectileUtil.getEntityHitResult(p, eye, end, box, Rays.PICKABLE, rangeSqr);
        if (entity != null && entity.getLocation().distanceToSqr(eye) < blockDistSqr) return within(entity, eye, entityRange);
        return within(hit, eye, blockRange);
    }

    private static HitResult within(HitResult hit, Vec3 eye, double range) {
        Vec3 at = hit.getLocation();
        if (at.closerThan(eye, range)) return hit;
        return BlockHitResult.miss(at, Mc.nearest(at.x - eye.x, at.y - eye.y, at.z - eye.z), BlockPos.containing(at));
    }

    /** Click target for the step result. */
    static void describe(ServerPlayer p, HitResult hit, JsonObject out) {
        if (hit instanceof EntityHitResult e) {
            JsonObject t = new JsonObject();
            t.addProperty("entity", EntityType.getKey(e.getEntity().getType()).toString());
            t.addProperty("name", e.getEntity().getName().getString());
            if (!(e.getEntity() instanceof ServerPlayer) && e.getEntity().hasCustomName()) t.add("untrusted", ua.zentix.almighty.feed.Inbox.untrusted("name"));
            t.addProperty("uuid", e.getEntity().getUUID().toString());
            out.add("target", t);
        } else if (hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK) {
            JsonObject t = new JsonObject();
            t.addProperty("block", BuiltInRegistries.BLOCK.getKey(p.level().getBlockState(b.getBlockPos()).getBlock()).toString());
            t.add("pos", Observe.pos(b.getBlockPos()));
            t.addProperty("face", b.getDirection().getSerializedName());
            out.add("target", t);
        } else {
            out.addProperty("target", "nothing within reach");
        }
    }

    private static JsonObject result(JsonObject out, InteractionHand hand, InteractionResult r) {
        out.addProperty("hand", hand == InteractionHand.MAIN_HAND ? "main" : "off");
        out.addProperty("result", Mc.resultName(r));
        return out;
    }

    private static JsonObject note(JsonObject out, String why) {
        out.addProperty("ignored", why);
        return out;
    }
}
