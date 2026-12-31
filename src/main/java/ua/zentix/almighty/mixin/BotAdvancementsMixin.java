package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.bot.BotPlayer;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A bot's advancements are written only when it earned or lost something since they were last written or read. Vanilla
 * writes everybody's at every save (each autosave, {@code /save-all}, {@code /reload}), and goes over every advancement of
 * the server for each player to do so: with thousands of them and a crowd of bots, most of the pause of an autosave.
 * Nothing it earned is lost: the file already holds what is skipped, and a missing file is written again (one changed by
 * hand while its bot is online stays as it is until the bot's next change). A mixin because no loader event or setting
 * decides about this write. People's are written as ever.
 */
@Mixin(PlayerAdvancements.class)
abstract class BotAdvancementsMixin {
    @Shadow
    private ServerPlayer player;

    @Shadow
    @Final
    private Path playerSavePath;

    /** Whether the file lacks something; no initializer, since loading in the constructor may already set it. */
    @Unique
    private boolean almighty$changed;

    // At the grant itself, not at the method's end: a reward that throws comes after it.
    @ModifyExpressionValue(method = "award", at = @At(value = "INVOKE", target = "Lnet/minecraft/advancements/AdvancementProgress;grantProgress(Ljava/lang/String;)Z"))
    private boolean almighty$granted(boolean changed) {
        almighty$changed |= changed;
        return changed;
    }

    @ModifyExpressionValue(method = "revoke", at = @At(value = "INVOKE", target = "Lnet/minecraft/advancements/AdvancementProgress;revokeProgress(Ljava/lang/String;)Z"))
    private boolean almighty$revoked(boolean changed) {
        almighty$changed |= changed;
        return changed;
    }

    @Inject(method = "save", at = @At("HEAD"), cancellable = true)
    private void almighty$onlyWhatChanged(CallbackInfo ci) {
        if (player instanceof BotPlayer && !almighty$changed && !Files.notExists(playerSavePath)) ci.cancel();
    }

    /**
     * Only here, where everything is encoded and the writing begins: a save that ends before has written nothing. The target
     * goes without its class, which 26.x moved to another package.
     */
    @Inject(method = "save", at = @At(value = "INVOKE", target = "createDirectoriesSafe(Ljava/nio/file/Path;)V"))
    private void almighty$writing(CallbackInfo ci) {
        almighty$changed = false;
    }

    /** The write failed (vanilla only logs it): the next save tries again. */
    @Inject(method = "save", at = @At(value = "INVOKE", target = "Lorg/slf4j/Logger;error(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V"))
    private void almighty$notWritten(CallbackInfo ci) {
        almighty$changed = true;
    }
}
