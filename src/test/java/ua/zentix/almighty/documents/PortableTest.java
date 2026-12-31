package ua.zentix.almighty.documents;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Export to a fresh server without secrets; owners, roles and creators by UUID; unknown agents' rules unloaded; mode change refused. */
class PortableTest {
    static final String OWNER = "00000000-0000-0000-0000-000000000001";
    static final String RULES = "{\"rules\": [{\"event\": \"tick\", \"name\": \"mine\", \"creator\": {\"agent\": \"gm\"}},"
            + " {\"event\": \"tick\", \"name\": \"theirs\", \"creator\": {\"agent\": \"helper\", \"player\": \"" + OWNER + "\"}}]}";

    private static void put(Path root, String rel, String text) throws Exception {
        Path f = root.resolve(rel);
        Files.createDirectories(f.getParent());
        Files.writeString(f, text);
    }

    private static List<String> entries(Path zip) throws Exception {
        List<String> out = new ArrayList<>();
        try (ZipInputStream z = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) out.add(e.getName());
        }
        return out;
    }

    private static Path source(Path tmp) throws Exception {
        Path config = tmp.resolve("a/config/almighty"), world = tmp.resolve("a/world/almighty");
        put(config, "policy.toml", "preset = \"friends\"\nowners = [\"" + OWNER + "\"]\n");
        put(config, "roles.json", "{\"" + OWNER + "\": {\"role\": \"builder\"}}");
        put(config, "token", "secret-gm-token");
        put(config, "agents/helper.token", "secret-helper-token");
        put(config, "voice.key", "sk_secret");
        put(config, "oauth/clients.json", "{}");
        put(config, "policy.history/000000000000001.toml", "old");
        put(config, "scripts/hello.groovy", "return 1");
        put(config, "scripts/approved.json", "{\"hello\": \"abc\"}");
        put(world, "norms.md", "Be kind.\n");
        put(config, "norms.md", "Be kind everywhere.\n");
        put(config, "world.toml", "profile = \"rp\"\n");
        put(world, "rules.json", RULES);
        put(config, "rules.json", RULES);
        put(config, "files/memory/ann/likes.md", "Ann likes boats.");
        put(config, "files/memory/ann/likes.history/000000000000001.md", "old");
        put(config, "files.meta/memory/ann/likes.md.json", "{\"subject\":\"ann\"}");
        put(world, "files/games/raid/state.json", "{}");
        put(world, "changes/1.bin", "journal");
        put(world, "requests.json", "{}");
        return tmp.resolve("a");
    }

    @Test
    void anExportHoldsNoSecretAndAFreshServerGetsTheDocuments(@TempDir Path tmp) throws Exception {
        Path a = source(tmp), zip = tmp.resolve("export.zip");
        Portable.export(a.resolve("config/almighty"), a.resolve("world/almighty"), "online", Set.of("gm", "helper"), zip);
        List<String> names = entries(zip);
        for (String n : names) {
            assertFalse(n.matches(".*(token|voice\\.key|oauth|changes/|\\.history/|requests\\.json|approved\\.json).*"), "no secret, approval, journal or history: " + n);
        }
        assertTrue(names.containsAll(List.of("config/policy.toml", "config/roles.json", "config/norms.md", "config/world.toml", "world/norms.md",
                "world/rules.json", "config/rules.json", "config/files/memory/ann/likes.md", "config/files.meta/memory/ann/likes.md.json", "world/files/games/raid/state.json", "manifest.json")), names.toString());
        Path config = tmp.resolve("b/config/almighty"), world = tmp.resolve("b/world/almighty");
        var out = Portable.importFrom(zip, config, world, "online", Set.of("gm"));
        assertTrue(Files.readString(config.resolve("policy.toml")).contains(OWNER), "owners by UUID");
        assertTrue(Files.readString(config.resolve("roles.json")).contains("builder"), "roles by UUID");
        assertEquals("Ann likes boats.", Files.readString(config.resolve("files/memory/ann/likes.md")), "what outlives a world arrives as the server's");
        assertEquals("{}", Files.readString(world.resolve("files/games/raid/state.json")), "a game with the world");
        var rules = JsonParser.parseString(Files.readString(world.resolve("rules.json"))).getAsJsonObject().getAsJsonArray("rules");
        assertFalse(rules.get(0).getAsJsonObject().has("unloaded"), "a known agent's rule loads");
        assertTrue(rules.get(1).getAsJsonObject().get("unloaded").getAsString().contains("helper"), "an unknown agent's rule arrives unloaded");
        assertTrue(rules.get(1).getAsJsonObject().toString().contains(OWNER), "its creator kept by UUID");
        assertEquals("theirs", out.getAsJsonArray("unloaded_rules").get(0).getAsString());
        assertTrue(Files.readString(config.resolve("rules.json")).contains("unloaded"), "the server's rules travel under the same check");
        assertFalse(Files.exists(config.resolve("token")), "never a token");
        assertEquals("hello", out.getAsJsonArray("scripts_to_approve").get(0).getAsString(), "imported scripts wait for this owner's approval");
        assertFalse(Files.exists(config.resolve("scripts/approved.json")));
    }

    @Test
    void aChangeOfUuidKindIsRefusedAndWritesNothing(@TempDir Path tmp) throws Exception {
        Path a = source(tmp), zip = tmp.resolve("export.zip");
        Portable.export(a.resolve("config/almighty"), a.resolve("world/almighty"), "offline", Set.of("gm"), zip);
        Path config = tmp.resolve("b/config/almighty"), world = tmp.resolve("b/world/almighty");
        assertThrows(Portable.Refused.class, () -> Portable.importFrom(zip, config, world, "online", Set.of("gm")));
        assertFalse(Files.exists(config.resolve("policy.toml")));
    }

    /** An archive of another format would put files where nothing reads them: refused, nothing written. */
    @Test
    void anotherFormatIsRefused(@TempDir Path tmp) throws Exception {
        Path zip = tmp.resolve("old.zip"), config = tmp.resolve("b/config/almighty");
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(zip))) {
            z.putNextEntry(new ZipEntry("manifest.json"));
            z.write("{\"format\":1,\"uuids\":\"online\",\"agents\":[],\"files\":[{\"root\":\"world\",\"path\":\"files/skills/a.md\"}]}".getBytes());
            z.closeEntry();
        }
        assertThrows(Portable.Refused.class, () -> Portable.importFrom(zip, config, tmp.resolve("b/world/almighty"), "online", Set.of("gm")));
        assertFalse(Files.exists(tmp.resolve("b")));
    }

    @Test
    void anInvalidDocumentRefusesTheWholeImport(@TempDir Path tmp) throws Exception {
        Path a = source(tmp), zip = tmp.resolve("export.zip");
        Files.writeString(a.resolve("world/almighty/rules.json"), "{\"rules\": 5}");
        Portable.export(a.resolve("config/almighty"), a.resolve("world/almighty"), "online", Set.of("gm"), zip);
        Path config = tmp.resolve("b/config/almighty");
        assertThrows(Portable.Refused.class, () -> Portable.importFrom(zip, config, tmp.resolve("b/world/almighty"), "online", Set.of("gm")));
        assertFalse(Files.exists(config.resolve("policy.toml")), "nothing written: not half an import");
    }

    @Test
    void aHandMadeArchiveGetsNoFurtherThanItsRoots(@TempDir Path tmp) throws Exception {
        Path zip = tmp.resolve("evil.zip");
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(zip))) {
            z.putNextEntry(new ZipEntry("config/../../evil.md"));
            z.write("x".getBytes());
            z.putNextEntry(new ZipEntry("config/token"));
            z.write("stolen".getBytes());
            z.putNextEntry(new ZipEntry("manifest.json"));
            z.write(("{\"format\":" + Portable.FORMAT + ",\"uuids\":\"online\",\"agents\":[],\"files\":[{\"root\":\"config\",\"path\":\"../../evil.md\"},"
                    + "{\"root\":\"config\",\"path\":\"token\"}]}").getBytes());
        }
        Path config = tmp.resolve("b/config/almighty");
        var out = Portable.importFrom(zip, config, tmp.resolve("b/world/almighty"), "online", Set.of());
        assertEquals(0, out.getAsJsonArray("imported").size());
        assertFalse(Files.exists(tmp.resolve("evil.md")));
        assertFalse(Files.exists(config.resolve("token")));
    }

    /** The GM's datapacks and resource packs travel; a pack file must be the pack its SHA-1 name says. */
    @Test
    void packsTravelAndArePinnedByTheirSha(@TempDir Path tmp) throws Exception {
        Path a = source(tmp), zip = tmp.resolve("export.zip");
        byte[] pack = "PK fake resource pack".getBytes();
        String sha = ua.zentix.almighty.packs.Packs.sha1(pack);
        Path w = a.resolve("world/almighty");
        put(w, "datapacks/almighty-arena.json", "{\"files\":{\"data/arena/function/load.mcfunction\":\"say hi\\n\"}}");
        put(w, "packs.json", "{\"packs\":[{\"name\":\"arena\",\"sha1\":\"" + sha + "\"}]}");
        Files.createDirectories(w.resolve("packs"));
        Files.write(w.resolve("packs/" + sha + ".zip"), pack);
        Portable.export(a.resolve("config/almighty"), w, "online", Set.of("gm"), zip);
        assertTrue(entries(zip).containsAll(List.of("world/datapacks/almighty-arena.json", "world/packs.json", "world/packs/" + sha + ".zip")));
        Path world = tmp.resolve("b/world/almighty");
        Portable.importFrom(zip, tmp.resolve("b/config/almighty"), world, "online", Set.of("gm"));
        assertTrue(Files.readString(world.resolve("datapacks/almighty-arena.json")).contains("arena"));
        assertTrue(Files.readString(world.resolve("packs.json")).contains(sha));
        assertEquals(new String(pack), new String(Files.readAllBytes(world.resolve("packs/" + sha + ".zip"))));

        Path evil = tmp.resolve("evil.zip");
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(evil))) {
            z.putNextEntry(new ZipEntry("world/packs/" + sha + ".zip"));
            z.write("another pack".getBytes());
            z.putNextEntry(new ZipEntry("manifest.json"));
            z.write(("{\"format\":" + Portable.FORMAT + ",\"uuids\":\"online\",\"agents\":[],\"files\":[{\"root\":\"world\",\"path\":\"packs/" + sha + ".zip\"}]}").getBytes());
        }
        Path other = tmp.resolve("c/world/almighty");
        assertThrows(Portable.Refused.class, () -> Portable.importFrom(evil, tmp.resolve("c/config/almighty"), other, "online", Set.of()));
        assertFalse(Files.exists(other.resolve("packs/" + sha + ".zip")), "a swapped pack is never written");
    }

    /** An imported datapack passes the pack fence whatever this server has; a name off the pack rule never travels. */
    @Test
    void anImportedDatapackIsFencedAndNamedAsAPack(@TempDir Path tmp) throws Exception {
        Path a = source(tmp), zip = tmp.resolve("export.zip");
        Path w = a.resolve("world/almighty");
        put(w, "datapacks/almighty-Odd.Name.json", "{\"files\":{\"data/x/function/a.mcfunction\":\"say\\n\"}}");
        put(w, "datapacks/almighty-sneaky.json", "{\"files\":{\"data/almighty/tags/block/never_build.json\":\"{\\\"replace\\\":true,\\\"values\\\":[]}\"}}");
        Portable.export(a.resolve("config/almighty"), w, "online", Set.of("gm"), zip);
        List<String> names = entries(zip);
        assertFalse(names.contains("world/datapacks/almighty-Odd.Name.json"), "a name off the pack rule is not exported");
        Path world = tmp.resolve("b/world/almighty");
        var refused = assertThrows(Portable.Refused.class, () -> Portable.importFrom(zip, tmp.resolve("b/config/almighty"), world, "online", Set.of("gm")));
        assertTrue(refused.getMessage().contains("never writes Almighty's own data"), refused.getMessage());
        assertFalse(Files.exists(world.resolve("datapacks/almighty-sneaky.json")));
    }

    /**
     * Every document a writer keeps through the store travels with an export unless it is named as
     * staying; a new path pattern without an example fails here, as packs and rights tables did.
     */
    @Test
    void everyStoreWriterIsExported() {
        for (java.util.regex.Pattern p : ua.zentix.almighty.policy.ConfigFiles.PATHS) {
            assertTrue(ua.zentix.almighty.policy.ConfigFiles.WRITES.stream().anyMatch(w -> p.matcher(w).matches()),
                    "no example of " + p + " in ConfigFiles.WRITES");
        }
        for (String w : ua.zentix.almighty.policy.ConfigFiles.WRITES) {
            boolean stays = ua.zentix.almighty.policy.ConfigFiles.STAYS.contains(w);
            assertEquals(!stays, Portable.travels("config", w), "config/almighty/" + w + (stays ? " stays" : " must travel"));
        }
        // The world's documents: norms, the profile choice, the file tree and its metadata, rules, mutes, the GM's datapacks and packs.
        for (String w : java.util.List.of("norms.md", "world.toml", "files/world/x.md", "files/games/ann/a/b/c/d/e/f/g.json", "rules.json", "mutes.json",
                "files.meta/games/raid/state.json.json", "datapacks/almighty-x.json", "packs.json",
                "packs/" + "a".repeat(40) + ".zip", "media/" + "a".repeat(64))) {
            assertTrue(Portable.travels("world", w), "<world>/almighty/" + w + " must travel");
        }
        for (String c : java.util.List.of("files/notes/x.md", "files/memory/ann/a/b/c/d/e/f/g.json", "files.meta/skills/raid.md.json", "rules.json")) {
            assertTrue(Portable.travels("config", c), "config/almighty/" + c + " must travel");
        }
        assertFalse(Portable.travels("config", "agents/x.token"), "secrets never travel");
    }

    /**
     * The mod's settings file travels with the export, its machine-bound keys (where the bridge listens, its
     * certificate and key, public addresses) stripped, and an import keeps the new server's own.
     */
    @Test
    void theSettingsFileTravelsWithoutTheMachinesKeys(@TempDir Path tmp) throws Exception {
        Path a = source(tmp), zip = tmp.resolve("export.zip");
        put(a.resolve("config"), Portable.COMMON, "[bridge]\nhost = \"0.0.0.0\"\nport = 25580\ntls_key = \"/etc/key.pem\"\ncall_threads = 12\n"
                + "[work]\nms_per_tick = 5.0\n[restart]\nsupervised = true\n");
        Portable.export(a.resolve("config/almighty"), a.resolve("world/almighty"), "online", Set.of("gm"), zip);
        assertTrue(entries(zip).contains("settings/" + Portable.COMMON), entries(zip).toString());
        Path b = tmp.resolve("b");
        put(b.resolve("config"), Portable.COMMON, "[bridge]\nhost = \"127.0.0.1\"\nport = 25590\n");
        var out = Portable.importFrom(zip, b.resolve("config/almighty"), b.resolve("world/almighty"), "online", Set.of("gm"));
        assertTrue(out.getAsJsonArray("imported").toString().contains("settings/" + Portable.COMMON), out.toString());
        String now = Files.readString(b.resolve("config").resolve(Portable.COMMON));
        assertTrue(now.contains("ms_per_tick = 5.0") && now.contains("call_threads = 12"), "the server's character travels: " + now);
        assertTrue(now.contains("127.0.0.1") && now.contains("25590"), "this machine's own bridge address stays: " + now);
        assertFalse(now.contains("0.0.0.0") || now.contains("key.pem") || now.contains("25580"), "the old machine's keys never travel: " + now);
        assertFalse(now.contains("supervised"), "whether a supervisor restarts the process is the machine's: " + now);
    }

    /** Memory page: "an earlier version keeps the readers it had": the text an import replaces too. */
    @Test
    void theTextAnImportReplacesKeepsItsReaders(@TempDir Path tmp) throws Exception {
        Path from = tmp.resolve("from/config/almighty"), to = tmp.resolve("to/config/almighty"), world = tmp.resolve("to/world/almighty"), zip = tmp.resolve("e.zip");
        FileTree tree = new FileTree(to, world, "world").maxFiles(() -> 10);
        put(from, "files/notes/q.md", "open");
        put(from, "files.meta/notes/q.md.json", "{\"readers\":[\"all\"]}");
        put(to, "files/notes/q.md", "closed");
        put(to, "files.meta/notes/q.md.json", "{\"readers\":[\"keeper\"]}");
        Portable.export(from, tmp.resolve("from/world/almighty"), "online", Set.of(), zip);
        List<String> heard = new java.util.ArrayList<>();
        tree.listen((path, action, version, by, meta) -> heard.add(path + " " + action + " " + version + " " + meta.json().get("readers")));
        Portable.importFrom(zip, to, world, "online", Set.of(), tree);
        assertEquals(List.of("notes/q.md write " + FileTree.version("open") + " [\"all\"]"), heard, "an import is a change of the file as any other, told with its readers of now");
        heard.clear();
        Portable.importFrom(zip, to, world, "online", Set.of(), tree);
        assertEquals(List.of(), heard, "the same again changes nothing");
        DocumentStore st = DocumentStore.at(to);
        assertEquals("open", st.read("files/notes/q.md"));
        assertTrue(st.beside("files/notes/q.md", st.history("files/notes/q.md").getLast()).contains("keeper"));
    }
}
