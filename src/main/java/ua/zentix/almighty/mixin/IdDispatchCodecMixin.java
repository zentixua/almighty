package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.IdDispatchCodec;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import ua.zentix.almighty.platform.PacketText;

/**
 * The codec every packet is written by. Here and not in {@code PacketEncoder}: NeoForge's packet splitter runs this codec
 * before that encoder, and its exception closes the connection just the same. Why a mixin: {@link PacketText}.
 */
@Mixin(IdDispatchCodec.class)
abstract class IdDispatchCodecMixin {
    @WrapMethod(method = "encode(Lio/netty/buffer/ByteBuf;Ljava/lang/Object;)V")
    private void almighty$encode(ByteBuf out, Object value, Operation<Void> encode) {
        @SuppressWarnings("unchecked") StreamCodec<ByteBuf, Object> codec = (StreamCodec<ByteBuf, Object>) (Object) this;
        if (value instanceof Packet<?> packet) PacketText.encode(out, packet, () -> encode.call(out, value), () -> codec.decode(out));
        else encode.call(out, value);
    }
}
