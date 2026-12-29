package ua.zentix.almighty.voice;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Minting a single-use token (the API reference's {@code POST /v1/single-use-token/realtime_scribe}, header
 * {@code xi-api-key}, answer {@code {"token": …}}) against a local server, and the key's handling: never in an error,
 * a string form or the realtime address; the key file is owner-only.
 */
class ElevenLabsTest {
    static final String KEY = "sk_0123456789abcdef0123456789abcdef";
    private HttpServer server;
    private final Map<String, String> seen = new ConcurrentHashMap<>();

    private ElevenLabs provider(int status, String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            seen.put("method", ex.getRequestMethod());
            seen.put("path", ex.getRequestURI().getPath());
            seen.put("query", String.valueOf(ex.getRequestURI().getQuery()));
            seen.put("key", String.valueOf(ex.getRequestHeaders().getFirst("xi-api-key")));
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        server.start();
        return new ElevenLabs(URI.create("http://127.0.0.1:" + server.getAddress().getPort()));
    }

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    @Test
    void mintsWithTheKeyInTheHeaderOnly() throws Exception {
        ElevenLabs p = provider(200, "{\"token\": \"sutkn_1234567890\"}");
        String token = p.mint(Secret.of(KEY), 60).get(5, TimeUnit.SECONDS);
        assertEquals("sutkn_1234567890", token);
        assertEquals("POST", seen.get("method"));
        assertEquals("/v1/single-use-token/realtime_scribe", seen.get("path"));
        assertEquals("max_session_duration_seconds=65", seen.get("query"), "the session closes after the reservation and its grace");
        assertEquals(KEY, seen.get("key"));
    }

    @Test
    void refusalsNameNoKey() throws Exception {
        for (int[] c : new int[][]{{401, 0}, {403, 0}, {429, 1}, {500, 2}}) {
            ElevenLabs p = provider(c[0], "{\"detail\": {\"message\": \"invalid api key\"}}");
            CompletionException e = assertThrows(CompletionException.class, () -> p.mint(Secret.of(KEY), 30).join());
            ElevenLabs.MintException m = assertInstanceOf(ElevenLabs.MintException.class, e.getCause());
            assertEquals(new String[]{"key_rejected", "provider_busy", "provider_error"}[c[1]], m.reason());
            assertFalse(m.getMessage().contains(KEY) || e.toString().contains(KEY), "the key never appears in errors");
            stop();
        }
        ElevenLabs p = provider(200, "{\"token\": \"has spaces and \\\"quotes\\\"\"}");
        assertEquals("provider_error", assertInstanceOf(ElevenLabs.MintException.class,
                assertThrows(CompletionException.class, () -> p.mint(Secret.of(KEY), 30).join()).getCause()).reason(), "a malformed token is refused");
    }

    @Test
    void unreachableIsNetwork() throws Exception {
        ElevenLabs p = provider(200, "{}");
        int port = server.getAddress().getPort();
        stop();
        server = null;
        ElevenLabs gone = new ElevenLabs(URI.create("http://127.0.0.1:" + port));
        CompletionException e = assertThrows(CompletionException.class, () -> gone.mint(Secret.of(KEY), 30).join());
        ElevenLabs.MintException m = assertInstanceOf(ElevenLabs.MintException.class, e.getCause());
        assertEquals("network", m.reason());
        assertFalse(m.getMessage().contains(KEY));
        assertNotNull(p);
    }

    @Test
    void secretIsRedacted() {
        Secret s = Secret.of("  " + KEY + "\n");
        assertNotNull(s);
        assertFalse(s.toString().contains(KEY));
        assertFalse(String.valueOf(new VoiceKey.Loaded("elevenlabs", s)).contains(KEY), "a record holding it prints no key either");
        assertNull(Secret.of("short"));
        assertNull(Secret.of("sk_with space inside it 0123456789"));
        assertNull(Secret.of(null));
    }

    @Test
    void keyFileIsOwnerOnlyAndRoundTrips(@TempDir Path dir) throws Exception {
        Path file = dir.resolve(VoiceKey.FILE);
        assertNull(VoiceKey.read(file));
        VoiceKey.write(file, ElevenLabs.ID, Secret.of(KEY));
        VoiceKey.Loaded k = VoiceKey.read(file);
        assertNotNull(k);
        assertEquals(ElevenLabs.ID, k.provider());
        assertEquals(KEY, k.secret().reveal());
        try {
            assertEquals(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), Files.getPosixFilePermissions(file));
        } catch (UnsupportedOperationException ignored) {
            // Not POSIX.
        }
        Files.writeString(file, KEY + "\n");
        assertEquals(KEY, VoiceKey.read(file).secret().reveal(), "a bare key means ElevenLabs");
        Files.writeString(file, "other " + KEY + "\n");
        assertNull(VoiceKey.read(file), "an unknown provider is no key");
        VoiceKey.clear(file);
        assertFalse(Files.exists(file));
    }

    @Test
    void realtimeAddress() {
        URI u = ElevenLabs.realtime(ElevenLabs.API, "sutkn_abc+/=", "scribe_v3_live", 16000, "RU");
        assertEquals("wss", u.getScheme());
        assertEquals("api.elevenlabs.io", u.getHost());
        assertEquals("/v1/speech-to-text/realtime", u.getPath());
        String q = u.getRawQuery();
        assertTrue(q.contains("model_id=scribe_v3_live"));
        assertTrue(ElevenLabs.realtime(ElevenLabs.API, "t", "x&token=evil", 16000, null).getRawQuery().startsWith("model_id=scribe_v3_live&"),
                "a malformed model id from the server falls back to the newest known");
        assertTrue(q.contains("token=sutkn_abc%2B%2F%3D"), q);
        assertTrue(q.contains("audio_format=pcm_16000"));
        assertTrue(q.contains("commit_strategy=turn_prediction"), "scribe_v3_live predicts turns: " + q);
        assertTrue(q.contains("vad_silence_threshold_secs=1.0"));
        String v2 = ElevenLabs.realtime(ElevenLabs.API, "t", "scribe_v2_realtime", 16000, null).getRawQuery();
        assertTrue(v2.contains("commit_strategy=vad"), "scribe_v2_realtime refuses turn_prediction (invalid_request, 29.11.2026): " + v2);
        String manual = ElevenLabs.realtime(ElevenLabs.API, "t", "scribe_v3_live", 16000, null, "manual").getRawQuery();
        assertTrue(manual.contains("commit_strategy=manual") && !manual.contains("vad_silence"), "an explicit override (tools): " + manual);
        assertTrue(ElevenLabs.realtime(ElevenLabs.API, "t", "scribe_v3_live", 16000, null, "bogus&x=1").getRawQuery()
                .contains("commit_strategy=turn_prediction&"), "an unknown strategy falls back to the model's");
        assertTrue(q.contains("language_code=ru"));
        assertFalse(ElevenLabs.realtime(ElevenLabs.API, "t", null, 48000, "auto").getRawQuery().contains("language_code"));
        assertFalse(ElevenLabs.realtime(ElevenLabs.API, "t", null, 48000, "ru&x=1").getRawQuery().contains("language_code"), "no injected parameters");
        assertTrue(ElevenLabs.realtime(ElevenLabs.API, "t", null, 48000, "ru&x=1,, EN,uk").getRawQuery().endsWith("&language_code=en&secondary_languages=uk"),
                "a malformed code is left out, the first good one is the main language");
        assertEquals("ws", ElevenLabs.realtime(URI.create("http://127.0.0.1:9"), "t", null, 16000, null).getScheme());
    }
}
