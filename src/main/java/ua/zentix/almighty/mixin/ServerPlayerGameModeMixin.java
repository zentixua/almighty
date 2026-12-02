package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.platform.Mc;

/**
 * A player's break inside GM work (a bot's program, G12): everything {@code destroyBlock} spawns (the block's loot, a
 * container's contents, experience) is that break's drop, and so is what went straight into the breaker's inventory or
 * experience (a mod's auto-pickup), so an undo can take it back before putting the block back.
 *
 * <p>Why a mixin: the loaders' break events fire at one end of the break only (NeoForge's before the block goes,
 * Fabric's {@code AFTER} once a container's contents already lie on the ground), and no event brackets the whole call.
 * The frame is opened and closed around the call itself, so nothing outside it (a rule's nested change, the bot's next
 * step) is taken for a drop. One volatile read outside GM work.
 */
@Mixin(ServerPlayerGameMode.class)
abstract class ServerPlayerGameModeMixin {
    @Shadow
    protected ServerLevel level;
    @Shadow
    @org.spongepowered.asm.mixin.Final
    protected net.minecraft.server.level.ServerPlayer player;

    @Inject(method = "destroyBlock", at = @At("HEAD"))
    private void almighty$breaking(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        Journal.breaking(Mc.id(level.dimension()).toString(), pos, player);
    }

    @Inject(method = "destroyBlock", at = @At("RETURN"))
    private void almighty$broken(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        Journal.broken(pos, Boolean.TRUE.equals(cir.getReturnValue()));
    }
}
