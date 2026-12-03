package ua.zentix.almighty.documents;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.voice.VoiceConfig;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** G63: the settings file written in words is checked against the declared settings, and the machine's keys stay. */
class SettingsTest {
    @Test
    void knownSettingsInRangePassOthersAreNamed() {
        var declared = VoiceConfig.with(GmConfig.ALL);
        assertNull(Settings.error("[scripts]\nwakes_per_hour = 60\n[journal]\nmax_days = 90\n", declared));
        String bad = Settings.error("[scripts]\nwakes_per_hour = \"many\"\nnonsense = 1\n", declared);
        assertTrue(bad.contains("scripts.wakes_per_hour") && bad.contains("scripts.nonsense: no such setting"), bad);
        assertTrue(Settings.error("[journal]\nmax_days = -5\n", declared).contains("journal.max_days"));
        // G96: the bot marker stays readable and never the server's own.
        assertNull(Settings.error("[bots]\nmarker = \"[npc]\"\n", declared));
        for (String m : new String[] {"\\u00a70", "\\u200b", "[Almighty]", "[\\u0410lmighty]", "[A.l.m.i.g.h.t.y]", "[Almíghty]"}) {
            assertTrue(Settings.error("[bots]\nmarker = \"" + m + "\"\n", declared) != null, "refused: " + m);
        }
        assertTrue(Settings.error("not toml [", declared).startsWith("not TOML"));
    }

    @Test
    void aShortWriteChangesOnlyWhatItNamesAndKeepsTheMachinesKeys() {
        String now = "[bridge]\nhost = \"127.0.0.1\"\nport = 25650\ncall_threads = 16\n[scripts]\nenabled = true\nwakes_per_hour = 20\n[journal]\nmax_mb = 4096\n";
        String asked = "[bridge]\nhost = \"0.0.0.0\"\n[scripts]\nenabled = false\nwakes_per_hour = 60\n";
        String merged = Settings.applied(asked, now);
        assertTrue(merged.contains("127.0.0.1") && merged.contains("25650") && merged.contains("wakes_per_hour = 60"), merged);
        assertTrue(merged.contains("max_mb = 4096") && merged.contains("call_threads = 16"), "settings the text left out stay: " + merged);
        assertFalse(merged.contains("0.0.0.0") || merged.contains("enabled = false"), merged);
        assertTrue(Settings.error("[journal]\nmax_days = 90.0\n", VoiceConfig.with(GmConfig.ALL)).contains("whole number"));
    }
}
