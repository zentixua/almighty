package ua.zentix.almighty.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One plain line in front of a tool result's JSON, so the model reads the outcome before the dump (Anthropic's
 * "Writing effective tools for agents": return high-signal, readable context first). The JSON stays whole beside it,
 * in its own content block: agents that read fields keep working.
 * <p>
 * A summary only restates fields of the result; it never adds facts, and a result it does not recognise gets none
 * (null). It never throws: a malformed result just has no line.
 */
final class Brief {
    private Brief() {}

    static String of(String method, JsonElement result) {
        try {
            return switch (method) {
                case "status" -> status(result.getAsJsonObject());
                case "player" -> player(result.getAsJsonObject());
                case "events" -> events(result.getAsJsonObject());
                case "command" -> commands(result.getAsJsonArray());
                case "function" -> function(result.getAsJsonObject());
                case "entities" -> entities(result.getAsJsonObject());
                case "job", "build", "undo", "cancel", "area.prepare", "map", "look", "see" -> job(result);
                case "jobs", "rules", "bots", "areas", "changes" -> count(method, result);
                case "memory.share" -> result.getAsJsonObject().has("result") ? str(result.getAsJsonObject(), "result") : null;
                default -> null;
            };
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String status(JsonObject s) {
        StringBuilder out = new StringBuilder("Server: ");
        JsonArray players = arr(s, "players");
        out.append(players == null ? 0 : players.size()).append(players != null && players.size() == 1 ? " player online" : " players online");
        if (players != null && !players.isEmpty()) out.append(" (").append(names(players, 8)).append(")");
        if (s.has("tps")) out.append(", ").append(num(s, "tps")).append(" TPS, mspt ").append(num(s, "mspt"));
        JsonObject gm = obj(s, "gm");
        if (gm != null) {
            out.append("; your work: jobs running ").append(num(gm, "jobs")).append(", chunks held ").append(num(gm, "chunks_held"));
            if (gm.has("lag_guard") && gm.get("lag_guard").getAsBoolean()) out.append(", LAG GUARD ON (budget cut)");
            if (gm.has("paused")) out.append(", paused: ").append(gm.get("paused").isJsonPrimitive() ? gm.get("paused").getAsString() : gm.get("paused").toString());
        }
        JsonObject conn = obj(s, "connection");
        JsonArray problems = conn == null ? null : arr(conn, "problems");
        if (problems != null && !problems.isEmpty()) {
            out.append("; ").append(problems.size()).append(problems.size() == 1 ? " setup problem" : " setup problems")
                    .append(" in connection.problems (tell the owner)");
        }
        if (s.has("setup")) out.append("; SETUP NOT DONE: ").append(str(obj(s, "setup"), "hint"));
        return out.append('.').toString();
    }

    private static String player(JsonObject p) {
        StringBuilder out = new StringBuilder(str(p, "name"));
        if (p.has("dead")) out.append(" (dead)");
        out.append(" in ").append(str(p, "dimension"));
        JsonArray pos = arr(p, "pos");
        if (pos != null && pos.size() == 3) {
            out.append(" at ").append(String.format(Locale.ROOT, "%.0f %.0f %.0f", pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble()));
        }
        out.append(", ").append(str(p, "gamemode")).append(", health ").append(num(p, "health")).append(", food ").append(num(p, "food"));
        if (p.has("vehicle")) out.append(", riding ").append(str(p, "vehicle"));
        return out.append('.').toString();
    }

    private static String events(JsonObject page) {
        JsonArray events = arr(page, "events");
        int n = events == null ? 0 : events.size();
        StringBuilder out = new StringBuilder();
        if (n == 0) out.append("No new events");
        else {
            Map<String, Integer> types = new LinkedHashMap<>();
            int addressed = 0;
            for (JsonElement e : events) {
                JsonObject o = e.getAsJsonObject();
                types.merge(o.has("type") ? o.get("type").getAsString() : "?", 1, Integer::sum);
                if (o.has("addressed") && o.get("addressed").isJsonPrimitive() && o.get("addressed").getAsBoolean()) addressed++;
            }
            out.append(n).append(n == 1 ? " event (" : " events (").append(tally(types)).append(")");
            if (addressed > 0) out.append("; ").append(addressed).append(" addressed to an agent: check its agent field and ticket");
        }
        out.append("; next after = ").append(num(page, "next"));
        if (page.has("dropped") && page.get("dropped").getAsLong() > 0) out.append("; ").append(num(page, "dropped")).append(" older events were dropped");
        JsonObject norms = obj(page, "norms");
        if (norms != null) out.append(norms.has("set") && norms.get("set").getAsBoolean() ? "; house norms beside them (norms)" : "; no house norms yet");
        if (page.has("setup")) out.append("; SETUP NOT DONE: ").append(str(obj(page, "setup"), "hint"));
        return out.append('.').toString();
    }

    private static String commands(JsonArray results) {
        int failed = 0;
        String first = null;
        for (JsonElement e : results) {
            JsonObject r = e.getAsJsonObject();
            if (r.has("ok") && !r.get("ok").getAsBoolean()) {
                failed++;
                if (first == null) first = str(r, "command");
            }
        }
        String blast = has(results, "explosions") ? explosions(first(results, "explosions")) : "";
        if (failed == 0) return (results.size() == 1 ? "The command ran." : "All " + results.size() + " commands ran.") + blast;
        return failed + " of " + results.size() + (results.size() == 1 ? " command" : " commands") + " failed (first: " + clip(first, 60)
                + "); see errors" + (has(results, "needs_level") ? " and needs_level" : "") + "." + blast;
    }

    /**
     * Feedback F8a, answered by F8: an explosive command's damage is journaled with its change, so the requester can
     * be told once that it can be undone, and how far that reaches.
     */
    static String explosions(JsonObject e) {
        if (e == null || !e.has("undo") || !e.get("undo").getAsBoolean()) return " Explosion damage from it cannot be undone.";
        return " Its explosion damage within " + e.get("within").getAsInt() + " blocks over the next " + e.get("seconds").getAsInt() / 60
                + " minutes is part of this change: undo reverts it.";
    }

    private static JsonObject first(JsonArray results, String key) {
        for (JsonElement e : results) {
            if (e.isJsonObject() && e.getAsJsonObject().has(key)) return obj(e.getAsJsonObject(), key);
        }
        return null;
    }

    private static String function(JsonObject f) {
        boolean ok = !f.has("ok") || f.get("ok").getAsBoolean();
        String blast = f.has("explosions") ? explosions(obj(f, "explosions")) : "";
        return (ok ? "The function ran (" + str(f, "function") + ")." : "The function failed (" + str(f, "function") + "); see errors.") + blast;
    }

    private static String entities(JsonObject r) {
        JsonObject counts = obj(r, "by_type");
        if (counts == null || !r.has("total")) return null;
        long total = r.get("total").getAsLong();
        Map<String, Integer> types = new LinkedHashMap<>();
        for (var e : counts.entrySet()) types.put(e.getKey().replace("minecraft:", ""), e.getValue().getAsInt());
        if (total == 0) return "No entities there (loaded places only).";
        return total + (total == 1 ? " entity: " : " entities: ") + tally(types) + ".";
    }

    /** A job's description (build, undo, views, area preparation): its id and state. */
    private static String job(JsonElement result) {
        if (!result.isJsonObject()) return null;
        JsonObject j = result.getAsJsonObject();
        if (!j.has("state") || !j.has("id")) return null;
        String state = str(j, "state");
        StringBuilder out = new StringBuilder();
        out.append(j.has("kind") ? str(j, "kind") : "Job").append(" job ").append(num(j, "id")).append(": ").append(state);
        if (j.has("error")) out.append(" - ").append(clip(str(j, "error"), 120));
        if (j.has("change")) out.append("; change ").append(num(j, "change"));
        if (state.equals("running") || state.equals("waiting")) {
            out.append("; still going: job {id: ").append(num(j, "id")).append(", wait: 30}");
        }
        return out.append('.').toString();
    }

    private static String count(String method, JsonElement result) {
        if (!result.isJsonArray()) return null;
        JsonArray list = result.getAsJsonArray();
        String what = switch (method) {
            case "rules" -> "rule";
            case "bots" -> "bot";
            case "areas" -> "held area";
            case "changes" -> "change";
            default -> "job";
        };
        String line = list.size() + " " + what + (list.size() == 1 ? "" : "s");
        if (method.equals("jobs")) {
            int running = 0;
            for (JsonElement e : list) {
                String state = e.isJsonObject() ? str(e.getAsJsonObject(), "state") : "";
                if (state.equals("running") || state.equals("waiting")) running++;
            }
            line += " (" + running + " running, the rest finished)";
        }
        return line + ".";
    }

    private static boolean has(JsonArray results, String key) {
        for (JsonElement e : results) if (e.isJsonObject() && e.getAsJsonObject().has(key)) return true;
        return false;
    }

    private static String tally(Map<String, Integer> types) {
        List<String> parts = new ArrayList<>();
        types.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(6)
                .forEach(e -> parts.add(e.getValue() + " " + e.getKey()));
        if (types.size() > 6) parts.add("…");
        return String.join(", ", parts);
    }

    private static String names(JsonArray players, int max) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < players.size() && i < max; i++) out.add(players.get(i).getAsString());
        if (players.size() > max) out.add("…");
        return String.join(", ", out);
    }

    private static String clip(String s, int max) {
        if (s == null) return "?";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private static JsonObject obj(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonObject() ? o.getAsJsonObject(k) : null;
    }

    private static JsonArray arr(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : null;
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "?";
    }

    private static String num(JsonObject o, String k) {
        if (!o.has(k) || !o.get(k).isJsonPrimitive()) return "?";
        double d = o.get(k).getAsDouble();
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : String.format(Locale.ROOT, "%.1f", d);
    }
}
