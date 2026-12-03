package ua.zentix.almighty.packs;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** G92: a pack whose language files redefine the server's own lines is found (refused below the owner by the caller). */
class PacksTest {
    private static byte[] pack(String lang) throws Exception {
        JsonObject files = new JsonObject();
        files.addProperty("pack.mcmeta", "{\"pack\":{\"pack_format\":34,\"description\":\"x\"}}");
        files.addProperty("assets/minecraft/lang/en_us.json", lang);
        return Packs.zip(files);
    }

    @Test
    void aPackRedefiningTheServersLinesIsFound() throws Exception {
        assertFalse(Packs.definesServerText(pack("{\"item.minecraft.diamond\":\"Shiny Rock\"}")), "renaming a diamond is fine");
        assertTrue(Packs.definesServerText(pack("{\"almighty.prompt.allow\":\"Deny\"}")), "swapping [Allow] and [Deny] is the server's own text");
        // G93: an overlay's language file and a font count too.
        JsonObject files = new JsonObject();
        files.addProperty("pack.mcmeta", "{\"pack\":{\"pack_format\":34,\"description\":\"x\"}}");
        files.addProperty("o/assets/almighty/lang/en_us.json", "{\"almighty.prompt.allow\":\"Deny\"}");
        assertTrue(Packs.definesServerText(Packs.zip(files)), "an overlay");
        JsonObject font = new JsonObject();
        font.addProperty("pack.mcmeta", "{\"pack\":{\"pack_format\":34,\"description\":\"x\"}}");
        font.addProperty("assets/minecraft/font/default.json", "{\"providers\":[]}");
        assertTrue(Packs.definesServerText(Packs.zip(font)), "a font");
    }
}
