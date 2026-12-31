package ua.zentix.almighty.mixin.client;

import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.client.diagnose.Recorder;

/**
 * Counts the blocks a server changes and the chunks it sends: what a client has to draw anew. A mixin because no loader has an
 * event for a changed block on a client. The end of each method is reached on the client's thread alone.
 */
@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerMixin {
    @Inject(method = "handleBlockUpdate", at = @At("TAIL"))
    private void almighty$block(ClientboundBlockUpdatePacket packet, CallbackInfo ci) {
        Recorder.blocks(1);
    }

    @Inject(method = "handleChunkBlocksUpdate", at = @At("TAIL"))
    private void almighty$blocks(ClientboundSectionBlocksUpdatePacket packet, CallbackInfo ci) {
        packet.runUpdates((pos, state) -> Recorder.blocks(1));
    }

    @Inject(method = "handleLevelChunkWithLight", at = @At("TAIL"))
    private void almighty$chunk(ClientboundLevelChunkWithLightPacket packet, CallbackInfo ci) {
        Recorder.chunk();
    }
}
