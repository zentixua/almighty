package ua.zentix.almighty.packs;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelProgressiveFuture;
import io.netty.channel.ChannelProgressiveFutureListener;
import io.netty.channel.ChannelProgressivePromise;
import io.netty.channel.DefaultFileRegion;
import io.netty.channel.ServerChannel;
import io.netty.channel.local.LocalServerChannel;
import io.netty.util.concurrent.ScheduledFuture;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.platform.Reflect;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Resource packs served on the game port itself (E6.6, the design in {@code contributing/design/resource-pack-hosting.md}), so an
 * owner whose host exposes only that port needs nothing else. The first bytes of every new connection are read: a
 * request line starting {@code GET } or {@code HEAD } is HTTP (a Minecraft frame starts with a VarInt length and packet
 * id 0, the legacy ping with {@code 0xFE}, so neither ever looks like one); anything else goes to vanilla untouched.
 * Only {@code GET|HEAD /pack/<sha1>.zip} is answered, from the hash-named pack store; any other HTTP path is handed on
 * unchanged (another mod's host, such as Polymer's AutoHost, sees it as if we were not there).
 *
 * <p>Why our own: vanilla has no pack host and no push command (the one mechanism E6 adds), the loaders none either;
 * Polymer's AutoHost does the same with a mixin on {@code Connection} and is Fabric only. No mixin here: a handler is
 * added to the listening channels' own pipelines after start ({@code ServerConnectionListener.channels}, the same
 * Mojang name on every node), before Netty's acceptor, and puts the sniffer first in each accepted connection. Netty's
 * HTTP codec is not used: 1.21.1 ships no {@code netty-codec-http}; the request line is three plain tokens. A missing
 * field logs and leaves hosting off ({@code packs.public_url} still works); it never fails the server's start.
 *
 * <p>The sniffer also reads the handshake through vanilla's own codec, to learn the host and port each player typed,
 * so a push names a URL that player can reach ({@link #urlFor}). Bounds: a request head of 8 KB (431) within 10 s, a
 * download that makes no write progress for 30 s is closed, at most {@value #PER_ADDRESS} downloads per address and
 * {@value #TOTAL} in all (503). A connection that is not HTTP is never held back: its bytes go on at once, and a tap
 * behind them reads the handshake as it passes. All of it runs on Netty's IO threads, never the server thread; files go
 * out zero-copy.
 */
public final class PackHost {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");
    private static final byte[] GET = "GET ".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] HEAD = "HEAD ".getBytes(StandardCharsets.US_ASCII);
    static final int MAX_HEAD = 8192;
    private static final int MAX_HANDSHAKE = 300;
    /**
     * Downloads at once per address and in all (E6.6 review: a household or school behind one address, a required pack
     * pushed to everyone in one tick). Zero-copy sends cost file descriptors, not CPU, so the bounds sit well above player
     * counts; past them a request gets 503 and the owner's log says so (the client counts it as a failed download).
     */
    static final int PER_ADDRESS = 32;
    static final int TOTAL = 1024;
    private static final long STALL_SECONDS = 30;
    private static final String ACCEPT = "almighty_pack_accept";
    private static final String SNIFF = "almighty_pack_sniff";
    private static final String TAP = "almighty_pack_tap";

    private static final Map<SocketAddress, String> HOSTS = new ConcurrentHashMap<>();
    private static final Map<InetAddress, AtomicInteger> DOWNLOADS = new ConcurrentHashMap<>();
    private static final AtomicInteger ALL = new AtomicInteger();
    private static volatile Path dir;
    private static volatile List<Channel> hooked = List.of();

    private PackHost() {}

    /** Where pack files are served from (also in GameTest, where nothing listens). */
    static void dir(Path d) {
        dir = d;
    }

    /** On a dedicated server after start: hook every TCP listener. Returns how many were hooked (0: hosting off). */
    @SuppressWarnings("unchecked")
    public static int install(MinecraftServer server, Path packs) {
        dir = packs;
        List<ChannelFuture> channels;
        try {
            channels = (List<ChannelFuture>) Reflect.field(server.getConnection().getClass(), "channels").get(server.getConnection());
        } catch (IllegalAccessException | RuntimeException e) {
            LOG.warn("Almighty packs: the game port cannot serve packs here ({}); set packs.public_url to host them elsewhere", e.toString());
            return 0;
        }
        List<Channel> out = new ArrayList<>();
        synchronized (channels) {
            for (ChannelFuture f : channels) {
                Channel ch = f.channel();
                if (!(ch instanceof ServerChannel) || ch instanceof LocalServerChannel) continue;
                if (ch.pipeline().get(ACCEPT) != null) continue;
                ch.pipeline().addFirst(ACCEPT, Accept.INSTANCE);
                out.add(ch);
            }
        }
        hooked = out;
        LOG.info("Almighty packs: served on the game port ({} listener(s))", out.size());
        return out.size();
    }

    /** At stop: the listeners go back to vanilla's own pipeline. */
    public static void uninstall() {
        for (Channel ch : hooked) {
            try {
                if (ch.pipeline().get(ACCEPT) != null) ch.pipeline().remove(ACCEPT);
            } catch (RuntimeException ignored) {
                // Closed already.
            }
        }
        hooked = List.of();
        HOSTS.clear();
    }

    /** Whether the game port serves packs (a dedicated server whose listeners were hooked). */
    public static boolean hosting() {
        return !hooked.isEmpty();
    }

    /**
     * The URL {@code player} can fetch {@code sha1}'s pack at: the owner's {@code packs.public_url} base when set (proxies,
     * Minecraft-only tunnels, a CDN), else the game port at the host and port from their own handshake; null when neither
     * is known (nothing hosts packs, or a connection we did not see: a bot, a mock player).
     */
    public static String urlFor(ServerPlayer player, String sha1, String publicUrl) {
        if (publicUrl != null && !publicUrl.isBlank()) {
            String base = publicUrl.strip();
            return (base.endsWith("/") ? base : base + "/") + sha1 + ".zip";
        }
        if (!hosting() || player.connection == null) return null;
        String host = HOSTS.get(player.connection.getRemoteAddress());
        return host == null ? null : "http://" + host + "/pack/" + sha1 + ".zip";
    }

    /** On the listening channel: every accepted connection gets the sniffer first, before vanilla's initializer runs. */
    @ChannelHandler.Sharable
    static final class Accept extends ChannelInboundHandlerAdapter {
        static final Accept INSTANCE = new Accept();

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof Channel child) child.pipeline().addLast(SNIFF, new Sniff());
            ctx.fireChannelRead(msg);
        }
    }

    /** What the first bytes say: not enough yet, Minecraft, or an HTTP request. */
    enum Kind { MORE, MINECRAFT, HTTP }

    /** The kind of a connection from its first bytes (package-private for {@code PackHostTest}). */
    static Kind decide(ByteBuf buf) {
        boolean maybeGet = starts(buf, GET), maybeHead = starts(buf, HEAD);
        // Not a request line: Minecraft (or a proxy header another mod reads), handed on at once, never held back.
        if (!maybeGet && !maybeHead) return Kind.MINECRAFT;
        if (maybeGet && buf.readableBytes() >= GET.length || maybeHead && buf.readableBytes() >= HEAD.length) return Kind.HTTP;
        return Kind.MORE;
    }

    /** Whether the bytes so far agree with {@code word} (as far as they go). */
    private static boolean starts(ByteBuf buf, byte[] word) {
        int n = Math.min(buf.readableBytes(), word.length);
        for (int i = 0; i < n; i++) if (buf.getByte(i) != word[i]) return false;
        return true;
    }

    /** The pack a request target names ({@code /pack/<40 hex>.zip}), or null: another path, handed on. */
    static String packOf(String target) {
        if (target.length() != 50 || !target.startsWith("/pack/") || !target.endsWith(".zip")) return null;
        String sha = target.substring(6, 46);
        for (int i = 0; i < sha.length(); i++) {
            char c = sha.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) return null;
        }
        return sha;
    }

    /**
     * Behind the sniffer on a Minecraft connection: passes every byte on as it comes and keeps a copy of the first ones
     * until the handshake frame is whole ({@value #MAX_HANDSHAKE} bytes at most), then reads the host and leaves.
     */
    static final class Tap extends ChannelInboundHandlerAdapter {
        private ByteBuf copy = Unpooled.buffer(64);

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (copy != null && msg instanceof ByteBuf in) {
                copy.writeBytes(in, in.readerIndex(), Math.min(in.readableBytes(), MAX_HANDSHAKE - copy.readableBytes()));
                Boolean whole = whole(copy);
                if (whole == null || whole || copy.readableBytes() >= MAX_HANDSHAKE) {
                    if (Boolean.TRUE.equals(whole)) record(ctx, copy);
                    ctx.pipeline().remove(this);
                }
            }
            ctx.fireChannelRead(msg);
        }

        @Override
        public void handlerRemoved(ChannelHandlerContext ctx) {
            if (copy != null) {
                copy.release();
                copy = null;
            }
        }
    }

    /** Whether the first frame is whole: true, false (more to come), null (not a handshake frame: give up). */
    static Boolean whole(ByteBuf buf) {
        if (buf.readableBytes() == 0) return false;
        if ((buf.getByte(0) & 0xFF) == 0xFE) return null;
        int len = 0, shift = 0, i = 0;
        while (i < buf.readableBytes() && i < 3) {
            byte b = buf.getByte(i++);
            len |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return len > MAX_HANDSHAKE ? null : buf.readableBytes() >= i + len;
            shift += 7;
        }
        return i >= 3 ? null : false;
    }

    /** Reads the host and port the player typed from a whole handshake frame, kept by remote address until it closes. */
    private static void record(ChannelHandlerContext ctx, ByteBuf buf) {
        try {
            FriendlyByteBuf b = new FriendlyByteBuf(buf.duplicate());
            int len = b.readVarInt();
            if (b.readableBytes() < len || b.readVarInt() != 0) return;
            ClientIntentionPacket hello = ClientIntentionPacket.STREAM_CODEC.decode(b);
            String host = host(hello);
            if (host.isEmpty() || !reachable(host, ctx.channel().remoteAddress())) return;
            if (host.indexOf(':') >= 0) host = "[" + host + "]";
            SocketAddress remote = ctx.channel().remoteAddress();
            HOSTS.put(remote, host + ":" + hello.port());
            ctx.channel().closeFuture().addListener(f -> HOSTS.remove(remote));
        } catch (RuntimeException ignored) {
            // Not a handshake we can read: vanilla's pipeline decides what it is.
        }
    }

    /** The host a client connected to, without what loaders (after a NUL) and 26.4 ({@code ?_o=<what they typed>}) add to it. */
    static String host(ClientIntentionPacket hello) {
        //? if >=26.4 {
        /*String host = net.minecraft.network.ServerConnectionDetails.fromIntentPacket(hello).host();
        *///?} else
        String host = hello.hostName();
        int zero = host.indexOf('\0');
        if (zero >= 0) host = host.substring(0, zero);
        return host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
    }

    /**
     * Whether a player at {@code remote} can reach {@code host}: an address literal that is loopback or private while the
     * player is not (a proxy's backend address, E6.6 review: Velocity forwards with its own target) is not; the push is
     * then skipped as unreachable and the owner sets {@code packs.public_url}. A name is taken as typed.
     */
    static boolean reachable(String host, SocketAddress remote) {
        InetAddress h = literal(host);
        if (h == null) return true;
        if (!local(h)) return true;
        return remote instanceof InetSocketAddress r && r.getAddress() != null && local(r.getAddress());
    }

    private static boolean local(InetAddress a) {
        return a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress();
    }

    /** An IP literal (never a DNS lookup), or null for a name. */
    private static InetAddress literal(String host) {
        boolean v4 = host.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"), v6 = host.indexOf(':') >= 0 && host.matches("[0-9a-fA-F:.]+");
        if (!v4 && !v6) return null;
        try {
            return InetAddress.getByName(host);
        } catch (java.net.UnknownHostException e) {
            return null;
        }
    }

    /** First handler of one connection: decides HTTP or Minecraft from its first bytes, then gets out of the way. */
    static final class Sniff extends ChannelInboundHandlerAdapter {
        private ByteBuf buf = Unpooled.buffer(64);
        private boolean http;
        private ScheduledFuture<?> deadline;
        private InetAddress counted;

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            ByteBuf in = (ByteBuf) msg;
            if (buf == null) {
                // Answered already: the rest of a request is not read.
                in.release();
                return;
            }
            try {
                buf.writeBytes(in);
            } finally {
                in.release();
            }
            if (!http) {
                Kind kind = decide(buf);
                if (kind == Kind.MORE) return;
                if (kind == Kind.MINECRAFT) {
                    // The tap reads the handshake from what passes; the bytes so far go on with it.
                    ctx.pipeline().addAfter(SNIFF, TAP, new Tap());
                    handOn(ctx);
                    return;
                }
                http = true;
                deadline = ctx.executor().schedule(() -> {
                    ctx.close();
                }, 10, TimeUnit.SECONDS);
            }
            int end = headEnd();
            if (end < 0) {
                if (buf.readableBytes() > MAX_HEAD) answer(ctx, 431, "Request Header Fields Too Large", null, false);
                return;
            }
            String line = buf.toString(0, Math.max(0, buf.indexOf(0, end, (byte) '\r')), StandardCharsets.US_ASCII);
            String[] parts = line.split(" ");
            String target = parts.length == 3 ? parts[1] : "";
            String sha = packOf(target);
            if (sha == null) {
                // Not ours (another mod's host, a stray request): handed on exactly as it came.
                if (deadline != null) deadline.cancel(false);
                handOn(ctx);
                return;
            }
            // Ours: vanilla's 30 s read timeout would cut a long download; the progress timeout covers it instead.
            if (ctx.pipeline().get("timeout") != null) ctx.pipeline().remove("timeout");
            boolean head = parts[0].equals("HEAD");
            Path d = dir;
            Path file = d == null ? null : d.resolve(sha + ".zip");
            if (file == null || !Files.isRegularFile(file)) answer(ctx, 404, "Not Found", null, head);
            else if (!admit(ctx)) answer(ctx, 503, "Service Unavailable", null, head);
            else answer(ctx, 200, "OK", file, head);
        }

        /** The bytes so far go on to vanilla's (or another mod's) pipeline; the sniffer leaves. */
        private void handOn(ChannelHandlerContext ctx) {
            ByteBuf pass = buf;
            buf = null;
            ctx.pipeline().remove(this);
            ctx.fireChannelRead(pass);
        }

        /** One more download from this address, within the caps; false: over. */
        private boolean admit(ChannelHandlerContext ctx) {
            if (!(ctx.channel().remoteAddress() instanceof InetSocketAddress a)) return true;
            AtomicInteger mine = DOWNLOADS.computeIfAbsent(a.getAddress(), k -> new AtomicInteger());
            if (ALL.incrementAndGet() > TOTAL | mine.incrementAndGet() > PER_ADDRESS) {
                ALL.decrementAndGet();
                mine.decrementAndGet();
                LOG.warn("Almighty packs: a download from {} refused (at most {} per address, {} in all at once)", a.getAddress().getHostAddress(),
                        PER_ADDRESS, TOTAL);
                return false;
            }
            counted = a.getAddress();
            ctx.channel().closeFuture().addListener(f -> release());
            return true;
        }

        private void release() {
            InetAddress a = counted;
            if (a == null) return;
            counted = null;
            ALL.decrementAndGet();
            AtomicInteger mine = DOWNLOADS.get(a);
            if (mine != null && mine.decrementAndGet() <= 0) DOWNLOADS.remove(a, mine);
        }

        private int headEnd() {
            for (int i = 3; i < buf.readableBytes(); i++) {
                if (buf.getByte(i) == '\n' && buf.getByte(i - 1) == '\r' && buf.getByte(i - 2) == '\n' && buf.getByte(i - 3) == '\r') return i + 1;
            }
            return -1;
        }

        private void answer(ChannelHandlerContext ctx, int status, String reason, Path file, boolean head) {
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
            String text = "HTTP/1.1 " + status + " " + reason + "\r\nConnection: close\r\nContent-Length: " + size
                    + (file != null ? "\r\nContent-Type: application/zip\r\nCache-Control: public, max-age=31536000, immutable" : "") + "\r\n\r\n";
            ctx.write(Unpooled.copiedBuffer(text, StandardCharsets.US_ASCII));
            if (file != null && !head) {
                // A client that stops reading holds a socket: closed after 30 s without write progress.
                long[] last = {System.nanoTime()};
                ChannelProgressivePromise sent = ctx.newProgressivePromise();
                ctx.writeAndFlush(new DefaultFileRegion(file.toFile(), 0, size), sent);
                sent.addListener(new ChannelProgressiveFutureListener() {
                    @Override
                    public void operationProgressed(ChannelProgressiveFuture f, long progress, long total) {
                        last[0] = System.nanoTime();
                    }

                    @Override
                    public void operationComplete(ChannelProgressiveFuture f) {
                        ctx.close();
                    }
                });
                ScheduledFuture<?> watch = ctx.executor().scheduleAtFixedRate(() -> {
                    if (System.nanoTime() - last[0] > TimeUnit.SECONDS.toNanos(STALL_SECONDS)) ctx.close();
                }, STALL_SECONDS, STALL_SECONDS, TimeUnit.SECONDS);
                ctx.channel().closeFuture().addListener(f -> watch.cancel(false));
                return;
            }
            ctx.writeAndFlush(Unpooled.EMPTY_BUFFER).addListener(ChannelFutureListener.CLOSE);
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
    }
}
