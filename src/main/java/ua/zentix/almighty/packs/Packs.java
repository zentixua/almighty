package ua.zentix.almighty.packs;

import com.google.common.hash.Hashing;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundResourcePackPopPacket;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.DocumentStore;
import ua.zentix.almighty.platform.Mc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Resource packs the game master puts on players (our own mechanism: vanilla has a per-pack push
 * and pop but no command for them). The state is a document, {@code <world>/almighty/packs.json}: which pack is active
 * for whom ({@code for}: {@code "all"} or player UUIDs), whether it is required, its prompt. It goes through the world's
 * document store, so it has history and a call's change points at it: {@code undo {change}} puts the earlier
 * {@code packs.json} back, and this document's reloader pops what is no longer active and pushes what is. The pack files
 * themselves are content-addressed and immutable ({@code packs/<sha1>.zip}, the name the client checks), so an undo
 * never needs their bytes back.
 *
 * <p>Vanilla re-sends nothing on reconnect: a joining player gets every pack active for them again ({@link #joined}).
 * Bots get none. A push names a URL each player can reach ({@link PackHost#urlFor}: the owner's {@code packs.public_url},
 * else the game port at the host they typed); without one the push is skipped and said so. Any thread calls; packets go
 * out on the server thread.
 */
public final class Packs {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");
    public static final String DOC = "packs.json";
    /** A pack's name: what the agent and the owner call it. */
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,40}");
    /** A path inside a pack built from files. */
    private static final Pattern ENTRY = Pattern.compile("[a-z0-9_./-]{1,200}");
    /** The vanilla client accepts packs up to 250 MB; the bridge's body bounds what an agent can send far below that. */
    static final long MAX_BYTES = 250L << 20;
    static final int MAX_PROMPT = 200;
    static final int MAX_PACKS = 32;

    /** One pack as the document holds it. {@code players}: empty for everyone. */
    public record Pack(String name, String sha1, Set<UUID> players, boolean required, String prompt) {
        boolean forPlayer(UUID id) {
            return players.isEmpty() || players.contains(id);
        }

        UUID id() {
            return UUID.nameUUIDFromBytes(("almighty:" + sha1).getBytes(StandardCharsets.UTF_8));
        }
    }

    private final MinecraftServer server;
    private final Path root;
    private final Path dir;
    private final DocumentStore store;
    private final Supplier<String> publicUrl;
    private final Predicate<ServerPlayer> bot;
    private volatile List<Pack> active = List.of();
    /** GameTest: a base URL standing in for {@code packs.public_url} (no game port listens there). */
    private volatile String testBase;
    /** What each online player was sent (pack id → sha1), to pop exactly what goes. Server thread. */
    private final Map<UUID, Map<UUID, String>> sent = new ConcurrentHashMap<>();
    /** Recent pushes and pops per player, for {@code pack {action: "list"}} and tests: what the server sent. */
    private final Map<UUID, List<String>> log = new ConcurrentHashMap<>();

    public Packs(MinecraftServer server, Path worldAlmighty, Supplier<String> publicUrl, Predicate<ServerPlayer> bot) {
        this.server = server;
        this.root = worldAlmighty;
        this.dir = worldAlmighty.resolve("packs");
        this.publicUrl = publicUrl;
        this.bot = bot;
        this.store = DocumentStore.at(worldAlmighty).register(DOC, Packs::validate, this::reload, true);
        PackHost.dir(dir);
        try {
            active = parse(store.read(DOC));
        } catch (IOException | IllegalArgumentException e) {
            LOG.warn("Almighty packs: {} is not read ({}); no pack is active", DOC, e.getMessage());
        }
    }

    private String base() {
        String t = testBase;
        if (t != null) return t;
        String b = publicUrl.get();
        return b == null ? "" : b;
    }

    /** GameTest only: pushes name this base instead of {@code packs.public_url}; null puts the setting back. */
    public void testBase(String base) {
        testBase = base;
    }

    public Path dir() {
        return dir;
    }

    public List<Pack> active() {
        return active;
    }

    /** The document's validator: null when good. */
    static String validate(String text) {
        try {
            parse(text);
            return null;
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
    }

    static List<Pack> parse(String text) {
        if (text == null || text.isBlank()) return List.of();
        JsonObject root;
        try {
            root = JsonParser.parseString(text).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not JSON: " + e.getMessage());
        }
        List<Pack> out = new ArrayList<>();
        Set<String> names = new java.util.HashSet<>();
        JsonArray list = root.has("packs") && root.get("packs").isJsonArray() ? root.getAsJsonArray("packs") : new JsonArray();
        for (JsonElement e : list) {
            JsonObject o = e.getAsJsonObject();
            String name = o.get("name").getAsString();
            String sha = o.get("sha1").getAsString();
            if (!NAME.matcher(name).matches()) throw new IllegalArgumentException("name: " + name);
            if (!sha.matches("[0-9a-f]{40}")) throw new IllegalArgumentException(name + ": sha1");
            if (!names.add(name)) throw new IllegalArgumentException("two packs named " + name);
            Set<UUID> players = new LinkedHashSet<>();
            if (o.has("for") && o.get("for").isJsonArray()) {
                for (JsonElement p : o.getAsJsonArray("for")) players.add(UUID.fromString(p.getAsString()));
            }
            String prompt = o.has("prompt") ? o.get("prompt").getAsString() : null;
            out.add(new Pack(name, sha, Set.copyOf(players), o.has("required") && o.get("required").getAsBoolean(), prompt));
        }
        if (out.size() > MAX_PACKS) throw new IllegalArgumentException("at most " + MAX_PACKS + " packs");
        return List.copyOf(out);
    }

    static String text(List<Pack> packs) {
        JsonArray list = new JsonArray();
        for (Pack p : packs) {
            JsonObject o = new JsonObject();
            o.addProperty("name", p.name());
            o.addProperty("sha1", p.sha1());
            if (p.players().isEmpty()) o.addProperty("for", "all");
            else {
                JsonArray f = new JsonArray();
                p.players().stream().map(UUID::toString).sorted().forEach(f::add);
                o.add("for", f);
            }
            if (p.required()) o.addProperty("required", true);
            if (p.prompt() != null) o.addProperty("prompt", p.prompt());
            list.add(o);
        }
        JsonObject root = new JsonObject();
        root.add("packs", list);
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root) + "\n";
    }

    /** The reloader: the live state follows the document (a write, an undo, a revert of a change), then players follow it. */
    private String reload() {
        try {
            active = parse(store.read(DOC));
        } catch (IOException | IllegalArgumentException e) {
            return e.getMessage();
        }
        if (server.isSameThread()) sync();
        else server.execute(this::sync);
        return null;
    }

    /** Every online player gets what is active for them and loses what is not. Server thread. */
    void sync() {
        for (ServerPlayer p : ua.zentix.almighty.policy.Logins.players(server)) sync(p);
    }

    private void sync(ServerPlayer p) {
        if (bot.test(p)) return;
        Map<UUID, String> mine = sent.computeIfAbsent(p.getUUID(), k -> new LinkedHashMap<>());
        Map<UUID, Pack> want = new LinkedHashMap<>();
        for (Pack k : active) if (k.forPlayer(p.getUUID())) want.put(k.id(), k);
        for (var it = mine.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            if (want.containsKey(e.getKey())) continue;
            p.connection.send(new ClientboundResourcePackPopPacket(Optional.of(e.getKey())));
            note(p, "pop " + e.getValue());
            it.remove();
        }
        for (Pack k : want.values()) {
            if (mine.containsKey(k.id())) continue;
            String url = PackHost.urlFor(p, k.sha1(), base());
            if (url == null) {
                note(p, "unreachable " + k.sha1());
                continue;
            }
            p.connection.send(new ClientboundResourcePackPushPacket(k.id(), url, k.sha1(), k.required(),
                    Optional.ofNullable(k.prompt()).map(Component::literal)));
            note(p, "push " + k.sha1());
            mine.put(k.id(), k.sha1());
        }
    }

    /**
     * What a player's client answered to one of our packs, once it has loaded it or will not: until then its pictures,
     * sounds and fonts are not there. Told as {@code game/pack}, which a rule that shows them waits for. Server thread.
     */
    public void answered(ServerPlayer p, UUID id, ServerboundResourcePackPacket.Action action) {
        String state = switch (action) {
            case SUCCESSFULLY_LOADED -> "loaded";
            case DECLINED -> "declined";
            case FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD -> "failed";
            case ACCEPTED, DOWNLOADED, DISCARDED -> null;
        };
        String sha = sent.getOrDefault(p.getUUID(), Map.of()).get(id);
        if (state == null || sha == null) return;
        // One answer to one push: what a client repeats is no news.
        String latest = sentTo(p.getUUID()).stream().filter(l -> l.endsWith(sha)).reduce((a, b) -> b).orElse("");
        if (!latest.startsWith("push ")) return;
        note(p, state + " " + sha);
        for (Pack k : active) if (k.sha1().equals(sha) && k.forPlayer(p.getUUID())) ua.zentix.almighty.feed.FeedListeners.onPack(p, k.name(), state);
    }

    private void note(ServerPlayer p, String what) {
        List<String> l = log.computeIfAbsent(p.getUUID(), k -> java.util.Collections.synchronizedList(new ArrayList<>()));
        l.add(what);
        if (l.size() > 64) l.remove(0);
    }

    /** What the server sent {@code player} lately ({@code push|pop|unreachable <sha1>}) and what they answered ({@code loaded|declined|failed <sha1>}), oldest first. */
    public List<String> sentTo(UUID player) {
        List<String> l = log.get(player);
        if (l == null) return List.of();
        synchronized (l) {
            return List.copyOf(l);
        }
    }

    /** A player joined: vanilla re-sends nothing, so every pack active for them goes again. Server thread. */
    public void joined(ServerPlayer p) {
        sent.remove(p.getUUID());
        sync(p);
    }

    public void left(ServerPlayer p) {
        sent.remove(p.getUUID());
    }

    /**
     * {@code pack {action: "add"}}: stores the pack's bytes under their SHA-1 and makes it active for {@code players}
     * (empty: everyone), replacing a pack of the same name. A document write: recorded in the call's change. Adds and
     * removes run one at a time (two workers at once would each write a list without the other's pack). {@code into}, when
     * given, are files put into the pack of that name (null: taken out) in place of writing {@code zip}: a second item
     * joins the first without its pictures and sounds passing through whoever writes. {@code players} null: whoever has the
     * pack added to, else {@code asker} alone.
     */
    public synchronized JsonObject add(String name, byte[] zip, Map<String, byte[]> into, Set<UUID> players, UUID asker, Boolean must, String prompt) throws RpcException {
        if (!NAME.matcher(name).matches()) throw RpcException.badRequest("name: 1-40 lowercase letters, digits, - and _");
        Pack had = into == null ? null : active(name);
        if (had != null && had.required() && must == null) {
            throw RpcException.badRequest(name + " is a required pack: say required, true (it stays so) or false");
        }
        boolean required = must != null && must;
        if (players == null) {
            if (had == null && asker == null) throw RpcException.badRequest("players: \"all\" or names (without a request there is no one asking)");
            players = had != null ? had.players() : Set.of(asker);
        }
        if (prompt == null) prompt = had == null ? null : had.prompt();
        else {
            prompt = prompt.strip();
            if (prompt.length() > MAX_PROMPT || prompt.indexOf('§') >= 0 || prompt.codePoints().anyMatch(Character::isISOControl)) {
                throw RpcException.badRequest("prompt: plain text, at most " + MAX_PROMPT + " characters");
            }
            if (prompt.isEmpty()) prompt = null;
        }
        if (had != null) zip = with(had, into);
        checkZip(zip);
        // Before anything is written: it only advises, and must not fail a write that is done.
        Set<UUID> audience = Set.copyOf(players);
        List<String> problems = PackCheck.problems(PackCheck.files(zip), paths(name, k -> meets(k.players(), audience)),
                paths(name, k -> k.players().isEmpty() || !audience.isEmpty() && k.players().containsAll(audience)).values().stream()
                        .flatMap(Set::stream).collect(java.util.stream.Collectors.toSet()),
                ua.zentix.almighty.platform.Platform.get()::isModLoaded, DataPacks.Formats.itemDefinitions());
        String sha = sha1(zip);
        try {
            Files.createDirectories(dir);
            Path f = dir.resolve(sha + ".zip");
            if (!Files.isRegularFile(f)) {
                ua.zentix.almighty.platform.AtomicFiles.write(f, zip);
            }
        } catch (IOException e) {
            throw new RpcException(500, "io", "The pack could not be stored: " + e.getMessage());
        }
        List<Pack> next = new ArrayList<>();
        for (Pack p : active) if (!p.name().equals(name)) next.add(p);
        next.add(new Pack(name, sha, Set.copyOf(players), required, prompt));
        write(next);
        JsonObject out = describe(next.get(next.size() - 1));
        out.addProperty("bytes", zip.length);
        out.addProperty("hosting", PackHost.hosting() ? "game port" : base().isBlank() ? "none" : "packs.public_url");
        if (!PackHost.hosting() && base().isBlank()) {
            out.addProperty("warning", "nothing hosts packs on this server (not a dedicated server, or the game port could not be hooked): "
                    + "set packs.public_url to where the owner serves config's packs folder");
        }
        if (!problems.isEmpty()) {
            JsonArray list = new JsonArray();
            problems.forEach(list::add);
            out.add("problems", list);
        }
        out.addProperty("undo", "build {undo_change} of this call pops it again");
        return out;
    }

    /** The active pack of that name, or null. */
    public Pack active(String name) {
        return active.stream().filter(k -> k.name().equals(name)).findFirst().orElse(null);
    }

    /** Whether someone has both packs (no players: everyone). */
    private static boolean meets(Set<UUID> a, Set<UUID> b) {
        return a.isEmpty() || b.isEmpty() || !java.util.Collections.disjoint(a, b);
    }

    private Path file(Pack p) {
        return dir.resolve(p.sha1() + ".zip");
    }

    /** The pack's zip with {@code into} put in (null: taken out), entry by entry: a large pack is never unpacked whole. */
    private byte[] with(Pack p, Map<String, byte[]> into) throws RpcException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (java.util.zip.ZipFile old = new java.util.zip.ZipFile(file(p).toFile()); ZipOutputStream z = new ZipOutputStream(out)) {
            Set<String> names = new java.util.TreeSet<>(into.keySet());
            old.stream().filter(e -> !e.isDirectory()).forEach(e -> names.add(e.getName()));
            for (String name : names) {
                if (into.containsKey(name) && into.get(name) == null) continue;
                ZipEntry e = new ZipEntry(name);
                e.setTime(0);
                z.putNextEntry(e);
                if (into.containsKey(name)) z.write(into.get(name));
                else try (var in = old.getInputStream(old.getEntry(name))) {
                    in.transferTo(z);
                }
                z.closeEntry();
            }
        } catch (IOException e) {
            throw new RpcException(500, "io", "The pack could not be added to: " + e.getMessage());
        }
        return out.toByteArray();
    }

    /** The files in the active packs but {@code name} that {@code which} takes, by pack. */
    private Map<String, Set<String>> paths(String name, java.util.function.Predicate<Pack> which) {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (Pack p : active) {
            if (p.name().equals(name) || !which.test(p)) continue;
            try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(file(p).toFile())) {
                out.put(p.name(), z.stream().filter(e -> !e.isDirectory()).map(ZipEntry::getName).collect(java.util.stream.Collectors.toSet()));
            } catch (IOException e) {
                LOG.warn("Almighty packs: {} is not read ({})", p.name(), e.getMessage());
            }
        }
        return out;
    }

    /** The most text {@code read} returns of one pack; past it a file shows its size. */
    static final int MAX_READ_BACK = 256 << 10;

    /**
     * {@code pack {action: "read"}}: an active pack with its {@code files}: text as text, a picture, a sound or what no
     * longer fits as {@code {bytes}}, its size. Enough to add to a pack another conversation made ({@code keep}).
     */
    public JsonObject read(String name) throws RpcException {
        Pack p = active(name);
        if (p == null) throw RpcException.notFound("No active pack " + name);
        JsonObject files = new JsonObject();
        int left = MAX_READ_BACK;
        try (java.util.zip.ZipFile z = new java.util.zip.ZipFile(file(p).toFile())) {
            for (ZipEntry e : z.stream().filter(e -> !e.isDirectory()).sorted(java.util.Comparator.comparing(ZipEntry::getName)).toList()) {
                String path = e.getName();
                byte[] text = null;
                if ((path.endsWith(".json") || path.endsWith(".mcmeta") || path.endsWith(".txt")) && e.getSize() <= left) {
                    try (var in = z.getInputStream(e)) {
                        text = in.readNBytes(left + 1);   // the size is the zip's own word
                    }
                }
                if (text != null && text.length <= left) {
                    left -= text.length;
                    files.addProperty(path, new String(text, StandardCharsets.UTF_8));
                } else files.add(path, one("bytes", new com.google.gson.JsonPrimitive(e.getSize())));
            }
        } catch (IOException e) {
            throw new RpcException(500, "io", "The pack could not be read: " + e.getMessage());
        }
        JsonObject out = describe(p);
        out.add("files", files);
        return out;
    }

    private static JsonObject one(String key, JsonElement value) {
        JsonObject o = new JsonObject();
        o.add(key, value);
        return o;
    }

    /** {@code pack {action: "remove"}}: the pack is no longer active (its file stays: an undo may push it again). */
    public synchronized JsonObject remove(String name) throws RpcException {
        List<Pack> next = new ArrayList<>(active);
        if (!next.removeIf(p -> p.name().equals(name))) throw RpcException.notFound("No active pack " + name);
        write(next);
        JsonObject out = new JsonObject();
        out.addProperty("name", name);
        out.addProperty("removed", true);
        return out;
    }

    public JsonObject list() {
        JsonArray packs = new JsonArray();
        for (Pack p : active) packs.add(describe(p));
        JsonObject out = new JsonObject();
        out.add("packs", packs);
        out.addProperty("hosting", PackHost.hosting() ? "game port" : base().isBlank() ? "none" : "packs.public_url");
        return out;
    }

    private JsonObject describe(Pack p) {
        JsonObject o = new JsonObject();
        o.addProperty("name", p.name());
        o.addProperty("sha1", p.sha1());
        if (p.players().isEmpty()) o.addProperty("for", "all");
        else {
            JsonArray f = new JsonArray();
            for (UUID id : p.players()) {
                ServerPlayer sp = server.getPlayerList().getPlayer(id);
                f.add(sp != null ? Mc.name(sp.getGameProfile()) : id.toString());
            }
            o.add("for", f);
        }
        o.addProperty("required", p.required());
        if (p.prompt() != null) o.addProperty("prompt", p.prompt());
        return o;
    }

    private void write(List<Pack> next) throws RpcException {
        try {
            DocumentStore.Result r = store.write(DOC, next.isEmpty() ? "" : text(next));
            if (r.reload() != null) throw new RpcException(500, "reload", r.reload());
        } catch (DocumentStore.Invalid e) {
            throw RpcException.badRequest(e.getMessage());
        } catch (DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        } catch (IOException e) {
            throw new RpcException(500, "io", "packs.json could not be written: " + e.getMessage());
        }
    }

    /** A language file and a font definition at any depth (overlays included). */
    private static final java.util.regex.Pattern LANG = java.util.regex.Pattern.compile("(^|/)assets/[^/]+/lang/[^/]+\\.json$"),
            FONT = java.util.regex.Pattern.compile("(^|/)assets/[^/]+/font/");
    /** The most a language file is read for the check (a zip bomb never inflates past it). */
    static final int MAX_LANG = 4 << 20;

    /**
     * Whether a pack's language files define one of the server's own keys ({@code almighty.*}): a client takes a
     * resource pack's translation before the server's fallback, so such a pack rewrites prompts, facts and notices.
     */
    public static boolean definesServerText(byte[] zip) {
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                String n = e.getName();
                // At any depth (an overlay directory is a pack inside the pack). A font can redraw any character, so
                // the server's lines with it: a font file counts as redefining them.
                if (FONT.matcher(n).find()) return true;
                if (!LANG.matcher(n).find()) continue;
                byte[] text = in.readNBytes(MAX_LANG + 1);
                if (text.length > MAX_LANG) return true;   // too large to read here: not let through below the owner
                JsonElement lang;
                try {
                    lang = com.google.gson.JsonParser.parseString(new String(text, java.nio.charset.StandardCharsets.UTF_8));
                } catch (RuntimeException bad) {
                    return true;   // unreadable here, read by the client somehow: not let through below the owner
                }
                if (lang instanceof JsonObject o && o.keySet().stream().anyMatch(k -> k.startsWith("almighty."))) return true;
            }
        } catch (IOException | IllegalArgumentException e) {
            return false;   // checkZip refuses a broken zip
        }
        return false;
    }

    /** A resource pack: a zip with {@code pack.mcmeta} at its root, within the client's size bound. */
    static void checkZip(byte[] zip) throws RpcException {
        if (zip.length == 0 || zip.length > MAX_BYTES) throw RpcException.badRequest("zip: a resource pack of 1 byte to 250 MB");
        boolean meta = false;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) if (e.getName().equals("pack.mcmeta")) meta = true;
        } catch (IOException | IllegalArgumentException e) {
            throw RpcException.badRequest("zip: not a zip file (" + e.getMessage() + ")");
        }
        if (!meta) throw RpcException.badRequest("zip: a resource pack needs pack.mcmeta at its root");
    }

    /**
     * A pack built from files ({@code path → text}, or an object for images and sounds, {@link Bytes}): entries in name order
     * with no timestamps, so the same files make the same SHA-1. Without {@code pack.mcmeta} it gets the running
     * version's, as a GM datapack does: the format number is the server's to know.
     */
    static byte[] zip(JsonObject files) throws RpcException {
        return zip(entries(files, false, ua.zentix.almighty.documents.Media::base64));
    }

    /** Bytes of the files one call gives a pack, held in memory together while it is made; a larger pack is made in several calls (keep). */
    static final int MAX_GIVEN = 64 << 20;

    /** The bytes a pack's file given as an object stands for ({@code {base64}}, {@code {url}}, {@code {file}}); {@code what}: its path, for a refusal. */
    @FunctionalInterface
    public interface Bytes {
        byte[] of(String what, JsonObject given) throws RpcException;
    }

    /** {@code files} as paths and bytes; with {@code removes} a JSON null is a path to take out (null here). */
    public static Map<String, byte[]> entries(JsonObject files, boolean removes, Bytes objects) throws RpcException {
        if (files.isEmpty()) throw RpcException.badRequest("files: at least one, path → text, {url}, {file} or {base64}");
        Map<String, byte[]> entries = new TreeMap<>();
        long all = 0;
        for (Map.Entry<String, JsonElement> e : files.entrySet()) {
            String path = e.getKey();
            if (!ENTRY.matcher(path).matches() || path.startsWith("/") || path.contains("..") || path.endsWith("/")) {
                throw RpcException.badRequest("files: " + path + " is not a path inside a pack (lowercase letters, digits, _ . - /)");
            }
            JsonElement v = e.getValue();
            if (v.isJsonNull() && removes) {
                entries.put(path, null);
                continue;
            }
            byte[] bytes;
            if (v.isJsonPrimitive()) bytes = v.getAsString().getBytes(StandardCharsets.UTF_8);
            else if (v.isJsonObject()) bytes = objects.of("files: " + path, v.getAsJsonObject());
            else throw RpcException.badRequest("files: " + path + ": a text or an object");
            if ((all += bytes.length) > MAX_GIVEN) {
                throw RpcException.badRequest("files: over " + (MAX_GIVEN >> 20) + " MB together at " + path + ": add the rest in another call with keep: true");
            }
            entries.put(path, bytes);
        }
        return entries;
    }

    /** The pack of these files (a null one left out). */
    public static byte[] zip(Map<String, byte[]> files) throws RpcException {
        Map<String, byte[]> entries = new TreeMap<>(files);
        entries.values().removeIf(java.util.Objects::isNull);
        if (!entries.containsKey("pack.mcmeta")) entries.put("pack.mcmeta", DataPacks.Formats.resourceMeta().getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                ZipEntry ze = new ZipEntry(e.getKey());
                ze.setTime(0);
                z.putNextEntry(ze);
                z.write(e.getValue());
                z.closeEntry();
            }
        } catch (IOException e) {
            throw new RpcException(500, "io", e.getMessage());
        }
        return out.toByteArray();
    }

    /** SHA-1, in hex: what the game knows a resource pack by. */
    @SuppressWarnings("deprecation")   // Guava discourages the algorithm, not the call
    public static String sha1(byte[] bytes) {
        return Hashing.sha1().hashBytes(bytes).toString();
    }
}
