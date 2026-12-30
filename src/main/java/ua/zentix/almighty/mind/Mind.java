package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.policy.Gate;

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
    /**
     * Its owner (P1): the person whose request opened it (the principal of the opening call; a companion's, the person
     * it serves), whom its own timer, job and rule turns act as; null: its opener agent at its floor.
     */
    UUID person;
    String personName;
    /** The agent whose ceiling and floor also cap it (an agent other than the host opened it, or its opener mind's), or null. */
    String capAgent;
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
    /** The requests its current work holds (P1), the one that started it first: of the deliveries handed since it was last idle. */
    final List<Gate.Request> work = new ArrayList<>();
    /** The host said it is idle (no turn running, no background task); the next delivery handed starts new work. */
    boolean idle = true;
    /** Distinct people whose lines it has read since it opened (its listing says when a mind is shared), bounded. */
    final Set<UUID> readFrom = new LinkedHashSet<>();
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
        /** A line's speaker (null on a note). */
        final UUID person;
        final String personName;
        final long time;
        /** Whose authority it carries (P1): a line's speaker, a note's writers; empty: nobody's words. */
        List<Gate.Actor> by = List.of();
        /** A rule's note: its maker's standing order, nobody's asking now. */
        boolean rule;
        /** A line's ticket: the key its receipts go by (in memory only; never authority). Not saved: tickets die with the
         * server, so a line redelivered after a restart gets no receipt or "on it" line; its answer still reaches the person. */
        transient String ticket;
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
            if (!by.isEmpty()) o.add("by", actors(by));
            if (rule) o.addProperty("rule", true);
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
            d.by = actors(o.get("by"));
            d.rule = o.has("rule");
            return d;
        }
    }

    static JsonArray actors(List<Gate.Actor> list) {
        JsonArray a = new JsonArray();
        for (Gate.Actor x : list) {
            JsonObject o = new JsonObject();
            if (x.person() != null) {
                o.addProperty("person", x.person().toString());
                o.addProperty("name", x.name());
            }
            if (x.via() != null) o.addProperty("via", x.via());
            if (!x.drop().isEmpty()) {
                JsonArray d = new JsonArray();
                x.drop().stream().sorted().forEach(d::add);
                o.add("drop", d);
            }
            a.add(o);
        }
        return a;
    }

    static List<Gate.Actor> actors(com.google.gson.JsonElement e) {
        if (!(e instanceof JsonArray a)) return List.of();
        List<Gate.Actor> out = new ArrayList<>();
        for (var x : a) {
            JsonObject o = x.getAsJsonObject();
            java.util.Set<String> drop = new java.util.HashSet<>();
            if (o.get("drop") instanceof JsonArray d) d.forEach(v -> drop.add(v.getAsString()));
            out.add(new Gate.Actor(o.has("person") ? UUID.fromString(o.get("person").getAsString()) : null,
                    o.has("person") ? string(o, "name") : null, string(o, "via"), drop));
        }
        return out;
    }

    /** Its owner as an actor. */
    Gate.Actor owner() {
        return person == null ? Gate.Actor.FLOOR : new Gate.Actor(person, personName);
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
        JsonArray w = new JsonArray();
        for (Gate.Request q : work) {
            JsonObject one = new JsonObject();
            one.addProperty("kind", q.kind().name());
            one.add("by", actors(q.by()));
            w.add(one);
        }
        o.add("work", w);
        if (!idle) o.addProperty("busy", true);
        JsonArray rf = new JsonArray();
        readFrom.forEach(p -> rf.add(p.toString()));
        if (!rf.isEmpty()) o.add("read_from", rf);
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

    /** As saved. */
    static Mind from(JsonObject o) {
        Mind m = new Mind(o.get("name").getAsString(), o.get("opened").getAsLong());
        m.opener = string(o, "opener");
        if (o.has("person")) m.person = UUID.fromString(o.get("person").getAsString());
        m.personName = string(o, "person_name");
        m.capAgent = string(o, "cap_agent");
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
        if (o.get("work") instanceof JsonArray w) for (var q : w) {
            m.work.add(new Gate.Request(Gate.Request.Kind.valueOf(q.getAsJsonObject().get("kind").getAsString()), actors(q.getAsJsonObject().get("by"))));
        }
        m.idle = !o.has("busy");
        list(o, "read_from").forEach(p -> m.readFrom.add(UUID.fromString(p)));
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
        o.addProperty("opened", opened);
        o.addProperty("scope", scope != null ? scope : root());
        return o;
    }
}
