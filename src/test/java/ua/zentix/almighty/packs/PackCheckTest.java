package ua.zentix.almighty.packs;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.view.Png;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #745: what a client could not show of a pack is said to whoever writes it; a pack that works has no problems. */
class PackCheckTest {
    private static final String MODEL = "assets/gm/models/item/wand.json", TEXTURE = "assets/gm/textures/item/wand.png",
            DEFINITION = "assets/gm/items/wand.json", STICK = "assets/minecraft/models/item/stick.json", SOUNDS = "assets/gm/sounds.json";

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static Map<String, byte[]> wand() {
        Map<String, byte[]> f = new TreeMap<>();
        f.put("pack.mcmeta", b("{\"pack\":{\"pack_format\":34,\"description\":\"x\"}}"));
        f.put(MODEL, b("{\"parent\":\"minecraft:item/handheld\",\"textures\":{\"layer0\":\"gm:item/wand\"}}"));
        f.put(TEXTURE, new Png(16, 16).encode());
        f.put(SOUNDS, b("{\"wand\":{\"sounds\":[\"minecraft:item/trident/thunder1\",{\"name\":\"entity.cat.purr\",\"type\":\"event\"}]}}"));
        return f;
    }

    private static List<String> check(Map<String, byte[]> files, boolean definitions) {
        return PackCheck.problems(files, Map.of(), Set.of(), ns -> ns.equals("create"), definitions);
    }

    private static void says(Map<String, byte[]> files, boolean definitions, String... words) {
        List<String> p = check(files, definitions);
        assertEquals(1, p.size(), p::toString);
        for (String w : words) assertTrue(p.get(0).contains(w), p::toString);
    }

    @Test
    void aWorkingPackHasNoProblems() {
        var f = wand();
        f.put(STICK, b("{\"overrides\":[{\"predicate\":{\"custom_model_data\":1},\"model\":\"gm:item/wand\"}]}"));
        assertEquals(List.of(), check(f, false));
        f = wand();
        f.put(DEFINITION, b("{\"model\":{\"type\":\"minecraft:model\",\"model\":\"gm:item/wand\"}}"));
        assertEquals(List.of(), check(f, true));
        // A mod's own files are on the client, not in the pack.
        f = wand();
        f.put("assets/create/models/item/wrench.json", b("{\"parent\":\"create:item/base\"}"));
        assertEquals(List.of(), check(f, true));
    }

    @Test
    void missingAndBrokenFilesAreNamed() {
        var f = wand();
        f.remove(TEXTURE);
        says(f, true, MODEL, TEXTURE);
        f = wand();
        f.put(DEFINITION, b("{\"model\":{\"type\":\"condition\",\"on_true\":{\"type\":\"model\",\"model\":\"gm:item/lit\"}}}"));
        says(f, true, DEFINITION, "assets/gm/models/item/lit.json");
        f = wand();
        f.put(SOUNDS, b("{\"wand\":{\"sounds\":[\"gm:zap\"]}}"));
        says(f, true, "assets/gm/sounds/zap.ogg");
        f = wand();
        f.put(MODEL, b("{\"parent\""));
        says(f, true, MODEL, "not JSON");
        f = wand();
        byte[] png = f.get(TEXTURE);
        f.put(TEXTURE, Arrays.copyOf(png, png.length - 20));
        says(f, true, TEXTURE, "not a picture");
        f.put(TEXTURE, b("not a picture at all, forty characters..."));
        says(f, true, TEXTURE, "no PNG header");
        f = wand();
        f.put("assets/gm/sounds/zap.ogg", b("OggS........................OpusHead........"));
        says(f, true, "zap.ogg", "Vorbis");
    }

    /** Each version reads an item's own look one way and drops the other's in silence. */
    @Test
    void theOtherVersionsWayIsNamed() {
        var f = wand();
        f.put(DEFINITION, b("{\"model\":{\"type\":\"minecraft:model\",\"model\":\"gm:item/wand\"}}"));
        says(f, false, DEFINITION, "custom_model_data");
        f = wand();
        f.put(STICK, b("{\"overrides\":[{\"predicate\":{\"custom_model_data\":1},\"model\":\"gm:item/wand\"}]}"));
        says(f, true, STICK, "item_model");
    }

    /** Two packs with one base item's model: the newest pack's file is the only one read (seen on a 1.21.1 client). */
    @Test
    void aFileAnotherPackHasIsNamed() {
        var f = wand();
        f.put(STICK, b("{\"overrides\":[]}"));
        List<String> p = PackCheck.problems(f, Map.of("sword", Set.of(STICK, SOUNDS, "pack.mcmeta")), Set.of(), ns -> false, false);
        assertEquals(1, p.size(), p::toString);
        assertTrue(p.get(0).contains(STICK) && p.get(0).contains("pack sword"), p::toString);
        // A model of another pack counts as there.
        f = wand();
        f.remove(TEXTURE);
        assertEquals(List.of(), PackCheck.problems(f, Map.of(), Set.of(TEXTURE, "assets/", "assets/gm/"), ns -> false, true));
    }

    /** The worked example of the making_items note compiles and passes the script guard, as an agent would send it. */
    @Test
    void theNotesExampleIsAScript() throws Exception {
        String note;
        try (var in = PackCheckTest.class.getResourceAsStream("/data/almighty/almighty/notes/making_items.md")) {
            note = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        int from = note.indexOf("```groovy\n") + 10;
        String code = note.substring(from, note.indexOf("```", from));
        ua.zentix.almighty.script.Scripts.compile("note", code, 50, true).close();
    }

    /** A zip bomb is not inflated: past the bound nothing is checked, and that is said. */
    @Test
    void aHugePackIsNotRead() throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        try (var z = new java.util.zip.ZipOutputStream(out)) {
            z.putNextEntry(new java.util.zip.ZipEntry("assets/gm/big.json"));
            byte[] zeros = new byte[1 << 20];
            for (int i = 0; i < 40; i++) z.write(zeros);
            z.closeEntry();
        }
        List<String> p = check(PackCheck.files(out.toByteArray()), true);
        assertTrue(p.size() == 1 && p.get(0).contains("not checked"), p::toString);
    }
}
