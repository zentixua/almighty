package ua.zentix.almighty.voice;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The owner's log lines for voice: one per finished utterance and one per refused token. Client values are untrusted:
 * whatever a client puts in them, a line never carries a token, the key or free text, only clamped numbers and known words.
 */
class VoiceLogTest {
    static final String TOKEN = "sutkn_0123456789abcdefSECRET";
    static final UUID ID = UUID.fromString("11111111-2222-4333-8444-555555555555");

    @Test
    void anUtteranceLine() {
        String line = Voice.usageLine("ZentixUA", ID, "elevenlabs", 412.7, 6.34, "sent", 87);
        assertEquals("Almighty voice: ZentixUA (11111111-2222-4333-8444-555555555555) elevenlabs, first words 412 ms, speech 6.3 s, sent, text 87 characters", line);
        assertTrue(Voice.usageLine("ZentixUA", ID, "elevenlabs", -1, 0, "cancelled", 0).contains("first words none, speech 0.0 s, cancelled, text 0"));
        assertTrue(Voice.usageLine("a", ID, "elevenlabs", 1, 1, "error:network", 0).contains("error:network"));
    }

    @Test
    void clientValuesAreClampedAndNeverCarrySecrets() {
        for (String outcome : new String[]{TOKEN, "error:" + TOKEN, "sent " + TOKEN, ElevenLabsTest.KEY, "error:\n" + TOKEN, null}) {
            String line = Voice.usageLine("Bob", ID, "elevenlabs", 1e12, 1e9, outcome, 1e9);
            assertFalse(line.contains(TOKEN) || line.contains(ElevenLabsTest.KEY) || line.contains("\n"), line);
            assertTrue(line.contains("unknown"), "an unknown outcome is a known word: " + line);
            assertTrue(line.contains("first words 600000 ms") && line.contains("speech 65.0 s") && line.contains("text " + ua.zentix.almighty.ui.UiProtocol.MAX_ASK + " characters"), line);
        }
        String nan = Voice.usageLine("Bob", ID, "elevenlabs", Double.NaN, Double.NaN, "sent", Double.NaN);
        assertTrue(nan.contains("first words none") && nan.contains("speech -1.0 s") && nan.contains("text 0"), nan);
        assertFalse(Voice.usageLine("Bob\n[Server] fake " + TOKEN, ID, "elevenlabs", 1, 1, "sent", 1).contains("\n"), "a name never breaks the line");
    }

    @Test
    void aRefusalLine() {
        assertEquals("Almighty voice: ZentixUA (11111111-2222-4333-8444-555555555555) elevenlabs, token refused: quota_player",
                Voice.refusalLine("ZentixUA", ID, "elevenlabs", "quota_player"));
        for (String why : new String[]{TOKEN, ElevenLabsTest.KEY, "key " + ElevenLabsTest.KEY, null}) {
            String line = Voice.refusalLine("Bob", ID, "elevenlabs", why);
            assertFalse(line.contains(TOKEN) || line.contains(ElevenLabsTest.KEY), line);
            assertTrue(line.endsWith("token refused: unknown"), line);
        }
    }
}
