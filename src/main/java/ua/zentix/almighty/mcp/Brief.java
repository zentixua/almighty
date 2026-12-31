package ua.zentix.almighty.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.platform.PlainText;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static ua.zentix.almighty.platform.JsonFields.array;
import static ua.zentix.almighty.platform.JsonFields.object;
import static ua.zentix.almighty.platform.JsonFields.string;

/**
 * One plain line in front of a tool result's JSON, so the model reads the outcome before the dump (Anthropic's
 * "Writing effective tools for agents": return high-signal, readable context first). The JSON stays whole beside it,
 * in its own content block: agents that read fields keep working.
 * <p>
 * A summary only restates fields of the result; it never adds facts, and a result it does not recognise gets none
 * (null). It never throws: a malformed result just has no line.
 */
final class Brief {
    /** The hint itself stands in the result; here only that there is one. */
    private static final String SETUP = "; SETUP NOT DONE (setup.hint says what to do)";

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
                case "event.types" -> types(result.getAsJsonObject());
                case "history" -> history(result.getAsJsonObject());
                case "job", "build", "undo", "cancel", "area.prepare", "map", "look", "see" -> job(result);
                case "jobs", "rules", "bots", "areas", "changes" -> count(method, result);
                case "client" -> result.getAsJsonObject().has("running") ? client(result.getAsJsonObject()) : null;
                default -> null;
            };
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String status(JsonObject s) {
        StringBuilder out = new StringBuilder("Server: ");
        JsonArray players = array(s, "players");
        out.append(players == null ? 0 : players.size()).append(players != null && players.size() == 1 ? " player online" : " players online");
        if (players != null && !players.isEmpty()) out.append(" (").append(names(players, 8)).append(")");
        if (s.has("tps")) out.append(", ").append(num(s, "tps")).append(" TPS, mspt ").append(num(s, "mspt"));
        JsonObject gm = object(s, "gm");
        if (gm != null) {
            out.append("; your work: jobs running ").append(num(gm, "jobs")).append(", chunks held ").append(num(gm, "chunks_held"));
            if (gm.has("paused")) out.append(", paused: ").append(gm.get("paused").isJsonPrimitive() ? gm.get("paused").getAsString() : gm.get("paused").toString());
        }
        JsonObject conn = object(s, "connection");
        JsonArray problems = conn == null ? null : array(conn, "problems");
        if (problems != null && !problems.isEmpty()) {
            out.append("; ").append(problems.size()).append(problems.size() == 1 ? " setup problem" : " setup problems")
                    .append(" in connection.problems (tell the owner)");
        }
        if (s.has("setup")) out.append(SETUP);
        return out.append('.').toString();
    }

    /** Who runs a program and who does not: nobody left out reads as success. */
    private static String client(JsonObject r) {
        StringBuilder out = new StringBuilder("client/" + string(r, "name", "?")).append(": runs for ").append(array(r, "running").isEmpty() ? "nobody" : names(array(r, "running"), 20));
        JsonArray failed = array(r, "failed"), without = array(r, "without");
        if (failed != null && !failed.isEmpty()) out.append("; not for ").append(failed.size()).append(" (failed says why)");
        if (r.has("notes")) out.append("; a key is not heard (notes says which)");
        JsonArray unseen = array(r, "not_shown");
        if (unseen != null && !unseen.isEmpty()) out.append("; NOT ALL SHOWN to ").append(unseen.size()).append(" (not_shown says why)");
        if (array(r, "hidden") instanceof JsonArray hidden && !hidden.isEmpty()) out.append("; page hidden until it calls page.window(), hud() or world(): ").append(names(hidden, 20));
        if (without != null && !without.isEmpty()) out.append("; no client part: ").append(names(without, 20));
        if (r.has("held")) out.append("; held: ").append(string(r, "held", "?"));
        return out.append('.').toString();
    }

    private static String player(JsonObject p) {
        StringBuilder out = new StringBuilder(string(p, "name", "?"));
        if (p.has("dead")) out.append(" (dead)");
        out.append(" in ").append(string(p, "dimension", "?"));
        JsonArray pos = array(p, "pos");
        if (pos != null && pos.size() == 3) {
            out.append(" at ").append(String.format(Locale.ROOT, "%.0f %.0f %.0f", pos.get(0).getAsDouble(), pos.get(1).getAsDouble(), pos.get(2).getAsDouble()));
        }
        out.append(", ").append(string(p, "gamemode", "?")).append(", health ").append(num(p, "health")).append(", food ").append(num(p, "food"));
        if (p.has("vehicle")) out.append(", riding ").append(string(p, "vehicle", "?"));
        return out.append('.').toString();
    }

    private static String events(JsonObject page) {
        JsonArray events = array(page, "events");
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
            if (addressed > 0) out.append("; ").append(addressed).append(" addressed to the game master (on player/<p> each names its agent, its mind when a mind took it, and its ticket unless a bot spoke; chat copies carry neither)");
        }
        if (page.has("earlier") && page.get("earlier").getAsInt() > 0) out.append("; the latest ones, ").append(num(page, "earlier")).append(" earlier left out (after reads from a cursor, 0 from the start)");
        if (page.has(ResultBudget.LINES_AFTER)) out.append(", LINES TO THE GAME MASTER AMONG THEM: events {after: ").append(num(page, ResultBudget.LINES_AFTER)).append("}");
        if (page.has(ResultBudget.SAID_ONCE)) out.append("; an event without source, uuid, verified and lang has those of that player's last one of its type with them");
        out.append("; next after = ").append(num(page, "next"));
        if (page.has("dropped") && page.get("dropped").getAsLong() > 0) out.append("; ").append(num(page, "dropped")).append(" events of any stream were dropped before this read");
        JsonObject norms = object(page, "norms");
        if (norms != null) out.append(norms.has("set") && norms.get("set").getAsBoolean() ? "; house norms beside them (norms)" : "; no house norms yet");
        if (page.has("setup")) out.append(SETUP);
        return out.append('.').toString();
    }

    private static String commands(JsonArray results) {
        int failed = 0;
        int idle = 0;    // an execute whose condition matched nothing (CommandRunner: ran false)
        int silent = 0;  // no error and no answer: a mod may refuse later, in the player's own chat
        String first = null;
        for (JsonElement e : results) {
            JsonObject r = e.getAsJsonObject();
            if (r.has("ok") && !r.get("ok").getAsBoolean()) {
                failed++;
                if (first == null) first = string(r, "command", "?");
            } else if (r.has("ran") && !r.get("ran").getAsBoolean()) idle++;
            else if (!r.has("output") && !r.has("plain")) silent++;
        }
        if (failed == 0) {
            int all = results.size();
            if (idle == all) return all == 1 ? "Nothing ran: the command's condition matched nothing." : "Nothing ran: no command's condition matched.";
            String ran = all == 1 ? "The command ran" : idle > 0 ? (all - idle) + " of " + all + " commands ran (the others' conditions matched nothing)" : "All " + all + " commands ran";
            if (silent == 0) return ran + ".";
            return ran + (all == 1 ? ", but" : "; " + silent) + " said nothing back: check the effect before you call it done"
                    + " (a mod may answer the player later, in their own chat).";
        }
        return failed + " of " + results.size() + (results.size() == 1 ? " command" : " commands") + " failed (first: " + PlainText.clip(first, 60)
                + "); see errors" + (has(results, "needs_level") ? " and needs_level" : "") + ".";
    }

    private static String function(JsonObject f) {
        boolean ok = !f.has("ok") || f.get("ok").getAsBoolean();
        return ok ? "The function ran (" + string(f, "function", "?") + ")." : "The function failed (" + string(f, "function", "?") + "); see errors.";
    }

    private static String entities(JsonObject r) {
        JsonObject counts = object(r, "by_type");
        if (counts == null || !r.has("total")) return null;
        long total = r.get("total").getAsLong();
        Map<String, Integer> types = new LinkedHashMap<>();
        for (var e : counts.entrySet()) types.put(e.getKey().replace("minecraft:", ""), e.getValue().getAsInt());
        if (total == 0) return "No entities there (loaded places only).";
        return total + (total == 1 ? " entity: " : " entities: ") + tally(types) + ".";
    }

    /** How many event names were found, and how to reach those not shown. */
    private static String types(JsonObject r) {
        int shown = array(r, "types").size();
        long matched = r.get("matched").getAsLong();
        return matched + (matched == 1 ? " event name" : " event names") + (shown < matched ? "; " + shown + " shown: a longer query finds the others" : "") + ".";
    }

    /** Who did the most in it, and how to read on. */
    private static String history(JsonObject h) {
        JsonArray entries = array(h, "entries");
        if (entries == null) return null;
        StringBuilder out = new StringBuilder();
        if (entries.isEmpty()) out.append("Nothing logged there in that time");
        else {
            Map<String, Integer> who = new LinkedHashMap<>();
            for (JsonElement e : entries) who.merge(string(e.getAsJsonObject(), "who", "?"), 1, Integer::sum);
            out.append(entries.size()).append(entries.size() == 1 ? " entry" : " entries").append(", newest first (").append(tally(who)).append(")");
        }
        if (h.has("incomplete")) out.append("; ").append(string(h, "incomplete", ""));
        if (h.has("next")) out.append("; older ones: the same call with page = next");
        JsonArray own = array(h, "own_changes");
        if (own != null) out.append("; the game master itself changed blocks in these chunks (own_changes)");
        return out.append('.').toString();
    }

    /** A job's description (build, undo, views, area preparation): its id and state. */
    private static String job(JsonElement result) {
        if (!result.isJsonObject()) return null;
        JsonObject j = result.getAsJsonObject();
        if (!j.has("state") || !j.has("id")) return null;
        String state = string(j, "state", "?");
        StringBuilder out = new StringBuilder();
        out.append(j.has("kind") ? string(j, "kind", "?") : "Job").append(" job ").append(num(j, "id")).append(": ").append(state);
        if (j.has("error")) out.append(" - ").append(PlainText.clip(string(j, "error", "?"), 120));
        if (j.has("change")) out.append("; change ").append(num(j, "change"));
        if (state.equals("running") || state.equals("waiting")) {
            out.append("; still going, job {id: ").append(num(j, "id")).append("} shows it");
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
                String state = e.isJsonObject() ? string(e.getAsJsonObject(), "state", "?") : "";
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

    private static String num(JsonObject o, String k) {
        if (!o.has(k) || !o.get(k).isJsonPrimitive()) return "?";
        double d = o.get(k).getAsDouble();
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : String.format(Locale.ROOT, "%.1f", d);
    }
}
