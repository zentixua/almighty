package ua.zentix.almighty.web;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * The mod's outbound HTTPS guard, shared by every request the server makes to an address it was handed (sign-in's
 * client metadata documents, {@code web.read}): HTTPS only, no user info or fragment, no private, loopback,
 * link-local, unique-local, carrier-NAT, multicast or wildcard address (no reaching into the owner's network), a byte
 * cap and one deadline for the whole answer (a server that drips its body cannot hold a thread), redirects only where
 * the caller allows them and each target checked again. Java's own {@link HttpClient}: no library needed.
 * The name is checked before the request and the HTTP client resolves it again, so a DNS answer that changes in
 * between could still reach a private address, but only over HTTPS with a valid certificate for that name.
 */
public final class Fetch {
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    private Fetch() {}

    /** A refused or failed fetch: its plain reason (never the body); {@code address}: the address itself is refused. */
    public static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;
        private final boolean address;

        public Refused(String why) {
            this(why, false);
        }

        public Refused(String why, boolean address) {
            super(why);
            this.address = address;
        }

        /** Whether the URL itself is not allowed (not https, user info, a private address), not a failure on the way. */
        public boolean address() {
            return address;
        }
    }

    /** An answer: the final URL (after redirects), status, content type (may be null), body, and whether it was cut at the cap. */
    public record Page(URI url, int status, String contentType, byte[] body, boolean truncated) {}

    /** How a fetch behaves: byte cap, whole-answer deadline, redirects to follow, and whether a longer body is cut or refused. */
    public record Limits(int maxBytes, Duration deadline, int redirects, boolean truncate) {}

    /** Resolves a host name (replaced in tests). */
    @FunctionalInterface
    public interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    static volatile Resolver resolver = InetAddress::getAllByName;

    /** The URL as a URI if it is HTTPS with a host, no user info and no fragment; refused otherwise. */
    public static URI https(String url) throws Refused {
        URI uri;
        try {
            uri = new URI(url);
        } catch (java.net.URISyntaxException | NullPointerException e) {
            throw new Refused("not a URL", true);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())) throw new Refused("only https:// addresses are read", true);
        if (uri.getHost() == null || uri.getHost().isEmpty()) throw new Refused("the URL has no host", true);
        if (uri.getRawUserInfo() != null) throw new Refused("a URL with user info is not read", true);
        if (uri.getRawFragment() != null) throw new Refused("a URL with a fragment is not read", true);
        return uri;
    }

    /** Refused if the host resolves to any address inside a private network (or does not resolve). */
    public static void publicHost(String host) throws Refused {
        InetAddress[] all;
        try {
            all = resolver.resolve(host);
        } catch (UnknownHostException e) {
            throw new Refused("the host " + host + " does not resolve");
        }
        for (InetAddress a : all) if (privateAddress(a)) throw new Refused("the URL points to a private address", true);
    }

    /** Loopback, private, link-local, wildcard, multicast, unique-local (fc00::/7) or carrier-NAT (100.64/10). */
    public static boolean privateAddress(InetAddress a) {
        return a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isAnyLocalAddress()
                || a.isMulticastAddress() || uniqueLocal(a) || carrierNat(a);
    }

    /** GET {@code url} within {@code limits}; every hop is checked as the first. Blocks the calling thread (never the server's). */
    public static Page get(String url, String accept, Limits limits) throws Refused {
        URI uri = https(url);
        long end = System.nanoTime() + limits.deadline().toNanos();
        for (int hop = 0; ; hop++) {
            publicHost(uri.getHost());
            HttpRequest req = HttpRequest.newBuilder(uri).timeout(limits.deadline()).header("Accept", accept)
                    .header("User-Agent", "Almighty-Minecraft-mod").GET().build();
            CompletableFuture<HttpResponse<byte[]>> f = HTTP.sendAsync(req, info -> new Limited(limits.maxBytes(), limits.truncate()));
            HttpResponse<byte[]> resp;
            try {
                resp = f.get(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                f.cancel(true);
                throw new Refused("no answer within " + limits.deadline().toSeconds() + " s");
            } catch (ExecutionException e) {
                Throwable c = e.getCause() == null ? e : e.getCause();
                throw new Refused("could not read it: " + (c.getMessage() == null ? c.getClass().getSimpleName() : c.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Refused("interrupted");
            }
            int status = resp.statusCode();
            if (status >= 300 && status < 400 && resp.headers().firstValue("Location").isPresent()) {
                if (hop >= limits.redirects()) throw new Refused("redirected (answered " + status + "), not followed");
                try {
                    uri = https(uri.resolve(resp.headers().firstValue("Location").get()).toString());
                } catch (IllegalArgumentException e) {
                    throw new Refused("a redirect to an unreadable address");
                }
                continue;
            }
            byte[] body = resp.body();
            boolean cut = body.length > limits.maxBytes();
            if (cut) body = java.util.Arrays.copyOf(body, limits.maxBytes());
            return new Page(uri, status, resp.headers().firstValue("Content-Type").orElse(null), body, cut);
        }
    }

    /**
     * Collects at most {@code max} bytes. Over the cap it either fails ({@code truncate} false) or keeps the first
     * {@code max + 1} bytes and stops reading (the extra byte tells the caller the body was longer).
     */
    static final class Limited implements HttpResponse.BodySubscriber<byte[]> {
        private final int max;
        private final boolean truncate;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private Flow.Subscription subscription;

        Limited(int max, boolean truncate) {
            this.max = max;
            this.truncate = truncate;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            subscription = s;
            s.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> items) {
            if (body.isDone()) return;
            for (ByteBuffer b : items) {
                if (out.size() + b.remaining() > max) {
                    // The body is settled before the download is cancelled: on HTTP/2 the cancel fails the response
                    // ("stream cancelled") unless its body has already completed.
                    if (!truncate) {
                        body.completeExceptionally(new IOException("over " + max / 1024 + " KB"));
                    } else {
                        byte[] part = new byte[max + 1 - out.size()];
                        b.get(part);
                        out.writeBytes(part);
                        body.complete(out.toByteArray());
                    }
                    subscription.cancel();
                    return;
                }
                byte[] chunk = new byte[b.remaining()];
                b.get(chunk);
                out.writeBytes(chunk);
            }
        }

        @Override
        public void onError(Throwable t) {
            body.completeExceptionally(t);
        }

        @Override
        public void onComplete() {
            body.complete(out.toByteArray());
        }
    }

    private static boolean carrierNat(InetAddress a) {
        byte[] b = a.getAddress();
        return b.length == 4 && (b[0] & 0xff) == 100 && (b[1] & 0xc0) == 64;
    }

    private static boolean uniqueLocal(InetAddress a) {
        byte[] b = a.getAddress();
        return b.length == 16 && (b[0] & 0xfe) == 0xfc;
    }
}
