package ua.zentix.almighty.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.Map;

/**
 * Each tool result's size budget, enforced in one place for every tool (06.12 P4: a session's context grew from 31 k
 * to 292 k tokens on tool results). Anthropic's "Writing effective tools for agents" asks for truncation with sensible
 * defaults and a way to the rest, and Claude Code cuts a tool response at 25,000 tokens: a budget here stays well below
 * that, so the model reads a cut it can act on instead of the client's blind one. A tool that may answer over 50,000
 * characters also declares it ({@link Tools#LONG_RESULTS}).
 * <p>
 * Results are serialised compactly (no pretty printing: indentation alone was a large share of nested results). A
 * result over its budget keeps its shape: the largest array keeps as many leading items as fit (the largest string
 * is cut where no array is), repeatedly, and the cut is said in the JSON ({@code truncated}, on an object) and in a
 * plain line after it, with the call that reads the rest. {@code events} keeps its cursor true: {@code next} becomes
 * the last kept event's seq, so reading on from it misses nothing. Pure.
 */
public final class ResultBudget {
    /** Serialised results: compact, as the model reads them. */
    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    /** Characters of a result's JSON when a tool sets no budget of its own (about 5,000 tokens). */
    static final int DEFAULT = 20_000;
    /** The largest budget any tool may have: Claude Code's 25,000-token cap at about 4 characters a token, with room. */
    static final int MAX = 80_000;
    /** Budgets by bridge method, where the default is too small for the work (a box read to build from, a note). */
    static final Map<String, Integer> BUDGETS = Map.of("blocks", 60_000, "file", 30_000, "events", 30_000, "history", 40_000, "rules", 30_000,
            "pack", 60_000);
    /** How to read what a cut left out, by bridge method; others get {@link #NARROW}. */
    static final Map<String, String> REST = Map.of(
            "events", "read on with events {after: next} (next is the last event shown)",
            "blocks", "read a smaller box (start, end)",
            "history", "ask for a smaller box or a shorter time (next would skip what was cut)",
            "entities", "narrow it: type, a smaller radius or box, or limit",
            "file", "file list a deeper path, or file search {path, query}",
            "jobs", "job {id} reads one job",
            "pack", "in a script gm.call('file', [action: 'read', path: 'packs/<name>']) reads it whole; writing with keep: true needs no read",
            "rules", "rule {action: \"list\", query} lists the rules whose name holds query",
            "status", "status {detail: [one section]} reads one part");
    static final String NARROW = "narrow the call (its filters, a smaller area or limit) to see the rest";
    private static final int MAX_CUTS = 8;

    private ResultBudget() {}

    /** The budget of a bridge method's result, in characters of compact JSON. */
    public static int budget(String method) {
        return BUDGETS.getOrDefault(method, DEFAULT);
    }

    /**
     * A result within its budget: the result as kept (the summary line is made from it, so it names the kept cursor and
     * counts), its JSON text, and the plain line saying what was cut and how to read it (or null).
     */
    record Fitted(JsonElement result, String json, String note) {}

    static Fitted fit(String method, JsonElement result) {
        String json = GSON.toJson(result);
        int budget = budget(method);
        // A file's text comes whole: it is bounded where it is written (FileTree.MAX_CHARS), and a cut text written back
        // with its version would lose its end; file read has no range to read the rest with.
        if (json.length() <= budget || wholeFile(method, result)) return new Fitted(result, json, null);
        int whole = json.length();
        JsonElement r = result.deepCopy();
        StringBuilder cut = new StringBuilder();
        for (int i = 0; i < MAX_CUTS && GSON.toJson(r).length() > budget; i++) {
            Largest big = largest(r, null, null, -1, null);
            if (big == null || !shrink(r, big, budget, cut)) break;
        }
        if (method.equals("events")) keepCursor(r);
        String rest = REST.getOrDefault(method, NARROW);
        String note = "Truncated to " + budget + " of " + whole + " characters (" + cut + "); for the rest: " + rest + ".";
        if (r instanceof JsonObject o) {
            JsonObject t = new JsonObject();
            t.addProperty("cut", cut.toString());
            t.addProperty("rest", rest);
            o.add("truncated", t);
        }
        json = GSON.toJson(r);
        // Still over (a result of many mid-sized parts): the text itself is cut; the note says so.
        if (json.length() > budget) json = json.substring(0, budget) + "…";
        return new Fitted(r, json, note);
    }

    private static boolean wholeFile(String method, JsonElement result) {
        return method.equals("file") && result instanceof JsonObject o && o.has("text") && o.has("version");
    }

    /** The largest array or string in the result: its parent and its place there. */
    private record Largest(JsonElement parent, String key, int index, int size, String path) {}

    private static Largest largest(JsonElement e, JsonElement parent, String key, int index, String path) {
        Largest best = null;
        // An array of one item is no candidate: the cut goes inside that item.
        if (parent != null && ((e.isJsonArray() && e.getAsJsonArray().size() > 1) || (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()))) {
            best = new Largest(parent, key, index, GSON.toJson(e).length(), path);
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
        if (parent == null && e.isJsonArray() && e.getAsJsonArray().size() > 1 && (best == null || best.size() * 2 < GSON.toJson(e).length())) {
            best = new Largest(null, null, -1, GSON.toJson(e).length(), "result");
        }
        return best;
    }

    /** Cut the largest part so the whole fits (an array keeps at least one item: a later cut goes inside it). */
    private static boolean shrink(JsonElement root, Largest big, int budget, StringBuilder cut) {
        JsonElement target = big.parent() == null ? root : big.key() != null ? ((JsonObject) big.parent()).get(big.key())
                : ((JsonArray) big.parent()).get(big.index());
        int over = GSON.toJson(root).length() - budget;
        if (target instanceof JsonArray a) {
            int n = a.size();
            if (n <= 1) return false;
            int lo = 1, hi = n - 1;
            JsonArray all = a.deepCopy();
            while (lo < hi) {
                int mid = (lo + hi + 1) / 2;
                keep(a, all, mid);
                if (GSON.toJson(root).length() <= budget - 200) lo = mid;
                else hi = mid - 1;
            }
            keep(a, all, lo);
            note(cut, big.path() + ": " + lo + " of " + n + " items");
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

    private static void keep(JsonArray a, JsonArray all, int count) {
        while (a.size() > 0) a.remove(a.size() - 1);
        for (int i = 0; i < count; i++) a.add(all.get(i));
    }

    private static void note(StringBuilder cut, String what) {
        if (!cut.isEmpty()) cut.append("; ");
        cut.append(what);
    }

    /** A cut page of events: {@code next} is the last kept event's seq, so reading on from it misses nothing. */
    private static void keepCursor(JsonElement r) {
        if (!(r instanceof JsonObject page) || !(page.get("events") instanceof JsonArray events) || events.isEmpty()) return;
        if (events.get(events.size() - 1) instanceof JsonObject last && last.has("seq")) page.add("next", last.get("seq"));
    }
}
