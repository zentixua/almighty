package ua.zentix.almighty.voice;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Scribe v2 Realtime messages, on samples shaped as the API reference's schemas (29.11.2026). */
class ScribeTest {
    @Test
    void serverMessages() {
        assertEquals(Scribe.Kind.STARTED, Scribe.parse("{\"message_type\":\"session_started\",\"session_id\":\"abc\",\"config\":{\"sample_rate\":16000,"
                + "\"audio_format\":\"pcm_16000\",\"language_code\":null,\"commit_strategy\":\"manual\",\"model_id\":\"scribe_v2_realtime\"}}").kind());
        Scribe.Event p = Scribe.parse("{\"message_type\":\"partial_transcript\",\"text\":\"привет, вед\"}");
        assertEquals(Scribe.Kind.PARTIAL, p.kind());
        assertEquals("привет, вед", p.text());
        Scribe.Event c = Scribe.parse("{\"message_type\":\"committed_transcript\",\"text\":\"Hello, game master.\"}");
        assertEquals(Scribe.Kind.COMMITTED, c.kind());
        assertEquals("Hello, game master.", c.text());
        Scribe.Event d = Scribe.parse("{\"message_type\":\"committed_transcript_with_timestamps\",\"text\":\"Hello, you.\",\"language_code\":\"en\",\"words\":["
                + "{\"text\":\"Hello,\",\"type\":\"word\",\"logprob\":-0.5},{\"text\":\" \",\"type\":\"spacing\",\"logprob\":-9},{\"text\":\"you.\",\"type\":\"word\",\"logprob\":-0.25}]}");
        assertEquals(Scribe.Kind.DETAILS, d.kind(), "the timestamped copy is not a second commit");
        assertEquals("en", d.language());
        assertEquals(-0.75, d.logprob());
        assertEquals(2, d.words());
        Scribe.Event untold = Scribe.parse("{\"message_type\":\"committed_transcript_with_timestamps\",\"text\":\"Hi\",\"language_code\":null,\"words\":null}");
        assertEquals(null, untold.language());
        assertEquals(Double.NaN, untold.logprob(), "no word told: not known, never sure");
        Scribe.Event e = Scribe.parse("{\"message_type\":\"auth_error\",\"error\":\"Invalid token\"}");
        assertEquals(Scribe.Kind.ERROR, e.kind());
        assertEquals("auth_error", e.text());
        assertEquals("Invalid token", e.error());
        assertEquals(Scribe.Kind.ERROR, Scribe.parse("{\"message_type\":\"insufficient_audio_activity\",\"error\":\"no speech\"}").kind());
        assertEquals(Scribe.Kind.ERROR, Scribe.parse("{\"message_type\":\"some_new_error\",\"error\":\"x\"}").kind(), "unknown *_error types are errors");
        assertEquals(Scribe.Kind.OTHER, Scribe.parse("{\"message_type\":\"warning\",\"warning\":\"slow\"}").kind());
        assertEquals(Scribe.Kind.PARTIAL, Scribe.parse("{\"message_type\":\"partial_transcript\"}").kind());
        assertEquals("", Scribe.parse("{\"message_type\":\"partial_transcript\"}").text());
        for (String bad : new String[]{"", "not json", "[1,2]", "{}", "{\"message_type\":{}}", "{\"message_type\":"}) {
            assertEquals(Scribe.Kind.OTHER, Scribe.parse(bad).kind(), bad);
        }
    }

    /** The empty commit the provider sends in answer to a final commit with nothing left (29.11.2026). */
    @Test
    void anEmptyCommitIsACommit() {
        Scribe.Event e = Scribe.parse("{\"message_type\":\"committed_transcript\",\"text\":\"\"}");
        assertEquals(Scribe.Kind.COMMITTED, e.kind());
        assertEquals("", e.text());
        assertEquals("{\"message_type\":\"committed_transcript\",\"text\":\"\"}", e.raw());
        assertEquals("turn_prediction", ScribeModels.commitStrategy("scribe_v3_live"));
        assertEquals("turn_prediction", ScribeModels.commitStrategy("scribe_v4_realtime"));
        assertEquals("vad", ScribeModels.commitStrategy("scribe_v2_realtime"));
        assertEquals("vad", ScribeModels.commitStrategy(null));
    }

    @Test
    void audioChunk() {
        byte[] pcm = {1, 2, 3, 4, 5, 6};
        JsonObject o = JsonParser.parseString(Scribe.chunk(pcm, 4, 16000, true)).getAsJsonObject();
        assertEquals("input_audio_chunk", o.get("message_type").getAsString());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, Base64.getDecoder().decode(o.get("audio_base_64").getAsString()));
        assertEquals(true, o.get("commit").getAsBoolean());
        assertEquals(16000, o.get("sample_rate").getAsInt());
    }
}
