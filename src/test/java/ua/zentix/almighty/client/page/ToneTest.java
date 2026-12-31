package ua.zentix.almighty.client.page;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a voice of a program's AudioContext sounds like: heights, loudness and times as the standard has them. */
final class ToneTest {
    private static final double SECOND = Tone.RATE;

    private static JsonObject voice(String more, String high, String loud) {
        return JsonParser.parseString("{\"wave\":\"sine\",\"detune\":{\"value\":0,\"events\":[]},\"high\":" + high + ",\"loud\":[" + loud + "]," + more + "}").getAsJsonObject();
    }

    private static short[] played(Tone t, double seconds) {
        ByteBuffer b = t.read((int) (seconds * SECOND) * 2);
        short[] s = new short[b.remaining() / 2];
        b.asShortBuffer().get(s);
        return s;
    }

    private static double high(short[] s, double from, double to) {
        int turns = 0;
        for (int i = (int) (from * SECOND) + 1; i < to * SECOND; i++) if (s[i - 1] < 0 && s[i] >= 0) turns++;
        return turns / (to - from);
    }

    private static int loud(short[] s, double from, double to) {
        int most = 0;
        for (int i = (int) (from * SECOND); i < to * SECOND; i++) most = Math.max(most, Math.abs(s[i]));
        return most;
    }

    @Test
    void aToneBeginsRisesFadesAndEnds() {
        short[] s = played(new Tone(voice("\"start\":10.1,\"stop\":10.9", "{\"value\":440,\"events\":[[\"set\",10.5,880]]}",
                "{\"value\":1,\"events\":[[\"set\",10.5,1],[\"linear\",10.9,0]]}"), null, 10), 2);
        assertEquals(0.9, s.length / SECOND, 0.001, "it is over at its end");
        assertEquals(0, loud(s, 0, 0.099));
        assertEquals(440, high(s, 0.1, 0.5), 5);
        assertEquals(880, high(s, 0.5, 0.8), 5);
        assertTrue(loud(s, 0.2, 0.4) > 32_000);
        assertEquals(16_384, loud(s, 0.7, 0.71), 600);
    }

    @Test
    void aProgramHoldsSoMuchSoundAndNoMore() {
        try (Sounds sounds = new Sounds(null)) {
            byte[] half = new byte[Sounds.MAX_SAMPLES / 2];
            sounds.call("samples", List.of(1.0, 44_100.0), half);
            Object second = sounds.call("samples", List.of(2.0, 44_100.0), half);
            assertThrows(IllegalStateException.class, () -> sounds.call("samples", List.of(1.0, 44_100.0), new byte[2]));
            sounds.call("forget", List.of(second), half);
            sounds.call("samples", List.of(1.0, 44_100.0), new byte[2]);
        }
    }

    @Test
    void samplesAreReadAtTheirOwnRateAndThatOfTheProgram() {
        short[] saw = new short[11_025];
        for (int i = 0; i < saw.length; i++) saw[i] = (short) (Math.sin(2 * Math.PI * 300 * i / 22_050) * 16_000);
        var samples = new Tone.Samples(saw, 1, 22_050);
        short[] s = played(new Tone(voice("\"start\":0.05", "{\"value\":1,\"events\":[[\"set\",0,1.5]]}", ""), samples, 0), 2);
        assertEquals(0.05 + 0.5 / 1.5, s.length / SECOND, 0.002);
        assertEquals(450, high(s, 0.05, 0.35), 5);
        assertEquals(16_000, loud(s, 0.05, 0.35), 200);
        // Told its own end, as every one is that is started without another.
        assertEquals(0.5 / 1.5, played(new Tone(voice("\"start\":0,\"stop\":" + 0.5 / 1.5, "{\"value\":1,\"events\":[[\"set\",0,1.5]]}", ""), samples, 0), 2).length / SECOND, 0.002);
        assertEquals(1, played(new Tone(voice("\"start\":0,\"loop\":true", "{\"value\":1,\"events\":[]}", ""), samples, 0), 1).length / SECOND, 0.002, "one that repeats has no end");
    }
}
