package ua.zentix.almighty.client.program;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import jdk.jfr.FlightRecorder;
import org.junit.jupiter.api.Test;

import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code diagnose} as a program sees it. {@code system()} needs the game: the client run. */
final class DiagnoseInBoxTest {
    private static Box program(String code) {
        return new Box("test", code, new JsonObject(), BoxParts.ALL, new Box.Out() {
            @Override
            public void emit(JsonElement value) {}

            @Override
            public void log(String line) {}
        });
    }

    private static void until(Box box, BooleanSupplier done) {
        long end = System.nanoTime() + 30_000_000_000L;
        while (!done.getAsBoolean()) {
            assertTrue(System.nanoTime() < end, () -> "in 30 s not there; ended: " + box.ended());
            box.serve(5_000_000);
            Thread.onSpinWait();
        }
    }

    private static void noRecording(Box box) {
        until(box, () -> FlightRecorder.getFlightRecorder().getRecordings().isEmpty());
    }

    /** One question at a time, of either kind, the next one after the answer; a wrong length is an error the program can catch. */
    @Test
    void aProgramWaitsForItsProfile() {
        Box box = program("""
                const said = []
                const first = diagnose.profile(1)
                for (const s of [5, 0, 'x', 121]) try { await diagnose.profile(s) } catch (e) { said.push(e.message.slice(0, 8)) }
                try { diagnose.system() } catch (e) { said.push(e.message.slice(0, 8)) }
                const a = await first, b = await diagnose.profile(0.1)
                return [said, Object.keys(a), b.laps.count]""");
        until(box, () -> box.result() != null || box.ended() != null);
        assertEquals(JsonParser.parseString("""
                [["diagnose", "seconds:", "seconds:", "seconds:", "diagnose"],
                 ["seconds", "laps", "samples", "time", "slow", "garbage_mb_s", "garbage", "memory", "cpu"], 0]"""), box.result());
        noRecording(box);
    }

    @Test
    void aRecordingEndsWithItsProgram() {
        Box box = program("await diagnose.profile(100)");
        until(box, () -> !FlightRecorder.getFlightRecorder().getRecordings().isEmpty());
        box.stop("stopped");
        noRecording(box);
    }
}
