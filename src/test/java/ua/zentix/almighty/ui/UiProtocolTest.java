package ua.zentix.almighty.ui;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The client part's messages: each one round-trips, malformed payloads are refused, ask text is cleaned. */
class UiProtocolTest {
    @Test
    void roundTrip() throws Exception {
        UiProtocol.Message h = UiProtocol.parse(UiProtocol.hello(List.of("voice", "status")));
        assertEquals(UiProtocol.HELLO, h.type());
        assertEquals(UiProtocol.UI_VERSION, (int) h.number("ui_version", 0));
        assertEquals(2, h.body().getAsJsonArray("features").size());

        JsonObject voice = new JsonObject();
        voice.addProperty("provider", "elevenlabs");
        voice.addProperty("minutes_left", 10);
        UiProtocol.Message w = UiProtocol.parse(UiProtocol.welcome(voice));
        assertEquals("elevenlabs", w.object("features").getAsJsonObject("voice").get("provider").getAsString());
        assertTrue(UiProtocol.parse(UiProtocol.welcome(null)).object("features").get("voice").isJsonNull(), "no voice: an explicit null");

        UiProtocol.Message a = UiProtocol.parse(UiProtocol.ask("Привет, построй мост", "voice"));
        assertEquals("Привет, построй мост", UiProtocol.askText(a));
        assertEquals("voice", a.string("via"));

        UiProtocol.Message t = UiProtocol.parse(UiProtocol.tokenResult(7, "sutkn_1", "elevenlabs", "scribe_v2_realtime", 840_000, 60));
        assertEquals("sutkn_1", t.string("token"));
        assertEquals(60, (int) t.number("max_seconds", 0));
        assertEquals(7, UiProtocol.utterance(t), "a token result names its utterance");
        assertEquals("quota_player", UiProtocol.parse(UiProtocol.tokenRefused(3, "quota_player")).string("refusal"));
        UiProtocol.Message used = UiProtocol.parse(UiProtocol.voiceUsed(3, 4.234));
        assertEquals(4.2, used.number("seconds", 0));
        assertEquals(3, UiProtocol.utterance(used));
        assertEquals(false, UiProtocol.parse(UiProtocol.askResult("refused")).body().get("ok").getAsBoolean());
        assertEquals(UiProtocol.VOICE_TOKEN, UiProtocol.parse(UiProtocol.voiceToken(1)).type());
    }

    /** Never silent: why the talk key does nothing, from the server's welcome (or its absence). */
    @Test
    void voiceOffReasons() throws Exception {
        assertEquals("almighty.voice.off.no_server", UiProtocol.offKey(null), "no welcome: no Almighty here");
        for (String r : new String[]{"no_key", "disabled", "rights", "unavailable"}) {
            UiProtocol.Message w = UiProtocol.parse(UiProtocol.welcome(null, r));
            assertEquals(r, w.object("features").get("voice_off").getAsString());
            assertEquals("almighty.voice.off." + r, UiProtocol.offKey(w));
        }
        assertEquals("almighty.voice.off.unavailable", UiProtocol.offKey(UiProtocol.parse(UiProtocol.welcome(null, "made_up"))), "an unknown reason");
        assertEquals("almighty.voice.off.unavailable", UiProtocol.offKey(UiProtocol.parse(UiProtocol.welcome(null))), "an older server: no reason");
        assertEquals("almighty.voice.off.unavailable", UiProtocol.offKey(UiProtocol.parse("{\"type\":\"welcome\",\"features\":{\"voice_off\":{}}}")));
        JsonObject on = new JsonObject();
        on.addProperty("provider", "elevenlabs");
        assertTrue(!UiProtocol.parse(UiProtocol.welcome(on, "no_key")).object("features").has("voice_off"), "voice on: no reason sent");
    }

    @Test
    void malformed() {
        for (String bad : new String[]{null, "", "not json", "[]", "42", "\"hello\"", "{}", "{\"type\":5}", "{\"type\":\"\"}",
                "{\"type\":{}}", "{\"type\":\"hello\"", "{\"type\":\"ask\",\"text\":\"" + "x".repeat(UiProtocol.MAX_CHARS) + "\"}"}) {
            assertThrows(UiProtocol.Malformed.class, () -> UiProtocol.parse(bad), String.valueOf(bad));
        }
    }

    @Test
    void fieldsOfTheWrongTypeAreAbsent() throws Exception {
        UiProtocol.Message m = UiProtocol.parse("{\"type\":\"ask\",\"text\":{\"a\":1},\"seconds\":\"5\"}");
        assertNull(UiProtocol.askText(m));
        assertEquals(-1, m.number("seconds", -1));
        assertNull(m.object("features"));
        for (String n : new String[]{"-1", "1.5", "\"2\"", "1e300", "null"}) {
            assertEquals(-1, UiProtocol.utterance(UiProtocol.parse("{\"type\":\"voice.used\",\"n\":" + n + "}")), n);
        }
    }

    /** Control characters and the formatting sign become spaces (the chat would refuse them). */
    @Test
    void askTextIsCleaned() throws Exception {
        assertEquals("build a bridge here c", UiProtocol.askText(UiProtocol.parse(UiProtocol.ask("  build\n a \u0000bridge\t here §c ", "voice"))));
        assertNull(UiProtocol.askText(UiProtocol.parse(UiProtocol.ask(" \n\t ", "voice"))));
    }

    /**
     * 06.12 P3: the long-text box (the 26.x dialog, the 1.21.1 client's screen) keeps line breaks, is refused whole
     * past 2000 characters (never cut) and when empty; other control characters and § are spaces.
     */
    @Test
    void longTextKeepsLinesAndIsCapped() throws Exception {
        assertEquals("first line\nsecond  line\nthird", UiProtocol.longText("  first line\r\nsecond\u0000 line\rthird \n"));
        assertEquals("a b", UiProtocol.longText("a§b"));
        assertEquals("a\nb\nc", UiProtocol.longText("a\u2028b\u2029c"), "a separator is a line break, one character on the wire");
        assertNull(UiProtocol.longText(" \n\t "));
        assertEquals("empty", UiProtocol.longTextRefusal(" \n "));
        assertEquals("empty", UiProtocol.longTextRefusal(null));
        String full = "x".repeat(1000) + "\n" + "y".repeat(999);
        assertNull(UiProtocol.longTextRefusal(full), "2000 characters, a line break among them: whole");
        assertEquals("too_long", UiProtocol.longTextRefusal(full + "z"), "one past the cap: refused, not cut");
        // The client's ask: via box goes as written; its answer names the via, so the client tells it from voice.
        UiProtocol.Message ask = UiProtocol.parse(UiProtocol.ask(full, UiProtocol.VIA_BOX));
        assertEquals(full, ask.string("text"));
        assertEquals(UiProtocol.VIA_BOX, UiProtocol.parse(UiProtocol.askResult("limit", UiProtocol.VIA_BOX)).string("via"));
        assertEquals(UiProtocol.VIA_VOICE, UiProtocol.parse(UiProtocol.askResult(null)).string("via"));
        assertEquals(2000, UiProtocol.parse(UiProtocol.compose(UiProtocol.MAX_ASK)).number("max", 0));
        assertTrue(UiProtocol.features(UiProtocol.parse(UiProtocol.hello(List.of("voice", "compose")))).contains(UiProtocol.FEATURE_COMPOSE));
        assertTrue(UiProtocol.features(UiProtocol.parse("{\"type\":\"hello\",\"features\":7}")).isEmpty(), "a malformed list: none");
        String worst = "\"\n".repeat(UiProtocol.MAX_ASK / 2);
        assertTrue(UiProtocol.ask(worst, UiProtocol.VIA_BOX).length() <= UiProtocol.MAX_CHARS, "a box message at the cap fits one payload, escaped");
    }

    @Test
    void aLongMessageTravelsInPieces() throws Exception {
        String text = "é😀\"\n".repeat(20_000);
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        o.addProperty("code", text);
        List<String> pieces = UiProtocol.pieces(UiProtocol.emit(UiProtocol.PROGRAM_PUT, o));
        UiProtocol.Pieces in = new UiProtocol.Pieces(UiProtocol.MAX_TO_CLIENT);
        UiProtocol.Message got = null;
        for (String p : pieces) {
            assertNull(got, "complete with its last piece alone");
            assertTrue(p.length() <= UiProtocol.MAX_CHARS);
            // As the payload's codec carries it.
            got = in.add(new String(p.getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.UTF_8));
        }
        assertEquals(text, got.string("code"));
        String small = UiProtocol.voiceToken(1);
        assertEquals(List.of(small), UiProtocol.pieces(small));
        assertEquals(UiProtocol.VOICE_TOKEN, in.add(small).type(), "a whole message between two long ones");
    }

    @Test
    void piecesHoldNoMoreThanTheirCap() throws Exception {
        UiProtocol.Pieces in = new UiProtocol.Pieces(20_000);
        for (int i = 0; i < 1000; i++) assertNull(in.add("+" + "x".repeat(8000)));
        assertThrows(UiProtocol.Malformed.class, () -> in.add("=x"));
        assertEquals(UiProtocol.HELLO, in.add(UiProtocol.hello(List.of())).type(), "the next message is read again");
    }

    @Test
    void deepNestingIsRefused() throws Exception {
        for (String open : new String[]{"[", "{\"a\":"}) {
            assertThrows(UiProtocol.Malformed.class, () -> UiProtocol.parse("{\"type\":\"program.event\",\"event\":" + open.repeat(1000)));
        }
        assertThrows(UiProtocol.Malformed.class, () -> UiProtocol.parse("{'\"':1,\"type\":\"a\",\"event\":" + "[".repeat(1000) + "]".repeat(1000) + "}"),
                "nothing the parser reads otherwise than the count does");
        assertEquals("a", UiProtocol.parse("{\"type\":\"a\",\"b\":\"" + "[\\\"".repeat(1000) + "\"}").type(), "brackets in a string are text");
    }
}
