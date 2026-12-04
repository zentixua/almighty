package ua.zentix.almighty.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.memory.Memory.Agreement;
import ua.zentix.almighty.memory.Memory.Entry;
import ua.zentix.almighty.memory.Memory.Line;
import ua.zentix.almighty.memory.Memory.Observation;
import ua.zentix.almighty.memory.Memory.Person;
import ua.zentix.almighty.memory.Memory.Project;
import ua.zentix.almighty.memory.Memory.Scope;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The memory's files as JSON: a person's file ({@code players/<uuid>.json}), {@code shared.json} (agreements, projects,
 * secret flags) and {@code log.json} (the action log), written and read back; also the agreements and projects of the
 * undo entries. {@link Memory} keeps the store and its lock; this class only encodes, decodes and reads files.
 */
final class MemoryJson {
    private static final Logger LOG = LogUtils.getLogger();

    private MemoryJson() {}

    /**
     * Read one memory file into {@code into} (#578): whether {@code f} is absent or loaded; false when it was damaged.
     * A damaged file is set aside as {@code <name>.damaged-<time>} with a warning, so the rest still loads and the next
     * save never overwrites what could not be read; the owner can repair and put it back.
     */
    static boolean load(Path f, java.util.function.Consumer<JsonObject> into) {
        try {
            JsonObject o = read(f);
            if (o != null) into.accept(o);
            return true;
        } catch (IOException | RuntimeException e) {
            Path aside = f.resolveSibling(f.getFileName() + ".damaged-" + System.currentTimeMillis());
            LOG.warn("Almighty: could not read the memory file {} ({}); set aside as {}", f, e.toString(), aside.getFileName());
            try {
                Files.move(f, aside);
            } catch (IOException moveFailed) {
                LOG.warn("Almighty: could not set aside {}: {}", f, moveFailed.toString());
            }
            return false;
        }
    }

    private static JsonObject read(Path f) throws IOException {
        if (!Files.isRegularFile(f)) return null;
        return JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    static Person personFrom(JsonObject o) {
        Person p = new Person(UUID.fromString(o.get("id").getAsString()), o.get("name").getAsString());
        for (JsonElement e : o.getAsJsonArray("transcript")) {
            JsonObject j = e.getAsJsonObject();
            p.transcript.add(new Line(j.get("time").getAsLong(), j.get("in").getAsBoolean(), j.get("text").getAsString()));
        }
        for (JsonElement e : o.getAsJsonArray("observations")) {
            JsonObject j = e.getAsJsonObject();
            p.observations.add(new Observation(j.get("time").getAsLong(), j.get("text").getAsString()));
        }
        if (o.has("language")) p.language = o.get("language").getAsString();
        if (o.has("consolidated")) p.consolidated = o.get("consolidated").getAsLong();
        return p;
    }

    /** {@code shared.json} read whole (a damaged entry throws before anything is kept). */
    static Memory.SharedState sharedFrom(JsonObject shared) {
        long next = shared.get("next_agreement").getAsLong();
        List<Agreement> as = new ArrayList<>();
        for (JsonElement e : shared.getAsJsonArray("agreements")) as.add(agreementFrom(e.getAsJsonObject()));
        Map<String, Project> ps = new LinkedHashMap<>();
        for (JsonElement e : shared.getAsJsonArray("projects")) {
            Project x = projectFrom(e.getAsJsonObject());
            ps.put(x.name(), x);
        }
        Map<UUID, Long> flags = new HashMap<>();
        if (shared.get("secret_at") instanceof JsonObject f) {
            f.entrySet().forEach(en -> flags.put(UUID.fromString(en.getKey()), en.getValue().getAsLong()));
        }
        return new Memory.SharedState(next, as, List.copyOf(ps.values()), flags);
    }

    static JsonObject logJson(List<Entry> log) {
        JsonArray a = new JsonArray();
        for (Entry e : log) {
            JsonObject j = new JsonObject();
            j.addProperty("time", e.time);
            if (e.player != null) j.addProperty("player", e.player.toString());
            if (e.name != null) j.addProperty("name", e.name);
            if (e.request != null) j.addProperty("request", e.request);
            j.addProperty("method", e.method);
            j.addProperty("what", e.what);
            j.addProperty("detail", e.detail);
            if (e.dim != null) j.addProperty("dimension", e.dim);
            if (e.pos != null) {
                JsonArray p = new JsonArray();
                for (int v : e.pos) p.add(v);
                j.add("pos", p);
            }
            if (e.personal) j.addProperty("personal", true);
            if (e.secret) j.addProperty("secret", true);
            if (e.prank) j.addProperty("prank", true);
            a.add(j);
        }
        JsonObject o = new JsonObject();
        o.add("entries", a);
        return o;
    }

    /** {@code log.json}'s entries, oldest first, read whole. */
    static List<Entry> logFrom(JsonObject logFile) {
        List<Entry> read = new ArrayList<>();
        for (JsonElement el : logFile.getAsJsonArray("entries")) {
            JsonObject j = el.getAsJsonObject();
            int[] pos = null;
            if (j.get("pos") instanceof JsonArray p) pos = new int[]{p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt()};
            read.add(new Entry(j.get("time").getAsLong(), j.has("player") ? UUID.fromString(j.get("player").getAsString()) : null,
                    j.has("name") ? j.get("name").getAsString() : null, j.has("request") ? j.get("request").getAsString() : null,
                    j.get("method").getAsString(), j.get("what").getAsString(), j.get("detail").getAsString(),
                    j.has("dimension") ? j.get("dimension").getAsString() : null, pos, j.has("personal"),
                    new Privacy.Flags(j.has("secret"), j.has("prank"))));
        }
        return read;
    }

    static JsonObject personJson(Person p) {
        JsonObject o = new JsonObject();
        o.addProperty("id", p.id.toString());
        o.addProperty("name", p.name);
        JsonArray t = new JsonArray();
        for (Line l : p.transcript) {
            JsonObject j = new JsonObject();
            j.addProperty("time", l.time());
            j.addProperty("in", l.in());
            j.addProperty("text", l.text());
            t.add(j);
        }
        o.add("transcript", t);
        JsonArray obs = new JsonArray();
        for (Observation x : p.observations) {
            JsonObject j = new JsonObject();
            j.addProperty("time", x.time());
            j.addProperty("text", x.text());
            obs.add(j);
        }
        o.add("observations", obs);
        if (p.language != null) o.addProperty("language", p.language);
        if (p.consolidated > 0) o.addProperty("consolidated", p.consolidated);
        return o;
    }

    static JsonObject sharedJson(Memory.SharedState st) {
        JsonObject o = new JsonObject();
        o.addProperty("next_agreement", st.nextAgreement());
        JsonArray a = new JsonArray();
        for (Agreement x : st.agreements()) a.add(agreementJson(x));
        o.add("agreements", a);
        JsonArray pr = new JsonArray();
        for (Project x : st.projects()) pr.add(projectJson(x));
        o.add("projects", pr);
        JsonObject flags = new JsonObject();
        st.secretAt().forEach((k, v) -> flags.addProperty(k.toString(), v));
        o.add("secret_at", flags);
        return o;
    }

    static JsonObject agreementJson(Agreement x) {
        JsonObject j = new JsonObject();
        j.addProperty("id", x.id());
        j.addProperty("owner", x.owner().toString());
        j.addProperty("owner_name", x.ownerName());
        j.addProperty("text", x.text());
        j.addProperty("scope", x.scope().id());
        JsonArray names = new JsonArray();
        x.players().forEach(names::add);
        j.add("players", names);
        j.addProperty("time", x.time());
        if (x.secret()) j.addProperty("secret", true);
        if (x.request() != null) j.addProperty("request", x.request());
        return j;
    }

    static Agreement agreementFrom(JsonObject j) {
        List<String> names = new ArrayList<>();
        j.getAsJsonArray("players").forEach(n -> names.add(n.getAsString()));
        return new Agreement(j.get("id").getAsString(), UUID.fromString(j.get("owner").getAsString()),
                j.get("owner_name").getAsString(), j.get("text").getAsString(), Scope.of(j.get("scope").getAsString()),
                List.copyOf(names), j.get("time").getAsLong(), j.has("secret"),
                j.has("request") ? j.get("request").getAsString() : null);
    }

    static JsonObject projectJson(Project x) {
        JsonObject j = new JsonObject();
        j.addProperty("name", x.name());
        j.addProperty("text", x.text());
        if (x.owner() != null) j.addProperty("owner", x.owner().toString());
        if (x.ownerName() != null) j.addProperty("owner_name", x.ownerName());
        if (x.secret()) j.addProperty("secret", true);
        if (x.request() != null) j.addProperty("request", x.request());
        j.addProperty("time", x.time());
        return j;
    }

    static Project projectFrom(JsonObject j) {
        return new Project(j.get("name").getAsString(), j.get("text").getAsString(),
                j.has("owner") ? UUID.fromString(j.get("owner").getAsString()) : null,
                j.has("owner_name") ? j.get("owner_name").getAsString() : null, j.has("secret"),
                j.has("request") ? j.get("request").getAsString() : null, j.get("time").getAsLong());
    }
}
