package ua.zentix.almighty.client.voice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.voice.ElevenLabs;
import ua.zentix.almighty.voice.Scribe;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What an utterance's connection sends, read by a local WebSocket server (the JDK has only the client side). */
class ScribeStreamTest {
    private static final List<Locale> EXPECTED = List.of(Locale.of("en", "us"), Locale.of("ru", "RU"), Locale.of("uk", "UA"));

    /** The request line, and the messages of one utterance: a chunk, the last one with the commit, the marker. */
    private record Sent(String request, List<JsonObject> messages) {}

    @AfterEach
    void provider() {
        ScribeStream.api = ElevenLabs.API;
    }

    private static Sent speak(String language) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            ScribeStream.api = URI.create("http://127.0.0.1:" + server.getLocalPort());
            CompletableFuture<Sent> sent = CompletableFuture.supplyAsync(() -> {
                try (Socket s = server.accept()) {
                    return serve(s);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            ScribeStream stream = new ScribeStream(language, EXPECTED, new ScribeStream.Listener() {
                @Override
                public void event(Scribe.Event event) {}

                @Override
                public void closed() {}

                @Override
                public void failed(String key) {
                    sent.completeExceptionally(new IOException("the stream failed: " + key));
                }
            });
            stream.audio(new byte[320], 320);
            stream.audio(new byte[320], 320);
            stream.rate(16000);
            stream.token("sutkn_test");
            stream.end();
            Sent result = sent.get(10, TimeUnit.SECONDS);
            stream.close();
            return result;
        }
    }

    private static Sent serve(Socket s) throws Exception {
        DataInputStream in = new DataInputStream(s.getInputStream());
        String request = line(in), key = null;
        for (String h = line(in); !h.isEmpty(); h = line(in)) {
            if (h.toLowerCase(Locale.ROOT).startsWith("sec-websocket-key:")) key = h.substring(h.indexOf(':') + 1).strip();
        }
        String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
        s.getOutputStream().write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        List<JsonObject> messages = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        while (messages.size() < 3) {
            boolean last = (in.readUnsignedByte() & 0x80) != 0;
            int length = in.readUnsignedByte() & 0x7f;
            if (length == 126) length = in.readUnsignedShort();
            else if (length == 127) length = Math.toIntExact(in.readLong());
            byte[] mask = in.readNBytes(4), data = in.readNBytes(length);
            for (int i = 0; i < length; i++) data[i] ^= mask[i % 4];
            text.append(new String(data, StandardCharsets.UTF_8));
            if (!last) continue;
            messages.add(JsonParser.parseString(text.toString()).getAsJsonObject());
            text.setLength(0);
        }
        return new Sent(request, messages);
    }

    private static String line(DataInputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c = in.readUnsignedByte(); c != '\n'; c = in.readUnsignedByte()) if (c != '\r') b.append((char) c);
        return b.toString();
    }

    /** Auto: the first chunk, and no other (the provider refuses it later), names the languages; the address limits none. */
    @Test
    void autoExpectsLanguagesAndForbidsNone() throws Exception {
        Sent sent = speak("auto");
        assertFalse(sent.request().contains("language"), sent.request());
        assertEquals("Spoken in English or Russian or Ukrainian.", sent.messages().get(0).get("previous_text").getAsString());
        for (JsonObject later : sent.messages().subList(1, 3)) assertFalse(later.has("previous_text"), "only the first chunk may carry it");
    }

    /** A language the player chose is the only one: nothing the client guesses goes with it. */
    @Test
    void aChosenLanguageStandsAlone() throws Exception {
        Sent sent = speak("uk");
        assertTrue(sent.request().contains("&language_code=uk"), sent.request());
        for (JsonObject m : sent.messages()) assertFalse(m.has("previous_text"));
    }
}
