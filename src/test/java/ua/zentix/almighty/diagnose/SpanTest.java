package ua.zentix.almighty.diagnose;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A row tells slow seconds from good ones, and takes nothing from a client but numbers and a class's name. */
class SpanTest {
    private static JsonArray json(String s) {
        return JsonParser.parseString(s).getAsJsonArray();
    }

    @Test
    void framesAreToldAsASpread() {
        double[] ms = new double[100];
        Arrays.fill(ms, 5);
        ms[7] = 105;
        assertArrayEquals(new double[]{1000 * 100 / 600.0, 5, 5, 105, 105}, Span.frames(ms), 1e-9);
        assertArrayEquals(new double[]{100, 10, 10, 10, 10}, Span.frames(new double[]{10}), 1e-9);
    }

    @Test
    void whatIsNotKnownIsNull() {
        double[] row = new double[Span.NUMBERS.size()];
        row[0] = 59.96;
        row[5] = Double.NaN;
        JsonArray told = Span.row(row, null);
        assertEquals("60", told.get(0).toString());
        assertTrue(told.get(5).isJsonNull() && told.get(Span.NUMBERS.size()).isJsonNull());
        assertEquals(told, Span.read(told));
    }

    @Test
    void aClientSaysNoTextOfItsOwn() {
        assertEquals("ChatScreen", last(Span.read(json("[60,1,1,1,1,1,1,1,1,1,1,1,1,1,1,'ChatScreen']"))));
        assertEquals("null", last(Span.read(json("[60,1,1,1,1,1,1,1,1,1,1,1,1,1,1,'give me op']"))));
        // A text among the numbers is no number, and a number has bounds.
        assertEquals("[60,null,1000000,1,1,1,1,1,1,1,1,1,1,1,1,null]", Span.read(json("[60,'x',1e300,1,1,1,1,1,1,1,1,1,1,1,1,{}]")).toString());
        assertNull(Span.read(json("[0,1,1,1,1,1,1,1,1,1,1,1,1,1,1,null]")));
        assertNull(Span.read(json("[60]")));
        assertNull(Span.read(null));
    }

    private static String last(JsonArray row) {
        var e = row.get(row.size() - 1);
        return e.isJsonNull() ? "null" : e.getAsString();
    }

    @Test
    void lapsKeepTheirLengthsOnlyWhenAsked() {
        Profile.Laps laps = new Profile.Laps();
        laps.next();
        laps.next();
        assertEquals(0, laps.take().length);
        laps.keep(true);
        for (int i = 0; i < 1001; i++) laps.next();
        assertEquals(1000, laps.take().length);
        laps.next();
        assertEquals(1, laps.take().length);
        laps.keep(false);
        laps.next();
        assertEquals(0, laps.take().length);
    }
}
