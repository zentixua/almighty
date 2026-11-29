package ua.zentix.almighty.voice;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Choosing the realtime model: "auto" is the newest known unless the listing ever names a newer realtime Scribe model. */
class ScribeModelsTest {
    /** The shape of GET /v1/models on 29.11.2026 (lead's check with the real key): text-to-speech and voice changers only. */
    static final String TODAY = """
            [{"model_id":"eleven_v4","name":"Eleven v4","can_do_text_to_speech":true,"can_do_voice_conversion":false},
             {"model_id":"eleven_v3","name":"Eleven v3","can_do_text_to_speech":true},
             {"model_id":"eleven_multilingual_v2","can_do_text_to_speech":true},
             {"model_id":"eleven_flash_v2_5","can_do_text_to_speech":true},
             {"model_id":"eleven_turbo_v2_5","can_do_text_to_speech":true},
             {"model_id":"eleven_multilingual_sts_v2","can_do_voice_conversion":true}]""";

    @Test
    void todaysListingNamesNoSpeechModel() {
        assertNull(ScribeModels.newest(TODAY));
        assertEquals(ScribeModels.NEWEST_KNOWN, ScribeModels.resolve("auto", ScribeModels.newest(TODAY)));
        assertEquals("scribe_v3_live", ScribeModels.resolve(null, null));
    }

    @Test
    void aFutureListingWinsWithItsNewestRealtimeScribe() {
        String later = """
                [{"model_id":"eleven_v4"},{"model_id":"scribe_v3_live"},{"model_id":"scribe_v4"},
                 {"model_id":"scribe_v4_realtime"},{"model_id":"scribe_v3_5_live"},{"model_id":"scribe_v2_realtime"}]""";
        assertEquals("scribe_v4_realtime", ScribeModels.newest(later), "batch scribe_v4 is not realtime");
        assertEquals("scribe_v4_realtime", ScribeModels.resolve("auto", ScribeModels.newest(later)));
        assertEquals("scribe_v3_live", ScribeModels.resolve("auto", "scribe_v2_realtime"), "never older than the newest known");
    }

    @Test
    void aPinWins() {
        assertEquals("scribe_v2_realtime", ScribeModels.resolve(" Scribe_V2_Realtime ", "scribe_v9_live"));
        assertEquals("scribe_v3_live", ScribeModels.resolve("bad id&x=1", null), "a malformed pin is ignored");
        assertEquals("scribe_v3_live", ScribeModels.resolve("", null));
    }

    @Test
    void malformedListings() {
        for (String bad : new String[]{null, "", "nope", "{}", "[1, \"scribe_v9_live\", {\"model_id\": {}}, {\"model_id\": \"scribe_v9_live&x\"}]"}) {
            assertNull(ScribeModels.newest(bad), String.valueOf(bad));
        }
        assertEquals(3000, ScribeModels.version("scribe_v3_live"));
        assertEquals(2005, ScribeModels.version("scribe_v2_5_realtime"));
        assertEquals(0, ScribeModels.version("scribe_live"));
    }
}
