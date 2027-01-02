package ua.zentix.almighty;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Links from the jar point at the docs of its own build's ref, in the reader's language (Docs). */
class DocsTest {
    private static ByteArrayInputStream props(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    @Test
    void theRefComesFromTheBuild() {
        assertEquals("v1.0.0-alpha.2", Docs.ref(props("# comment\nref=v1.0.0-alpha.2\n")));
        assertEquals("main", Docs.ref(props("ref=main\n")));
        assertEquals("main", Docs.ref(null), "a jar without the file links main");
        assertEquals("main", Docs.ref(props("ref=${docs_ref}\n")), "an unexpanded template links main");
        assertEquals("main", Docs.ref(props("ref=../../evil\n")), "only a branch or a tag shape");
    }

    @Test
    void theJarCarriesItsRef() {
        // gradle.properties says main; a release build (docs_ref=v<mod_version>) carries its tag.
        assertTrue(Docs.REF.equals("main") || Docs.REF.startsWith("v"), Docs.REF);
        assertNotNull(Docs.class.getResource("/assets/almighty/docs.properties"), "the expanded template is in the jar");
    }

    @Test
    void theInstallCommandIsTheSystemsOwn() {
        assertEquals("curl -fsSL https://zentixua.github.io/almighty/install.sh | bash", Docs.installCommand("Linux"));
        assertEquals(Docs.installCommand("Linux"), Docs.installCommand("Mac OS X"));
        assertEquals("powershell -ExecutionPolicy ByPass -c \"irm https://zentixua.github.io/almighty/install.ps1 | iex\"", Docs.installCommand("Windows 11"));
    }

    @Test
    void theReadersLanguagePicksTheTwin() {
        String en = Docs.url("admin/safety.md#your-apps-own-tools", "en_us");
        assertEquals(Docs.REPO + Docs.REF + "/docs/admin/safety.md#your-apps-own-tools", en);
        assertEquals(en, Docs.url("admin/safety.md#your-apps-own-tools", null));
        assertTrue(Docs.url("admin/safety.md", "ru_RU").endsWith("/docs/ru/admin/safety.md"));
    }
}
