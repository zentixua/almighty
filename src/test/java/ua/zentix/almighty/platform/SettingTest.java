package ua.zentix.almighty.platform;

import com.electronwill.nightconfig.toml.TomlFormat;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.client.ClientConfig;
import ua.zentix.almighty.documents.Settings;
import ua.zentix.almighty.voice.VoiceConfig;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SettingTest {
    /** The reference of the settings files: a key this version does not have is named, without its value; one it has is not. */
    @Test
    void namesKeysNoSettingHas() {
        var file = """
                loose = 1
                [work]
                max_chunks = 0
                jobs_per_worker = 48
                [bridge]
                port = 25650
                [gone]
                a = "x"
                [gone.deeper]
                b = 1
                """;
        assertEquals(List.of("gone.a", "gone.deeper.b", "loose", "work.jobs_per_worker"),
                Settings.unknown(file, GmConfig.ALL).stream().map(u -> u.split(":")[0]).sorted().toList());
    }

    /** A file with every setting the mod has, on the server and on a client, names none. */
    @Test
    void namesNoSettingOfItsOwn() {
        for (List<Setting<?>> all : List.of(VoiceConfig.with(GmConfig.ALL), ClientConfig.ALL)) {
            var file = TomlFormat.newConfig();
            for (Setting<?> s : all) file.set(s.section().isEmpty() ? List.of(s.key()) : List.of(s.section(), s.key()), s.fallback());
            assertEquals(List.of(), Settings.unknown(TomlFormat.instance().createWriter().writeToString(file), all));
        }
    }
}
