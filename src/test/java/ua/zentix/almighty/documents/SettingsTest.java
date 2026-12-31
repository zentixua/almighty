package ua.zentix.almighty.documents;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.voice.VoiceConfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The settings file written in words is checked against the declared settings, and the machine's keys stay. */
class SettingsTest {
    private static final java.util.List<ua.zentix.almighty.platform.Setting<?>> DECLARED = VoiceConfig.with(GmConfig.ALL);

    @Test
    void aValueOutOfItsRangeOrTypeIsNamed() {
        var declared = VoiceConfig.with(GmConfig.ALL);
        assertNull(Settings.error("[journal]\nmax_mb = 512\nmax_days = 90\n", declared));
        assertTrue(Settings.error("[journal]\nmax_mb = \"many\"\n", declared).contains("journal.max_mb"));
        assertTrue(Settings.error("[journal]\nmax_days = -5\n", declared).contains("journal.max_days"));
        // The bot marker stays readable and never the server's own.
        assertNull(Settings.error("[bots]\nmarker = \"[npc]\"\n", declared));
        for (String m : new String[] {"\\u00a70", "\\u200b", "[Almighty]", "[\\u0410lmighty]", "[A.l.m.i.g.h.t.y]", "[Almíghty]"}) {
            assertTrue(Settings.error("[bots]\nmarker = \"" + m + "\"\n", declared) != null, "refused: " + m);
        }
        assertTrue(Settings.error("not toml [", declared).startsWith("not TOML"));
    }

    @Test
    void aShortWriteChangesOnlyWhatItNamesAndKeepsTheMachinesKeys() {
        String now = "[bridge]\nhost = \"127.0.0.1\"\nport = 25650\ncall_threads = 16\n[scripts]\nenabled = true\n[journal]\nmax_mb = 4096\nmax_days = 30\n";
        String asked = "[bridge]\nhost = \"0.0.0.0\"\n[scripts]\nenabled = false\n[journal]\nmax_days = 60\n";
        String merged = Settings.applied(asked, now, DECLARED);
        assertTrue(merged.contains("127.0.0.1") && merged.contains("25650") && merged.contains("max_days = 60"), merged);
        assertTrue(merged.contains("max_mb = 4096") && merged.contains("call_threads = 16"), "settings the text left out stay: " + merged);
        assertFalse(merged.contains("0.0.0.0") || merged.contains("enabled = false"), merged);
        assertTrue(Settings.error("[journal]\nmax_days = 90.0\n", VoiceConfig.with(GmConfig.ALL)).contains("whole number"));
    }

    /** Game 08.12: a write's answer names each setting it moved, so a text cut on the way shows what it changed. */
    @Test
    void aWriteNamesWhatItChanged() {
        String now = "[bots]\nmax = 20\n[journal]\nmax_days = 30\nmax_mb = 4096\n";
        String after = Settings.applied("[bots]\nmax = 2\n[journal]\nmax_days = 30\n", now, DECLARED);
        assertEquals(java.util.List.of("bots.max: 20 -> 2"), Settings.changes(now, after));
        assertEquals(java.util.List.of(), Settings.changes(now, Settings.applied("[journal]\nmax_days = 30\n", now, DECLARED)), "nothing moved");
        assertEquals(java.util.List.of("feed.x: (unset) -> \"a\""), Settings.changes("", "[feed]\nx = \"a\"\n"));
        assertEquals(java.util.List.of("bridge.host"), Settings.machineKeys("[bridge]\nhost = \"0.0.0.0\"\n[journal]\nmax_days = 9\n"),
                "a text naming the machine's keys is told they were kept");
    }

    /** A dot inside a quoted key makes no section: the loader reads no setting from it, so it is named, not taken for one. */
    @Test
    void aQuotedDotIsNoSection() {
        String text = "\"journal.max_days\" = 60\n";
        assertTrue(Settings.unknown(text, DECLARED).get(0).contains("sections"));
        assertFalse(Settings.anyKnown(text, DECLARED));
        assertFalse(Settings.applied(text, "[journal]\nmax_days = 30\n", DECLARED).contains("60"));
    }

    /** A setting an update dropped, or nobody ever had, is named with what holds in its place, and stops nothing: neither a file that still has it nor a text that names it. */
    @Test
    void aSettingNobodyKnowsStopsNothing() {
        String old = "[work]\njobs_per_worker = 8\n[dropped]\nsome_ms = 5\n[journal]\nmax_days = 30\n";
        assertNull(Settings.error(old, DECLARED));
        assertEquals(java.util.List.of("work.jobs_per_worker: gone, work.jobs_per_scope holds in its place", "dropped.some_ms: no such setting, nothing reads it"),
                Settings.unknown(old, DECLARED));
        String after = Settings.applied("[journal]\nmax_days = 60\nmax_dais = 7\n", old, DECLARED);
        assertEquals(java.util.List.of("journal.max_days: 30 -> 60"), Settings.changes(old, after), "the owner's old lines stay, a new unknown one is not written");
        // One that stands where a section belongs makes room for it.
        String blocked = Settings.applied("[journal]\nmax_days = 60\n", "journal = 5\nvoice = false\n[bots]\nmax = 3\n", DECLARED);
        assertTrue(blocked.contains("max_days = 60") && blocked.contains("max = 3") && !blocked.contains("journal = 5"), blocked);
    }
}
