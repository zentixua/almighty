package ua.zentix.almighty.client.program;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.ui.UiProtocol;
import ua.zentix.almighty.web.loader.Loader;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The server's files on the client: each asked for once, in parts, another version in place of the first, bounded and gone at the end. */
@org.junit.jupiter.api.Tag("same-everywhere")
final class MediaFilesTest {
    private static final int PART = 100;
    private final Map<String, byte[]> server = new HashMap<>();
    private final List<JsonObject> asked = new ArrayList<>();
    private final java.util.Set<String> limited = new java.util.HashSet<>();
    private int redrawn;

    @BeforeEach
    void init() {
        MediaFiles.init(m -> asked.add(JsonParser.parseString(m).getAsJsonObject()), () -> true, () -> redrawn++);
    }

    @AfterEach
    void gone() {
        MediaFiles.left();
        Loader.media = null;
    }

    /** Answers everything asked, and what is asked on that. */
    private int serve() {
        int n = 0;
        for (; !asked.isEmpty(); n++) {
            JsonObject ask = asked.removeFirst(), o = new JsonObject();
            assertEquals("media.get", ask.get("type").getAsString());
            o.add("path", ask.get("path"));
            byte[] file = server.get(ask.get("path").getAsString());
            if (file == null) o.addProperty("error", "there is none");
            else {
                String sha = Arrays.hashCode(file) + "-" + file.length;
                int at = ask.get("at").getAsInt();
                o.addProperty("sha", sha);
                if (limited.contains(ask.get("path").getAsString())) o.addProperty("limited", true);
                if (ask.has("have") && ask.get("have").getAsString().equals(sha)) o.addProperty("same", true);
                else {
                    o.addProperty("at", at);
                    o.addProperty("size", file.length);
                    o.addProperty("data", Base64.getEncoder().encodeToString(Arrays.copyOfRange(file, at, Math.min(file.length, at + PART))));
                }
            }
            MediaFiles.receive(new UiProtocol.Message("media.part", o));
        }
        return n;
    }

    private static byte[] bytes(int length, int seed) {
        byte[] b = new byte[length];
        new java.util.Random(seed).nextBytes(b);
        return b;
    }

    private static void changed(String path) {
        JsonObject o = new JsonObject();
        if (path != null) o.addProperty("path", path);
        MediaFiles.receive(new UiProtocol.Message("media.changed", o));
    }

    @Test
    void oneIsAskedForOnceAndComesInParts() {
        byte[] file = bytes(PART * 3 + 7, 1);
        server.put("media/a.png", file);
        List<CompletableFuture<byte[]>> all = new ArrayList<>();
        for (int i = 0; i < 50; i++) all.add(MediaFiles.get("media/a.png"));
        assertEquals(1, asked.size());
        assertEquals(4, serve());
        for (var f : all) assertArrayEquals(file, f.join());
        for (int i = 0; i < 50; i++) assertArrayEquals(file, Loader.media.now("media/a.png"));
        assertTrue(asked.isEmpty(), "however often it is drawn");
        assertEquals("media/a.png", Loader.resolve("program.html", "media/a.png"));
    }

    @Test
    void anotherVersionTakesItsPlaceOnceItIsHere() {
        server.put("media/a.png", bytes(250, 1));
        server.put("media/b.png", bytes(250, 2));
        MediaFiles.get("media/a.png");
        MediaFiles.get("media/b.png");
        serve();
        byte[] second = bytes(320, 3);
        server.put("media/a.png", second);
        changed(null);
        assertEquals("media/a.png", Loader.resolve("p.html", "media/a.png"), "the one there is stays until the new one is here");
        assertEquals(5, serve(), "the new one in parts, of the other a word that it is the same");
        assertEquals(1, redrawn);
        assertEquals("media/a.png#1", Loader.resolve("p.html", "/media/a.png"));
        assertEquals("media/b.png", Loader.resolve("p.html", "media/b.png"));
        assertArrayEquals(second, MediaFiles.get("media/a.png").join());
        server.remove("media/a.png");
        changed("media/a.png");
        serve();
        assertEquals(2, redrawn, "taken away: the page no longer shows it");
        assertTrue(MediaFiles.get("media/a.png").isCompletedExceptionally());
    }

    @Test
    void writtenAnewOnItsWay() {
        server.put("media/a", bytes(250, 1));
        var f = MediaFiles.get("media/a");
        JsonObject first = asked.getFirst();
        serve();
        byte[] now = bytes(270, 2);
        server.put("media/a", now);
        changed(null);
        asked.removeFirst();
        // The first part of the second version came, then a third is written.
        JsonObject o = JsonParser.parseString("{\"path\":\"media/a\",\"sha\":\"old\",\"at\":0,\"size\":270}").getAsJsonObject();
        o.addProperty("data", Base64.getEncoder().encodeToString(new byte[PART]));
        MediaFiles.receive(new UiProtocol.Message("media.part", o));
        serve();
        assertArrayEquals(now, MediaFiles.get("media/a").join(), "never a mixture: " + first);
        assertTrue(f.isDone());
    }

    /** What readers limit is asked for anew for each program that starts: the server may refuse it then, on its way too. */
    @Test
    void aLimitedFileIsDecidedAgainForAnotherProgram() {
        byte[] plan = bytes(250, 1);
        server.put("media/plan", plan);
        server.put("media/open", plan.clone());
        limited.add("media/plan");
        var f = MediaFiles.get("media/plan");
        MediaFiles.joined();
        assertEquals(4, serve(), "its first part was on the way: from the beginning");
        assertArrayEquals(plan, f.join());
        assertTrue(MediaFiles.get("media/plan").isDone() && asked.isEmpty());
        MediaFiles.joined();
        server.remove("media/plan");
        var other = MediaFiles.get("media/plan");
        assertFalse(other.isDone());
        serve();
        assertTrue(other.isCompletedExceptionally());
        MediaFiles.get("media/open");
        serve();
        MediaFiles.joined();
        assertTrue(MediaFiles.get("media/open").isDone(), "one for everyone stays");
    }

    @Test
    void aChangeWhileItIsOnItsWay() {
        server.put("media/a", bytes(50, 1));
        MediaFiles.get("media/a");
        JsonObject ask = asked.getFirst();
        // The part answered from the first version comes after the word that there is a second.
        changed("media/a");
        serve();
        assertTrue(ask != null && asked.isEmpty());
        byte[] second = bytes(60, 2);
        MediaFiles.left();
        server.put("media/a", bytes(50, 1));
        MediaFiles.get("media/a");
        JsonObject late = asked.removeFirst(), o = JsonParser.parseString("{\"path\":\"media/a\",\"sha\":\"first\",\"at\":0,\"size\":3,\"data\":\"AAAA\"}").getAsJsonObject();
        server.put("media/a", second);
        changed("media/a");
        MediaFiles.receive(new UiProtocol.Message("media.part", o));
        serve();
        assertArrayEquals(second, MediaFiles.get("media/a").join(), "asked again: " + late);
    }

    @Test
    void whatIsNotThereIsNotAskedForAtEveryFrame() {
        for (int i = 0; i < 100; i++) {
            assertNull(Loader.media.now("media/none.png"));
            serve();
        }
        assertTrue(asked.isEmpty());
        assertTrue(assertThrows(IOException.class, () -> Loader.media.read("media/none.png")).getMessage().contains("there is none"));
        server.put("media/none.png", bytes(5, 1));
        changed("media/none.png");
        MediaFiles.get("media/none.png");
        serve();
        assertEquals(5, MediaFiles.get("media/none.png").join().length, "written since: there at once");
    }

    @Test
    void fewSideBySideAndTheGameNeverWaits() throws IOException {
        for (int i = 0; i < 10; i++) {
            server.put("media/" + i, bytes(150, i));
            MediaFiles.get("media/" + i);
        }
        assertEquals(MediaFiles.AT_ONCE, asked.size());
        assertThrows(IOException.class, () -> Loader.media.read("media/1"), "on the game's thread");
        assertEquals(20, serve());
        for (int i = 0; i < 10; i++) assertEquals(150, Loader.media.read("media/" + i).length);
    }

    @Test
    void whatTheServerSendsIsBounded() {
        var f = MediaFiles.get("media/huge");
        JsonObject o = JsonParser.parseString("{\"path\":\"media/huge\",\"sha\":\"x\",\"at\":0,\"size\":1e12,\"data\":\"AAAA\"}").getAsJsonObject();
        MediaFiles.receive(new UiProtocol.Message("media.part", o));
        assertTrue(f.isCompletedExceptionally());
        MediaFiles.receive(new UiProtocol.Message("media.part", o));
        assertFalse(MediaFiles.get("media/other").isDone(), "a part nobody asked for is nothing");
        MediaFiles.left();
        assertTrue(assertThrows(java.util.concurrent.CompletionException.class, () -> MediaFiles.get("media/other").orTimeout(1, java.util.concurrent.TimeUnit.MILLISECONDS).join()) != null, "gone with the connection");
    }
}
