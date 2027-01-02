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
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What an utterance's connection sends, read by a local WebSocket server (the JDK has only the client side). */
class ScribeStreamTest {
    /** The request line, and the messages of one utterance: a chunk, the last one with the commit, the marker. */
    private record Sent(String request, List<JsonObject> messages) {}

    @AfterEach
    void provider() {
        ScribeStream.api = ElevenLabs.API;
    }

    private static Sent speak(String language) throws Exception {
        return speak(language, false, 2);
    }

    /** {@code likely}: the languages are the computer's, and the provider refuses them with all it was sent unread. */
    private static Sent speak(String language, boolean likely, int chunks) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            ScribeStream.api = URI.create("http://127.0.0.1:" + server.getLocalPort());
            CompletableFuture<Sent> sent = CompletableFuture.supplyAsync(() -> {
                try {
                    if (likely) {
                        try (Socket s = server.accept()) {
                            greet(s);
                            // Until all has come or, of more than the buffers hold, the sending stands still.
                            for (int come = 0, was = -1; come == 0 || come != was; Thread.sleep(150)) {
                                was = come;
                                come = s.getInputStream().available();
                            }
                            byte[] refusal = "{\"message_type\":\"invalid_request\",\"error\":\"Invalid language code received\"}".getBytes(StandardCharsets.UTF_8);
                            s.getOutputStream().write(new byte[]{(byte) 0x81, (byte) refusal.length});
                            s.getOutputStream().write(refusal);
                            s.getInputStream().readAllBytes(); // until the client leaves
                        } catch (java.net.SocketException left) {
                            // Cut off rather than closed: it has left too.
                        }
                    }
                    try (Socket s = server.accept()) {
                        return serve(s, chunks + 1);
                    }
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            ScribeStream stream = new ScribeStream(language, likely, new ScribeStream.Listener() {
                @Override
                public void event(Scribe.Event event) {
                    sent.completeExceptionally(new IOException("the refusal came through: " + event));
                }

                @Override
                public void closed() {}

                @Override
                public void failed(String key) {
                    sent.completeExceptionally(new IOException("the stream failed: " + key));
                }
            });
            for (int i = 0; i < chunks; i++) stream.audio(new byte[9600], 9600);
            stream.rate(16000);
            stream.token("sutkn_test");
            stream.end();
            Sent result = sent.get(10, TimeUnit.SECONDS);
            stream.close();
            return result;
        }
    }

    /** Answers the handshake; the request line. */
    private static String greet(Socket s) throws Exception {
        DataInputStream in = new DataInputStream(s.getInputStream());
        String request = line(in), key = null;
        for (String h = line(in); !h.isEmpty(); h = line(in)) {
            if (h.toLowerCase(Locale.ROOT).startsWith("sec-websocket-key:")) key = h.substring(h.indexOf(':') + 1).strip();
        }
        String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
        s.getOutputStream().write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: "
                + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        return request;
    }

    private static Sent serve(Socket s, int count) throws Exception {
        String request = greet(s);
        DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(s.getInputStream()));
        List<JsonObject> messages = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        while (messages.size() < count) {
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
        String query = sent.request().split(" ")[1].split("\\?")[1];
        return Arrays.stream(query.split("&")).filter(p -> p.contains("language")).collect(Collectors.joining("&"));
    }

    @Test
    void autoLeavesTheLanguageToTheProvider() throws Exception {
        assertEquals("", languages("auto"));
    }

    @Test
    void oneLanguage() throws Exception {
        assertEquals("language_code=ru", languages("ru"));
    }

    /** A likely language the provider does not take costs no word: the same token, the same audio, no languages. */
    @Test
    void aRefusedLikelyLanguageLosesNothing() throws Exception {
        // The second is more than the connection's buffers hold, so the refusal comes while it is being sent. What the cut
        // connection fails then depends on the moment: several times. That a failed send may overtake a refusal is not tested.
        for (int chunks : new int[]{2, 2000, 2000, 2000, 2000, 2000}) {
            Sent plain = speak("auto", false, chunks), again = speak("gsw,de", true, chunks);
            assertEquals(plain.request(), again.request());
            assertTrue(plain.messages().equals(again.messages()), "other audio, of " + chunks + " chunks");
        }
    }

    /** The list a computer gives goes as one the player wrote. */
    @Test
    void theLikelyLanguagesOfAComputer() throws Exception {
        assertEquals("language_code=ru&secondary_languages=en&secondary_languages=uk",
                languages(SpokenLanguages.list(List.of("ru-RU", "eng", "ukr", "en_us"), "en_us")));
        assertEquals("", languages(SpokenLanguages.list(List.of("en-US", "en_us"), "en_us")));
    }

    /** The main language first, the parameter for the others repeated once each, as the provider's guide shows it. */
    @Test
    void severalLanguages() throws Exception {
        assertEquals("language_code=ru&secondary_languages=en&secondary_languages=uk", languages("ru, en, uk"));
    }
}
