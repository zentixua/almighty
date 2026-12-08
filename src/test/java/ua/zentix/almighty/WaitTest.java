package ua.zentix.almighty;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Game 08.12: {@code events} let a call wait 60 s, as long as the bridge waits for an answer, and it timed out. Every
 * tool's {@code wait} says the one maximum, {@link Api#MAX_WAIT}, which the methods enforce.
 */
class WaitTest {
    @Test
    void everyToolsWaitHasTheOneMaximum() throws Exception {
        JsonElement tools;
        try (var in = WaitTest.class.getResourceAsStream("/assets/almighty/mcp/tools.json")) {
            tools = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        }
        List<String> waits = new ArrayList<>();
        find(tools, "", waits);
        assertTrue(waits.size() >= 5, "the scan finds the tools' waits: " + waits);
        for (String w : waits) assertEquals(w.substring(0, w.indexOf('=') + 1) + Api.MAX_WAIT, w, "a wait past the others' maximum");
    }

    private static void find(JsonElement e, String at, List<String> out) {
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) find(x, at, out);
        } else if (e.isJsonObject()) {
            JsonObject o = e.getAsJsonObject();
            String here = o.has("name") && o.get("name").isJsonPrimitive() ? o.get("name").getAsString() : at;
            for (var en : o.entrySet()) {
                if (en.getKey().equals("wait") && en.getValue().isJsonObject() && en.getValue().getAsJsonObject().has("maximum")) {
                    out.add(here + ".wait=" + en.getValue().getAsJsonObject().get("maximum").getAsInt());
                } else {
                    find(en.getValue(), here, out);
                }
            }
        }
    }
}
