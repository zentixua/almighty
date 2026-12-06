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
