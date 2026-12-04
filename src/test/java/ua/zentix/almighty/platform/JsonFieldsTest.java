package ua.zentix.almighty.platform;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link JsonFields}: lenient reads give what is there in the expected shape, else null or the fallback, never throw. */
class JsonFieldsTest {
    private static final JsonObject O = JsonParser.parseString(
            "{\"s\": \"text\", \"n\": 5, \"f\": 2.5, \"b\": true, \"nul\": null, \"o\": {\"k\": \"v\"}, \"a\": [\"x\", 1, {}, \"y\"]}").getAsJsonObject();

    @Test
    void strings() {
        assertEquals("text", JsonFields.string(O, "s"));
        assertEquals("5", JsonFields.string(O, "n"), "a number as written");
        assertEquals("true", JsonFields.string(O, "b"));
        assertNull(JsonFields.string(O, "o"));
        assertNull(JsonFields.string(O, "nul"));
        assertNull(JsonFields.string(O, "missing"));
        assertNull(JsonFields.string(null, "s"));
        assertEquals("?", JsonFields.string(O, "a", "?"));
        assertEquals("v", JsonFields.string(JsonFields.object(O, "o"), "k"));
    }

    @Test
    void lists() {
        assertEquals(List.of("x", "1", "y"), JsonFields.strings(O.get("a")), "non-primitive items are skipped");
        assertEquals(List.of("text"), JsonFields.strings(O.get("s")), "one string is a list of one");
        assertEquals(List.of(), JsonFields.strings(O.get("nul")));
        assertEquals(List.of(), JsonFields.strings(O.get("o")));
        assertEquals(List.of(), JsonFields.strings(null));
    }

    @Test
    void numbersObjectsArrays() {
        assertEquals(5, JsonFields.number(O, "n", 0));
        assertEquals(0, JsonFields.number(O, "s", 0), "a string is not a number");
        assertEquals(-1, JsonFields.number(null, "n", -1));
        assertNull(JsonFields.object(O, "a"));
        assertNull(JsonFields.array(O, "o"));
        assertEquals(4, JsonFields.array(O, "a").size());
        assertTrue(JsonFields.has(O, "s"));
        assertFalse(JsonFields.has(O, "nul"), "JSON null is absent");
        assertFalse(JsonFields.has(null, "s"));
    }
}
