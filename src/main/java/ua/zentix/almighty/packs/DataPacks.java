package ua.zentix.almighty.packs;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.act.Reloads;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.documents.DocumentStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * The game master's datapacks (E6.3, layer 1; ADR-8: the owner's by default, since vanilla runs a pack's functions at
 * level 2 every tick). A pack is one document of the world's store, {@code <world>/almighty/datapacks/almighty-<name>.json}
 * ({@code {"description": …, "files": {"data/<ns>/…": text}}}), so it has history and the change of the call that wrote
 * it points at it (E4.3): {@code undo {change}} puts the earlier pack back, or none. Its reloader writes the pack out to
 * {@code <world>/datapacks/almighty-<name>/} (with a {@code pack.mcmeta} of the running version) and, while the pack is
 * enabled, reloads the server's data off the tick ({@link Reloads}); a removed pack is disabled first. Enabling one is the
 * reload lever's {@code datapack enable "file/almighty-<name>"}.
 *
 * <p>Why the document is not the pack folder itself: a document's history lives beside it, and vanilla would load the
 * history's old functions from inside a pack. The fence ({@link #fenced}): a GM pack never writes Almighty's own data
 * ({@code data/almighty/…}: the classifier tags {@code never_build}, {@code never_give}, {@code never_summon},
 * {@code explosive}, the base and notes; {@code data/<any>/almighty/…}: effect tables, rights, profiles, notes), nor
 * anything outside {@code data/}. Spike Q2 measured one such pack emptying {@code never_build} and replacing the effect
 * table. What its functions do on the tick records into one change per pack and minute ({@code ServerFunctionManagerMixin},
 * {@link #recording}).
 */
public final class DataPacks {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");
    /** The document folder in the world's store, and the prefix of a pack's folder in {@code <world>/datapacks}. */
    public static final String DIR = "datapacks/", PREFIX = "almighty-";
    public static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,40}");
    /** A file in a pack: data only, lowercase as vanilla's resource paths. */
    private static final Pattern FILE = Pattern.compile("data/[a-z0-9_.-]{1,64}/[a-z0-9_./-]{1,200}");
    static final int MAX_FILES = 512;
    static final long MAX_BYTES = 1L << 20;

    private final MinecraftServer server;
    private final Path worldAlmighty, datapacks;
    private final Reloads reloads;
    private final DocumentStore store;

    /** Function ids of GM packs → the pack's name (read by the function hook on the server thread). */
    private static volatile Map<String, String> functions = Map.of();
    /** The change a pack's functions record into, by pack name (set by the server; null: none). */
    private static volatile Function<String, Journal.Change> changes;

    /**
     * The server whose dispatcher reads a pack's function lines for the deny list (G125, on the parse): the fence is a
     * static validator (the store, an import), and parsing only reads the dispatcher and registries.
     */
    private static volatile MinecraftServer parsing;

    public DataPacks(MinecraftServer server, Path worldAlmighty, Path datapacks, Reloads reloads, Function<String, Journal.Change> changeFor) {
        this.server = server;
        parsing = server;
        this.worldAlmighty = worldAlmighty;
        this.datapacks = datapacks;
        this.reloads = reloads;
        this.store = DocumentStore.at(worldAlmighty);
        changes = changeFor;
        // Packs written in an earlier run: their documents get their fence and reloader again, so an undo restores
        // the folder too. A document without its folder (an import, G6) is written out now, disabled until the owner
        // enables it; one the fence refuses (a hand edit) is left unwritten and named in the log.
        try {
            for (String name : names()) {
                declared(name);
                Path folder = datapacks.resolve(PREFIX + name);
                if (Files.exists(folder)) continue;
                String text = Files.readString(worldAlmighty.resolve(doc(name)), StandardCharsets.UTF_8);
                String why = fenced(text);
                if (why != null) LOG.warn("Almighty: GM datapack {} not written out: {}", name, why);
                else if (!text.isBlank()) {
                    write(folder, JsonParser.parseString(text).getAsJsonObject());
                    keepDisabled(name);
                }
            }
        } catch (IOException | RuntimeException e) {
            LOG.warn("Almighty: GM datapacks unreadable: {}", e.toString());
        }
        refreshFunctions();
    }

    /** The document path of pack {@code name} ({@code datapacks/almighty-<name>.json}); refused names are 400 to the caller. */
    public static String doc(String name) {
        if (!NAME.matcher(name).matches()) throw new IllegalArgumentException("a pack name is 1 to 40 of a-z, 0-9, - and _");
        return DIR + PREFIX + name + ".json";
    }

    /** The pack's id as vanilla's pack list names it. */
    public static String packId(String name) {
        return "file/" + PREFIX + name;
    }

    /** Declares the document of pack {@code name} with its fence and reloader (before any read or write of it). */
    public DocumentStore declared(String name) {
        String path = doc(name);
        if (!store.has(path)) store.register(path, DataPacks::fenced, () -> applied(name), true);
        return store;
    }

    /**
     * Null when {@code text} is a pack the fence lets through, else why not: {@code {"files": {"data/<ns>/…": text}}},
     * at most {@value #MAX_FILES} files and 1 MB, never Almighty's own data.
     */
    public static String fenced(String text) {
        // Empty: the pack goes (an undo of its first write, or the owner's write of nothing).
        if (text == null || text.isBlank()) return null;
        JsonObject root;
        try {
            JsonElement e = JsonParser.parseString(text);
            if (!e.isJsonObject()) return "a pack is a JSON object {\"files\": {\"data/<namespace>/…\": text}}";
            root = e.getAsJsonObject();
        } catch (RuntimeException e) {
            return "not JSON: " + e.getMessage();
        }
        for (String k : root.keySet()) if (!k.equals("files") && !k.equals("description")) return "unknown key " + k + " (files, description)";
        if (root.has("description") && !(root.get("description").isJsonPrimitive())) return "description: a line of text";
        if (!(root.get("files") instanceof JsonObject files) || files.isEmpty()) return "files: an object of paths to texts";
        if (files.size() > MAX_FILES) return "at most " + MAX_FILES + " files in a pack";
        long bytes = 0;
        for (var f : files.entrySet()) {
            String path = f.getKey();
            if (!FILE.matcher(path).matches() || path.contains("..") || path.contains("//") || path.endsWith("/")) {
                return path + ": a file under data/<namespace>/ (lowercase a-z, 0-9, _ . - /)";
            }
            String[] seg = path.split("/");
            // Almighty's own data and every classifier tag (data/almighty/…), and its data in any namespace
            // (data/<ns>/almighty/…: effect tables, rights, profiles, notes): the rights would change through the pack.
            if (seg[1].equals("almighty") || seg.length > 2 && seg[2].equals("almighty")) {
                return path + ": a game master's pack never writes Almighty's own data (its tags, effect tables, rights, notes)";
            }
            // G99: only what vanilla's /reload loads live. Registries read once at start (worldgen, dimension types,
            // enchantments, damage types …) would take effect only at the next start, where a bad or narrower one
            // stops the server or cuts off world data that no undo reaches.
            if (seg.length < 4 || !LIVE.contains(seg[2]) || seg[2].equals("tags") && (seg.length < 5 || !LIVE_TAGS.contains(seg[3]))) {
                return path + ": a game master's pack holds only what reloads live (" + String.join(", ", new java.util.TreeSet<>(LIVE))
                        + "); worldgen and other start-up data are the owner's own datapack";
            }
            if (!(f.getValue().isJsonPrimitive() && f.getValue().getAsJsonPrimitive().isString())) return path + ": the file's text";
            // G125: a function's lines meet the deny list as a function call's do, for every writer, the owner too: a
            // pack's stop, forceload or crash-sized game rule would run at every start, where no undo reaches.
            MinecraftServer s = parsing;
            if (s != null && seg.length > 3 && seg[2].equals("function") && path.endsWith(".mcfunction")) {
                for (String line : ua.zentix.almighty.policy.DenyList.logicalLines(List.of(f.getValue().getAsString().split("\n", -1)))) {
                    String t = line.strip();
                    if (t.isEmpty() || t.startsWith("#")) continue;
                    String why = ua.zentix.almighty.policy.DenyList.command(s.getCommands().getDispatcher(), s.createCommandSourceStack(),
                            t.startsWith("$") ? t.substring(1) : t);
                    if (why != null) return path + ": " + why;
                }
            }
            bytes += f.getValue().getAsString().getBytes(StandardCharsets.UTF_8).length;
        }
        if (bytes > MAX_BYTES) return "a pack holds at most 1 MB of text";
        return null;
    }

    /** Folders under data/<namespace>/ that vanilla's reload replaces while the server runs (G99). */
    static final java.util.Set<String> LIVE = java.util.Set.of("function", "tags", "recipe", "loot_table", "advancement",
            "predicate", "item_modifier");
    /** Tags of the static registries only: worldgen and other start-up registries' tags load with them (G99). */
    static final java.util.Set<String> LIVE_TAGS = java.util.Set.of("function", "block", "item", "entity_type", "fluid", "game_event");

    /** The reloader: the pack's folder follows its document; an enabled pack reloads, a removed one is disabled first. */
    private String applied(String name) {
        Path folder = datapacks.resolve(PREFIX + name);
        Path docFile = worldAlmighty.resolve(doc(name));
        boolean enabled = server.getPackRepository().getSelectedIds().contains(packId(name));
        try {
            if (!Files.isRegularFile(docFile)) {
                // Never waited for here: a reloader may run on the server thread, which the reload itself needs. The
                // folder goes now; the reload finds the pack gone and drops it from the selection.
                if (enabled) reloads.request(new Reloads.Change(packId(name), false));
                deleteTree(folder);
            } else {
                write(folder, JsonParser.parseString(Files.readString(docFile, StandardCharsets.UTF_8)).getAsJsonObject());
                if (enabled) reloads.request(new Reloads.Change(null, true));
                else server.execute(() -> keepDisabled(name));
            }
            refreshFunctions();
            return null;
        } catch (IOException | RuntimeException e) {
            return "the pack's folder could not follow its document: " + e.getMessage();
        }
    }

    /**
     * G11: a GM pack written but not enabled goes on the world's disabled list (saved in {@code level.dat}). Vanilla
     * enables by itself every world pack in neither list, at start ({@code MinecraftServer.configurePackRepository}) and on
     * a plain {@code /reload} ({@code ReloadCommand.discoverNewPacks}); only {@code datapack enable} may turn it on. Server
     * thread.
     */
    private void keepDisabled(String name) {
        String id = packId(name);
        var world = server.getWorldData();
        var config = world.getDataConfiguration();
        var packs = config.dataPacks();
        if (packs.getEnabled().contains(id) || packs.getDisabled().contains(id)) return;
        java.util.List<String> disabled = new java.util.ArrayList<>(packs.getDisabled());
        disabled.add(id);
        world.setDataConfiguration(new net.minecraft.world.level.WorldDataConfiguration(
                new net.minecraft.world.level.DataPackConfig(packs.getEnabled(), disabled), config.enabledFeatures()));
    }

    private void write(Path folder, JsonObject pack) throws IOException {
        // Absolute and normalized: the world path may hold "./", and each file's path is checked against it.
        folder = folder.toAbsolutePath().normalize();
        Path tmp = folder.resolveSibling(folder.getFileName() + ".tmp");
        deleteTree(tmp);
        Files.createDirectories(tmp);
        int format = Formats.data();
        String description = pack.has("description") ? pack.get("description").getAsString() : "The game master's datapack";
        JsonObject meta = new JsonObject();
        JsonObject p = new JsonObject();
        p.addProperty("pack_format", format);
        p.addProperty("min_format", format);
        p.addProperty("max_format", format);
        p.addProperty("description", description);
        meta.add("pack", p);
        Files.writeString(tmp.resolve("pack.mcmeta"), meta.toString(), StandardCharsets.UTF_8);
        for (var f : pack.getAsJsonObject("files").entrySet()) {
            Path to = tmp.resolve(f.getKey()).normalize();
            if (!to.startsWith(tmp)) throw new IOException("a path outside the pack: " + f.getKey());
            Files.createDirectories(to.getParent());
            Files.writeString(to, f.getValue().getAsString(), StandardCharsets.UTF_8);
        }
        deleteTree(folder);
        Files.move(tmp, folder);
    }

    /** Every GM pack's function ids, from the documents (the hook reads them on the server thread). */
    private void refreshFunctions() {
        Map<String, String> out = new HashMap<>();
        Path dir = worldAlmighty.resolve(DIR);
        if (Files.isDirectory(dir)) {
            try (var s = Files.list(dir)) {
                for (Path f : s.filter(x -> x.getFileName().toString().startsWith(PREFIX) && x.getFileName().toString().endsWith(".json")).toList()) {
                    String file = f.getFileName().toString();
                    String name = file.substring(PREFIX.length(), file.length() - ".json".length());
                    try {
                        JsonObject files = JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("files");
                        for (String path : files.keySet()) {
                            String[] seg = path.split("/", 4);
                            if (seg.length == 4 && seg[2].equals("function") && path.endsWith(".mcfunction")) {
                                out.put(seg[1] + ":" + seg[3].substring(0, seg[3].length() - ".mcfunction".length()), name);
                            }
                        }
                    } catch (IOException | RuntimeException e) {
                        LOG.warn("Almighty: GM datapack {} unreadable: {}", file, e.toString());
                    }
                }
            } catch (IOException e) {
                LOG.warn("Almighty: GM datapacks unreadable: {}", e.toString());
            }
        }
        functions = Map.copyOf(out);
    }

    /** What a pack's files define, read into kinds on the server thread (E6.4; set by the server, {@link PackKinds}). */
    private volatile Function<JsonObject, JsonObject> classifier;

    public void classifier(Function<JsonObject, JsonObject> c) {
        this.classifier = c;
    }

    /**
     * What pack {@code name} defines, classified from its document (E6.4, {@link PackKinds}): {@code kinds},
     * {@code files}, {@code runs}; null without the pack or a classifier. Any thread (the classifier runs on the server's).
     */
    public JsonObject kinds(String name) throws IOException {
        Function<JsonObject, JsonObject> c = classifier;
        Path file = worldAlmighty.resolve(doc(name));
        if (c == null || !Files.isRegularFile(file)) return null;
        String text = Files.readString(file, StandardCharsets.UTF_8);
        if (text.isBlank()) return null;
        // Classified once per text (a read by any agent must not re-run it on the server thread; review of E6.4).
        String sha = ua.zentix.almighty.documents.DocumentStore.sha(text);
        Classified cached = classified.get(name);
        if (cached != null && cached.sha().equals(sha)) return cached.kinds().deepCopy();
        JsonObject out = classify(text);
        if (out == null || out.has("error")) return out;
        classified.put(name, new Classified(sha, out));
        return out.deepCopy();
    }

    /**
     * The kinds a pack document's text defines (G91: a write is decided by them before it lands), or null without a
     * classifier or files; {@code error} when it could not be read. Any thread.
     */
    public JsonObject classify(String text) {
        Function<JsonObject, JsonObject> c = classifier;
        if (c == null || text == null || text.isBlank()) return null;
        try {
            JsonObject pack = JsonParser.parseString(text).getAsJsonObject();
            return pack.get("files") instanceof JsonObject files ? c.apply(files) : null;
        } catch (RuntimeException e) {
            // A server stopping mid-call, or a file the classifier could not read: said, never thrown.
            JsonObject out = new JsonObject();
            out.addProperty("error", "not classified: " + e);
            return out;
        }
    }

    private record Classified(String sha, JsonObject kinds) {}

    private final Map<String, Classified> classified = new java.util.concurrent.ConcurrentHashMap<>();

    /** The names of the GM packs that exist (their documents), sorted. */
    public List<String> names() throws IOException {
        Path dir = worldAlmighty.resolve(DIR);
        if (!Files.isDirectory(dir)) return List.of();
        try (var s = Files.list(dir)) {
            return s.map(x -> x.getFileName().toString()).filter(f -> f.startsWith(PREFIX) && f.endsWith(".json"))
                    .map(f -> f.substring(PREFIX.length(), f.length() - ".json".length()))
                    .filter(n -> NAME.matcher(n).matches()).sorted().toList();   // a stray file never stops a start
        }
    }

    /**
     * The function hook (server thread): when {@code function} is a GM pack's, the change its writes record into (one per
     * pack and minute), else null. Called by {@code ServerFunctionManagerMixin} around vanilla's function call.
     */
    public static Journal.Change recording(String function) {
        String pack = functions.get(function);
        Function<String, Journal.Change> c = changes;
        return pack == null || c == null ? null : c.apply(pack);
    }

    /**
     * {@code /almighty stop} (E6.3): every enabled GM pack is disabled (its functions stop running), off the tick.
     * Returns how many were enabled.
     */
    public int disableAll() {
        int n = 0;
        for (String id : server.getPackRepository().getSelectedIds()) {
            if (!id.startsWith("file/" + PREFIX)) continue;
            reloads.request(new Reloads.Change(id, false));
            n++;
        }
        return n;
    }

    /** Stop of the server run: the hook forgets this server's changes. */
    public void stop() {
        changes = null;
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (var walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
    }

    /** The running version's data pack format (the pack.mcmeta vanilla accepts without a warning). */
    static final class Formats {
        private Formats() {}

        static int data() {
            //? if >=26.1 {
            /*return net.minecraft.SharedConstants.getCurrentVersion().packVersion(net.minecraft.server.packs.PackType.SERVER_DATA).major();
            *///?} else {
            return net.minecraft.SharedConstants.getCurrentVersion().getPackVersion(net.minecraft.server.packs.PackType.SERVER_DATA);
            //?}
        }
    }

}
