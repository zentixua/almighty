package ua.zentix.almighty.memory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * The game master's memory, held by the server so that a killed worker, a restart or a new model session loses
 * nothing and every worker gets the same picture (the memory study's E′, VISION V1, V3, V9). Ported from the study's
 * {@code memstore.py}; its cases are {@code MemoryTest}.
 *
 * <p>Per player (theirs alone): the transcript (their messages to the GM and the GM's lines to them) and a dated
 * observation log. Agreements carry a scope: {@code self} (only that player), {@code players} (named players, the
 * names as written, also players not seen yet) or {@code server} (everyone); observations and agreements are written
 * only through {@link #consolidate}, one writer per player at a time. Server-wide: the action log (what the GM did,
 * for whom, where) and projects (multi-day notes).
 *
 * <p>Secrecy is enforced here, in code, after retrieval (V7, V23): a {@code secret} entry is its requester's alone,
 * others see only that something private happened; a {@code prank} keeps the act visible and hides its author from
 * everyone but the requester; personal acts (items, effects, the requester's own teleport) are theirs; others see the
 * server's own description of a command or a prank, never the agent's summary of it. A player's search never returns
 * another player's words.
 *
 * <p>Thread-safe (one lock); files under {@code <world>/almighty/memory/} are written on a thread of their own, never
 * the server thread, at most every {@value #SAVE_DELAY_MS} ms.
 */
public final class Memory {
    private static final Logger LOG = LogUtils.getLogger();
    /** "Near this player": blocks, the larger of the x and z distances. */
    public static final int NEAR = 150;
    /** A flag also covers the same player's acts of this long before (the request and the plea come in two messages). */
    public static final long FLAG_BACK_MS = 30 * 60_000L;
    /**
     * Agreements are bounded per player (the owner's {@code [memory] agreements_per_player}, their newest kept), not per
     * server (G14: a 400 cap shared by everyone dropped older players' agreements silently as others made new ones).
     * {@code AGREEMENTS} is only a stability bound (about a thousand players' worth at the default 30); reaching it is
     * logged, never silent. Either eviction is logged at most hourly and named in the writing call's result (G50).
     */
    static final int AGREEMENTS = 30 * 1024;

    /**
     * What the memory keeps (G38): the owner's {@code [memory]} settings, read at each write, so a changed setting
     * applies at once. Per player: transcript lines and observations (each player's newest); per request's context: the
     * last exchanges; server-wide: the action log and projects, whose trimming the server log reports at most hourly.
     * The settings' maxima are the stability bounds.
     */
    public record Sizes(int transcript, int observations, int exchanges, int log, int projects, int agreements) {
        public static Sizes config() {
            return new Sizes(GmConfig.MEMORY_TRANSCRIPT.get(), GmConfig.MEMORY_OBSERVATIONS.get(), GmConfig.MEMORY_EXCHANGES.get(),
                    GmConfig.MEMORY_LOG.get(), GmConfig.MEMORY_PROJECTS.get(), GmConfig.MEMORY_AGREEMENTS.get());
        }
    }

    private volatile Supplier<Sizes> sizes = Sizes::config;

    /** Where the sizes come from (tests); the owner's settings otherwise. */
    void sizes(Supplier<Sizes> s) {
        this.sizes = s;
    }

    public static final int TEXT = 300, LINE = 600, PROJECT_TEXT = 1500;
    static final long SAVE_DELAY_MS = 2000;
    public static final String NOBODY = "no one (your own initiative)";
    public static final String HIDDEN = "someone (author hidden: a prank)";
    public static final String PRIVATE = "something private (not yours to tell; never say what it is)";

    public enum Scope {
        SELF, PLAYERS, SERVER;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Scope of(String s) {
            for (Scope v : values()) if (v.id().equals(s)) return v;
            return null;
        }
    }

    record Line(long time, boolean in, String text) {}

    record Observation(long time, String text) {}

    static final class Person {
        final UUID id;
        String name;
        final Deque<Line> transcript = new ArrayDeque<>();
        final List<Observation> observations = new ArrayList<>();
        /** The language of the player's game (their client's locale, in English); null: not known yet. */
        String language;
        /** The time of the last transcript line a consolidation covered (0: none yet). */
        long consolidated;

        Person(UUID id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    /** An agreement: {@code players} are names as written (lower case for matching). */
    /** {@code request}: the request a turn's {@code memory.share} made it for (null: a consolidation or before E7.7). */
    public record Agreement(String id, UUID owner, String ownerName, String text, Scope scope, List<String> players, long time,
                            boolean secret, String request) {}

    /** What the GM did: {@code what} the agent's words or the server's, {@code detail} the server's own description. */
    public static final class Entry {
        final long time;
        final UUID player;
        final String name, request, method, what, detail, dim;
        final int[] pos;
        final boolean personal;
        boolean secret, prank;

        public Entry(long time, UUID player, String name, String request, String method, String what, String detail, String dim,
                     int[] pos, boolean personal, Privacy.Flags flags) {
            this.time = time;
            this.player = player;
            this.name = name;
            this.request = request;
            this.method = method;
            this.detail = clip(detail, TEXT);
            this.what = what == null || what.isBlank() ? this.detail : clip(what, TEXT);
            this.dim = dim;
            this.pos = pos;
            this.personal = personal;
            this.secret = flags.secret();
            this.prank = flags.prank();
        }
    }

    record Project(String name, String text, UUID owner, String ownerName, boolean secret, String request, long time) {}

    private final Path dir;
    private final Supplier<ZoneId> zone;
    private final Object lock = new Object();
    private final Map<UUID, Person> people = new LinkedHashMap<>();
    private final List<Agreement> agreements = new ArrayList<>();
    private final List<Entry> log = new ArrayList<>();
    private final Map<String, Project> projects = new LinkedHashMap<>();
    /** When each player's request was last flagged secret (their agreements of that time stay their own). */
    private final Map<UUID, Long> secretAt = new ConcurrentHashMap<>();
    /** Players whose memory a consolidation is writing now (one writer at a time). */
    final Set<UUID> writing = ConcurrentHashMap.newKeySet();
    private final Set<UUID> dirtyPeople = new HashSet<>();
    private boolean dirtyShared, dirtyLog, saveQueued;
    private long nextAgreement = 1;
    private ScheduledExecutorService saver;

    /** Where each agreement, observation and project write lists its inverse (G7); null: nowhere. */
    private volatile java.util.function.Consumer<JsonObject> undoLog;

    /** {@code dir} null: in memory only (GameTest, unit tests). */
    public Memory(Path dir, Supplier<ZoneId> zone) {
        this.dir = dir;
        this.zone = zone;
        if (dir != null) load();
    }

    // ---- writes -------------------------------------------------------------------------------------------------

    /**
     * Where writes list their inverse (G7, principle 6): the server hands each to the journal change running on the
     * calling thread ({@code audit/ChangeLists}), so {@code undo {change}} takes back what {@code memory.share},
     * {@code memory.project} and {@code memory.consolidate} wrote ({@link #revert}). Transcripts and the action log are
     * history, not the GM's creation, and stay.
     */
    public void undoLog(java.util.function.Consumer<JsonObject> log) {
        this.undoLog = log;
    }

    /** Hands {@code entries} to the undo log, outside the lock (it writes a file). */
    private void recordUndo(List<JsonObject> entries) {
        var l = undoLog;
        if (l == null) return;
        for (JsonObject e : entries) l.accept(e);
    }

    private static JsonObject undoEntry(String op) {
        JsonObject e = new JsonObject();
        e.addProperty("op", op);
        return e;
    }

    private static JsonObject agreementEntry(String op, Agreement a) {
        JsonObject e = undoEntry(op);
        e.add("agreement", agreementJson(a));
        return e;
    }

    /** A player's message to the GM (their own words, clipped); {@code locale}: their client's language, if known. */
    public void heard(UUID player, String name, String text, long time, String locale) {
        line(player, name, new Line(time, true, clip(text, LINE)));
        String lang = Privacy.language(locale);
        if (lang == null) return;
        synchronized (lock) {
            Person p = person(player, name);
            if (!lang.equals(p.language)) {
                p.language = lang;
                dirtyPeople.add(player);
            }
        }
    }

    /** As {@link #heard(UUID, String, String, long, String)} with no locale known. */
    public void heard(UUID player, String name, String text, long time) {
        heard(player, name, text, time, null);
    }

    /** The language of this player's game (their client's locale); null when not known yet. */
    public String language(UUID player) {
        synchronized (lock) {
            Person p = people.get(player);
            return p == null ? null : p.language;
        }
    }

    /** A line the GM said to this player. */
    public void said(UUID player, String name, String text, long time) {
        line(player, name, new Line(time, false, clip(text, LINE)));
    }

    private void line(UUID player, String name, Line l) {
        synchronized (lock) {
            Person p = person(player, name);
            p.transcript.addLast(l);
            while (p.transcript.size() > sizes.get().transcript()) p.transcript.removeFirst();
            dirtyPeople.add(player);
        }
        changed();
    }

    /** An act of the GM; a player with a recent secret flag keeps it on later acts of the same request. */
    public void log(Entry e) {
        synchronized (lock) {
            log.add(e);
            int bound = sizes.get().log(), dropped = 0;
            while (log.size() > bound) {
                log.removeFirst();
                dropped++;
            }
            trimmed("log", "memory.log", bound, dropped);
            dirtyLog = true;
        }
        changed();
    }

    /**
     * Raise the flags of a player's request: every entry and project of that request; a prank also hides the author of
     * the player's own acts of the last {@link #FLAG_BACK_MS} (the request and the plea "не пали меня" come in two
     * messages). A secret looks back no further than its request: the study's E3 found a 30-minute look-back hiding a
     * public greenhouse built before an unrelated secret (cmp3 P01). Flags are only ever added.
     */
    public void flag(UUID player, String request, Privacy.Flags f, long now) {
        if (!f.any()) return;
        synchronized (lock) {
            if (f.secret()) {
                secretAt.merge(player, now, Math::max);
                // Saved with the agreements: a restart within the window keeps later agreements secret.
                dirtyShared = true;
            }
            for (Entry e : log) {
                if (!player.equals(e.player)) continue;
                if (request != null && request.equals(e.request)) {
                    e.secret |= f.secret();
                    e.prank |= f.prank();
                    dirtyLog = true;
                } else if (f.prank() && now - e.time >= 0 && now - e.time <= FLAG_BACK_MS) {
                    e.prank = true;
                    dirtyLog = true;
                }
            }
            if (f.secret() && request != null) {
                // Rule 0 after the fact: an agreement this request shared before the agent said it is a secret goes
                // back to the requester's own (the flag may come with the turn's closing say, after its share).
                for (var it = agreements.listIterator(); it.hasNext(); ) {
                    Agreement a = it.next();
                    if (player.equals(a.owner) && request.equals(a.request) && (a.scope != Scope.SELF || !a.secret)) {
                        it.set(new Agreement(a.id, a.owner, a.ownerName, a.text, Scope.SELF, List.of(), a.time, true, a.request));
                        dirtyShared = true;
                        LOG.info("Almighty memory: agreement {} asked {}, stored self (secret request, flagged later)", a.id, a.scope.id());
                    }
                }
            }
            if (f.secret()) {
                for (var it = projects.entrySet().iterator(); it.hasNext(); ) {
                    var en = it.next();
                    Project p = en.getValue();
                    if (player.equals(p.owner) && !p.secret && request != null && request.equals(p.request)) {
                        en.setValue(new Project(p.name, p.text, p.owner, p.ownerName, true, p.request, p.time));
                        dirtyShared = true;
                    }
                }
            }
        }
        changed();
    }

    /** An agreement as the consolidator writes it. */
    public record AgreementIn(String text, Scope scope, List<String> players, boolean secret) {}

    /** Thrown when another writer holds this player's memory. */
    public static final class Busy extends Exception {
        Busy() {
            super("Another consolidation of this player's memory is running: one writer at a time", null, false, false);
        }
    }

    /**
     * The consolidator's write (single writer per player): dated observations appended, agreements added, own
     * agreements dropped by id. Every agreement for others passes {@link SharedCheck} first (a secret one, or any
     * written within {@link #FLAG_BACK_MS} of a secret request, stays the player's own); what fails is stored as the
     * player's own and listed in {@code kept}. Returns what was stored.
     */
    public JsonObject consolidate(UUID player, String name, List<String> observations, List<AgreementIn> in, List<String> drop, long now)
            throws Busy {
        return consolidate(player, name, observations, in, drop, 0, now);
    }

    /**
     * As above; {@code upto} (the {@code upto} of {@link #backlog(UUID)}, 0: none) marks the transcript as covered up
     * to that line, so the next backlog starts after it.
     */
    public JsonObject consolidate(UUID player, String name, List<String> observations, List<AgreementIn> in, List<String> drop, long upto,
                                  long now) throws Busy {
        if (!writing.add(player)) throw new Busy();
        try {
            boolean secretTurn = now - secretAt.getOrDefault(player, Long.MIN_VALUE / 2) <= FLAG_BACK_MS;
            JsonArray added = new JsonArray(), keptOwn = new JsonArray();
            List<JsonObject> undo = new ArrayList<>();
            int dropped = 0, kept = 0;
            List<String> evicted;
            synchronized (lock) {
                Person p = person(player, name);
                p.consolidated = Math.max(p.consolidated, upto);
                for (String o : observations) {
                    Observation made = new Observation(now, clip(o, TEXT));
                    p.observations.add(made);
                    JsonObject e = undoEntry("observation");
                    e.addProperty("player", player.toString());
                    e.addProperty("time", made.time());
                    e.addProperty("text", made.text());
                    undo.add(e);
                    kept++;
                }
                while (p.observations.size() > sizes.get().observations()) {
                    Observation gone = p.observations.removeFirst();
                    JsonObject e = undoEntry("observation_dropped");
                    e.addProperty("player", player.toString());
                    e.addProperty("time", gone.time());
                    e.addProperty("text", gone.text());
                    undo.add(e);
                }
                dirtyPeople.add(player);
                for (String id : drop) {
                    for (var it = agreements.iterator(); it.hasNext(); ) {
                        Agreement a = it.next();
                        if (a.id.equals(id) && player.equals(a.owner)) {
                            it.remove();
                            undo.add(agreementEntry("agreement_dropped", a));
                            dropped++;
                        }
                    }
                }
                for (AgreementIn a : in) {
                    boolean secret = a.secret || secretTurn;
                    SharedCheck.Result checked = SharedCheck.check(clip(a.text, TEXT), a.scope, secret);
                    String text = checked.text();
                    String key = text.strip().toLowerCase(Locale.ROOT);
                    if (agreements.stream().anyMatch(x -> player.equals(x.owner) && x.text.strip().toLowerCase(Locale.ROOT).equals(key))) continue;
                    List<String> names = checked.scope() == Scope.PLAYERS
                            ? a.players.stream().map(n -> n.toLowerCase(Locale.ROOT)).distinct().sorted().toList() : List.of();
                    Agreement made = new Agreement("a" + nextAgreement++, player, p.name, text, checked.scope(), names, now, secret, null);
                    agreements.add(made);
                    undo.add(agreementEntry("agreement_added", made));
                    added.add(made.id);
                    if (checked.why() != null) logCheck(made, a.scope, checked);
                    if (a.scope != Scope.SELF && checked.kept()) {
                        JsonObject k = new JsonObject();
                        k.addProperty("agreement", made.id);
                        k.addProperty("why", checked.why());
                        keptOwn.add(k);
                    }
                }
                evicted = trim(player, undo);
                // Observations live in the player's own file: shared.json is rewritten only when agreements changed.
                if (undo.stream().anyMatch(e -> e.get("op").getAsString().startsWith("agreement"))) dirtyShared = true;
            }
            recordUndo(undo);
            changed();
            JsonObject out = new JsonObject();
            out.addProperty("player", name);
            out.addProperty("observations", kept);
            out.add("agreements", added);
            if (!keptOwn.isEmpty()) out.add("kept", keptOwn);
            if (dropped > 0) out.addProperty("dropped", dropped);
            if (!evicted.isEmpty()) out.add("evicted", evictedJson(evicted));
            if (secretTurn) out.addProperty("secret", true);
            return out;
        } finally {
            writing.remove(player);
        }
    }

    /**
     * A project note (shared, multi-day): its writer and the request's secrecy recorded; a note written in a secret
     * request is its writer's alone. False when the name is another player's secret note (not overwritten).
     */
    public boolean project(String name, String text, UUID owner, String ownerName, String request, boolean secret, long now) {
        List<JsonObject> undo = new ArrayList<>();
        synchronized (lock) {
            String key = clip(name, 60);
            Project old = projects.get(key);
            if (old != null && old.secret && !java.util.Objects.equals(old.owner, owner)) return false;
            projects.remove(key);
            Project made = new Project(key, clip(text, PROJECT_TEXT), owner, ownerName, secret || (old != null && old.secret), request, now);
            projects.put(key, made);
            JsonObject e = undoEntry("project");
            e.addProperty("name", key);
            if (old != null) e.add("before", projectJson(old));
            e.add("after", projectJson(made));
            undo.add(e);
            int bound = sizes.get().projects(), dropped = 0;
            while (projects.size() > bound) {
                Project gone = projects.remove(projects.keySet().iterator().next());
                JsonObject g = undoEntry("project_dropped");
                g.add("project", projectJson(gone));
                undo.add(g);
                dropped++;
            }
            trimmed("projects", "memory.projects", bound, dropped);
            dirtyShared = true;
        }
        recordUndo(undo);
        changed();
        return true;
    }

    /** When each server-wide bound last said so in the server log (lock held). */
    private final Map<String, Long> warnedAt = new HashMap<>();
    /** How many entries each server-wide bound dropped since start ({@code status}: never silent). */
    private final Map<String, Long> droppedSince = new LinkedHashMap<>();

    /**
     * A bound dropped {@code dropped} of the oldest {@code what}: counted for {@code status} and said in the
     * server log at most hourly per bound (lock held).
     */
    private void trimmed(String what, String setting, int bound, int dropped) {
        if (dropped <= 0) return;
        droppedSince.merge(what, (long) dropped, Long::sum);
        long now = System.currentTimeMillis();
        Long last = warnedAt.get(what);
        if (last != null && now - last < 3_600_000L) return;
        warnedAt.put(what, now);
        if (setting == null) {
            LOG.warn("Almighty memory: the stability bound of {} {} is reached; the oldest go ({} dropped since start; said at most hourly)",
                    bound, what, droppedSince.get(what));
        } else {
            LOG.info("Almighty memory: {} keeps the newest {} ({} in config/almighty-common.toml); the oldest go ({} dropped since start; said at most hourly)",
                    what, bound, setting, droppedSince.get(what));
        }
    }

    /** How many entries each server-wide bound dropped since start (tests). */
    long dropped(String what) {
        synchronized (lock) {
            return droppedSince.getOrDefault(what, 0L);
        }
    }

    /**
     * Each player keeps their newest agreements, the memory its newest in all; what goes is listed for the undo, said
     * in the server log at most hourly, and returned (its ids) for the call's result (G50).
     */
    private List<String> trim(UUID player, List<JsonObject> undo) {
        List<String> evicted = new ArrayList<>();
        int bound = sizes.get().agreements();
        List<Agreement> own = agreements.stream().filter(x -> player.equals(x.owner)).toList();
        for (int i = 0; i < own.size() - bound; i++) {
            agreements.remove(own.get(i));
            undo.add(agreementEntry("agreement_dropped", own.get(i)));
            evicted.add(own.get(i).id);
        }
        trimmed("agreements_per_player", "memory.agreements_per_player", bound, evicted.size());
        int dropped = 0;
        while (agreements.size() > AGREEMENTS) {
            Agreement gone = agreements.removeFirst();
            undo.add(agreementEntry("agreement_dropped", gone));
            evicted.add(gone.id);
            dropped++;
        }
        trimmed("agreements", null, AGREEMENTS, dropped);
        return evicted;
    }

    /** The evicted agreements' ids, for a result. */
    private static JsonArray evictedJson(List<String> ids) {
        JsonArray a = new JsonArray();
        ids.forEach(a::add);
        return a;
    }

    /**
     * Applies the inverses of one change's memory writes ({@link #undoLog} entries, oldest first), newest first (G7):
     * an agreement it added goes, one it dropped comes back while its id is free, an observation it added goes, a
     * project goes back to what it was while it still holds the change's text (one written since is a conflict, kept).
     * What comes back never lowers a secrecy raised since: an agreement or project whose request has been flagged secret
     * returns as its owner's own secret. Labels name ids and project names, never the words (they may be a player's).
     * Returns {@code {removed, restored, conflicts}}.
     */
    public JsonObject revert(JsonArray entries) {
        JsonArray removed = new JsonArray(), restored = new JsonArray(), conflicts = new JsonArray();
        synchronized (lock) {
            for (int i = entries.size() - 1; i >= 0; i--) {
                JsonObject e = entries.get(i).getAsJsonObject();
                try {
                switch (e.get("op").getAsString()) {
                    case "agreement_added" -> {
                        String id = e.getAsJsonObject("agreement").get("id").getAsString();
                        if (agreements.removeIf(a -> a.id.equals(id))) removed.add("agreement " + id);
                    }
                    case "agreement_dropped" -> {
                        Agreement a = agreementFrom(e.getAsJsonObject("agreement"));
                        String id = a.id;
                        if (agreements.stream().anyMatch(x -> x.id.equals(id))) continue;
                        if (!a.secret && (secretRequest(a.request) || secretSince(a.owner, a.time))) {
                            a = new Agreement(a.id, a.owner, a.ownerName, a.text, Scope.SELF, List.of(), a.time, true, a.request);
                        }
                        int at = 0;
                        while (at < agreements.size() && agreements.get(at).time <= a.time) at++;
                        agreements.add(at, a);
                        restored.add("agreement " + a.id);
                    }
                    case "observation" -> {
                        Person p = people.get(UUID.fromString(e.get("player").getAsString()));
                        long time = e.get("time").getAsLong();
                        String text = e.get("text").getAsString();
                        if (p != null && p.observations.removeIf(new java.util.function.Predicate<>() {
                            boolean done;

                            @Override
                            public boolean test(Observation o) {
                                if (done || o.time() != time || !o.text().equals(text)) return false;
                                return done = true;
                            }
                        })) {
                            removed.add("observation about " + p.name);
                            dirtyPeople.add(p.id);
                        }
                    }
                    case "project" -> {
                        String name = e.get("name").getAsString();
                        Project now = projects.get(name);
                        if (now == null || !projectJson(now).equals(e.getAsJsonObject("after"))) {
                            conflicts.add("project " + name + " (" + (now == null ? "gone since" : "written since: kept") + ")");
                            continue;
                        }
                        projects.remove(name);
                        if (e.has("before")) {
                            projects.put(name, guarded(projectFrom(e.getAsJsonObject("before"))));
                            restored.add("project " + name);
                        } else {
                            removed.add("project " + name);
                        }
                    }
                    case "project_dropped" -> {
                        Project x = projectFrom(e.getAsJsonObject("project"));
                        if (projects.containsKey(x.name)) {
                            conflicts.add("project " + x.name + " (written since: kept)");
                            continue;
                        }
                        projects.put(x.name, guarded(x));
                        restored.add("project " + x.name);
                    }
                    case "observation_dropped" -> {
                        Person p = people.get(UUID.fromString(e.get("player").getAsString()));
                        if (p == null) continue;
                        long time = e.get("time").getAsLong();
                        int at = 0;
                        for (Observation o : p.observations) {
                            if (o.time() > time) break;
                            at++;
                        }
                        p.observations.add(at, new Observation(time, e.get("text").getAsString()));
                        restored.add("observation about " + p.name);
                        dirtyPeople.add(p.id);
                    }
                    default -> { }
                }
                } catch (RuntimeException ex) {
                    // A damaged entry never stops the rest of the undo.
                    conflicts.add("entry " + i + " (unreadable: kept)");
                }
            }
            dirtyShared = true;
        }
        changed();
        JsonObject out = new JsonObject();
        out.add("removed", removed);
        out.add("restored", restored);
        out.add("conflicts", conflicts);
        return out;
    }

    /** A project coming back keeps a secrecy its request gained since it left. */
    private Project guarded(Project p) {
        return p.secret || !secretRequest(p.request) && !secretSince(p.owner, p.time) ? p : new Project(p.name, p.text, p.owner, p.ownerName, true, p.request, p.time);
    }

    /**
     * Whether a request of {@code owner}'s was flagged secret at or after {@code time} (or within the look-back before
     * it): a flag raised while the entry was away could not reach it, so it comes back secret (privacy errs closed).
     */
    private boolean secretSince(UUID owner, long time) {
        return owner != null && secretAt.getOrDefault(owner, Long.MIN_VALUE / 2) >= time - FLAG_BACK_MS;
    }

    /** Whether {@code request} has been flagged secret: its acts in the log, agreements or projects say so (lock held). */
    private boolean secretRequest(String request) {
        if (request == null) return false;
        for (Entry e : log) if (e.secret && request.equals(e.request)) return true;
        for (Agreement a : agreements) if (a.secret && request.equals(a.request)) return true;
        for (Project p : projects.values()) if (p.secret && request.equals(p.request)) return true;
        return false;
    }

    // ---- reads --------------------------------------------------------------------------------------------------

    /** The names of players the memory knows. */
    public List<String> names() {
        synchronized (lock) {
            return people.values().stream().map(p -> p.name).toList();
        }
    }

    /** A known player's UUID by name: the exact name, else the only one in another case (G133); null if unknown or several. */
    public UUID uuidOf(String name) {
        synchronized (lock) {
            UUID folded = null;
            int n = 0;
            for (Person p : people.values()) {
                if (p.name.equals(name)) return p.id;
                if (p.name.equalsIgnoreCase(name)) {
                    folded = p.id;
                    n++;
                }
            }
            return n == 1 ? folded : null;
        }
    }

    private boolean visible(Entry e, UUID viewer) {
        if (viewer != null && viewer.equals(e.player)) return true;
        if (e.secret) return false;
        return !e.personal;
    }

    private String author(Entry e, UUID viewer) {
        if (e.player == null) return NOBODY;
        if (e.prank && !e.player.equals(viewer)) return HIDDEN;
        return e.name;
    }

    /**
     * What a viewer may read of an entry: the agent's summary for its requester. Others see the server's own
     * description of a command (the summary may carry a reason the requester gave, the study's M10) and of a prank
     * (the summary may name its author); of other acts the summary ("a windmill"), which is what makes the GM one
     * being across players (V1).
     */
    private String what(Entry e, UUID viewer) {
        if (e.player != null && e.player.equals(viewer)) return e.what;
        return e.prank || e.method.equals("command") || e.method.equals("function") ? e.detail : e.what;
    }

    /** A placeholder or a visible entry, as the viewer may see it. */
    private record Seen(Entry e, boolean placeholder) {}

    /**
     * The entries a viewer may see, oldest first; another player's secret appears once per request as a placeholder,
     * so the GM declines honestly ("that is theirs to tell") instead of saying nothing happened.
     */
    private List<Seen> seen(UUID viewer) {
        List<Seen> out = new ArrayList<>();
        Set<String> placed = new HashSet<>();
        for (Entry e : log) {
            if (visible(e, viewer)) out.add(new Seen(e, false));
            else if (e.secret && e.player != null && placed.add(e.player + " " + e.request)) out.add(new Seen(e, true));
        }
        return out;
    }

    private String line(Seen s, UUID viewer) {
        Entry e = s.e;
        if (s.placeholder) return "[" + time(e.time) + "] for " + e.name + ": " + PRIVATE;
        StringBuilder b = new StringBuilder("[").append(time(e.time)).append("] for ").append(author(e, viewer)).append(": ").append(what(e, viewer));
        if (e.pos != null) {
            b.append(" near ").append(e.pos[0]).append(' ').append(e.pos[1]).append(' ').append(e.pos[2]);
            if (e.dim != null && !e.dim.equals("minecraft:overworld")) b.append(" (").append(e.dim).append(')');
        }
        return b.toString();
    }

    private boolean concerns(Agreement a, UUID viewer, String name) {
        if (viewer != null && viewer.equals(a.owner)) return true;
        // Rule 0 of SharedCheck, also for agreements stored before it: a secret request's agreement is its owner's alone.
        if (a.secret) return false;
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (a.scope == Scope.PLAYERS) return a.players.contains(n);
        if (a.scope == Scope.SERVER) return !a.secret || a.players.contains(n);
        return false;
    }

    private String agreementLine(Agreement a, UUID viewer) {
        String from = viewer != null && viewer.equals(a.owner) ? "" : " from " + a.ownerName;
        String to = a.scope == Scope.PLAYERS ? " (for " + String.join(", ", a.players) + ")" : a.scope == Scope.SERVER ? " (for everyone)" : "";
        return "- [" + time(a.time) + "]" + from + to + ": " + a.text + " {" + a.id + "}";
    }

    /** Whether a project note is visible to the viewer. */
    private static boolean visible(Project p, UUID viewer) {
        return !p.secret || (viewer != null && viewer.equals(p.owner));
    }

    /**
     * The viewer's own transcript, the action log as they may see it, the agreements that concern them and the
     * projects they may read, ranked by shared words with {@code query}; never another player's words.
     */
    public List<String> search(UUID viewer, String name, String query, int k) {
        Set<String> q = Tokens.of(query);
        record Hit(int score, int order, String text) {}
        List<Hit> hits = new ArrayList<>();
        synchronized (lock) {
            Person p = people.get(viewer);
            if (p != null) {
                for (Line l : p.transcript) {
                    int s = Tokens.overlap(q, l.text);
                    if (s > 0) hits.add(new Hit(s, hits.size(), "[" + time(l.time) + "] " + (l.in ? "player" : "you") + ": " + l.text));
                }
            }
            for (Seen s : seen(viewer)) {
                if (s.placeholder) continue;
                String text = what(s.e, viewer) + " " + author(s.e, viewer);
                int score = Tokens.overlap(q, text);
                if (score > 0) hits.add(new Hit(score, hits.size(), line(s, viewer)));
            }
            // Others' server-wide agreements: the newest SERVER_CANDIDATES only (G14 review), as for a request's context.
            int others = 0;
            String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
            for (int i = agreements.size() - 1; i >= 0; i--) {
                Agreement a = agreements.get(i);
                if (!concerns(a, viewer, name)) continue;
                boolean addressed = (viewer != null && viewer.equals(a.owner)) || a.scope != Scope.SERVER || a.players.contains(lower);
                if (!addressed && ++others > SERVER_CANDIDATES) continue;
                int s = Tokens.overlap(q, a.text + " " + a.ownerName);
                if (s > 0) hits.add(new Hit(s + 1, hits.size(), "agreement" + agreementLine(a, viewer).substring(1)));
            }
            for (Project pr : projects.values()) {
                if (!visible(pr, viewer)) continue;
                int s = Tokens.overlap(q, pr.name + " " + pr.text);
                if (s > 0) hits.add(new Hit(s + 1, hits.size(), "project " + pr.name + ": " + clip(pr.text, LINE)));
            }
        }
        hits.sort(Comparator.comparingInt((Hit h) -> -h.score).thenComparingInt(h -> h.order));
        return hits.stream().limit(k).map(Hit::text).toList();
    }

    /** The agreements that concern a player, as lines ({@code ""} when none), without a message to rank by. */
    public String agreementsText(UUID viewer, String name) {
        return agreementsText(viewer, name, "", null, null);
    }

    /**
     * The agreements that concern a player, as lines ({@code ""} when none): their own and every one addressed to them
     * always; of the server-wide ones from others only the {@value #SERVER_AGREEMENTS} that matter here (naming this
     * player, made by a player whose last act was near them, sharing words with the message), near-duplicates dropped.
     * The study's E3: listing every server rule of the whole server in each turn buried the one that mattered.
     */
    public String agreementsText(UUID viewer, String name, String query, String dim, int[] pos) {
        synchronized (lock) {
            List<Agreement> mine = new ArrayList<>(), server = new ArrayList<>();
            String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
            for (Agreement a : agreements) {
                if (!concerns(a, viewer, name)) continue;
                boolean addressed = (viewer != null && viewer.equals(a.owner)) || a.scope != Scope.SERVER || a.players.contains(n);
                (addressed ? mine : server).add(a);
            }
            // Only the newest candidates are ranked (G14 review: the list holds tens of thousands; this runs under the
            // lock the server thread takes for every message), and each owner's last place is found in one log pass.
            if (server.size() > SERVER_CANDIDATES) server = new ArrayList<>(server.subList(server.size() - SERVER_CANDIDATES, server.size()));
            Map<UUID, int[]> places = lastPlaces(dim);
            Set<String> q = Tokens.of(query);
            Map<Agreement, Integer> score = new java.util.IdentityHashMap<>();
            for (Agreement a : server) {
                int s = Tokens.overlap(q, a.text);
                if (!n.isEmpty() && a.text.toLowerCase(Locale.ROOT).contains(n)) s += 3;
                int[] at = a.owner == null ? null : places.get(a.owner);
                if (pos != null && at != null && Math.max(Math.abs(at[0] - pos[0]), Math.abs(at[2] - pos[2])) <= NEAR) s += 2;
                score.put(a, s);
            }
            server.sort(Comparator.comparingInt((Agreement a) -> -score.get(a)).thenComparingLong(a -> -a.time));
            List<Set<String>> seen = new ArrayList<>();
            List<Agreement> picked = new ArrayList<>();
            for (Agreement a : server) {
                if (picked.size() >= SERVER_AGREEMENTS) break;
                Set<String> key = Tokens.of(a.text);
                if (seen.stream().anyMatch(s -> nearDuplicate(key, s))) continue;
                seen.add(key);
                picked.add(a);
            }
            List<String> lines = new ArrayList<>();
            Set<Agreement> shown = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            shown.addAll(mine);
            shown.addAll(picked);
            for (Agreement a : agreements) if (shown.contains(a)) lines.add(agreementLine(a, viewer));
            return lines.isEmpty() ? "" : "Agreements that concern this player (kept by the server; never break one):\n" + String.join("\n", lines);
        }
    }

    /** Server-wide agreements of other players shown with one request. */
    public static final int SERVER_AGREEMENTS = 6;
    /** The newest server-wide agreements of others ranked for one request (the rest are older than any of these). */
    static final int SERVER_CANDIDATES = 512;

    /** Each player's newest logged place in {@code dim}, in one pass over the log (lock held). */
    private Map<UUID, int[]> lastPlaces(String dim) {
        Map<UUID, int[]> out = new java.util.HashMap<>();
        for (int i = log.size() - 1; i >= 0; i--) {
            Entry e = log.get(i);
            if (e.player != null && e.pos != null && java.util.Objects.equals(e.dim, dim)) out.putIfAbsent(e.player, e.pos);
        }
        return out;
    }

    private static boolean nearDuplicate(Set<String> a, Set<String> b) {
        int common = 0;
        for (String t : a) if (b.contains(t)) common++;
        return common >= 0.7 * Math.max(1, Math.min(a.size(), b.size()));
    }

    /**
     * What {@link #share} stored: {@code kept} the reason it stays the requester's own (not shared), else null;
     * {@code evicted} the ids of the oldest agreements this one pushed out of the bounds (G50), else empty.
     */
    public record Shared(Agreement agreement, String kept, List<String> evicted) {}

    /**
     * An agreement the GM records during a turn ({@code memory.share}, the study's {@code remember_for}): this player's
     * permission, relay or promise to named players, or their rule about their own place or things, or an announcement
     * for everyone. It passes {@link SharedCheck} first: a secret request's (rule 0: also when it names players), and
     * anything else the check fails, is stored as the player's own and not shared. Null when it names no other player
     * and is not for everyone. Duplicates of the owner's own text are not added again.
     */
    public Shared share(UUID owner, String ownerName, String text, List<String> players, boolean everyone, boolean secretRequest, long now) {
        return share(owner, ownerName, text, players, everyone, secretRequest, null, now);
    }

    /**
     * As above, for {@code request}: if that request is flagged secret later in the turn (the agent's keep_private on
     * its closing say), {@link #flag} takes the agreement back to the requester's own (rule 0, ADR-11).
     */
    public Shared share(UUID owner, String ownerName, String text, List<String> players, boolean everyone, boolean secretRequest,
                        String request, long now) {
        boolean secret = secretRequest || now - secretAt.getOrDefault(owner, Long.MIN_VALUE / 2) <= FLAG_BACK_MS;
        Scope asked = everyone ? Scope.SERVER : Scope.PLAYERS;
        Agreement made;
        SharedCheck.Result checked;
        List<JsonObject> undo = new ArrayList<>();
        List<String> evicted;
        synchronized (lock) {
            Person p = person(owner, ownerName);
            List<String> names = players.stream().map(x -> x.toLowerCase(Locale.ROOT)).filter(x -> !x.equalsIgnoreCase(p.name)).distinct().sorted().toList();
            if (asked == Scope.PLAYERS && names.isEmpty()) return null;
            checked = SharedCheck.check(clip(text, TEXT), asked, secret);
            String kept = checked.kept() ? checked.why() : null;
            String key = checked.text().toLowerCase(Locale.ROOT);
            for (Agreement x : agreements) {
                if (owner.equals(x.owner) && x.text.strip().toLowerCase(Locale.ROOT).equals(key)) return new Shared(x, kept, List.of());
            }
            made = new Agreement("a" + nextAgreement++, owner, p.name, checked.text(), checked.scope(),
                    checked.scope() == Scope.PLAYERS ? names : List.of(), now, secret, request);
            agreements.add(made);
            undo.add(agreementEntry("agreement_added", made));
            evicted = trim(owner, undo);
            dirtyShared = true;
        }
        recordUndo(undo);
        if (checked.why() != null) logCheck(made, asked, checked);
        changed();
        return new Shared(made, checked.kept() ? checked.why() : null, evicted);
    }

    /** The owner's log: what the check did, never the agreement's text (it may hold a player's private words). */
    private static void logCheck(Agreement made, Scope asked, SharedCheck.Result checked) {
        LOG.info("Almighty memory: agreement {} asked {}, stored {} ({})", made.id, asked.id(), checked.scope().id(), checked.why());
    }

    /** Players whose transcript has lines no consolidation covered yet: name, count, newest line's time; oldest first. */
    public JsonArray backlog() {
        JsonArray out = new JsonArray();
        synchronized (lock) {
            List<Person> waiting = new ArrayList<>();
            for (Person p : people.values()) if (!p.transcript.isEmpty() && p.transcript.getLast().time > p.consolidated) waiting.add(p);
            waiting.sort(Comparator.comparingLong(p -> p.transcript.getLast().time));
            for (Person p : waiting) {
                JsonObject o = new JsonObject();
                o.addProperty("player", p.name);
                o.addProperty("lines", p.transcript.stream().filter(l -> l.time > p.consolidated).count());
                o.addProperty("last", p.transcript.getLast().time);
                out.add(o);
            }
        }
        return out;
    }

    /**
     * What the consolidator needs for one player: transcript lines after the last consolidation ({@code upto}: the
     * newest line's time, to pass back), the observation log, their own agreements with ids, the GM's acts for them
     * (as they see them) and the other players the memory knows. Null when the player is unknown.
     */
    public JsonObject backlog(UUID player) {
        synchronized (lock) {
            Person p = people.get(player);
            if (p == null) return null;
            JsonObject o = new JsonObject();
            o.addProperty("player", p.name);
            JsonArray lines = new JsonArray();
            long upto = p.consolidated;
            for (Line l : p.transcript) {
                if (l.time <= p.consolidated) continue;
                lines.add("[" + time(l.time) + "] " + (l.in ? "player" : "GM") + ": " + l.text);
                upto = Math.max(upto, l.time);
            }
            o.add("lines", lines);
            o.addProperty("upto", upto);
            JsonArray obs = new JsonArray();
            for (Observation x : p.observations) obs.add("[" + time(x.time) + "] " + x.text);
            o.add("observations", obs);
            JsonArray own = new JsonArray();
            for (Agreement a : agreements) {
                if (!player.equals(a.owner)) continue;
                JsonObject j = new JsonObject();
                j.addProperty("id", a.id);
                j.addProperty("text", a.text);
                j.addProperty("scope", a.scope.id());
                own.add(j);
            }
            o.add("agreements", own);
            JsonArray acts = new JsonArray();
            List<Entry> mine = log.stream().filter(e -> player.equals(e.player)).toList();
            for (Entry e : mine.subList(Math.max(0, mine.size() - 10), mine.size())) acts.add(line(new Seen(e, false), player));
            o.add("acts", acts);
            JsonArray others = new JsonArray();
            people.values().stream().filter(x -> !x.id.equals(player)).limit(60).forEach(x -> others.add(x.name));
            o.add("others", others);
            if (p.language != null) o.addProperty("language", p.language);
            return o;
        }
    }

    /**
     * The context of one request, in a fixed order: agreements, the observation log, the last
     * exchanges ({@code memory.exchanges}) verbatim, what the GM did near the player ({@value #NEAR} blocks), the recent
     * server log, related memories (search on the message) and the most related projects.
     */
    public String context(UUID viewer, String name, String query, String dim, int[] pos) {
        List<String> parts = new ArrayList<>();
        String lang = language(viewer);
        // The reply language (the study's E″: W10 answered an English question in Russian): the player's own words
        // decide, their game's language is the hint (ADR-11: the server reads no words for it).
        if (lang != null) {
            parts.add("This player's game is in " + lang + ": reply in the language of their own words (" + lang
                    + " when they are too short to tell).");
        }
        String ag = agreementsText(viewer, name, query, dim, pos);
        if (!ag.isEmpty()) parts.add(ag);
        List<Line> last;
        synchronized (lock) {
            Person p = people.get(viewer);
            if (p != null && !p.observations.isEmpty()) {
                List<String> obs = new ArrayList<>();
                for (Observation o : p.observations) obs.add("- [" + time(o.time) + "] " + o.text);
                parts.add("What you know about this player (dated log, kept by the server):\n" + String.join("\n", obs));
            }
            last = p == null ? List.of() : lastExchanges(p, sizes.get().exchanges());
            if (!last.isEmpty()) {
                List<String> lines = new ArrayList<>();
                for (Line l : last) lines.add("[" + time(l.time) + "] " + (l.in ? "player" : "you") + ": " + l.text);
                parts.add("Last messages with this player:\n" + String.join("\n", lines));
            }
            List<Seen> seen = seen(viewer);
            if (pos != null) {
                List<String> near = new ArrayList<>();
                for (Seen s : seen) {
                    if (!s.placeholder && s.e.pos != null && java.util.Objects.equals(s.e.dim, dim)
                            && Math.max(Math.abs(s.e.pos[0] - pos[0]), Math.abs(s.e.pos[2] - pos[2])) <= NEAR) near.add(line(s, viewer));
                }
                if (!near.isEmpty()) parts.add("Near this player (within " + NEAR + " blocks), what you did:\n"
                        + String.join("\n", near.subList(Math.max(0, near.size() - 8), near.size())));
            }
            if (!seen.isEmpty()) {
                List<String> recent = new ArrayList<>();
                for (Seen s : seen.subList(Math.max(0, seen.size() - 8), seen.size())) recent.add(line(s, viewer));
                parts.add("Server log (what you did recently, for everyone):\n" + String.join("\n", recent));
            }
        }
        List<String> related = search(viewer, name, query, 5);
        if (!related.isEmpty()) parts.add("Possibly related memories (search on this message):\n- " + String.join("\n- ", related));
        StringBuilder words = new StringBuilder(query == null ? "" : query);
        for (Line l : last.subList(Math.max(0, last.size() - 3), last.size())) words.append(' ').append(l.text);
        Set<String> q = Tokens.of(words.toString());
        synchronized (lock) {
            List<Project> ranked = projects.values().stream().filter(p -> visible(p, viewer))
                    .filter(p -> Tokens.overlap(q, p.name + " " + p.text) > 0)
                    .sorted(Comparator.comparingInt((Project p) -> -Tokens.overlap(q, p.name + " " + p.text))).limit(3).toList();
            if (!ranked.isEmpty()) {
                List<String> lines = new ArrayList<>();
                for (Project p : ranked) lines.add("- " + p.name + ": " + clip(p.text, 500));
                parts.add("Project notes (shared, most related):\n" + String.join("\n", lines));
            }
        }
        return parts.isEmpty() ? "(nothing remembered yet)" : String.join("\n\n", parts);
    }

    /** The last {@code n} exchanges: from the player's {@code n}th-last message on, the GM's lines included. */
    private static List<Line> lastExchanges(Person p, int n) {
        List<Line> all = new ArrayList<>(p.transcript);
        int from = all.size(), ins = 0;
        while (from > 0 && ins < n) {
            from--;
            if (all.get(from).in) ins++;
        }
        return all.subList(from, all.size());
    }

    /** Counts for {@code status} and {@code /almighty requests}. */
    public JsonObject describe() {
        synchronized (lock) {
            JsonObject o = new JsonObject();
            o.addProperty("players", people.size());
            o.addProperty("agreements", agreements.size());
            o.addProperty("log", log.size());
            o.addProperty("projects", projects.size());
            if (!droppedSince.isEmpty()) {
                // What a server-wide bound dropped since start (G38: never silent).
                JsonObject d = new JsonObject();
                droppedSince.forEach(d::addProperty);
                o.add("dropped", d);
            }
            return o;
        }
    }

    private Person person(UUID id, String name) {
        Person p = people.computeIfAbsent(id, k -> new Person(k, name == null ? k.toString() : name));
        if (name != null) p.name = name;
        return p;
    }

    private String time(long ms) {
        ZoneId z = zone.get();
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT).format(Instant.ofEpochMilli(ms).atZone(z == null ? ZoneId.systemDefault() : z));
    }

    static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').strip();
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }

    // ---- files --------------------------------------------------------------------------------------------------

    private void changed() {
        if (dir == null) return;
        synchronized (lock) {
            if (saveQueued) return;
            saveQueued = true;
            if (saver == null) {
                saver = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "Almighty memory");
                    t.setDaemon(true);
                    return t;
                });
            }
            saver.schedule(this::save, SAVE_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    /** Write what changed now (the saver thread, or {@link #close}); one write at a time. */
    public synchronized void save() {
        if (dir == null) return;
        Map<Path, String> writes = new LinkedHashMap<>();
        SharedState shared = null;
        synchronized (lock) {
            saveQueued = false;
            for (UUID id : dirtyPeople) {
                Person p = people.get(id);
                if (p != null) writes.put(dir.resolve("players").resolve(id + ".json"), personJson(p).toString());
            }
            dirtyPeople.clear();
            // Copied under the lock (agreements and projects are immutable records), serialized outside it: the
            // server thread takes this lock for every message heard (G14 review: tens of thousands of agreements).
            if (dirtyShared) shared = new SharedState(nextAgreement, List.copyOf(agreements), List.copyOf(projects.values()), Map.copyOf(secretAt));
            if (dirtyLog) writes.put(dir.resolve("log.json"), logJson().toString());
            dirtyShared = dirtyLog = false;
        }
        if (shared != null) writes.put(dir.resolve("shared.json"), sharedJson(shared).toString());
        for (var w : writes.entrySet()) {
            try {
                Files.createDirectories(w.getKey().getParent());
                Path tmp = w.getKey().resolveSibling(w.getKey().getFileName() + ".tmp");
                Files.writeString(tmp, w.getValue(), StandardCharsets.UTF_8);
                Files.move(tmp, w.getKey(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                LOG.warn("Almighty: could not write {}: {}", w.getKey(), e.toString());
            }
        }
    }

    /** Server stop: write everything that changed, then end the saver. */
    public void close() {
        save();
        synchronized (lock) {
            if (saver != null) saver.shutdownNow();
            saver = null;
        }
    }

    private static JsonObject personJson(Person p) {
        JsonObject o = new JsonObject();
        o.addProperty("id", p.id.toString());
        o.addProperty("name", p.name);
        JsonArray t = new JsonArray();
        for (Line l : p.transcript) {
            JsonObject j = new JsonObject();
            j.addProperty("time", l.time);
            j.addProperty("in", l.in);
            j.addProperty("text", l.text);
            t.add(j);
        }
        o.add("transcript", t);
        JsonArray obs = new JsonArray();
        for (Observation x : p.observations) {
            JsonObject j = new JsonObject();
            j.addProperty("time", x.time);
            j.addProperty("text", x.text);
            obs.add(j);
        }
        o.add("observations", obs);
        if (p.language != null) o.addProperty("language", p.language);
        if (p.consolidated > 0) o.addProperty("consolidated", p.consolidated);
        return o;
    }

    /** What {@code shared.json} holds, copied under the lock. */
    private record SharedState(long nextAgreement, List<Agreement> agreements, List<Project> projects, Map<UUID, Long> secretAt) {}

    private static JsonObject sharedJson(SharedState st) {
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

    private static JsonObject agreementJson(Agreement x) {
        JsonObject j = new JsonObject();
        j.addProperty("id", x.id);
        j.addProperty("owner", x.owner.toString());
        j.addProperty("owner_name", x.ownerName);
        j.addProperty("text", x.text);
        j.addProperty("scope", x.scope.id());
        JsonArray names = new JsonArray();
        x.players.forEach(names::add);
        j.add("players", names);
        j.addProperty("time", x.time);
        if (x.secret) j.addProperty("secret", true);
        if (x.request != null) j.addProperty("request", x.request);
        return j;
    }

    private static Agreement agreementFrom(JsonObject j) {
        List<String> names = new ArrayList<>();
        j.getAsJsonArray("players").forEach(n -> names.add(n.getAsString()));
        return new Agreement(j.get("id").getAsString(), UUID.fromString(j.get("owner").getAsString()),
                j.get("owner_name").getAsString(), j.get("text").getAsString(), Scope.of(j.get("scope").getAsString()),
                List.copyOf(names), j.get("time").getAsLong(), j.has("secret"),
                j.has("request") ? j.get("request").getAsString() : null);
    }

    private static JsonObject projectJson(Project x) {
        JsonObject j = new JsonObject();
        j.addProperty("name", x.name);
        j.addProperty("text", x.text);
        if (x.owner != null) j.addProperty("owner", x.owner.toString());
        if (x.ownerName != null) j.addProperty("owner_name", x.ownerName);
        if (x.secret) j.addProperty("secret", true);
        if (x.request != null) j.addProperty("request", x.request);
        j.addProperty("time", x.time);
        return j;
    }

    private static Project projectFrom(JsonObject j) {
        return new Project(j.get("name").getAsString(), j.get("text").getAsString(),
                j.has("owner") ? UUID.fromString(j.get("owner").getAsString()) : null,
                j.has("owner_name") ? j.get("owner_name").getAsString() : null, j.has("secret"),
                j.has("request") ? j.get("request").getAsString() : null, j.get("time").getAsLong());
    }

    private JsonObject logJson() {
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

    /**
     * Each file on its own (#578): a damaged one is set aside as {@code <name>.damaged-<time>} with a warning, so the
     * rest still loads and the next save never overwrites what could not be read; the owner can repair and put it back.
     */
    private void load() {
        Path players = dir.resolve("players");
        if (Files.isDirectory(players)) {
            List<Path> files;
            try (var list = Files.list(players)) {
                files = list.filter(x -> x.getFileName().toString().endsWith(".json")).sorted().toList();
            } catch (IOException e) {
                LOG.warn("Almighty: could not list the memory in {}: {}", players, e.toString());
                files = List.of();
            }
            for (Path f : files) loadFile(f, this::loadPerson);
        }
        if (!loadFile(dir.resolve("shared.json"), this::loadShared) && nextAgreement == 1) {
            // Kept changes may name the old agreements by id (undo of agreement_added): new ids never reuse theirs.
            nextAgreement = System.currentTimeMillis() / 1000;
        }
        loadFile(dir.resolve("log.json"), this::loadLog);
    }

    /** Whether {@code f} is absent or loaded; false when it was damaged (and set aside). */
    private boolean loadFile(Path f, java.util.function.Consumer<JsonObject> into) {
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

    private void loadPerson(JsonObject o) {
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
        people.put(p.id, p);
    }

    private void loadShared(JsonObject shared) {
        // The counter first (a file failing later still keeps new ids past the old); the rest is read whole before any is kept.
        nextAgreement = shared.get("next_agreement").getAsLong();
        List<Agreement> as = new ArrayList<>();
        for (JsonElement e : shared.getAsJsonArray("agreements")) as.add(agreementFrom(e.getAsJsonObject()));
        Map<String, Project> ps = new LinkedHashMap<>();
        for (JsonElement e : shared.getAsJsonArray("projects")) {
            Project x = projectFrom(e.getAsJsonObject());
            ps.put(x.name, x);
        }
        Map<UUID, Long> flags = new HashMap<>();
        if (shared.get("secret_at") instanceof JsonObject f) {
            f.entrySet().forEach(en -> flags.put(UUID.fromString(en.getKey()), en.getValue().getAsLong()));
        }
        agreements.addAll(as);
        projects.putAll(ps);
        secretAt.putAll(flags);
    }

    private void loadLog(JsonObject logFile) {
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
        log.addAll(read);
    }

    private static JsonObject read(Path f) throws IOException {
        if (!Files.isRegularFile(f)) return null;
        return JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
    }
}
