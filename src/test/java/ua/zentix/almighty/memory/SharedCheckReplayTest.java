package ua.zentix.almighty.memory;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The memory study's offline replay (its port spec §5: "the same split"): {@link SharedCheck} on every shared
 * agreement of its runs gives the study's {@code e4.gate_shared} answer. The runs' agreements are players' words and
 * never enter the repository: the test runs only when {@code ALMIGHTY_E4_REPLAY} names a local JSON array of
 * {@code {text, scope, msgs, e4_text, e4_scope, why}} written by the study's harness; otherwise it is skipped.
 */
class SharedCheckReplayTest {
    @Test
    void theStudysSplit() throws IOException {
        String file = System.getenv("ALMIGHTY_E4_REPLAY");
        assumeTrue(file != null && !file.isBlank(), "ALMIGHTY_E4_REPLAY not set: no local replay");
        int n = 0, shared = 0;
        for (JsonElement e : JsonParser.parseString(Files.readString(Path.of(file))).getAsJsonArray()) {
            JsonObject r = e.getAsJsonObject();
            List<String> msgs = new ArrayList<>();
            r.getAsJsonArray("msgs").forEach(m -> msgs.add(m.getAsString()));
            var got = SharedCheck.check(r.get("text").getAsString(), Memory.Scope.of(r.get("scope").getAsString()), msgs, false);
            String why = r.get("why").isJsonNull() ? null : r.get("why").getAsString();
            String where = "agreement " + n;   // never the text: the failure message may reach a CI log
            assertEquals(r.get("e4_scope").getAsString(), got.scope().id(), where);
            assertEquals(why, got.why(), where);
            assertEquals(r.get("e4_text").getAsString(), got.text(), where);
            if (!got.kept()) shared++;
            n++;
        }
        System.out.println("E4 replay: " + n + " agreements, " + shared + " still shared, " + (n - shared) + " kept own");
    }
}
