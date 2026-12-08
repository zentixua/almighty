package ua.zentix.almighty.script;

import com.google.gson.JsonElement;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Game 08.12: {@link Json#exact} (a script's call arguments, a bot program) keeps every character, element and key;
 * {@link Json#from} (what the GM reads) stays bounded. A cycle is refused, never turned into text.
 */
class JsonTest {
    @Test
    void callArgumentsAreNeverClipped() {
        String text = "x".repeat(Json.MAX_TEXT * 5);
        List<Object> ops = new ArrayList<>();
        for (int i = 0; i < Json.MAX_ITEMS * 3; i++) ops.add(Map.of("op", "set", "i", i));
        Map<String, Object> palette = new LinkedHashMap<>();
        for (int i = 0; i < Json.MAX_ITEMS + 10; i++) palette.put("k" + i, i);
        JsonElement e = Json.exact(Map.of("text", text, "ops", ops, "palette", palette));
        assertEquals(text, e.getAsJsonObject().get("text").getAsString());
        assertEquals(Json.MAX_ITEMS * 3, e.getAsJsonObject().getAsJsonArray("ops").size());
        assertEquals(Json.MAX_ITEMS * 3 - 1, e.getAsJsonObject().getAsJsonArray("ops").get(Json.MAX_ITEMS * 3 - 1).getAsJsonObject().get("i").getAsInt());
        assertEquals(Json.MAX_ITEMS + 10, e.getAsJsonObject().getAsJsonObject("palette").size());
        int[] array = new int[Json.MAX_ITEMS + 1];
        assertEquals(Json.MAX_ITEMS + 1, Json.exact(array).getAsJsonArray().size());
    }

    @Test
    void whatTheGmReadsStaysBounded() {
        String text = "x".repeat(Json.MAX_TEXT * 5);
        JsonElement e = Json.from(Map.of("text", text, "list", new ArrayList<>(java.util.Collections.nCopies(Json.MAX_ITEMS * 2, 1))));
        assertTrue(e.getAsJsonObject().get("text").getAsString().endsWith("(" + text.length() + " characters)"));
        assertEquals(Json.MAX_ITEMS + 1, e.getAsJsonObject().getAsJsonArray("list").size(), "the items shown and a count of the rest");
    }

    @Test
    void aCycleIsRefusedNotStringified() {
        List<Object> loop = new ArrayList<>();
        loop.add(loop);
        IllegalArgumentException x = assertThrows(IllegalArgumentException.class, () -> Json.exact(loop));
        assertTrue(x.getMessage().contains("deeper than"), x.getMessage());
    }
}
