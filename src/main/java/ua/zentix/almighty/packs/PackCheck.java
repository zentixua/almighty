package ua.zentix.almighty.packs;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * What a client will not show of a resource pack, said to whoever writes it. A client reports a broken picture, a model
 * without its texture or a missing sound only in the player's own log, and shows a purple-black cube or plays nothing
 * (#745, seen on 1.21.1 and 26.3 clients), so without this the game master hears "added" and never learns.
 *
 * <p>Own code: vanilla's readers of models, textures and sounds are client classes, absent on a dedicated server, and
 * Java's image library may be absent too ({@code view/Png}). It warns and never refuses: a pack made elsewhere may hold
 * what this does not know. Pure, unit-tested; reads at most {@value #MAX_READ} bytes of a pack.
 */
final class PackCheck {
    private PackCheck() {}

    static final int MAX_PROBLEMS = 20;
    /** What is read of one file and of a whole pack (a zip bomb never inflates past it). */
    static final int MAX_FILE = 1 << 20, MAX_READ = 32 << 20;

    private static final Pattern MODEL = Pattern.compile("assets/([^/]+)/models/(.+)\\.json"),
            ITEM = Pattern.compile("assets/([^/]+)/items/(.+)\\.json"),
            SOUNDS = Pattern.compile("assets/([^/]+)/sounds\\.json");
    /** Files the client merges over all packs instead of taking the topmost pack's. */
    private static final Pattern MERGED = Pattern.compile("assets/[^/]+/(sounds\\.json|lang/.+|atlases/.+|font/.+)");

    /** A pack's files by path, the content null for a file past {@value #MAX_FILE} bytes; null for a pack past {@value #MAX_READ}. */
    static Map<String, byte[]> files(byte[] zip) {
        return files(zip, MAX_FILE);
    }

    static Map<String, byte[]> files(byte[] zip, int maxFile) {
        Map<String, byte[]> out = new TreeMap<>();
        long left = MAX_READ;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                if (e.isDirectory()) continue;
                byte[] bytes = in.readNBytes(maxFile + 1);
                boolean large = bytes.length > maxFile;
                left -= bytes.length;
                // The rest of a large file inflates to nowhere, within what is left.
                if (large) for (byte[] sink = new byte[8192]; left > 0; ) {
                    int n = in.read(sink);
                    if (n < 0) break;
                    left -= n;
                }
                if (left <= 0) return null;
                out.put(e.getName(), large ? null : bytes);
            }
        } catch (IOException | IllegalArgumentException e) {
            // Packs.checkZip refuses a broken zip.
        }
        return out;
    }

    /**
     * The problems of a pack, in words that name the file and the way.
     *
     * @param others      the paths in each other active pack someone has beside this one, by its name
     * @param present     the paths in the packs everyone with this one has too
     * @param mods        whether a namespace is a mod's, whose files the client has
     * @param definitions whether this version reads item definitions ({@code items/*.json}, 26.x) instead of a model's
     *                    {@code overrides} (1.21.1)
     */
    static List<String> problems(Map<String, byte[]> files, Map<String, Set<String>> others, Set<String> present, Predicate<String> mods, boolean definitions) {
        if (files == null) return List.of("over " + (MAX_READ >> 20) + " MB unpacked: its files were not checked");
        Set<String> known = new HashSet<>(files.keySet());
        known.addAll(present);
        Set<String> namespaces = new HashSet<>();
        for (String path : known) {
            String[] parts = path.split("/");
            if (parts.length > 2 && parts[0].equals("assets")) namespaces.add(parts[1]);
        }
        namespaces.removeIf(ns -> ns.equals("minecraft") || mods.test(ns));   // the client has files there of its own
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            String path = e.getKey();
            for (var other : others.entrySet()) {
                if (path.startsWith("assets/") && !MERGED.matcher(path).matches() && other.getValue().contains(path)) {
                    out.add(path + " is also in pack " + other.getKey() + ": the client reads only the newest pack's, so what " + other.getKey()
                            + " set there is lost; write both packs' entries in this one");
                }
            }
            byte[] bytes = e.getValue();
            if (bytes == null) continue;
            if (path.endsWith(".png")) {
                String why = png(bytes);
                if (why != null) out.add(path + " is not a picture the client can read: " + why);
            } else if (path.endsWith(".ogg")) {
                if (!vorbis(bytes)) out.add(path + " is not Ogg Vorbis, the only sound the client plays (Opus in an .ogg is not)");
            } else if (path.endsWith(".json") || path.endsWith(".mcmeta")) {
                JsonElement json;
                try {
                    json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
                } catch (RuntimeException bad) {
                    out.add(path + " is not JSON: " + bad.getMessage());
                    continue;
                }
                if (json instanceof JsonObject o) references(path, o, known, namespaces, definitions, out);
            }
        }
        List<String> all = new ArrayList<>(out);
        return all.size() <= MAX_PROBLEMS ? all : all.subList(0, MAX_PROBLEMS);
    }

    private static void references(String path, JsonObject json, Set<String> known, Set<String> namespaces, boolean definitions, Set<String> out) {
        Matcher m;
        if (MODEL.matcher(path).matches()) {
            need(path, json.get("parent"), "models/", ".json", known, namespaces, out);
            if (json.get("textures") instanceof JsonObject textures) {
                for (var t : textures.entrySet()) {
                    JsonElement v = t.getValue() instanceof JsonObject o ? o.get("sprite") : t.getValue();
                    if (text(v) != null && !text(v).startsWith("#")) need(path, v, "textures/", ".png", known, namespaces, out);
                }
            }
            if (json.get("overrides") instanceof JsonArray overrides) {
                if (definitions) {
                    out.add(path + " has overrides, which this version does not read: name the item's look in assets/<ns>/items/<id>.json"
                            + " and give the item item_model=\"<ns>:<id>\"");
                } else for (JsonElement o : overrides) if (o instanceof JsonObject x) need(path, x.get("model"), "models/", ".json", known, namespaces, out);
            }
        } else if (ITEM.matcher(path).matches()) {
            if (!definitions) {
                out.add(path + " is an item definition, which this version does not read: use overrides with custom_model_data in"
                        + " assets/minecraft/models/item/<base item>.json");
            } else models(path, json, known, namespaces, out);
        } else if ((m = SOUNDS.matcher(path)).matches()) {
            for (var event : json.entrySet()) {
                if (!(event.getValue() instanceof JsonObject o) || !(o.get("sounds") instanceof JsonArray list)) continue;
                for (JsonElement s : list) {
                    JsonElement name = s instanceof JsonObject x ? "event".equals(text(x.get("type"))) ? null : x.get("name") : s;
                    need(path, name, "sounds/", ".ogg", known, namespaces, out);
                }
            }
        }
    }

    /** Every {@code "model": "<id>"} of an item definition, however deep (conditions, ranges, composites). */
    private static void models(String path, JsonElement at, Set<String> known, Set<String> namespaces, Set<String> out) {
        if (at instanceof JsonArray a) a.forEach(x -> models(path, x, known, namespaces, out));
        if (!(at instanceof JsonObject o)) return;
        need(path, o.get("model"), "models/", ".json", known, namespaces, out);
        for (var e : o.entrySet()) models(path, e.getValue(), known, namespaces, out);
    }

    /** {@code path} names {@code id}: said when it lies in a namespace the packs define and no pack has the file. */
    private static void need(String path, JsonElement id, String folder, String ending, Set<String> known, Set<String> namespaces, Set<String> out) {
        String v = text(id);
        if (v == null) return;
        int colon = v.indexOf(':');
        String ns = colon < 0 ? "minecraft" : v.substring(0, colon);
        String file = "assets/" + ns + "/" + folder + v.substring(colon + 1) + ending;
        if (namespaces.contains(ns) && !known.contains(file)) out.add(path + " names " + v + ", but there is no " + file);
    }

    private static String text(JsonElement e) {
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};

    /** Why {@code b} is not a readable PNG (its header, and that its pixel data unpacks to the size it says), or null. */
    static String png(byte[] b) {
        if (b.length < 33 || !Arrays.equals(b, 0, 8, PNG, 0, 8)) return "no PNG header";
        ByteBuffer in = ByteBuffer.wrap(b);
        long width = in.getInt(16), height = in.getInt(20);
        int channels = switch (b[25]) {
            case 0, 3 -> 1;
            case 2 -> 3;
            case 4 -> 2;
            case 6 -> 4;
            default -> 0;
        };
        if (width <= 0 || height <= 0 || channels == 0) return "a header without a size or colour type";
        Inflater inflater = new Inflater();
        long got = 0;
        try {
            byte[] sink = new byte[8192];
            for (int at = 8; at + 12 <= b.length; ) {
                int length = in.getInt(at);
                if (length < 0 || length > b.length - at - 12) return "cut short";
                if (new String(b, at + 4, 4, StandardCharsets.US_ASCII).equals("IDAT")) {
                    inflater.setInput(b, at + 8, length);
                    for (int n; (n = inflater.inflate(sink)) > 0 && got <= 64L << 20; ) got += n;
                }
                at += length + 12;
            }
        } catch (DataFormatException e) {
            return "its pixel data does not unpack";
        } finally {
            inflater.end();
        }
        // Interlaced pictures hold a little more; a picture is short when it has less than its rows need.
        return got < Math.min((width * channels * b[24] + 7) / 8 * height + height, 64L << 20) ? "its pixel data is shorter than " + width + "x" + height : null;
    }

    /** An Ogg stream whose first packet is Vorbis's identification header. */
    static boolean vorbis(byte[] b) {
        return b.length > 35 && new String(b, 0, 4, StandardCharsets.US_ASCII).equals("OggS")
                && new String(b, 29, 6, StandardCharsets.US_ASCII).equals("vorbis");
    }
}
