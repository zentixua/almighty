package ua.zentix.almighty.platform;

import io.netty.buffer.ByteBuf;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.protocol.Packet;

import java.io.DataOutput;
import java.io.UTFDataFormatException;

/**
 * No text disconnects its readers (#806). A string over {@link PlainText#MAX_UTF} cannot be encoded, and the exception
 * closes the connection of everyone the packet goes to: whoever wrote the text, and by whatever way (a command, block
 * data, a script, a datapack, a stored compound shown as text). Every such string passes the game's packet codec, so the
 * guard is there ({@code mixin/IdDispatchCodecMixin}): a packet of the game that failed for this alone is encoded once
 * more with the output vanilla saves worlds with ({@link NbtIo.StringFallbackDataOutput}), which logs the string and
 * writes an empty one. The reader sees what a restart would leave of it.
 *
 * <p>A mixin, as neither loader has an event there. Vanilla's own answer, a skippable packet ({@link Packet#isSkippable}),
 * covers chat only, and not on NeoForge, whose packet splitter encodes first and fails outside it; skipping other packets
 * would drop a whole chunk or inventory for one string. A packet that can be sent keeps its bytes, and another mod's packet
 * is never touched.
 */
public final class PacketText {
    /** Set while a packet is encoded again (the connection's own thread). */
    private static final ThreadLocal<Boolean> AGAIN = new ThreadLocal<>();

    private PacketText() {}

    /** Encodes {@code packet} into {@code out}; a string too long to send does not fail a packet of the game. */
    public static void encode(ByteBuf out, Packet<?> packet, Runnable encode) {
        int start = out.writerIndex();
        try {
            encode.run();
        } catch (RuntimeException e) {
            if (!vanillas(packet) || !tooLong(e)) throw e;
            out.writerIndex(start);
            AGAIN.set(true);
            try {
                encode.run();
            } finally {
                AGAIN.remove();
            }
        }
    }

    /** What a packet's NBT is written to ({@code mixin/FriendlyByteBufMixin}). */
    public static DataOutput output(DataOutput out) {
        return AGAIN.get() == null ? out : new NbtIo.StringFallbackDataOutput(out);
    }

    /** The game's own packet: no mod's payload or packet. */
    private static boolean vanillas(Packet<?> packet) {
        var id = packet.type().id();
        return id.getNamespace().equals("minecraft") && !id.getPath().equals("custom_payload");
    }

    private static boolean tooLong(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) if (t instanceof UTFDataFormatException) return true;
        return false;
    }
}
