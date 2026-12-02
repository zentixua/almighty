package ua.zentix.almighty.spike;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.DefaultFileRegion;
import io.netty.channel.ServerChannel;
import io.netty.channel.local.LocalServerChannel;
import io.netty.util.concurrent.ScheduledFuture;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.platform.Reflect;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * SPIKE (vision plan E6.5, REVIEW I9): resource packs served on the game port, so an owner whose host exposes only
 * that port needs nothing else. The approach of Polymer's AutoHost: sniff the first bytes of every new connection on
 * the game port; {@code GET } is HTTP (a Minecraft frame starts with a VarInt length and packet id 0, the legacy ping
 * with 0xFE, so the two never collide), anything else is handed to vanilla's pipeline untouched.
 *
 * <p>No mixin: the handler is added to the listening channels' own pipelines after start
 * ({@code ServerConnectionListener.channels}, Mojang-named on every node), before Netty's acceptor, and puts a sniffer
 * first in each accepted connection, ahead of vanilla's handlers. Netty's HTTP codec is not used: 1.21.1 ships no
 * {@code netty-codec-http}; the request line is three plain tokens.
 *
 * <p>The sniffer also reads the handshake ({@code ClientIntentionPacket}, through vanilla's own codec) to learn the
 * host and port each player typed (after SRV resolution), so a push can name a URL that player can reach.
 */
public final class GamePortPacks {
    private static final Logger LOG = LoggerFactory.getLogger("almighty-spike");
    private static final byte[] GET = "GET ".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_HEAD = 8192;
    private static final int MAX_HANDSHAKE = 300;
    private static final Map<SocketAddress, String> HOSTS = new ConcurrentHashMap<>();
    public static final AtomicLong SERVED = new AtomicLong();
    public static final AtomicLong SNIFFED = new AtomicLong();
    public static final AtomicLong SNIFF_NANOS = new AtomicLong();
    private static volatile Path dir;

    private GamePortPacks() {}

    /** On a dedicated server after start: hook every TCP listener. Returns how many listeners were hooked. */
    @SuppressWarnings("unchecked")
    public static int install(MinecraftServer server) {
        dir = server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("packs");
        List<ChannelFuture> channels;
        try {
            channels = (List<ChannelFuture>) Reflect.field(server.getConnection().getClass(), "channels").get(server.getConnection());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        int hooked = 0;
        synchronized (channels) {
            for (ChannelFuture f : channels) {
                Channel ch = f.channel();
                if (!(ch instanceof ServerChannel) || ch instanceof LocalServerChannel) continue;
                if (ch.pipeline().get("almighty_pack_accept") != null) continue;
                ch.pipeline().addFirst("almighty_pack_accept", Accept.INSTANCE);
                hooked++;
            }
        }
        LOG.info("SPIKE E6.5 game-port pack host on {} listener(s), serving {}", hooked, dir);
        return hooked;
    }

    /** The URL this player can reach the game port at: the host and port from their own handshake. */
    public static String urlFor(ServerPlayer player, String sha1) {
        String host = HOSTS.get(player.connection.getRemoteAddress());
        return host == null ? null : "http://" + host + "/pack/" + sha1 + ".zip";
    }

    /** Vanilla's per-pack push to one player, with the URL from their handshake. */
    public static String push(MinecraftServer server, String player, String sha1, boolean required, String prompt) {
        ServerPlayer p = server.getPlayerList().getPlayerByName(player);
        if (p == null) return "no player " + player;
        String url = urlFor(p, sha1);
        if (url == null) return "no handshake host for " + player;
        UUID id = UUID.nameUUIDFromBytes(sha1.getBytes(StandardCharsets.UTF_8));
        p.connection.send(new ClientboundResourcePackPushPacket(id, url, sha1, required, Optional.ofNullable(prompt).map(Component::literal)));
        return url;
    }

    /** On the listening channel: every accepted connection gets a sniffer first, before vanilla's initializer runs. */
    @ChannelHandler.Sharable
    static final class Accept extends ChannelInboundHandlerAdapter {
        static final Accept INSTANCE = new Accept();

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof Channel child) child.pipeline().addLast("almighty_pack_sniff", new Sniff());
            ctx.fireChannelRead(msg);
        }
    }

    /** First handler of one connection: decides HTTP or Minecraft from its first bytes, then gets out of the way. */
    static final class Sniff extends ChannelInboundHandlerAdapter {
        private ByteBuf buf = Unpooled.buffer(64);
        private boolean http;
        private ScheduledFuture<?> deadline;

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            long t0 = System.nanoTime();
            ByteBuf in = (ByteBuf) msg;
            try {
                if (buf == null) return; // answered already; ignore the rest
                buf.writeBytes(in);
            } finally {
                in.release();
            }
            if (!http) {
                int decided = decide();
                if (decided < 0) {
                    SNIFF_NANOS.addAndGet(System.nanoTime() - t0);
                    return; // need more bytes
                }
                if (decided == 0) {
                    recordHandshake(ctx);
                    ByteBuf pass = buf;
                    buf = null;
                    ctx.pipeline().remove(this);
                    SNIFFED.incrementAndGet();
                    SNIFF_NANOS.addAndGet(System.nanoTime() - t0);
                    ctx.fireChannelRead(pass);
                    return;
                }
                http = true;
                // vanilla's 30 s read timeout would cut a long download; our own deadline covers the request head
                if (ctx.pipeline().get("timeout") != null) ctx.pipeline().remove("timeout");
                deadline = ctx.executor().schedule(() -> ctx.close(), 10, TimeUnit.SECONDS);
            }
            int end = headEnd();
            if (end < 0) {
                if (buf.readableBytes() > MAX_HEAD) answer(ctx, 431, "Request Header Fields Too Large", null);
                return;
            }
            String line = buf.toString(0, buf.indexOf(0, end, (byte) '\r'), StandardCharsets.US_ASCII);
            String[] parts = line.split(" ");
            String target = parts.length == 3 ? parts[1] : "";
            Path file = null;
            if (target.length() == 50 && target.startsWith("/pack/") && target.endsWith(".zip") && hex(target.substring(6, 46))) {
                Path f = dir == null ? null : dir.resolve(target.substring(6, 50));
                if (f != null && Files.isRegularFile(f)) file = f;
            }
            if (file == null) answer(ctx, 404, "Not Found", null);
            else answer(ctx, 200, "OK", file);
        }

        /** -1 undecided, 0 Minecraft, 1 HTTP. */
        private int decide() {
            int n = Math.min(buf.readableBytes(), GET.length);
            for (int i = 0; i < n; i++) if (buf.getByte(i) != GET[i]) return framedEnough() ? 0 : -1;
            return n == GET.length ? 1 : -1;
        }

        /** Holds a Minecraft connection's first bytes until its handshake frame is whole (bounded), to read the host. */
        private boolean framedEnough() {
            if ((buf.getByte(0) & 0xFF) == 0xFE || buf.readableBytes() >= MAX_HANDSHAKE) return true;
            int len = 0, shift = 0, i = 0;
            while (i < buf.readableBytes() && i < 3) {
                byte b = buf.getByte(i++);
                len |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) return buf.readableBytes() >= i + len || len > MAX_HANDSHAKE;
                shift += 7;
            }
            return i >= 3;
        }

        private void recordHandshake(ChannelHandlerContext ctx) {
            try {
                FriendlyByteBuf b = new FriendlyByteBuf(buf.duplicate());
                int len = b.readVarInt();
                if (b.readableBytes() < len || b.readVarInt() != 0) return;
                ClientIntentionPacket hello = ClientIntentionPacket.STREAM_CODEC.decode(b);
                String host = hello.hostName();
                int zero = host.indexOf('\0');
                if (zero >= 0) host = host.substring(0, zero);
                if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
                if (host.indexOf(':') >= 0) host = "[" + host + "]";
                SocketAddress remote = ctx.channel().remoteAddress();
                HOSTS.put(remote, host + ":" + hello.port());
                ctx.channel().closeFuture().addListener(f -> HOSTS.remove(remote));
            } catch (RuntimeException ignored) {
                // not a handshake we can read: vanilla's pipeline decides what it is
            }
        }

        private int headEnd() {
            for (int i = 3; i < buf.readableBytes(); i++)
                if (buf.getByte(i) == '\n' && buf.getByte(i - 1) == '\r' && buf.getByte(i - 2) == '\n' && buf.getByte(i - 3) == '\r') return i + 1;
            return -1;
        }

        private void answer(ChannelHandlerContext ctx, int status, String reason, Path file) {
            if (deadline != null) deadline.cancel(false);
            buf.release();
            buf = null;
            long size = 0;
            try {
                if (file != null) size = Files.size(file);
            } catch (java.io.IOException e) {
                status = 404;
                reason = "Not Found";
                file = null;
            }
            String head = "HTTP/1.1 " + status + " " + reason + "\r\nConnection: close\r\nContent-Length: " + size
                    + (file != null ? "\r\nContent-Type: application/zip\r\nCache-Control: public, max-age=31536000, immutable" : "") + "\r\n\r\n";
            ctx.write(Unpooled.copiedBuffer(head, StandardCharsets.US_ASCII));
            if (file != null) {
                ctx.write(new DefaultFileRegion(file.toFile(), 0, size));
                SERVED.incrementAndGet();
            }
            ctx.writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(ChannelFutureListener.CLOSE);
            if (ctx.channel().remoteAddress() instanceof InetSocketAddress a)
                LOG.info("SPIKE E6.5 {} {} {} bytes to {}", status, file == null ? "-" : file.getFileName(), size, a.getAddress().getHostAddress());
        }

        @Override
        public void handlerRemoved(ChannelHandlerContext ctx) {
            if (buf != null) {
                buf.release();
                buf = null;
            }
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
            if (http) ctx.close();
            else ctx.fireExceptionCaught(cause);
        }

        private static boolean hex(String s) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) return false;
            }
            return true;
        }
    }
}
