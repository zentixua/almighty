package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.IdDispatchCodec;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ua.zentix.almighty.platform.PacketText;

/**
 * The codec every packet is written by. Here and not in {@code PacketEncoder}: NeoForge's packet splitter runs this codec
 * before that encoder, and its exception closes the connection just the same. Why a mixin: {@link PacketText}.
 */
@Mixin(IdDispatchCodec.class)
abstract class IdDispatchCodecMixin {
    @WrapOperation(method = "encode(Lio/netty/buffer/ByteBuf;Ljava/lang/Object;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/network/codec/StreamCodec;encode(Ljava/lang/Object;Ljava/lang/Object;)V"))
    private void almighty$encode(StreamCodec<?, ?> codec, Object out, Object value, Operation<Void> encode) {
        if (value instanceof Packet<?> packet) PacketText.encode((ByteBuf) out, packet, () -> encode.call(codec, out, value));
        else encode.call(codec, out, value);
    }
}
