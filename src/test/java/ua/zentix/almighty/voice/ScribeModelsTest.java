package ua.zentix.almighty.voice;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Choosing the realtime model: "auto" is the newest known, a model id pins it. */
class ScribeModelsTest {
    @Test
    void autoIsTheNewestKnown() {
        assertEquals("scribe_v3_live", ScribeModels.NEWEST_KNOWN);
        for (String auto : new String[]{"auto", " Auto ", "", null}) assertEquals(ScribeModels.NEWEST_KNOWN, ScribeModels.resolve(auto), String.valueOf(auto));
    }

    @Test
    void aPinWins() {
        assertEquals("scribe_v2_realtime", ScribeModels.resolve(" Scribe_V2_Realtime "));
        assertEquals("scribe_v3_live", ScribeModels.resolve("bad id&x=1"), "a malformed pin is ignored");
    }

    @Test
    void versions() {
        assertEquals(3000, ScribeModels.version("scribe_v3_live"));
        assertEquals(2005, ScribeModels.version("scribe_v2_5_realtime"));
        assertEquals(0, ScribeModels.version("scribe_live"));
    }
}
