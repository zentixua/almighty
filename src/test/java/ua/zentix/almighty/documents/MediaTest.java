package ua.zentix.almighty.documents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Files under {@code media/}: what a write answers, bytes apart from the text, and the tree's own readers, undo and purge. */
class MediaTest {
    private static final FileAccess.Who GM = new FileAccess.Who(false, null, "gm", null, false), OTHER = new FileAccess.Who(false, null, "other", null, false),
            ANN = new FileAccess.Who(false, null, null, "Ann", false);
    static final byte[] PNG = head("89504e470d0a1a0a0000000d4948445200000040000000300806000000", 60);

    @TempDir
    Path root;
    private FileTree tree;
    private Media media;
    private boolean tick;

    @BeforeEach
    void tree() {
        media = new Media(root, a -> {
            throw new RpcException(403, "policy", "no web");
        }, () -> tick);
        tree = new FileTree(root.resolve("config"), root, "world").maxFiles(() -> 100).media(media);
    }

    private static byte[] head(String hex, int length) {
        return Arrays.copyOf(HexFormat.of().parseHex(hex), length);
    }

    private JsonObject call(FileAccess.Who who, String action, String path, String more) throws Exception {
        try {
            return tree.call(new Args(JsonParser.parseString("{\"action\":\"" + action + "\",\"path\":\"" + path + "\"" + more + "}").getAsJsonObject()), who).join().getAsJsonObject();
        } catch (java.util.concurrent.CompletionException e) {
            throw e.getCause() instanceof RpcException r ? r : e;
        }
    }

    private JsonObject put(String path, byte[] bytes, String more) throws Exception {
        return call(GM, "write", path, ",\"text\":{\"base64\":\"" + Base64.getEncoder().encodeToString(bytes) + "\"}" + more);
    }

    private String refused(String path, String text) {
        return assertThrows(RpcException.class, () -> call(GM, "write", path, ",\"text\":" + text)).getMessage();
    }

    private long stored() throws IOException {
        try (var s = Files.list(root.resolve("media"))) {
            return s.count();
        }
    }

    @Test
    void whatAPictureIs() {
        assertEquals(new Picture("png", 64, 48), Picture.of(PNG));
        assertEquals(new Picture("gif", 320, 200), Picture.of(head("4749463839614001c800", 20)));
        // A JPEG with a segment before its frame: 2448 x 1016.
        assertEquals(new Picture("jpeg", 2448, 1016), Picture.of(head("ffd8ffe000044a46ffc2001108" + "03f8" + "0990", 40)));
        assertEquals(new Picture("webp", 550, 368), Picture.of(head("5249464600000000574542505650382000000000000000" + "9d012a" + "26027001", 40)));
        assertEquals(new Picture("webp", 400, 301), Picture.of(head("5249464600000000574542505650385800000000" + "00000000" + "8f0100" + "2c0100", 40)));
        for (byte[] none : new byte[][] {{}, {1}, "BMW is no picture, nor is this line of text".getBytes(), head("ffd8ffe00004", 6), head("89504e47", 30)}) assertNull(Picture.of(none));
    }

    /** "The answer says at once what came"; a read says it too and never carries the bytes. */
    @Test
    void aWriteSaysWhatCame() throws Exception {
        JsonObject w = put("media/map.png", PNG, "");
        assertEquals("png", w.get("kind").getAsString());
        assertEquals(64, w.get("width").getAsInt());
        assertEquals(PNG.length, w.get("bytes").getAsInt());
        assertEquals("written", w.get("done").getAsString());
        JsonObject read = call(GM, "read", "media/map.png", "");
        assertTrue(read.get("text").getAsString().contains("\"height\":48") && read.toString().length() < 400, read::toString);
        assertArrayEquals(PNG, tree.bytes("media/map.png", GM));
        assertEquals("text", call(GM, "write", "media/track.json", ",\"text\":\"[1,2]\"").get("kind").getAsString());
        assertEquals("[1,2]", new String(tree.bytes("media/track.json", GM)));
        assertTrue(refused("media/a.png", "\"<!DOCTYPE html><title>Sign in</title>\"").contains("Sign in"));
        assertTrue(refused("media/a.png", "{\"base64\":\"\"}").contains("0 bytes"));
        assertTrue(refused("media/a.bin", "{\"base64\":\"?\"}").contains("base64"));
        assertTrue(refused("media/a.bin", "{\"base64\":\"AAAA\",\"url\":\"https://x.example\"}").contains("{\"url\""));
        assertTrue(refused("media/a.bin", "{\"url\":\"https://x.example\"}").contains("no web"));
        assertTrue(refused("notes/a.md", "{\"base64\":\"AAAA\"}").contains("text"));
        assertThrows(RpcException.class, () -> call(GM, "append", "media/track.json", ",\"text\":\"x\""));
        assertThrows(RpcException.class, () -> put("media/over.bin", new byte[Media.MAX_BYTES + 1], ""));
        assertNotNull(put("media/full.bin", new byte[Media.MAX_BYTES], ""));
    }

    private JsonObject up(String path, byte[] bytes, java.util.UUID player, String program) throws Exception {
        String ticket = media.arrived(new Media.Given(bytes, null, new Media.Sender(player, "Bob", program)));
        try {
            return call(GM, "write", path, ",\"text\":{\"arrived\":\"" + ticket + "\"}");
        } finally {
            media.gone(ticket);
        }
    }

    private static final java.util.UUID BOB = java.util.UUID.randomUUID(), EVE = java.util.UUID.randomUUID();

    /** What a client hands up is a file like any other and says from whom; it takes the place only of what the same program or client put. */
    @Test
    void whatAClientHandsUp() throws Exception {
        put("media/logo.png", PNG, "");
        assertEquals(403, assertThrows(RpcException.class, () -> up("media/logo.png", PNG, BOB, "cam")).status());
        assertTrue(refused("media/x.txt", "{\"arrived\":\"" + java.util.UUID.randomUUID() + "\"}").contains("base64"), "a ticket is not made up");
        JsonObject w = up("media/shot.png", PNG, BOB, "cam");
        assertEquals("Bob", w.get("player").getAsString());
        assertFalse(w.has("player_id"));
        JsonObject read = call(GM, "read", "media/shot.png", ",\"size\":0");
        assertTrue(read.get("text").getAsString().contains("\"program\":\"cam\"") && read.get("untrusted").toString().equals("[\"picture\"]"), read::toString);
        assertEquals(403, assertThrows(RpcException.class, () -> up("media/shot.png", PNG, EVE, "cam")).status(), "not by another client with the same program");
        up("media/shot.png", Arrays.copyOf(PNG, 61), BOB, null);
        up("media/shot.png", Arrays.copyOf(PNG, 62), BOB, "other");
        call(GM, "undo", "media/shot.png", "");
        assertEquals(61, tree.bytes("media/shot.png", GM).length);
        // A name of its own is enough of them.
        for (int i = 1; i < Media.MAX_NAMES; i++) up("media/n" + i + ".txt", new byte[] {'a', (byte) ('0' + i % 70)}, BOB, "many");
        assertTrue(assertThrows(RpcException.class, () -> up("media/more.txt", PNG, BOB, "many")).getMessage().contains("already"));
        up("media/n1.txt", new byte[] {'b'}, BOB, "many");
        // The same contents as Bob's, and none of his names are hers.
        up("media/eve.txt", new byte[] {'a', '1'}, EVE, "many");
        // Readers are given to a new file alone.
        for (String readers : List.of("[\"eve\",\"p0\"]", "[\"P0\",\"eve\"]", "[\"p1\"]", "[]")) {
            String ticket = media.arrived(new Media.Given(new byte[] {'c', (byte) readers.length(), 1}, null, new Media.Sender(EVE, "Eve", null)));
            String write = ",\"readers\":" + readers + ",\"text\":{\"arrived\":\"" + ticket + "\"}";
            if (readers.contains("eve")) call(GM, "write", "media/hers.bin", write);
            else assertTrue(assertThrows(RpcException.class, () -> call(GM, "write", "media/hers.bin", write)).getMessage().contains("eve, p0"));
            // What is meant for few never lands in a file for all.
            assertTrue(assertThrows(RpcException.class, () -> call(GM, "write", "media/eve.txt", write)).getMessage().contains("everyone"));
        }
        assertEquals("[\"eve\",\"p0\"]", call(GM, "read", "media/hers.bin", "").get("readers").toString());
    }

    /** One client's files and versions stay within its share: its own oldest versions go first, nobody else's. */
    @Test
    void aClientsShareOfTheDisk() throws Exception {
        up("media/eve.bin", new byte[] {1, -1}, EVE, "cam");
        up("media/eve.bin", new byte[] {2, -1}, EVE, "cam");
        // The journal keeps a copy of every text beside the history (DocumentChanges).
        DocumentStore.listen((store, path, change) -> {
            try {
                store.keep(path, change.before(), change.beforeSha());
                store.keep(path, change.after(), change.afterSha());
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        try {
            share();
        } finally {
            DocumentStore.listen(null);
        }
    }

    private void share() throws Exception {
        for (int i = 0; i < 12; i++) {
            byte[] big = new byte[Media.MAX_BYTES];
            big[0] = (byte) (200 + i);
            up("media/bob.bin", big, BOB, "cam");
        }
        assertEquals((byte) 211, tree.bytes("media/bob.bin", GM)[0]);
        assertEquals(8, call(GM, "history", "media/bob.bin", "").getAsJsonArray("earlier").size(), "64 MB: the one of now, seven before it, and that there was none");
        call(GM, "undo", "media/bob.bin", "");
        assertEquals((byte) 210, tree.bytes("media/bob.bin", GM)[0]);
        call(GM, "undo", "media/eve.bin", "");
        media.sweep();
        assertEquals(1, tree.bytes("media/eve.bin", GM)[0]);
        for (int i = 0; i < 7; i++) {
            byte[] big = new byte[Media.MAX_BYTES];
            big[1] = (byte) (200 + i);
            up("media/b" + i + ".bin", big, BOB, "cam");
        }
        assertTrue(assertThrows(RpcException.class, () -> up("media/b8.bin", new byte[Media.MAX_BYTES], BOB, "cam")).getMessage().contains("64 MB"));
        for (int i = 0; i < 20; i++) up("media/bob.bin", new byte[] {(byte) i, -1, 1}, BOB, "cam");
        assertTrue(call(GM, "history", "media/bob.bin", "").getAsJsonArray("earlier").size() > 19, "small ones cost no large ones and none of themselves");
    }

    /** "The model sees it": a read gives the picture, scaled; a text as pages; nothing of either on the server's thread. */
    @Test
    void aReadShowsWhatItIs() throws Exception {
        var image = new java.awt.image.BufferedImage(1920, 1080, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int x = 0; x < 1920; x++) for (int y = 0; y < 1080; y++) image.setRGB(x, y, x < 960 ? 0xff0000 : 0x0000ff);
        for (String kind : List.of("png", "jpg", "bmp")) {
            var out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, kind, out);
            put("media/screen." + kind, out.toByteArray(), "");
            JsonObject read = call(GM, "read", "media/screen." + kind, "");
            assertEquals("1008x567", read.get("shown").getAsString());
            assertTrue(read.get("text").getAsString().contains("\"width\":1920") && read.has("version"), read::toString);
            var seen = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(Base64.getDecoder().decode(read.get("png_base64").getAsString())));
            assertTrue((seen.getRGB(10, 10) >> 16 & 255) > 250 && (seen.getRGB(1000, 560) & 255) > 250, kind);
        }
        assertEquals("280x158", call(GM, "read", "media/screen.png", ",\"size\":280").get("shown").getAsString());
        assertFalse(call(GM, "read", "media/screen.png", ",\"size\":0").has("png_base64"));
        var dot = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(16, 8, java.awt.image.BufferedImage.TYPE_INT_ARGB), "png", dot);
        put("media/dot.png", dot.toByteArray(), "");
        assertEquals("16x8", call(GM, "read", "media/dot.png", "").get("shown").getAsString());
        assertEquals("160x80", call(GM, "read", "media/dot.png", ",\"size\":170").get("shown").getAsString(), "a texture grows by whole steps");
        put("media/a.webp", head("5249464600000000574542505650382000000000000000" + "9d012a" + "26027001", 40), "");
        assertTrue(call(GM, "read", "media/a.webp", "").get("not_shown").getAsString().contains("PNG"));
        String json = "[" + "\"é\",".repeat(30_000) + "1]";
        call(GM, "write", "media/long.json", ",\"text\":" + new com.google.gson.JsonPrimitive(json));
        JsonObject whole = call(GM, "read", "media/long.json", ""), first = call(GM, "read", "media/long.json", ",\"offset\":0");
        assertEquals(json, whole.get("text").getAsString());
        assertEquals("text", whole.getAsJsonObject("file").get("kind").getAsString());
        assertEquals(json.length(), first.get("chars").getAsInt());
        assertEquals(json.substring(64_000), call(GM, "read", "media/long.json", ",\"offset\":" + first.get("next_offset")).get("text").getAsString());
        call(GM, "write", "media/long.json", ",\"text\":\"[]\",\"base\":" + whole.get("version"));
        assertThrows(RpcException.class, () -> call(GM, "read", "memory/ann/a.md", ",\"size\":5"));
        tick = true;
        assertFalse(call(GM, "read", "media/screen.png", "").has("png_base64"));
    }

    /** What compresses badly is made smaller until an interface takes it. */
    @Test
    void aPictureOfNoiseStillFits() throws Exception {
        var image = new java.awt.image.BufferedImage(1500, 1500, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var r = new java.util.Random(1);
        for (int x = 0; x < 1500; x++) for (int y = 0; y < 1500; y++) image.setRGB(x, y, r.nextInt());
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", out);
        put("media/noise.png", out.toByteArray(), "");
        JsonObject read = call(GM, "read", "media/noise.png", ",\"size\":2000");
        assertTrue(Base64.getDecoder().decode(read.get("png_base64").getAsString()).length <= Media.MAX_PNG, read.get("shown")::toString);
    }

    @Test
    void versionsAndPurge() throws Exception {
        put("media/a.png", PNG, "");
        byte[] second = PNG.clone();
        second[59] = 7;
        put("media/a.png", second, "");
        put("media/copy.png", PNG, "");
        assertEquals(2, stored(), "the same bytes once");
        call(GM, "undo", "media/a.png", "");
        assertArrayEquals(PNG, tree.bytes("media/a.png", GM));
        call(GM, "write", "media/a.png", ",\"text\":\"\"");
        assertEquals(404, assertThrows(RpcException.class, () -> tree.bytes("media/a.png", GM)).status());
        media.sweep();
        assertEquals(2, stored(), "a removed file's versions may come back");
        call(FileAccess.Who.SERVER, "purge", "media/a.png", "");
        media.sweep();
        assertEquals(1, stored(), "purged: what another file names stays");
        assertArrayEquals(PNG, tree.bytes("media/copy.png", GM));
    }

    /** "The server gives a file never one its readers keep from them", nor any file elsewhere in the tree. */
    @Test
    void whomItIsFor() throws Exception {
        put("media/open.png", PNG, "");
        put("media/ann.png", PNG, ",\"readers\":[\"Ann\"]");
        put("media/secret.png", PNG, ",\"readers\":[\"owner\"]");
        assertNotNull(tree.served("media/open.png", List.of(ANN)));
        assertNotNull(tree.served("media/ann.png", List.of(ANN)));
        assertNull(tree.served("media/ann.png", List.of(new FileAccess.Who(false, null, null, "Bob", false))));
        assertTrue(tree.served("media/ann.png", List.of(ANN)).limited() && !tree.served("media/open.png", List.of(ANN, OTHER)).limited());
        assertNull(tree.served("media/ann.png", List.of(ANN, OTHER)), "nor to a program whose maker may not read it");
        assertNull(tree.served("media/secret.png", List.of(ANN)));
        assertNull(tree.served("media/none.png", List.of(ANN)));
        tree.hide((who, path) -> "companion-bob".equals(who.mind()) && path.equals("media/open.png"));
        assertNotNull(tree.served("media/open.png", List.of(ANN)));
        assertNull(tree.served("media/open.png", List.of(ANN, new FileAccess.Who(false, "companion-bob", "gm", null, false))), "nor to a program of a mind that dropped it");
        assertThrows(RpcException.class, () -> tree.bytes("media/secret.png", OTHER));
        call(GM, "write", "memory/ann/likes.md", ",\"text\":\"tea\"");
        assertThrows(RpcException.class, () -> tree.bytes("memory/ann/likes.md", GM));
    }

    /** "What a rule changes goes into the program's data": the server's thread neither writes nor reads one, and the refusal names the way. */
    @Test
    void neverOnTheServersThread() throws Exception {
        put("media/a.png", PNG, "");
        tick = true;
        assertTrue(refused("media/score.json", "\"[1]\"").contains("program's data (client/<name>)"));
        assertThrows(RpcException.class, () -> put("media/a.png", PNG, ""));
        assertThrows(RpcException.class, () -> tree.bytes("media/a.png", GM));
        call(GM, "write", "media/a.png", ",\"text\":\"\"");
        call(GM, "undo", "media/a.png", "");
        tick = false;
        assertArrayEquals(PNG, tree.bytes("media/a.png", GM));
    }

    /** A sweep beside texts that come and go neither fails nor deletes what one of them names. */
    @Test
    void aSweepWhileFilesChange() throws Exception {
        put("media/a.png", PNG, "");
        byte[] second = PNG.clone();
        second[59] = 7;
        var sweeps = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                for (int i = 0; i < 60; i++) media.sweep();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        do {
            put("media/a.png", second, "");
            call(GM, "undo", "media/a.png", "");
        } while (!sweeps.isDone());
        sweeps.join();
        assertArrayEquals(PNG, tree.bytes("media/a.png", GM));
    }

    @Test
    void partsMakeTheWhole() throws Exception {
        byte[] file = new byte[1000];
        new java.util.Random(1).nextBytes(file);
        put("media/x.bin", file, "");
        Media.Named named = Media.named(tree.served("media/x.bin", List.of(ANN)).line());
        assertEquals(1000, named.bytes());
        assertArrayEquals(Arrays.copyOfRange(file, 900, 1000), media.part(named, 900, 300));
        assertEquals(0, media.part(named, 1000, 300).length);
        assertThrows(IOException.class, () -> Media.named("by hand"));
        assertFalse(Files.exists(root.resolve("config/files/media")), "it goes with the world");
    }
}
