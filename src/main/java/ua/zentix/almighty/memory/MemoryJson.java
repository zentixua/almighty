package ua.zentix.almighty.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.memory.Memory.Agreement;
import ua.zentix.almighty.memory.Memory.Line;
import ua.zentix.almighty.memory.Memory.Observation;
import ua.zentix.almighty.memory.Memory.Person;
import ua.zentix.almighty.memory.Memory.Project;
import ua.zentix.almighty.memory.Memory.Scope;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The memory's files written as JSON (a person's file, {@code shared.json}) and its agreements and projects read back; the loaders and the log codec stay in {@link Memory}. */
final class MemoryJson {
    private MemoryJson() {}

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
