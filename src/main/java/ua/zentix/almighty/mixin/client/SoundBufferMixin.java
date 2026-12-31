package ua.zentix.almighty.mixin.client;

import com.mojang.blaze3d.audio.SoundBuffer;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.client.page.Sounds;

import java.util.concurrent.CompletableFuture;

/** The samples of a program's sound ({@link Sounds}), which lie in no resource pack: the loaders let a sound bring a stream of its own, and none a whole buffer. */
@Mixin(SoundBufferLibrary.class)
public abstract class SoundBufferMixin {
    @Inject(method = "getCompleteBuffer", at = @At("HEAD"), cancellable = true)
    private void almighty$whole(ResourceLocation path, CallbackInfoReturnable<CompletableFuture<SoundBuffer>> back) {
        if (Sounds.whole(path) instanceof CompletableFuture<SoundBuffer> own) back.setReturnValue(own);
    }

    @Inject(method = "getStream", at = @At("HEAD"), cancellable = true)
    private void almighty$stream(ResourceLocation path, boolean loop, CallbackInfoReturnable<CompletableFuture<AudioStream>> back) {
        if (Sounds.stream(path) instanceof CompletableFuture<AudioStream> own) back.setReturnValue(own);
    }

    /** The sound engine begins anew, and what the card held is gone. */
    @Inject(method = "clear", at = @At("HEAD"))
    private void almighty$cleared(CallbackInfo to) {
        Sounds.cleared();
    }
}
