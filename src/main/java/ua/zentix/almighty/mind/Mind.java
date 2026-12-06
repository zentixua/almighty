package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One mind of the registry ({@link Minds}): a separate Claude Code session the host runs, with its brief, model,
 * rights (its opener's minus {@link #dropAll}), budget, inbox and the stops its host has not confirmed yet. Guarded by
 * the registry's lock.
 */
final class Mind {
    enum State {
        LIVE, CLOSED;

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    final String name;
    final long opened;
    /** Who opened it: {@code mind:<m>}, {@code agent:<a>}, {@code agent:internal} or {@link Minds#ROUTE} (the owner's default route). */
    String opener;
    /** The person whose call opened it ({@code for}), or null. */
    UUID person;
    String personName;
    /** The agent whose ceiling and floor also cap it (an agent other than the host opened it, or its opener mind's), or null. */
    String capAgent;
    /** People whose rights cap its unasked rights: the person of the call that opened it, and its opener mind's. */
    final Set<UUID> capPersons = new LinkedHashSet<>();
    /** What its opener dropped (as asked), and with every drop of the minds above it (what the gate removes). */
    List<String> drop = List.of();
    Set<String> dropAll = Set.of();
    String brief;
    String model;
    String effort;
    /** USD; 0: no budget of its own. */
    double budgetUsd;
    double spendUsd;
    /** Epoch ms it closes by itself; 0: never. */
    long expires;
    boolean batch;
    int batchS = 60;
    /** The scope it was opened in (stopping that scope closes it); null for a mind the default route opened. */
    String scope;
    String sessionId;
    State state = State.LIVE;
    /** SHA-256 of its bearer token (hex). The token itself lives in memory only and is minted again at a restart. */
    String tokenHash;
    transient String token;
    /** The host's last word on its tasks (REPLACE: the full live set). */
    JsonArray tasks = new JsonArray();
    /** Deliveries not acked yet, by id, oldest first. */
    final Map<String, Delivery> inbox = new LinkedHashMap<>();
    /** People's lines delivered to it, newest last, within {@code ticket_minutes}: what {@code for} resolves to. */
    final List<Line> lines = new ArrayList<>();
    /** Stops the host has not confirmed ({@code host.stopped}), by id. */
    final Map<String, Stop> stops = new LinkedHashMap<>();
    /** When its batch was last handed over (epoch ms). */
    long lastBatch;
    /** The hold its limit event was last told for ({@code budget:<scope>} …), so each hold is told once. */
    String toldHold;
    /** The powers the host was last told it holds (#618; null: not told since the server started). Not saved. */
    List<String> powers;

    Mind(String name, long opened) {
        this.name = name;
        this.opened = opened;
    }

    String root() {
        return "mind:" + name;
    }

    /**
     * One line or note on its inbox ({@code mind/<m>}, C4). {@code item}: the poll item that last handed it to the
     * host (0: not handed since the host last started); {@code effects}: what calls made for it already did.
     */
    static final class Delivery {
        final String id;
        final long seq;
        final String kind;
        final UUID person;
        final String personName;
        final long time;
        long item;
        boolean redelivered;
        /** A line of this mind reached the person since: the line is answered, whatever its `for` (not kept on disk:
         * after a restart only its effects tell). */
        boolean spokenTo;
        final List<String> effects = new ArrayList<>();

        Delivery(String id, long seq, String kind, UUID person, String personName, long time) {
            this.id = id;
            this.seq = seq;
            this.kind = kind;
            this.person = person;
            this.personName = personName;
            this.time = time;
        }

        JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("seq", seq);
            o.addProperty("kind", kind);
            if (person != null) {
                o.addProperty("person", person.toString());
                o.addProperty("person_name", personName);
            }
            o.addProperty("time", time);
            if (item > 0) o.addProperty("handed", true);
            JsonArray e = new JsonArray();
            effects.forEach(e::add);
            if (!e.isEmpty()) o.add("effects", e);
            return o;
        }

        static Delivery from(JsonObject o) {
            Delivery d = new Delivery(o.get("id").getAsString(), o.get("seq").getAsLong(), o.get("kind").getAsString(),
                    o.has("person") ? UUID.fromString(o.get("person").getAsString()) : null,
                    o.has("person_name") ? o.get("person_name").getAsString() : null, o.get("time").getAsLong());
            // Handed before the restart: it goes again marked as such.
            d.redelivered = o.has("handed");
            if (o.get("effects") instanceof JsonArray e) e.forEach(x -> d.effects.add(x.getAsString()));
            return d;
        }
    }

    /** A person's line delivered to this mind: its delivery id and the ticket minted for it (in memory only). */
    record Line(String delivery, UUID person, String name, long time, String ticket) {
        JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("delivery", delivery);
            o.addProperty("person", person.toString());
            o.addProperty("name", name);
            o.addProperty("time", time);
            return o;
        }
    }

    /** A stop of a scope in this mind's tree the host must read ({@code stop} item) and confirm ({@code host.stopped}). */
    static final class Stop {
        final String id;
        final String path;
        final String by;
        final UUID person;
        final long time;
        final String text;
        long item;

        Stop(String id, String path, String by, UUID person, long time, String text) {
            this.id = id;
            this.path = path;
            this.by = by;
            this.person = person;
            this.time = time;
            this.text = text;
        }

        JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("id", id);
            o.addProperty("path", path);
            if (by != null) o.addProperty("by", by);
            if (person != null) o.addProperty("person", person.toString());
            o.addProperty("time", time);
            o.addProperty("text", text);
            return o;
        }

        static Stop from(JsonObject o) {
            return new Stop(o.get("id").getAsString(), o.get("path").getAsString(), o.has("by") ? o.get("by").getAsString() : null,
                    o.has("person") ? UUID.fromString(o.get("person").getAsString()) : null, o.get("time").getAsLong(),
                    o.get("text").getAsString());
        }
    }

    JsonObject json() {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("opened", opened);
        o.addProperty("opener", opener);
        if (person != null) {
            o.addProperty("person", person.toString());
            if (personName != null) o.addProperty("person_name", personName);
        }
        if (capAgent != null) o.addProperty("cap_agent", capAgent);
        JsonArray caps = new JsonArray();
        capPersons.forEach(p -> caps.add(p.toString()));
        if (!caps.isEmpty()) o.add("cap_persons", caps);
        o.add("drop", strings(drop));
        o.add("drop_all", strings(dropAll));
        o.addProperty("brief", brief);
        if (model != null) o.addProperty("model", model);
        if (effort != null) o.addProperty("effort", effort);
        if (budgetUsd > 0) o.addProperty("budget_usd", budgetUsd);
        if (spendUsd > 0) o.addProperty("spend_usd", spendUsd);
        if (expires > 0) o.addProperty("expires", expires);
        o.addProperty("delivery", batch ? "batch" : "live");
        o.addProperty("batch_s", batchS);
        if (scope != null) o.addProperty("scope", scope);
        if (sessionId != null) o.addProperty("session_id", sessionId);
        o.addProperty("state", state.id());
        o.addProperty("token_sha256", tokenHash);
        if (!tasks.isEmpty()) o.add("tasks", tasks);
        JsonArray in = new JsonArray();
        inbox.values().forEach(d -> in.add(d.json()));
        if (!in.isEmpty()) o.add("inbox", in);
        JsonArray ls = new JsonArray();
        lines.forEach(l -> ls.add(l.json()));
        if (!ls.isEmpty()) o.add("lines", ls);
        JsonArray st = new JsonArray();
        stops.values().forEach(s -> st.add(s.json()));
        if (!st.isEmpty()) o.add("stops", st);
        if (toldHold != null) o.addProperty("told_hold", toldHold);
        return o;
    }

    private static JsonArray strings(java.util.Collection<String> c) {
        JsonArray a = new JsonArray();
        c.forEach(a::add);
        return a;
    }

    private static List<String> list(JsonObject o, String k) {
        List<String> out = new ArrayList<>();
        if (o.get(k) instanceof JsonArray a) a.forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private static String string(JsonObject o, String k) {
        return o.get(k) instanceof JsonPrimitive p ? p.getAsString() : null;
    }

    /** As saved. Tickets of its people's lines are minted again by the registry (they never touch the disk). */
    static Mind from(JsonObject o) {
        Mind m = new Mind(o.get("name").getAsString(), o.get("opened").getAsLong());
        m.opener = string(o, "opener");
        if (o.has("person")) m.person = UUID.fromString(o.get("person").getAsString());
        m.personName = string(o, "person_name");
        m.capAgent = string(o, "cap_agent");
        list(o, "cap_persons").forEach(p -> m.capPersons.add(UUID.fromString(p)));
        m.drop = List.copyOf(list(o, "drop"));
        m.dropAll = Set.copyOf(list(o, "drop_all"));
        m.brief = string(o, "brief");
        m.model = string(o, "model");
        m.effort = string(o, "effort");
        if (o.has("budget_usd")) m.budgetUsd = o.get("budget_usd").getAsDouble();
        if (o.has("spend_usd")) m.spendUsd = o.get("spend_usd").getAsDouble();
        if (o.has("expires")) m.expires = o.get("expires").getAsLong();
        m.batch = "batch".equals(string(o, "delivery"));
        if (o.has("batch_s")) m.batchS = o.get("batch_s").getAsInt();
        m.scope = string(o, "scope");
        m.sessionId = string(o, "session_id");
        m.state = "closed".equals(string(o, "state")) ? State.CLOSED : State.LIVE;
        m.tokenHash = string(o, "token_sha256");
        if (o.get("tasks") instanceof JsonArray t) m.tasks = t;
        if (o.get("inbox") instanceof JsonArray in) in.forEach(e -> {
            Delivery d = Delivery.from(e.getAsJsonObject());
            m.inbox.put(d.id, d);
        });
        if (o.get("lines") instanceof JsonArray ls) ls.forEach(e -> {
            JsonObject l = e.getAsJsonObject();
            m.lines.add(new Line(l.get("delivery").getAsString(), UUID.fromString(l.get("person").getAsString()),
                    l.get("name").getAsString(), l.get("time").getAsLong(), null));
        });
        if (o.get("stops") instanceof JsonArray st) st.forEach(e -> {
            Stop s = Stop.from(e.getAsJsonObject());
            m.stops.put(s.id, s);
        });
        m.toldHold = string(o, "told_hold");
        return m;
    }

    /** What the host starts the mind with (C5 MindInfo): its token too, so only for the host agent. */
    JsonObject info() {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("token", token);
        o.addProperty("brief", brief);
        if (model != null) o.addProperty("model", model);
        if (effort != null) o.addProperty("effort", effort);
        o.add("drop", strings(drop));
        o.addProperty("delivery", batch ? "batch" : "live");
        o.addProperty("batch_s", batchS);
        if (sessionId != null) o.addProperty("session_id", sessionId);
        o.addProperty("scope", scope != null ? scope : root());
        return o;
    }
}
