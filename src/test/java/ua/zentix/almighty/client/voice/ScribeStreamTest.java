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
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What an utterance's connection sends, read by a local WebSocket server (the JDK has only the client side). */
class ScribeStreamTest {
    /** The request line, and the messages of one utterance: a chunk, the last one with the commit, the marker. */
    private record Sent(String request, List<JsonObject> messages) {}

    @AfterEach
    void provider() {
        ScribeStream.api = ElevenLabs.API;
    }

    private static Sent speak(String language) throws Exception {
        return speak(listener -> {
            ScribeStream stream = new ScribeStream(language, listener);
            stream.audio(new byte[320], 320);
            stream.audio(new byte[320], 320);
            stream.rate(16000);
            return stream;
        });
    }

    private static Sent speak(Function<ScribeStream.Listener, ScribeStream> open) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            ScribeStream.api = URI.create("http://127.0.0.1:" + server.getLocalPort());
            CompletableFuture<Sent> sent = CompletableFuture.supplyAsync(() -> {
                try (Socket s = server.accept()) {
                    return serve(s);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            ScribeStream stream = open.apply(new ScribeStream.Listener() {
                @Override
                public void event(Scribe.Event event) {}

                @Override
                public void closed() {}

                @Override
                public void failed(String key) {
                    sent.completeExceptionally(new IOException("the stream failed: " + key));
                }
            });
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

    /** The language parameters of the address for a setting; the messages themselves say nothing of languages. */
    private static String languages(String setting) throws Exception {
        Sent sent = speak(setting);
        for (JsonObject m : sent.messages()) {
            assertEquals(Set.of("message_type", "audio_base_64", "commit", "sample_rate"), m.keySet());
        }
        return languages(sent);
    }

    private static String languages(Sent sent) {
        String query = sent.request().split(" ")[1].split("\\?")[1];
        return Arrays.stream(query.split("&")).filter(p -> p.contains("language_code=") || p.startsWith("secondary_languages=")).collect(Collectors.joining("&"));
    }

    @Test
    void autoLeavesTheLanguageToTheProvider() throws Exception {
        assertEquals("", languages("auto"));
    }

    @Test
    void oneLanguage() throws Exception {
        assertEquals("language_code=ru", languages("ru"));
    }

    /** The main language first, the parameter for the others repeated once each, as the provider's guide shows it. */
    @Test
    void severalLanguages() throws Exception {
        assertEquals("language_code=ru&secondary_languages=en&secondary_languages=uk", languages("ru, en, uk"));
    }

    /** The second reading of a doubtful line: the same audio, over a connection of its own, in the languages named for it. */
    @Test
    void againSendsTheSameAudioInTheNamedLanguages() throws Exception {
        byte[] speech = new byte[640];
        new java.util.Random(7).nextBytes(speech);
        Function<ScribeStream.Listener, ScribeStream> first = listener -> {
            ScribeStream stream = new ScribeStream("auto", listener);
            stream.rate(16000);
            stream.audio(Arrays.copyOf(speech, 320), 320);
            stream.audio(Arrays.copyOfRange(speech, 320, 640), 320);
            return stream;
        };
        Sent once = speak(first);
        Sent again = speak(listener -> {
            ScribeStream stream = first.apply(listener);
            stream.end();
            return stream.again("ru,en", listener);
        });
        assertEquals(once.messages(), again.messages());
        assertEquals("language_code=ru&secondary_languages=en", languages(again));
    }

    /** A line too long to be read twice is not kept. */
    @Test
    void aLongLineIsNotKept() {
        ScribeStream stream = new ScribeStream("auto", null);
        stream.rate(16000);
        for (int i = 0; i < 100; i++) stream.audio(new byte[3200], 3200);
        assertEquals(10, stream.spokenSeconds());
    }
}
