package ua.zentix.almighty.documents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Moving Almighty to another server: one zip of the owner's documents
 * ({@code config/almighty}, the server's part of the file tree included) and the world's ({@code <world>/almighty}: house
 * norms, profile, rules, its part of the file tree), never
 * a secret (agent tokens, the voice key, sign-in state) nor the journal (block records mean nothing elsewhere) nor
 * documents' histories. The manifest names the agents (so rules keep their creators) and the kind of UUIDs the server
 * uses ({@code online} or {@code offline}: an offline UUID comes from the name, an online one from Mojang, so moving
 * between them would change every owner, role and creator; such an import is refused). On import every file is written
 * through the target's {@link DocumentStore} (the text it replaces keeps its history), and a rule whose creator agent
 * the target does not know arrives {@code unloaded} with the reason, never running under the gate's default ceiling.
 *
 * <p>Why our own: no library knows which of Almighty's files are secrets or how rules bind to agents; a zip is the
 * JDK's own ({@code java.util.zip}).
 */
public final class Portable {
    /** 2: the server's part of the file tree lies under {@code config/}. */
    public static final int FORMAT = 2;
    static final String MANIFEST = "manifest.json";

    /** Files that travel as bytes, not through a document store: resource packs, named by their SHA-1, and {@link Media}, by SHA-256. */
    static final Pattern BINARY = Pattern.compile("packs/[0-9a-f]{40}\\.zip|media/[0-9a-f]{64}");
    /** A GM datapack's document; its name as {@code DataPacks.NAME}. */
    static final Pattern DATAPACK = Pattern.compile("datapacks/almighty-[a-z0-9_-]{1,40}\\.json");
    /** What goes: paths under each root, as regular expressions over the path with {@code /}. */
    static final Map<String, List<Pattern>> INCLUDE = Map.of(
            "config", List.of(Pattern.compile("policy\\.toml"), Pattern.compile("roles\\.json"), Pattern.compile("kind-grants\\.json"),
                    // Scripts travel, their approvals never: the owner of the new server approves the code they run there.
                    Pattern.compile("scripts/[^/]+\\.groovy"),
                    Pattern.compile("profiles/[^/]+\\.toml"), Pattern.compile("effects/[^/]+\\.json"), Pattern.compile("roles/[^/]+\\.md"),
                    // The server's own norms, profile choice and rules; a world's own travel with the world.
                    Pattern.compile("world\\.toml"), Pattern.compile("norms\\.md"), Pattern.compile("rules\\.json"),
                    // The owner's method defaults travel with the rest of the rights.
                    Pattern.compile("rights/[^/]+\\.json"),
                    // The server's part of the file tree, each file's readers and writers with it.
                    Pattern.compile(FileTree.DIR + "/.+"), Pattern.compile(Pattern.quote(FileTree.META) + "/.+\\.json")),
            "world", List.of(Pattern.compile("world\\.toml"), Pattern.compile("norms\\.md"), Pattern.compile("rules\\.json"),
                    // This world's part of it.
                    Pattern.compile(FileTree.DIR + "/.+"), Pattern.compile(Pattern.quote(FileTree.META) + "/.+\\.json"), Pattern.compile("mutes\\.json"),
                    // The GM's datapacks (documents; written out and left disabled on the new server until its owner
                    // enables them) and resource packs (the state and its content-addressed files).
                    DATAPACK, Pattern.compile("packs\\.json"), BINARY,
                    // Programs on clients; they run after the restart an import asks for.
                    Pattern.compile("client/[a-z0-9_-]{1,40}\\.json")),
            // The mod's own settings file beside the other mods' (config/), its machine-bound keys stripped.
            "settings", List.of(Pattern.compile("almighty-common\\.toml")));
    /** The mod's settings file under {@code config/}. */
    public static final String COMMON = "almighty-common.toml";
    /**
     * Keys of {@link #COMMON} that belong to the machine or to the target owner's own switches, not the server's
     * character: where the bridge listens, its certificate and key files, the public addresses, whether a
     * supervisor restarts the process (else the restart lever would promise a return that never comes), and the switches
     * an owner turns off on purpose (the bridge, scripts, pack hosting). Never exported; an import keeps the target's own.
     */
    static final List<List<String>> MACHINE_KEYS = List.of(List.of("bridge", "host"), List.of("bridge", "port"),
            List.of("bridge", "public_url"), List.of("bridge", "tls_cert"), List.of("bridge", "tls_key"),
            List.of("bridge", "allow_plain_http_off_loopback"), List.of("bridge", "allowed_origins"), List.of("packs", "public_url"),
            List.of("restart", "supervised"), List.of("restart", "exit_code"), List.of("bridge", "enabled"), List.of("scripts", "enabled"),
            List.of("packs", "host"));

    /** {@code toml} without {@link #MACHINE_KEYS}, read and written by NightConfig (the format's own parser). */
    static String stripped(String toml) {
        var c = new com.electronwill.nightconfig.toml.TomlParser().parse(toml);
        for (List<String> k : MACHINE_KEYS) c.remove(k);
        return new com.electronwill.nightconfig.toml.TomlWriter().writeToString(c);
    }

    /** {@code imported} with the target's own {@link #MACHINE_KEYS} ({@code target}: its file now, or null). */
    public static String merged(String imported, String target) {
        var c = new com.electronwill.nightconfig.toml.TomlParser().parse(imported);
        for (List<String> k : MACHINE_KEYS) c.remove(k);
        if (target != null) {
            var t = new com.electronwill.nightconfig.toml.TomlParser().parse(target);
            for (List<String> k : MACHINE_KEYS) if (t.contains(k)) c.set(k, t.get(k));
        }
        return new com.electronwill.nightconfig.toml.TomlWriter().writeToString(c);
    }

    /** The hash a {@link #BINARY} file is named by. */
    private static String sum(String rel, byte[] bytes) {
        return rel.startsWith("packs/") ? ua.zentix.almighty.packs.Packs.sha1(bytes) : com.google.common.hash.Hashing.sha256().hashBytes(bytes).toString();
    }

    /** Never, whatever the patterns say: secrets, sign-in state, the journal, histories. */
    static final Pattern NEVER = Pattern.compile("(^|/)(token|voice\\.key|agents|oauth|changes)(/|$)|\\.token$|\\.key$|\\.history/|(^|/)undone/");

    private Portable() {}

    /** Whether {@code rel} under {@code root} ({@code config} or {@code world}) goes into an export. */
    public static boolean travels(String root, String rel) {
        return !NEVER.matcher(rel).find() && INCLUDE.get(root).stream().anyMatch(x -> x.matcher(rel).matches());
    }

    /** A refused import: nothing was written. */
    public static final class Refused extends Exception {
        Refused(String why) {
            super(why, null, false, false);
        }
    }

    /** Writes the archive to {@code zip}; returns the manifest. */
    public static JsonObject export(Path config, Path world, String uuids, Set<String> agents, Path zip) throws IOException {
        Map<String, Path> roots = new LinkedHashMap<>();
        roots.put("config", config);
        roots.put("world", world);
        if (config != null && config.getParent() != null) roots.put("settings", config.getParent());
        JsonArray files = new JsonArray();
        Files.createDirectories(zip.toAbsolutePath().getParent());
        try (OutputStream out = Files.newOutputStream(zip); ZipOutputStream z = new ZipOutputStream(out)) {
            for (var root : roots.entrySet()) {
                for (String rel : list(root.getKey(), root.getValue())) {
                    byte[] bytes = Files.readAllBytes(root.getValue().resolve(rel));
                    if (root.getKey().equals("settings")) {
                        try {
                            bytes = stripped(new String(bytes, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
                        } catch (RuntimeException e) {
                            continue;   // an unreadable settings file stays behind; the rest travels
                        }
                    }
                    z.putNextEntry(new ZipEntry(root.getKey() + "/" + rel));
                    z.write(bytes);
                    z.closeEntry();
                    JsonObject f = new JsonObject();
                    f.addProperty("root", root.getKey());
                    f.addProperty("path", rel);
                    f.addProperty("sha", BINARY.matcher(rel).matches() ? sum(rel, bytes) : DocumentStore.sha(new String(bytes, StandardCharsets.UTF_8)));
                    files.add(f);
                }
            }
            JsonObject manifest = new JsonObject();
            manifest.addProperty("format", FORMAT);
            manifest.addProperty("uuids", uuids);
            JsonArray names = new JsonArray();
            agents.stream().sorted().forEach(names::add);
            manifest.add("agents", names);
            manifest.add("files", files);
            z.putNextEntry(new ZipEntry(MANIFEST));
            z.write(manifest.toString().getBytes(StandardCharsets.UTF_8));
            z.closeEntry();
            return manifest;
        }
    }

    /** The files of one root that go, relative, with {@code /}. */
    static List<String> list(String root, Path dir) throws IOException {
        List<String> out = new ArrayList<>();
        if (dir == null || !Files.isDirectory(dir)) return out;
        // The settings root is config/ itself: only its one file, never a walk through every mod's configs.
        if (root.equals("settings")) {
            if (Files.isRegularFile(dir.resolve(COMMON))) out.add(COMMON);
            return out;
        }
        try (Stream<Path> walk = Files.walk(dir, 10)) {
            for (Path p : walk.filter(Files::isRegularFile).sorted().toList()) {
                String rel = dir.relativize(p).toString().replace('\\', '/');
                if (NEVER.matcher(rel).find()) continue;
                if (INCLUDE.get(root).stream().anyMatch(x -> x.matcher(rel).matches())) out.add(rel);
            }
        }
        return out;
    }

    /**
     * Applies the archive: refused ({@link Refused}) when its UUID kind differs from {@code uuids} or its format is
     * another (its files would land where nothing reads them); each file is written through the root's store; rules of an agent not in {@code agents} arrive unloaded.
     * Returns what was imported and what was held back.
     */
    public static JsonObject importFrom(Path zip, Path config, Path world, String uuids, Set<String> agents) throws IOException, Refused {
        return importFrom(zip, config, world, uuids, agents, null);
    }

    /** As above on a running server: {@code tree} reads each of its files whole, never a text with the readers of the one it replaces. */
    public static JsonObject importFrom(Path zip, Path config, Path world, String uuids, Set<String> agents, FileTree tree) throws IOException, Refused {
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(zip.toFile())) {
            return importFrom(z, config, world, uuids, agents, tree);
        } catch (java.util.zip.ZipException e) {
            throw new Refused("not an Almighty export (" + e.getMessage() + ")");
        }
    }

    private static byte[] entry(java.util.zip.ZipFile zip, String name) throws IOException {
        ZipEntry e = zip.getEntry(name);
        if (e == null) return null;
        try (InputStream in = zip.getInputStream(e)) {
            return in.readAllBytes();
        }
    }

    /** Packs and media are read one at a time, to be checked and again to be written: together they are hundreds of megabytes. */
    private static JsonObject importFrom(java.util.zip.ZipFile zip, Path config, Path world, String uuids, Set<String> agents, FileTree tree) throws IOException, Refused {
        byte[] m = entry(zip, MANIFEST);
        if (m == null) throw new Refused("not an Almighty export (no " + MANIFEST + ")");
        JsonObject manifest = JsonParser.parseString(new String(m, StandardCharsets.UTF_8)).getAsJsonObject();
        if (manifest.get("format").getAsInt() != FORMAT) {
            throw new Refused("made by another version of Almighty (format " + manifest.get("format") + ", this one reads " + FORMAT
                    + "): update both servers to one version and export again");
        }
        String from = manifest.get("uuids").getAsString();
        if (!from.equals(uuids)) {
            throw new Refused("the export comes from a server with " + from + " UUIDs and this one uses " + uuids
                    + ": every owner, role and rule creator would point at someone else; not imported");
        }
        Map<String, Path> roots = new java.util.HashMap<>(Map.of("config", config, "world", world));
        if (config.getParent() != null) roots.put("settings", config.getParent());
        JsonArray imported = new JsonArray(), unloaded = new JsonArray(), scripts = new JsonArray();
        // Everything is read and checked first; nothing is written unless every file passes (no half-applied import).
        List<String[]> todo = new ArrayList<>();
        Map<String, Path> binaries = new LinkedHashMap<>();
        for (JsonElement el : manifest.getAsJsonArray("files")) {
            JsonObject f = el.getAsJsonObject();
            String root = f.get("root").getAsString(), rel = f.get("path").getAsString();
            // Only what an export may hold, never outside its root: a hand-made archive gets no further.
            if (!roots.containsKey(root) || NEVER.matcher(rel).find() || rel.contains("..") || rel.startsWith("/")
                    || INCLUDE.get(root).stream().noneMatch(x -> x.matcher(rel).matches())) {
                continue;
            }
            byte[] bytes = entry(zip, root + "/" + rel);
            if (bytes == null) continue;
            if (BINARY.matcher(rel).matches()) {
                // Content-addressed: the bytes must be what the name says, or a hand-made archive could swap one in.
                if (!rel.contains(sum(rel, bytes))) throw new Refused(root + "/" + rel + " in the export does not match its SHA-1 or SHA-256; nothing was imported");
                binaries.put(root + "/" + rel, roots.get(root).resolve(rel));
                continue;
            }
            String text = new String(bytes, StandardCharsets.UTF_8);
            if (rel.equals("rules.json")) {
                try {
                    text = unknownAgents(text, agents, unloaded);
                } catch (RuntimeException e) {
                    throw new Refused(root + "/rules.json in the export cannot be read: " + e.getMessage());
                }
            }
            if (root.equals("settings")) {
                Path target = roots.get(root).resolve(rel);
                String own = Files.isRegularFile(target) ? Files.readString(target, StandardCharsets.UTF_8) : null;
                try {
                    new com.electronwill.nightconfig.toml.TomlParser().parse(text);
                } catch (RuntimeException e) {
                    throw new Refused("settings/" + rel + " in the export cannot be read: " + e.getMessage() + "; nothing was imported");
                }
                try {
                    text = merged(text, own);
                } catch (RuntimeException e) {
                    throw new Refused("this server's own config/" + rel + " cannot be read (" + e.getMessage() + "): fix it first; nothing was imported");
                }
            }
            // A datapack's fence is checked here: its store kind is declared only for packs this server already has.
            String why = root.equals("world") && DATAPACK.matcher(rel).matches() ? ua.zentix.almighty.packs.DataPacks.fenced(text)
                    : DocumentStore.at(roots.get(root)).validate(rel, text);
            if (why != null) throw new Refused(root + "/" + rel + " in the export is not valid here: " + why + "; nothing was imported");
            todo.add(new String[] {root, rel, text});
            if (root.equals("config") && rel.startsWith("scripts/")) scripts.add(rel.substring("scripts/".length(), rel.length() - ".groovy".length()));
        }
        // Pack files first: packs.json's reloader pushes what it names. Written only after every document passed; a
        // later write failure may leave a pack file behind, which is content-addressed and inert.
        for (var b : binaries.entrySet()) {
            if (!Files.exists(b.getValue())) ua.zentix.almighty.platform.AtomicFiles.write(b.getValue(), entry(zip, b.getKey()));
            imported.add(b.getKey());
        }
        Map<String, String[]> files = new LinkedHashMap<>();   // a file of the tree: its root, path, text, metadata
        for (String[] t : todo) {
            String file = FileTree.fileOf(t[1]);
            if (file == null) {
                put(() -> DocumentStore.at(roots.get(t[0])).write(t[1], t[2]), t[0] + "/" + t[1]);
                imported.add(t[0] + "/" + t[1]);
                continue;
            }
            files.computeIfAbsent(t[0] + "/" + file, k -> new String[] {t[0], file, null, null})[t[1].startsWith(FileTree.META + "/") ? 3 : 2] = t[2];
        }
        for (String[] t : files.values()) {
            // The metadata of a file removed there says nothing of the text that may be here.
            if (t[2] == null) continue;
            String label = t[0] + "/" + FileTree.doc(t[1]);
            Write land = () -> FileTree.land(DocumentStore.at(roots.get(t[0])), t[1], t[2], null, t[3], null);
            if (tree == null) put(land, label);
            else if (tree.whole(() -> put(land, label)).changed()) tree.landed(t[1], "write", FileAccess.Who.SERVER);
            imported.add(label);
            if (t[3] != null) imported.add(t[0] + "/" + FileTree.metaDoc(t[1]));
        }
        JsonObject out = new JsonObject();
        out.add("imported", imported);
        out.add("unloaded_rules", unloaded);
        out.add("scripts_to_approve", scripts);
        out.add("agents_in_export", manifest.get("agents"));
        return out;
    }

    private interface Write {
        DocumentStore.Result run() throws IOException, DocumentStore.Invalid, DocumentStore.Conflict;
    }

    private static DocumentStore.Result put(Write write, String label) throws IOException {
        try {
            return write.run();
        } catch (DocumentStore.Invalid | DocumentStore.Conflict e) {
            throw new IOException(label + ": " + e.getMessage());
        }
    }

    /** rules.json with every rule of an agent this server does not know marked unloaded (it stays, removable by name). */
    static String unknownAgents(String rulesJson, Set<String> agents, JsonArray unloaded) {
        JsonObject root = JsonParser.parseString(rulesJson).getAsJsonObject();
        JsonArray list = root.has("rules") ? root.getAsJsonArray("rules") : new JsonArray();
        for (JsonElement e : list) {
            if (!e.isJsonObject()) continue;
            JsonObject spec = e.getAsJsonObject();
            String agent = ua.zentix.almighty.platform.JsonFields.string(ua.zentix.almighty.platform.JsonFields.object(spec, "creator"), "agent");
            if (agent != null && !agents.contains(agent)) {
                spec.addProperty("unloaded", "its creator, agent " + agent + ", has no token on this server (imported)");
                unloaded.add(spec.has("name") ? spec.get("name").getAsString() : "#" + unloaded.size());
            }
        }
        return new com.google.gson.GsonBuilder().serializeNulls().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }
}
