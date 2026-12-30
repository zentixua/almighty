package ua.zentix.almighty.platform;

import com.mojang.logging.LogUtils;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.EncoderException;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.protocol.Packet;

import java.io.DataOutput;
import java.io.UTFDataFormatException;

/**
 * No text disconnects its readers (#806). A string over {@link PlainText#MAX_UTF} (a name or id: {@link PlainText#MAX_NAME})
 * cannot be encoded, and the exception closes the connection of everyone the packet goes to: whoever wrote the text, and by
 * whatever way (a command, block data, a script, a datapack, a stored compound shown as text). Every such string passes
 * the game's packet codec, so the guard is there ({@code mixin/IdDispatchCodecMixin}). A packet of the game that failed for
 * this alone is encoded once more with the output vanilla saves worlds with ({@link NbtIo.StringFallbackDataOutput}),
 * which logs the string and writes an empty one: the reader sees what a restart would leave of it. Where the client could
 * not read that (a link without an address, a name), the packet is dropped as vanilla drops a skippable one.
 *
 * <p>A mixin, as neither loader has an event there. Vanilla's own answer, a skippable packet ({@link Packet#isSkippable}),
 * covers chat only, and not on NeoForge, whose packet splitter encodes first and fails outside it; dropping every such
 * packet would lose a whole chunk or inventory for one string. A packet that can be sent keeps its bytes, and another
 * mod's packet is never touched.
 */
public final class PacketText {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    /** Set while a packet is encoded again (the connection's own thread). */
    private static final ThreadLocal<Boolean> AGAIN = new ThreadLocal<>();

    private PacketText() {}

    /** Encodes {@code packet} into {@code out}; {@code decode} reads it back from there, as the client will. */
    public static void encode(ByteBuf out, Packet<?> packet, Runnable encode, Runnable decode) {
        int start = out.writerIndex(), reader = out.readerIndex();
        try {
            encode.run();
        } catch (RuntimeException e) {
            if (!vanillas(packet) || !tooLong(e)) throw e;
            try {
                out.writerIndex(start);
                again(encode);
                out.readerIndex(start);
                decode.run();
            } catch (RuntimeException unreadable) {
                LOG.warn("Not sent, a string in it is too long: {}", packet.type());
                throw skipped(e);
            } finally {
                out.readerIndex(reader);
            }
        }
    }

    private static void again(Runnable encode) {
        AGAIN.set(true);
        try {
            encode.run();
        } finally {
            AGAIN.remove();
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

    /** NBT's own exception, or the one of {@code writeUtf}, which has no type of its own. */
    private static boolean tooLong(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof UTFDataFormatException) return true;
            if (t instanceof EncoderException && t.getMessage() != null && t.getMessage().startsWith("String too big")) return true;
        }
        return false;
    }

    /** What the connection logs without closing. */
    private static EncoderException skipped(RuntimeException e) {
        //? if >=26.1 {
        /*return new net.minecraft.network.SkipPacketEncoderException(e);
        *///?} else {
        return new net.minecraft.network.SkipPacketException(e);
        //?}
    }
}
