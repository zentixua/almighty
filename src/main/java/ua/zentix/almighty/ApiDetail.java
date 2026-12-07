package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Concise results by default, the rest on request (06.12 P4; Anthropic, "Writing effective tools for agents": a
 * {@code response_format} of concise or detailed). {@code status} and {@code job} answer what changes from call to
 * call; what the caller already knows or rarely needs comes with {@code detail}, one parameter shared by both:
 * {@code true} for everything, or (status) a list of section names. Constant facts (the norms, the profile, the reply
 * style) are in the MCP instructions, read once ({@code McpEndpoint}).
 */
final class ApiDetail {
    /** The status sections {@code detail} may name, in the order a full status has them. */
    static final List<String> STATUS = List.of("world", "work", "rights", "connection", "norms", "profile", "style", "setup",
            "voice", "bridge", "friction");
    /** What a concise job leaves out: the caller's own parameters (its box), known to the caller. */
    private static final List<String> JOB_DETAIL = List.of("dimension", "from", "to");
    /**
     * And for a list row: what one job's own answer says at length (a script's value and output, the partial-undo
     * sentence); its peak timings ({@code *_ms_max}) go by suffix in {@link #jobs}. {@code job {id}} or {@code detail}
     * keeps them (07.12b E: a list of 39 jobs answered 32,033 characters, 13,075 of them values).
     */
    private static final List<String> JOB_LIST_DETAIL = List.of("value", "output", "undo_partial");
    /** And for one job asked by id (the caller's own, or one it named): who made it. A list keeps whose each job is. */
    private static final List<String> JOB_OWNER = List.of("agent", "scope");
    /** The concise work summary: the caller's jobs and chunks, and the guards that change what its calls do. */
    private static final List<String> WORK_BRIEF = List.of("jobs", "chunks_held", "lag_guard", "paused");
    /** The concise rights: who the caller is and whose rights it carries; the list of what it may do is {@code rights}. */
    private static final List<String> RIGHTS_BRIEF = List.of("agent", "ceiling", "floor", "for", "mind", "dropped", "rows");

    private ApiDetail() {}

    /** {@code detail} of a status call: the sections asked for (all for {@code true}, none when absent or false). */
    static Set<String> status(Args a) throws RpcException {
        if (!a.has("detail")) return Set.of();
        JsonElement d = a.raw().get("detail");
        if (d instanceof JsonPrimitive p && p.isBoolean()) return p.getAsBoolean() ? new LinkedHashSet<>(STATUS) : Set.of();
        Set<String> out = new LinkedHashSet<>();
        for (String s : a.strings("detail")) {
            if (!STATUS.contains(s)) throw RpcException.badRequest("detail: true, or some of " + String.join(", ", STATUS) + " (not " + s + ")");
            out.add(s);
        }
        return out;
    }

    /** {@code detail} of a job call: true or false. */
    static boolean job(Args a) throws RpcException {
        return a.bool("detail", false);
    }

    /**
     * A full status cut to the concise one plus the asked sections. Concise: the stream cursor, tick, measured tps and
     * mspt, players, the caller's work and its guards, who it is and whose rights it carries, where a reply belongs
     * now, and, only when there is one, a setup to finish or a connection problem to tell the owner.
     */
    static JsonObject status(JsonObject full, Set<String> detail) {
        JsonObject out = new JsonObject();
        for (String k : List.of("seq", "tick", "tick_rate", "frozen", "tps", "tps_60s", "mspt", "mspt_max", "players")) copy(full, out, k);
        if (detail.contains("world")) for (String k : List.of("version", "levels")) copy(full, out, k);
        if (full.get("gm") instanceof JsonObject work) out.add("gm", detail.contains("work") ? work : pick(work, WORK_BRIEF));
        if (full.get("rights") instanceof JsonObject rights) out.add("rights", detail.contains("rights") ? rights : pick(rights, RIGHTS_BRIEF));
        if (full.get("style") instanceof JsonObject style && style.has("reply_privately")) out.add("reply_privately", style.get("reply_privately"));
        if (full.get("connection") instanceof JsonObject conn) {
            if (detail.contains("connection")) out.add("connection", conn);
            else if (conn.get("problems") instanceof JsonArray problems && !problems.isEmpty()) {
                JsonObject c = new JsonObject();
                c.add("problems", problems);
                out.add("connection", c);
            }
        }
        // A setup to finish is said every time until it is done (the GM's first task on a new server), and so are
        // mistakes in the owner's profile file.
        copy(full, out, "setup");
        if (!detail.contains("profile") && full.get("profile") instanceof JsonObject p && p.has("errors")) out.add("profile_errors", p.get("errors"));
        for (String k : List.of("norms", "profile", "style", "voice", "bridge", "friction")) if (detail.contains(k)) copy(full, out, k);
        return out;
    }

    /** A job's description without what the caller already knows (unless {@code detail}); its progress always stays. */
    static JsonElement job(JsonElement description, boolean detail) {
        if (detail || !(description instanceof JsonObject o)) return description;
        JsonObject copy = o.deepCopy();
        for (String k : JOB_DETAIL) copy.remove(k);
        for (String k : JOB_OWNER) copy.remove(k);
        return copy;
    }

    /**
     * The job list: each without its box, value, output, partial-undo sentence and peak timings unless {@code detail},
     * but with whose it is (the list holds every agent's).
     */
    static JsonElement jobs(JsonArray list, boolean detail) {
        if (detail) return list;
        JsonArray out = new JsonArray();
        for (JsonElement e : list) {
            JsonObject copy = e.getAsJsonObject().deepCopy();
            for (String k : JOB_DETAIL) copy.remove(k);
            for (String k : JOB_LIST_DETAIL) copy.remove(k);
            copy.keySet().removeIf(k -> k.endsWith("_ms_max"));
            out.add(copy);
        }
        return out;
    }

    private static JsonObject pick(JsonObject from, List<String> keys) {
        JsonObject out = new JsonObject();
        for (String k : keys) copy(from, out, k);
        return out;
    }

    private static void copy(JsonObject from, JsonObject to, String key) {
        if (from.has(key)) to.add(key, from.get(key));
    }
}
