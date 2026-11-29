package ua.zentix.almighty.ui;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import ua.zentix.almighty.Almighty;

/** The one payload of the {@value UiProtocol#CHANNEL} channel: a {@link UiProtocol} message as JSON text. */
public record UiPayload(String json) implements CustomPacketPayload {
    public static final CustomPacketPayload.Type<UiPayload> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(Almighty.ID, "ui"));
    public static final StreamCodec<FriendlyByteBuf, UiPayload> CODEC =
            StreamCodec.composite(ByteBufCodecs.stringUtf8(UiProtocol.MAX_CHARS), UiPayload::json, UiPayload::new);

    @Override
    public CustomPacketPayload.Type<UiPayload> type() {
        return TYPE;
    }
}
