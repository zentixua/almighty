package ua.zentix.almighty.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.Bridge;
import ua.zentix.almighty.documents.FileTree;
import ua.zentix.almighty.packs.DataPacks;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Each tool result's size budget, enforced in one place for every tool (a session's context grew from 31 k
 * to 292 k tokens on tool results). Anthropic's "Writing effective tools for agents" asks for truncation with sensible
 * defaults and a way to the rest, and Claude Code cuts a tool response at 25,000 tokens: a budget here stays well below
 * that, so the model reads a cut it can act on instead of the client's blind one. A tool that may answer over 50,000
 * characters also declares it ({@link Tools#LONG_RESULTS}); for that tool Claude Code goes by the declared size and
 * not by its token limit, so the bounds here are all that protects the model's context.
 * <p>
 * Results are serialised compactly (no pretty printing: indentation alone was a large share of nested results). A
 * result over its budget keeps its shape: the largest array keeps as many leading items as fit (the largest string
 * is cut where no array is), repeatedly, and the cut is said in the JSON ({@code truncated}, on an object; a list ends with
 * an item that holds only that, so a script never takes the rest for all there is) and in a plain line after it, with the call that reads the rest. {@code events} keeps its cursor true: {@code next} becomes
 * the last kept event's seq, so reading on from it misses nothing (a page of the latest events keeps its end instead).
 * Pure.
 */
public final class ResultBudget {
    /** Characters of a result's JSON when a tool sets no budget of its own (about 5,000 tokens). */
    static final int DEFAULT = 20_000;
    /** The largest budget any tool may have, about 20,000 tokens: under Claude Code's 25,000-token cap, which holds for
     * every tool that declares no size of its own ({@link Tools#LONG_RESULTS}). */
    static final int MAX = 80_000;
    /** Budgets by bridge method, where the default is too small for the work (a box read to build from, a note), or too
     * large for its use (game 29.12: 16 pages of events filled 30,000 characters and were a third of all that events cost,
     * only 2 were read on; a list of 50 finished jobs was more than half of what jobs cost). Bots are listed to know who is
     * there, about 200 characters each: room for some 220 of them, near the most that needs no declared size. */
    static final Map<String, Integer> BUDGETS = Map.of("blocks", 60_000, "file", 30_000, "history", 40_000, "rules", 30_000,
            "pack", 60_000, "client", 60_000, "events", 12_000, "jobs", 3_000, "map", 40_000, "bots", 48_000);
    /** What a job answered stays with it: it is read again, and the work with its effects is never run again for it. */
    private static final String JOB_WHOLE = "do not run it again; in a script gm.call('job', [id: <its id>]) reads the whole answer, to pick from or write to a file";
    /** A command may have changed something: a long answer is read where only what is needed of it comes back. */
    private static final String COMMAND_READ = "it has run, do not repeat what changes something; a command that only reads goes in a script, gm.command('...') answers it whole there, and return what you need";
    /** How to read what a cut left out, by bridge method, beside reading the whole answer ({@link Answers}). */
    static final Map<String, String> REST = Map.ofEntries(
            Map.entry("events", "read on with events {after: next} (next is the last event shown)"),
            Map.entry("blocks", "read a smaller box (from, to)"),
            Map.entry("history", "ask for a smaller box or a shorter time (next would skip what was cut)"),
            Map.entry("entities", "narrow it: type, a smaller radius or box, fewer fields"),
            Map.entry("client", "in a script gm.call('file', [action: 'read', path: 'client/<name>']) reads it whole"),
            Map.entry("file", "file list a deeper path, or file search {path, query}"),
            Map.entry("bots", "in a script gm.call('bot', [action: 'list']) has every one; bot {action: \"state\", name} tells of one"),
            Map.entry("jobs", "job {id} reads one job, scope {action: \"list\"} names every running one"),
            Map.entry("pack", "in a script gm.call('file', [action: 'read', path: 'packs/<name>']) reads it whole; writing with keep: true needs no read"),
            Map.entry("rules", "rule {action: \"list\", query} lists the rules whose name holds query"),
            Map.entry("status", "status {detail: [one section]} reads one part"),
            Map.entry("script", JOB_WHOLE), Map.entry("job", JOB_WHOLE),
            Map.entry("command", COMMAND_READ), Map.entry("function", COMMAND_READ));
    static final String NARROW = "narrow the call (its filters, a smaller area or limit) to see the rest";
    /** For work with effects: never told to run again for its answer. */
    static final String DONE = "it is done, do not repeat it; read what you need of what it did";
    private static final int MAX_CUTS = 8;
    /** A file read is sent whole up to this much JSON: the longest part of a text, whose line breaks and quotes JSON doubles. */
    static final int WHOLE_FILE = 2 * FileTree.PART_CHARS + 1_000;
    /** What a result may hold beside its JSON: the summary line and the note about a cut. */
    static final int SPARE = 1_000;

    private ResultBudget() {}

    /** The budget of a bridge method's result, in characters of compact JSON. */
    public static int budget(String method) {
        return BUDGETS.getOrDefault(method, DEFAULT);
    }

    /**
     * A result within its budget: the result as kept (a page's summary line is made from it, so it names the kept cursor and
     * counts; a list's from the whole list), its JSON text, and the plain line saying what was cut and how to read it (or null).
     */
    record Fitted(JsonElement result, String json, String note) {}

    static Fitted fit(String method, JsonElement result) {
        return fit(method, result, json -> null);
    }

    /** {@code keep}: keeps the whole answer when it is cut, and says at which path of the file tree (null: not kept). */
    static Fitted fit(String method, JsonElement result, UnaryOperator<String> keep) {
        Fitted f = within(method, result, keep);
        if (!method.equals("events") || !(f.result() instanceof JsonObject page) || !(page.get("events") instanceof JsonArray)) return f;
        JsonObject once = page.deepCopy();
        if (sayPeopleOnce(once.getAsJsonArray("events"))) once.addProperty(SAID_ONCE, true);
        return new Fitted(once, bounded(Bridge.GSON.toJson(once), budget(method)), f.note());
    }

    /** What says who a player is, on every event of theirs. */
    private static final List<String> PERSON = List.of("source", "uuid", "verified", "lang");

    /** Set on a page some of whose events leave out {@link #PERSON}: the summary line then says how to read them. */
    static final String SAID_ONCE = "people_once";

    /** An event leaves out who its player is where the last one of its type by the same player says just that; whether any does. */
    private static boolean sayPeopleOnce(JsonArray events) {
        boolean any = false;
        Map<String, JsonObject> said = new HashMap<>();
        for (JsonElement e : events) {
            if (!(e instanceof JsonObject event) || !event.has("player")) continue;
            JsonObject who = new JsonObject();
            for (String k : PERSON) if (event.has(k)) who.add(k, event.get(k));
            if (who.equals(said.put(event.get("type") + " " + event.get("player"), who)) && !who.isEmpty()) {
                PERSON.forEach(event::remove);
                any = true;
            }
        }
        return any;
    }

    /** The text itself is cut where cutting its parts was not enough. */
    private static String bounded(String json, int budget) {
        return json.length() > budget ? json.substring(0, budget) + "…" : json;
    }

    private static Fitted within(String method, JsonElement result, UnaryOperator<String> keep) {
        String json = Bridge.GSON.toJson(result);
        int budget = budget(method);
        if (json.length() <= budget) return new Fitted(result, json, null);
        // A file's text comes whole: a cut text written back with its version would lose its end.
        if (wholeFile(method, result)) return json.length() <= WHOLE_FILE ? new Fitted(result, json, null) : longFile((JsonObject) result, json, keep);
        String hint = newest(result) ? "name fewer streams, or read on from a cursor with events {after}" : REST.get(method);
        String path = keep.apply(json);
        String whole = path == null ? null : wholeAt(path);
        String rest = whole != null ? hint == null ? whole : hint + "; or " + whole : hint != null ? hint
                : ua.zentix.almighty.policy.Methods.readOnly(method, new JsonObject()) ? NARROW : DONE;
        return cut(method, result.deepCopy(), json.length(), budget, new StringBuilder(), rest);
    }

    private static String wholeAt(String kept) {
        return "file {action: \"read\", path: \"" + kept + "\"} reads the whole answer, for " + Answers.KEEP_MS / 60_000 + " minutes (with the for of this call)";
    }

    /**
     * A file over {@link #WHOLE_FILE} goes without its version, so that nothing is written back from a part of it: a
     * datapack as the list of its files, which are read one by one; any other owner's table as its start; every other
     * file as its first part, read on by {@code offset}.
     */
    private static Fitted longFile(JsonObject result, String json, UnaryOperator<String> keep) {
        int whole = json.length();
        JsonObject r = result.deepCopy();
        String path = r.has("path") ? r.get("path").getAsString() : "";
        if (r.has("chars") || !FileTree.table(path)) return firstPart(r, path);
        r.remove("version");
        String kept = keep.apply(json);
        String script = "a script reads it whole: gm.call('file', [action: 'read', path: '" + path + "'])" + (kept == null ? "" : "; or " + wholeAt(kept));
        JsonArray files = path.startsWith(DataPacks.DIR) ? packFiles(r.get("text").getAsString()) : null;
        if (files == null) return cut("file", r, whole, budget("file"), new StringBuilder(), script);
        StringBuilder cut = new StringBuilder("text: left out, its files are listed");
        r.remove("text");
        r.add("files", files);
        return cut("file", r, whole, WHOLE_FILE, cut, "file {action: \"read\", path: \"" + path + "/<path of a file>\"} reads one file; " + script);
    }

    /** The beginning of a file's text, or of a part of it that JSON made too long, as {@link FileTree#part} answers one. */
    private static Fitted firstPart(JsonObject r, String path) {
        String text = r.get("text").getAsString();
        int all = r.has("chars") ? r.get("chars").getAsInt() : text.length();
        int start = (r.has("next_offset") ? r.get("next_offset").getAsInt() : all) - text.length();
        // The version of a whole file; a part of a datapack has its pack's.
        if (!r.has("chars")) r.remove("version");
        r.addProperty("chars", all);
        String json;
        int end = Math.min(text.length(), FileTree.PART_CHARS);
        while (true) {
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            r.addProperty("text", text.substring(0, end));
            r.addProperty("next_offset", start + end);
            json = Bridge.GSON.toJson(r);
            if (json.length() <= WHOLE_FILE) break;
            end = end * 3 / 4;
        }
        return new Fitted(r, json, "Characters " + start + " to " + (start + end) + " of " + all + "; read on: file {action: \"read\", path: \"" + path
                + "\", offset: " + (start + end) + "}; a script reads it whole: gm.call('file', [action: 'read', path: '" + path + "']).");
    }

    /** The files of a datapack's document with their sizes; null when it is no such document. */
    private static JsonArray packFiles(String text) {
        try {
            if (!(JsonParser.parseString(text) instanceof JsonObject pack) || !(pack.get("files") instanceof JsonObject files)) return null;
            JsonArray out = new JsonArray();
            for (var f : files.entrySet()) {
                JsonObject o = new JsonObject();
                o.addProperty("path", f.getKey());
                o.addProperty("chars", f.getValue().getAsString().length());
                out.add(o);
            }
            return out;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** {@code r} (changed in place) within {@code budget}: {@code cut} says what is gone already, {@code rest} how to read it. */
    private static Fitted cut(String method, JsonElement r, int whole, int budget, StringBuilder cut, String rest) {
        // What says the cut has its room, or the text of the JSON would be cut for it.
        int room = budget - Bridge.GSON.toJson(rest).length();
        for (int i = 0; i < MAX_CUTS && Bridge.GSON.toJson(r).length() > room; i++) {
            Largest big = largest(r, null, null, -1, null);
            if (big == null || !shrink(r, big, room, cut)) break;
        }
        if (method.equals("events") && !newest(r)) keepCursor(r);
        String note = "Truncated to " + budget + " of " + whole + " characters (" + cut + "); for the rest: " + rest + ".";
        JsonObject t = new JsonObject();
        t.addProperty("cut", cut.toString());
        t.addProperty("rest", rest);
        if (r instanceof JsonObject o) {
            o.add("truncated", t);
        } else if (r instanceof JsonArray list) {
            JsonObject end = new JsonObject();
            end.add("truncated", t);
            list.add(end);
        }
        // A result of many mid-sized parts may still be over; the note says so.
        String json = bounded(Bridge.GSON.toJson(r), budget);
        return new Fitted(r, json, note);
    }

    private static boolean wholeFile(String method, JsonElement result) {
        return method.equals("file") && result instanceof JsonObject o && o.has("text") && (o.has("version") || o.has("chars"));
    }

    /** The largest array or string in the result: its parent and its place there. */
    private record Largest(JsonElement parent, String key, int index, int size, String path) {}

    private static Largest largest(JsonElement e, JsonElement parent, String key, int index, String path) {
        Largest best = null;
        // An array of one item is no candidate: the cut goes inside that item.
        if (parent != null && ((e.isJsonArray() && e.getAsJsonArray().size() > 1) || (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()))) {
            best = new Largest(parent, key, index, Bridge.GSON.toJson(e).length(), path);
        }
        if (e instanceof JsonObject o) {
            for (Map.Entry<String, JsonElement> m : o.entrySet()) {
                Largest l = largest(m.getValue(), o, m.getKey(), -1, path == null ? m.getKey() : path + "." + m.getKey());
                if (l != null && (best == null || l.size() > best.size())) best = l;
            }
        } else if (e instanceof JsonArray a) {
            for (int i = 0; i < a.size(); i++) {
                Largest l = largest(a.get(i), a, null, i, (path == null ? "" : path) + "[" + i + "]");
                if (l != null && (best == null || l.size() > best.size() * 2)) best = l;
            }
        }
        // A top-level array is cut as itself.
        if (parent == null && e.isJsonArray() && e.getAsJsonArray().size() > 1 && (best == null || best.size() * 2 < Bridge.GSON.toJson(e).length())) {
            best = new Largest(null, null, -1, Bridge.GSON.toJson(e).length(), "result");
        }
        return best;
    }

    /** Cut the largest part so the whole fits (an array keeps at least one item: a later cut goes inside it). */
    private static boolean shrink(JsonElement root, Largest big, int budget, StringBuilder cut) {
        JsonElement target = big.parent() == null ? root : big.key() != null ? ((JsonObject) big.parent()).get(big.key())
                : ((JsonArray) big.parent()).get(big.index());
        int over = Bridge.GSON.toJson(root).length() - budget;
        if (target instanceof JsonArray a) {
            int n = a.size();
            if (n <= 1) return false;
            boolean newest = newest(root) && a == ((JsonObject) root).get("events");
            int lo = 1, hi = n - 1;
            JsonArray all = a.deepCopy();
            while (lo < hi) {
                int mid = (lo + hi + 1) / 2;
                keep(a, all, mid, newest);
                if (Bridge.GSON.toJson(root).length() <= budget - 200) lo = mid;
                else hi = mid - 1;
            }
            keep(a, all, newest ? n : lo, newest);
            if (newest) leaveOutEarlier((JsonObject) root, a, n - lo);
            note(cut, big.path() + ": " + (newest ? "the last " : "") + lo + " of " + n + " items");
            return true;
        }
        String s = target.getAsString();
        int keep = Math.max(0, s.length() - over - 200);
        if (keep >= s.length()) return false;
        JsonPrimitive shorter = new JsonPrimitive(s.substring(0, keep) + "…");
        if (big.key() != null) ((JsonObject) big.parent()).add(big.key(), shorter);
        else ((JsonArray) big.parent()).set(big.index(), shorter);
        note(cut, big.path() + ": " + keep + " of " + s.length() + " characters");
        return true;
    }

    /** {@code count} items of {@code all}: the first ones, or the last ones of a page that is the newest anyway. */
    private static void keep(JsonArray a, JsonArray all, int count, boolean newest) {
        a.asList().clear();
        int from = newest ? all.size() - count : 0;
        for (int i = from; i < from + count; i++) a.add(all.get(i));
    }

    private static void note(StringBuilder cut, String what) {
        if (!cut.isEmpty()) cut.append("; ");
        cut.append(what);
    }

    /** A page of the latest events (read without a cursor): what a cut leaves out is its oldest part, counted in {@code earlier}. */
    private static boolean newest(JsonElement r) {
        return r instanceof JsonObject page && page.has("earlier") && page.get("events") instanceof JsonArray;
    }

    /** On a page of the latest events: the cursor from which the first left-out line to the game master is read. */
    public static final String LINES_AFTER = "earlier_lines_after";

    /** Take the {@code count} oldest events off a page of the latest ones: counted, and a line to the game master among them never silently. */
    public static void leaveOutEarlier(JsonObject page, JsonArray events, int count) {
        List<JsonElement> left = events.asList().subList(0, count);
        for (JsonElement e : left) {
            if (page.has(LINES_AFTER)) break;
            JsonObject o = e.getAsJsonObject();
            if (o.get("addressed") instanceof JsonPrimitive p && p.getAsBoolean()) page.addProperty(LINES_AFTER, o.get("seq").getAsLong() - 1);
        }
        page.addProperty("earlier", page.get("earlier").getAsInt() + count);
        left.clear();
    }

    /** A cut page of events: {@code next} is the last kept event's seq, so reading on from it misses nothing. */
    private static void keepCursor(JsonElement r) {
        if (!(r instanceof JsonObject page) || !(page.get("events") instanceof JsonArray events) || events.isEmpty()) return;
        if (events.get(events.size() - 1) instanceof JsonObject last && last.has("seq")) page.add("next", last.get("seq"));
    }
}
