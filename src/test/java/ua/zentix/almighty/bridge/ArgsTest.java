package ua.zentix.almighty.bridge;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Game 08.12: {@code build {undo_change: "88"}} was refused although its schema takes the change's number. Every
 * scalar number parameter takes a number or a string holding one (read with Java's number grammar); anything else, a
 * fraction where an integer is due, or a value out of range is still refused.
 */
class ArgsTest {
    private static Args args(String json) {
        return new Args(JsonParser.parseString(json).getAsJsonObject());
    }

    @Test
    void aNumberMayComeAsAString() throws Exception {
        assertEquals(88, args("{\"n\": \"88\"}").integer("n", 0, 1000));
        assertEquals(88, args("{\"n\": \" 88 \"}").integer("n", 0, 1000));
        assertEquals(88L, args("{\"n\": \"88\"}").longValue("n", 0, 0, 1000));
        assertEquals(2.5, args("{\"n\": \"2.5\"}").number("n", 0, 0, 10));
        assertEquals(7, args("{\"n\": 7}").integer("n", 0, 10), "a number stays a number");
    }

    @Test
    void notANumberIsStillRefused() {
        for (String bad : new String[]{"{\"n\": \"eighty\"}", "{\"n\": \"\"}", "{\"n\": true}", "{\"n\": [1]}", "{\"n\": \"NaN\"}"}) {
            RpcException e = assertThrows(RpcException.class, () -> args(bad).integer("n", 0, 1000), bad);
            assertEquals(400, e.status(), bad);
        }
        assertThrows(RpcException.class, () -> args("{\"n\": \"2.5\"}").integer("n", 0, 10), "an integer is due");
        assertThrows(RpcException.class, () -> args("{\"n\": \"2000\"}").integer("n", 0, 1000), "out of range");
    }

    /** What nobody asked for is refused once the rest is read; null counts as not given. */
    @Test
    void nothingElseNamesWhatNobodyAskedFor() throws Exception {
        Args a = args("{\"n\": 1, \"m\": 2, \"z\": null}");
        a.integer("n", 0, 10);
        RpcException e = assertThrows(RpcException.class, () -> a.nothingElse("ops[0]: ", "it takes n"));
        assertEquals("ops[0]: does not take m: it takes n", e.getMessage());
        a.has("m");
        a.nothingElse("", "");
    }
}
