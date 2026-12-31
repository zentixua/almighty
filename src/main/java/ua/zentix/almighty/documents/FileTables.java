package ua.zentix.almighty.documents;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * The paths of the file tree that are not world files: the owner's tables, handed to their own writer with the
 * tree's versions and compare-and-set, and the live catalog under {@code catalog/}. Split from {@link FileTree}, which
 * keeps the game masters' files and their access.
 */
final class FileTables {
    private FileTables() {}

    // ---- the owner's tables -----------------------------------------------------------------------------------


    private static Args tableArgs(Args a, String action, String path) {
        JsonObject p = a.raw().deepCopy();
        p.addProperty("action", action);
        p.addProperty("path", path);
        for (String k : List.of("base", "readers", "writers", "subject", "query", "set", "old")) p.remove(k);
        return new Args(p, a.caller());
    }

    /** How often an edit is worked out again on a text that changed under it. */
    private static final int EDIT_TRIES = 10;

    /**
     * {@code text} written by the table's own writer. {@code from}: the text it was made from, or null; it goes with the call as
     * its {@code base}, which the writer compares as it writes, and which still holds when the owner allows it later.
     */
    private static JsonObject written(FileTree.Tables t, Args a, String path, String from, String text) throws RpcException {
        Args whole = tableArgs(a, "write", path);
        whole.raw().addProperty("text", text);
        if (from != null) whole.raw().addProperty("base", from.isEmpty() ? FileTree.NEW : DocumentStore.sha(from));
        JsonObject out = t.call(whole);
        // As it is kept: a table's writer may lay it out anew.
        out.addProperty("version", FileTree.version(now(t, a, path)));
        return out;
    }

    /** The table's text as this caller reads it; "" for none. */
    private static String now(FileTree.Tables t, Args a, String path) throws RpcException {
        try {
            JsonObject cur = t.call(tableArgs(a, "read", path));
            return cur.has("text") ? cur.get("text").getAsString() : "";
        } catch (RpcException e) {
            if (e.status() != 404) throw e;
            return "";
        }
    }

    /** 409 unless {@code now} is the version the call's {@code base} names. */
    private static void unchanged(Args a, String path, String now) throws RpcException {
        String base = a.string("base").strip().toLowerCase(Locale.ROOT);
        boolean same = base.equals(FileTree.NEW) ? now.isEmpty() : !now.isEmpty() && base.length() >= 6 && DocumentStore.sha(now).startsWith(base);
        if (!same) throw FileTree.changed(path, base, now);
    }

    /** {@code file} on one of the owner's tables: handed to their own writer ({@code ConfigFiles}), with versions. */
    static JsonElement table(FileTree.Tables t, Args a, String action, String path, java.util.function.Predicate<String> visible) throws IOException, RpcException {
        if (t == null) throw RpcException.notFound("No owner's tables on this server");
        for (String k : List.of("readers", "writers", "subject")) {
            if (a.has(k)) throw RpcException.badRequest(k + ": the owner's tables are decided by their own rights rows, not by readers and writers");
        }
        switch (action) {
            case "read" -> {
                JsonObject out = t.call(tableArgs(a, "read", path));
                // A file inside a datapack comes with the pack's version.
                if (out.has("text") && !out.has("version")) out.addProperty("version", FileTree.version(out.get("text").getAsString()));
                return out;
            }
            case "write" -> {
                // Compare-and-set as for any file; the table's own writer then validates and applies it.
                String now = a.has("base") ? now(t, a, path) : null;
                if (now != null) unchanged(a, path, now);
                return written(t, a, path, now, a.string("text"));
            }
            case "edit" -> {
                TextEdit.check(a);
                for (int again = EDIT_TRIES; ; again--) {
                    String now = now(t, a, path);
                    if (a.has("base")) unchanged(a, path, now);
                    // Its writer judges the whole text this makes, exactly as it would one written whole.
                    String text = TextEdit.apply(a, path, now);
                    try {
                        return written(t, a, path, now, text);
                    } catch (RpcException e) {
                        // Somebody wrote in between: worked out again on theirs, so both stay.
                        if (e.status() != 409 || again == 0 || a.has("base") || now(t, a, path).equals(now)) throw e;
                    }
                }
            }
            case "undo" -> {
                return t.call(tableArgs(a, "undo", path));
            }
            case "history" -> {
                FileTree.StoredAt at = t.stored(path);
                if (at == null) throw RpcException.badRequest(path + ": its history is not kept as a file's (" + (path.endsWith("world.toml")
                        ? "choose the profile again" : "file {action: \"undo\", path} walks it back") + ")");
                return FileTree.history(at.store(), at.path(), path, at.store().history(at.path()));
            }
            case "list", "search" -> {
                JsonArray files = new JsonArray();
                for (JsonElement f : list(t, path)) if (visible.test(f.getAsJsonObject().get("path").getAsString())) files.add(f);
                JsonObject res = new JsonObject();
                res.addProperty("path", path);
                res.add("files", files);
                return res;
            }
            case "purge" -> throw RpcException.badRequest(path + " is the owner's table: write an empty text to remove it (its history stays)");
            default -> throw RpcException.badRequest("action: read, write, edit, list, history or undo for the owner's tables");
        }
    }

    /** The owner's tables under {@code folder} (null tables: none), for a list. */
    static JsonArray list(FileTree.Tables t, String folder) throws RpcException {
        JsonArray out = new JsonArray();
        if (t == null) return out;
        JsonObject p = new JsonObject();
        p.addProperty("action", "list");
        JsonObject all = t.call(new Args(p, ua.zentix.almighty.bridge.Caller.INTERNAL));
        for (JsonElement e : all.getAsJsonArray("files")) {
            JsonObject f = e.getAsJsonObject();
            String path = f.get("path").getAsString();
            if (!path.startsWith(folder)) continue;
            JsonObject o = new JsonObject();
            o.addProperty("path", path);
            o.addProperty("first", "the owner's table");
            if (f.has("bytes")) o.addProperty("bytes", f.get("bytes").getAsLong());
            out.add(o);
        }
        return out;
    }

    /** Table hits of one search: the hits kept (at most {@link FileTree#MAX_FOUND}) and how many matched past them. */
    record Found(List<JsonObject> hits, int more) {}

    /**
     * Search the owner's tables under {@code folder} (or the one table {@code folder} names) that {@code a}'s caller
     * may read: each read through the tables' own reader, so their rights rows decide (a refused or missing one is
     * skipped, as an unreadable file is), and only those {@code visible} keeps (a mind's {@code file:} drop). Bounded
     * on the bridge thread: a table over {@link FileTree#MAX_BYTES} by its listed size is never read, nor are GM
     * datapacks ({@code datapacks/}: reading one classifies the pack on the server thread; they hold content, not
     * settings). Each hit has its path and first matching line; matches past {@link FileTree#MAX_FOUND} are counted.
     */
    static Found search(FileTree.Tables t, Args a, String folder, String[] words, java.util.function.Predicate<String> visible) {
        List<JsonObject> hits = new java.util.ArrayList<>();
        int more = 0;
        if (t == null) return new Found(hits, 0);
        JsonArray all;
        boolean one = !folder.isEmpty() && !folder.endsWith("/");
        try {
            all = list(t, one ? "" : folder);
        } catch (RpcException e) {
            return new Found(hits, 0);
        }
        for (JsonElement e : all) {
            JsonObject listed = e.getAsJsonObject();
            String path = listed.get("path").getAsString();
            if (one && !path.equals(folder)) continue;
            if (path.endsWith("/") || path.startsWith(ua.zentix.almighty.packs.DataPacks.DIR) || !visible.test(path)) continue;
            if (listed.has("bytes") && listed.get("bytes").getAsLong() > FileTree.MAX_BYTES) continue;
            String text;
            try {
                JsonObject read = t.call(tableArgs(a, "read", path));
                if (!read.has("text") || !read.get("text").isJsonPrimitive()) continue;
                text = read.get("text").getAsString();
            } catch (RpcException | RuntimeException refused) {
                continue;
            }
            if (text.length() > FileTree.MAX_BYTES) continue;
            JsonObject hit = FileTree.hit(path, text, words);
            if (hit == null) continue;
            if (hits.size() < FileTree.MAX_FOUND) hits.add(hit);
            else more++;
        }
        return new Found(hits, more);
    }

    // ---- the catalog ------------------------------------------------------------------------------------------

    /** {@code file} under {@code catalog/}: the live catalog, listed by kind or searched, paged by {@code offset}. */
    static CompletableFuture<JsonElement> catalog(FileTree.Catalog c, Args a, String action) throws RpcException {
        if (c == null) throw RpcException.notFound("No catalog on this server");
        String path = a.has("path") ? FileTree.clean(a.string("path"), true) : FileTree.CATALOG;
        String kind = path.length() > FileTree.CATALOG.length() ? path.substring(FileTree.CATALOG.length()).replace("/", "") : null;
        if (kind != null && kind.isEmpty()) kind = null;
        if (kind != null && !c.kinds().contains(kind)) throw RpcException.badRequest("path: catalog/<kind>, one of " + String.join(", ", c.kinds()));
        switch (action) {
            case "list" -> {
                // A kind's list pages like its search: next_offset is given back as offset (game 08.12).
                if (kind != null) return c.search(kind, null, a.integer("offset", 0, 0, Integer.MAX_VALUE), FileTree.MAX_FOUND).thenApply(o -> o);
                if (a.has("offset")) throw RpcException.badRequest("offset: catalog/ lists its kinds whole; page a kind's list (catalog/<kind>)");
                JsonArray kinds = new JsonArray();
                for (String k : c.kinds()) {
                    JsonObject f = new JsonObject();
                    f.addProperty("path", FileTree.CATALOG + k);
                    f.addProperty("first", "what this server has: " + k + " (search it with query)");
                    kinds.add(f);
                }
                JsonObject out = new JsonObject();
                out.addProperty("path", FileTree.CATALOG);
                out.add("files", kinds);
                return CompletableFuture.completedFuture(out);
            }
            case "search" -> {
                String query = a.string("query", "").strip();
                if (query.isEmpty() && kind == null) throw RpcException.badRequest("query: the words to find, or a namespace (\"create:\")");
                return c.search(kind, query.isEmpty() ? null : query, a.integer("offset", 0, 0, Integer.MAX_VALUE), FileTree.MAX_FOUND).thenApply(o -> o);
            }
            default -> throw RpcException.badRequest("catalog/ is the live catalog: list or search it (it is read-only)");
        }
    }
}
