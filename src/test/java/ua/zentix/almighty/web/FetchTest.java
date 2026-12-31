package ua.zentix.almighty.web;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Flow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The outbound guard ({@link Fetch}, sign-in's client metadata documents): public HTTPS on port 443 only, within its byte cap. */
class FetchTest {
    private static final Fetch.Limits LIMITS = new Fetch.Limits(16 * 1024, Duration.ofSeconds(2));

    @AfterEach
    void realResolver() {
        Fetch.resolver = InetAddress::getAllByName;
    }

    @Test
    void httpsOnTheStandardPortOnly() {
        for (String url : new String[] {"http://example.com/", "ftp://example.com/x", "javascript:alert(1)", "file:///etc/passwd",
                "https://user:pw@example.com/", "https://example.com/#frag", "https:///nohost", "not a url", "",
                "https://example.com:8443/", "https://example.com:25565/", "https://example.com:22/"}) {
            assertThrows(Fetch.Refused.class, () -> Fetch.get(url, "*/*", LIMITS), url);
        }
        assertThrows(Fetch.Refused.class, () -> Fetch.https(null));
    }

    @Test
    void privateAddressRefused() {
        // Literal addresses resolve without the network.
        for (String url : new String[] {"https://127.0.0.1/", "https://10.1.2.3/x", "https://192.168.0.10/", "https://172.16.5.5/",
                "https://169.254.169.254/latest/meta-data", "https://100.64.1.1/", "https://[::1]/", "https://[fd00::1]/",
                "https://0.0.0.0/", "https://224.0.0.1/", "https://[::127.0.0.1]/", "https://[64:ff9b::a00:1]/",
                "https://[2002:c0a8:0101::1]/", "https://198.18.0.1/", "https://240.0.0.1/", "https://2130706433/"}) {
            Fetch.Refused e = assertThrows(Fetch.Refused.class, () -> Fetch.get(url, "*/*", LIMITS), url);
            assertTrue(e.getMessage().contains("private"), url + ": " + e.getMessage());
        }
        // A public-looking name that resolves inside the owner's network (one private answer among public ones).
        Fetch.resolver = host -> new InetAddress[] {InetAddress.getByAddress(host, new byte[] {93, (byte) 184, (byte) 215, 14}),
                InetAddress.getByAddress(host, new byte[] {(byte) 192, (byte) 168, 1, 5})};
        Fetch.Refused e = assertThrows(Fetch.Refused.class, () -> Fetch.get("https://wiki.example/page", "*/*", LIMITS));
        assertTrue(e.getMessage().contains("private"), e.getMessage());
        assertTrue(Fetch.privateAddress(InetAddress.getLoopbackAddress()));
    }

    /** "Each address on the way is held to the same rules": a redirect into the owner's network is refused before it is asked. */
    @Test
    void aRedirectIsCheckedAsTheFirstAddress() throws Exception {
        Fetch.resolver = host -> new InetAddress[] {InetAddress.getByAddress(host, host.startsWith("inner")
                ? new byte[] {10, 0, 0, 7} : new byte[] {93, (byte) 184, (byte) 215, 14})};
        List<String> asked = new java.util.ArrayList<>();
        java.util.Map<String, String> to = java.util.Map.of("/a", "/b", "/b", "https://cdn.example/c", "/in", "https://inner.example/x",
                "/plain", "http://pics.example/c", "/port", "https://cdn.example:8443/", "/round", "/round");
        Fetch.Hop web = uri -> {
            asked.add(uri.toString());
            return new Fetch.Answer(new Fetch.Page(200, "image/png", new byte[] {1}), to.get(uri.getPath()));
        };
        assertEquals(1, Fetch.follow("https://pics.example/a", 4, web).body().length);
        assertEquals(List.of("https://pics.example/a", "https://pics.example/b", "https://cdn.example/c"), asked);
        asked.clear();
        assertTrue(assertThrows(Fetch.Refused.class, () -> Fetch.follow("https://pics.example/in", 4, web)).getMessage().contains("private"));
        assertEquals(List.of("https://pics.example/in"), asked, "the private address is never asked");
        assertThrows(Fetch.Refused.class, () -> Fetch.follow("https://pics.example/plain", 4, web));
        assertThrows(Fetch.Refused.class, () -> Fetch.follow("https://pics.example/port", 4, web));
        asked.clear();
        assertTrue(assertThrows(Fetch.Refused.class, () -> Fetch.follow("https://pics.example/round", 4, web)).getMessage().contains("more than 4"));
        assertEquals(5, asked.size());
        asked.clear();
        Fetch.follow("https://pics.example/a", 0, web);
        assertEquals(1, asked.size(), "sign-in follows none");
    }

    private static Fetch.Limited fed(int max, int... sizes) {
        Fetch.Limited l = new Fetch.Limited(max);
        l.onSubscribe(new Flow.Subscription() {
            @Override
            public void request(long n) {}

            @Override
            public void cancel() {}
        });
        for (int s : sizes) {
            byte[] b = new byte[s];
            java.util.Arrays.fill(b, (byte) 'a');
            l.onNext(List.of(ByteBuffer.wrap(b)));
        }
        l.onComplete();
        return l;
    }

    @Test
    void aBodyOverTheCapIsRefused() throws Exception {
        assertTrue(fed(16 * 1024, 20_000).getBody().toCompletableFuture().isCompletedExceptionally());
        assertEquals(1000, fed(16 * 1024, 600, 400).getBody().toCompletableFuture().get().length, "under the cap: whole");
    }
}
