package ua.zentix.almighty.mixin;

import net.minecraft.network.FriendlyByteBuf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import ua.zentix.almighty.platform.PacketText;

import java.io.DataOutput;

/** Where the NBT of every packet is written, components and items included; what for: {@link PacketText}. */
@Mixin(FriendlyByteBuf.class)
abstract class FriendlyByteBufMixin {
    @ModifyArg(method = "writeNbt(Lio/netty/buffer/ByteBuf;Lnet/minecraft/nbt/Tag;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/nbt/NbtIo;writeAnyTag(Lnet/minecraft/nbt/Tag;Ljava/io/DataOutput;)V"))
    private static DataOutput almighty$output(DataOutput out) {
        return PacketText.output(out);
    }
}
