package ua.zentix.almighty.client.voice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** How Linux's list of layouts is read; the systems' own calls need a real one: on Linux the client
 * tests ({@code ClientTests}); Windows and macOS were tried by hand on a real client (02.01.2027), no check runs them. */
class KeyboardLayoutsTest {
    /** As xkeyboard-config writes it, its DTD (not there) included. */
    private static final String LIST = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE xkbConfigRegistry SYSTEM "xkb.dtd">
            <xkbConfigRegistry version="1.1">
              <modelList><model><configItem><name>pc105</name><description>Russian</description></configItem></model></modelList>
              <layoutList>
                <layout>
                  <configItem><name>us</name><description>English (US)</description>
                    <languageList><iso639Id>eng</iso639Id></languageList></configItem>
                  <variantList>
                    <variant><configItem><name>chr</name><description>Cherokee</description>
                      <languageList><iso639Id>chr</iso639Id></languageList></configItem></variant>
                    <variant><configItem><name>dvorak</name><description>English (Dvorak)</description></configItem></variant>
                  </variantList>
                </layout>
                <layout>
                  <configItem><name>ru</name><description>Russian</description>
                    <languageList><iso639Id>rus</iso639Id></languageList></configItem>
                </layout>
                <layout>
                  <configItem><name>be</name><description>Belgian</description>
                    <languageList><iso639Id>deu</iso639Id><iso639Id>nld</iso639Id><iso639Id>fra</iso639Id></languageList></configItem>
                </layout>
              </layoutList>
            </xkbConfigRegistry>
            """;

    @Test
    void languagesOfLayoutsAndVariants(@TempDir Path folder) throws Exception {
        Path list = Files.writeString(folder.resolve("evdev.xml"), LIST);
        assertEquals(List.of("eng", "rus"), KeyboardLayouts.described(list, List.of("English (US)", "Russian")));
        assertEquals(List.of("chr", "eng"), KeyboardLayouts.described(list, List.of("Cherokee", "English (Dvorak)")), "a variant's own, else its layout's");
        assertEquals(List.of("deu", "nld", "fra"), KeyboardLayouts.described(list, List.of("Belgian")), "all that are typed on it");
        assertEquals(List.of(), KeyboardLayouts.described(list, List.of("My own layout")));
    }
}
