package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.annotations.SerializedName;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.JsonFile;
import ua.zentix.almighty.policy.Gate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * One mind of the registry ({@link Minds}): a separate Claude Code session the host runs, with its brief, model,
 * rights (its opener's minus {@link #dropAll}), budget, inbox and the stops its host has not confirmed yet. Saved field
 * by field ({@link JsonFile#GSON}) but for the transient ones. Guarded by the registry's lock.
 */
final class Mind {
    String name;
    long opened;
    /** Who opened it: {@code mind:<m>}, {@code agent:<a>}, {@code agent:internal} or {@link Minds#ROUTE} (the owner's default route). */
    String opener;
    /**
     * Its owner: the person whose request opened it (the principal of the opening call; a companion's, the person
     * it serves), whom its own timer, job and rule turns act as; null: its opener agent at its floor.
     */
    UUID person;
    String personName;
    /** The agents its owner's words came through to whoever opened it (a note): each bounds all the mind does and makes. */
    @com.google.gson.annotations.JsonAdapter(JsonFile.Names.class)
    Set<String> via = Set.of();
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
    /** How its deliveries come: {@code live}, or {@code batch} every {@link #batchS} seconds. */
    String delivery = "live";
    int batchS = 60;
    /** The scope it was opened in (stopping that scope closes it); null for a mind the default route opened. */
    String scope;
    String sessionId;
    transient boolean closed;
    /** SHA-256 of its bearer token (hex). The token itself lives in memory only and is minted again at a restart. */
    @SerializedName("token_sha256")
    String tokenHash;
    transient String token;
    /** The host's last word on its tasks (REPLACE: the full live set). */
    JsonArray tasks = new JsonArray();
    /** Deliveries not acked yet, by id, oldest first. Kept as a list ({@link #json}), as are the stops. */
    final transient Map<String, Delivery> inbox = new LinkedHashMap<>();
    /** The requests its current work holds, the one that started it first: of the deliveries handed since it was last idle. */
    List<Gate.Request> work = new ArrayList<>();
    /** False: the host said it is idle (no turn running, no background task); the next delivery handed starts new work. */
    boolean busy;
    /** Distinct people whose lines it has read since it opened (its listing says when a mind is shared), bounded. */
    Set<UUID> readFrom = new LinkedHashSet<>();
    /** Stops the host has not confirmed ({@code host.stopped}), by id. */
    final transient Map<String, Stop> stops = new LinkedHashMap<>();
    /** When its batch was last handed over (epoch ms). */
    transient long lastBatch;
    /** The hold its limit event was last told for ({@code budget:<scope>} …), so each hold is told once. */
    String toldHold;
    /** The powers the host was last told it holds (#618; null: not told since the server started). Not saved. */
    transient List<String> powers;

    Mind(String name, long opened) {
        this.name = name;
        this.opened = opened;
    }

    private Mind() {}

    boolean batch() {
        return delivery.equals("batch");
    }

    String root() {
        return "mind:" + name;
    }

    /**
     * One line or note on its inbox ({@code mind/<m>}). {@code item}: the poll item that last handed it to the
     * host (0: not handed since the host last started); {@code effects}: the calls made for it that ended.
     */
    static final class Delivery {
        /** What it remembers of the calls made for it, ended and under way each. */
        static final int MAX_EFFECTS = 20;
        String id;
        long seq;
        String kind;
        /** A line's speaker (null on a note). */
        UUID person;
        String personName;
        long time;
        /** Whose authority it carries: a line's speaker, a note's writers; empty: nobody's words. */
        List<Gate.Actor> by = List.of();
        /** A rule's note: its maker's standing order, nobody's asking now. */
        boolean rule;
        /** A line's ticket: the key its receipts go by (in memory only; never authority). Not saved: tickets die with the
         * server, so a line redelivered after a restart gets no receipt or "on it" line; its answer still reaches the person. */
        transient String ticket;
        transient long item;
        /** The host had it before: when it goes again it is marked {@code redelivered}. */
        boolean handed;
        /** A line of this mind reached the person since: the line is answered, whatever its `for` (not kept on disk:
         * after a restart only its effects tell). */
        transient boolean spokenTo;
        List<String> effects = new ArrayList<>();
        /** Calls with effects made for it that have not ended yet, as far as known: a call's jobs belong to it. */
        List<Begun> begun = new ArrayList<>();

        /** Calls past the bound: how many are not named. */
        int more;

        /** What ended since goes to the effects; a call that ended in an error did nothing for it once no job of it goes on. */
        void settle() {
            begun.removeIf(b -> {
                if (b.failed) return b.run.jobs().isEmpty();
                // Its change may close a moment before its end is told: until then it is not known whether it failed.
                if (!b.ended || !b.run.over()) return false;
                did(b.what);
                return true;
            });
        }

        /** The oldest gives way: what was made last says most of where the work stands. */
        void did(String what) {
            effects.add(what);
            if (effects.size() <= MAX_EFFECTS) return;
            effects.removeFirst();
            more++;
        }

        /** Whether a call was made for it that did something or still may. */
        boolean served() {
            settle();
            return !effects.isEmpty() || !begun.isEmpty();
        }

        Delivery(String id, long seq, String kind, UUID person, String personName, long time) {
            this.id = id;
            this.seq = seq;
            this.kind = kind;
            this.person = person;
            this.personName = personName;
            this.time = time;
        }

        /** A person's line, not a note: {@link #person} spoke it. */
        boolean line() {
            return person != null;
        }

        private Delivery() {}
    }

    /** How a call goes on: the change it and its jobs write into. */
    public interface Run {
        boolean over();

        java.util.Collection<Long> jobs();
    }

    /** A call with effects under way. */
    static final class Begun {
        long change;
        String method;
        String what;
        /** The call itself has ended; its jobs may go on. */
        boolean ended;
        /** It ended in an error: refused, waiting for a yes, or failed. */
        boolean failed;
        transient Run run;

        String said() {
            List<Long> jobs = List.copyOf(run.jobs());
            String named = jobs.isEmpty() ? "" : (jobs.size() == 1 ? " as job " : " as jobs ")
                    + jobs.stream().limit(3).map(String::valueOf).collect(java.util.stream.Collectors.joining(", "))
                    + (jobs.size() > 3 ? " and " + (jobs.size() - 3) + " more" : "");
            return what + ", still running" + named;
        }
    }

    /** Its owner as an actor. */
    Gate.Actor owner() {
        return new Gate.Actor(person, personName, via, java.util.Set.of());
    }

    /** A stop of a scope in this mind's tree the host must read ({@code stop} item) and confirm ({@code host.stopped}). */
    static final class Stop {
        String id;
        String path;
        String by;
        UUID person;
        long time;
        String text;
        transient long item;

        Stop(String id, String path, String by, UUID person, long time, String text) {
            this.id = id;
            this.path = path;
            this.by = by;
            this.person = person;
            this.time = time;
            this.text = text;
        }
    }

    JsonObject json() {
        inbox.values().forEach(Delivery::settle);
        JsonObject o = JsonFile.GSON.toJsonTree(this).getAsJsonObject();
        o.add("inbox", JsonFile.GSON.toJsonTree(new ArrayList<>(inbox.values())));
        o.add("stops", JsonFile.GSON.toJsonTree(new ArrayList<>(stops.values())));
        return o;
    }

    /** As saved. Gson leaves null what a damaged file has as null or as a word it does not know: such a mind is refused here, alone. */
    static Mind from(JsonObject o) {
        Mind m = JsonFile.GSON.fromJson(o, Mind.class);
        whole(m.name, m.delivery, m.drop, m.dropAll, m.tasks, m.work, m.readFrom);
        for (Gate.Request r : m.work) whole(r.kind(), r.by());
        for (Delivery d : list(o, "inbox", Delivery.class)) {
            whole(d.id, d.kind, d.by, d.effects, d.begun);
            // The jobs ended with the server that ran them; whether a call ended just before is not known.
            for (Begun b : d.begun) {
                whole(b.what);
                d.did(b.what + ", not known to have ended before the server restarted");
            }
            d.begun.clear();
            m.inbox.put(d.id, d);
        }
        for (Stop s : list(o, "stops", Stop.class)) {
            whole(s.id, s.path);
            m.stops.put(s.id, s);
        }
        return m;
    }

    private static void whole(Object... parts) {
        for (Object part : parts) Objects.requireNonNull(part);
    }

    private static <T> List<T> list(JsonObject o, String key, Class<T> type) {
        JsonArray a = JsonFields.array(o, key);
        return a == null ? List.of() : a.asList().stream().map(e -> JsonFile.GSON.fromJson(e, type)).toList();
    }

    /** What the host starts the mind with: its token too, so only for the host agent. */
    JsonObject info() {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        o.addProperty("token", token);
        o.addProperty("brief", brief);
        if (model != null) o.addProperty("model", model);
        if (effort != null) o.addProperty("effort", effort);
        o.add("drop", JsonFile.GSON.toJsonTree(drop, List.class));
        o.addProperty("delivery", delivery);
        o.addProperty("batch_s", batchS);
        if (sessionId != null) o.addProperty("session_id", sessionId);
        o.addProperty("opened", opened);
        o.addProperty("scope", scope != null ? scope : root());
        return o;
    }
}
