package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.JsonFile;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.scope.ScopePaths;
import ua.zentix.almighty.scope.Scopes;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.stream.Words;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The mind registry (gm-sessions WP3, contracts C1 and C4): every mind the host runs, persisted per world in
 * {@code <world>/almighty/minds.json} (owner-only, written off the server thread). A mind has a name unique among live
 * minds, its opener (and its owner, the person whose request opened it), brief, model, effort, what its opener dropped of its own
 * rights, budget and spend, an end time, live or batch delivery, the scope it was opened in (stopping that scope closes
 * it) and its own root {@code mind:<name>}, the host's session id and a bearer token.
 *
 * <p>Tokens (C1): 32 random bytes in hex, minted at open and revoked at close, never logged; only their SHA-256 is on
 * disk, so a restart mints each live mind a new one (the host reads it from {@code host.minds}, which it calls after
 * every bridge gap, and from a {@code set} item). The bridge maps a token to the host agent acting as that mind
 * ({@link #authenticate}); the token never comes from parameters.
 *
 * <p>Inbox (C4): a line to a mind is an event on {@code mind/<m>} with delivery id {@code d<seq>}; until the host acks
 * it the registry keeps it (and redelivers it after a host or server restart, with what calls made for it already did).
 * Every delivery carries whose authority it is (P1, {@link Gate.Actor}): a line its speaker's, a note its writer's;
 * a call of the mind serves one of the requests its current work holds ({@link Gate#asking}, {@code for}), however long the work
 * lives. The host protocol is {@link Host}.
 *
 * <p>Thread-safe: the bridge's threads (mind and host methods) and the server thread (lines, stops) share one lock.
 */
public final class Minds {
    private static final Logger LOG = LoggerFactory.getLogger(Minds.class);
    /** A mind's name: as it appears in {@code mind/<name>} and {@code mind:<name>}. */
    public static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,48}");
    /** The opener of a mind the owner's default route opened (a person's companion): the host agent's floor. */
    public static final String ROUTE = "route";
    /**
     * A model name as the GM writes it: Claude Code's alias ({@code opus}) or a full id, passed to Claude Code as it is,
     * which accepts or refuses it (the host tells a refusal as {@code host.limit failed}). Empty means the opener's (a
     * mind's own), else Claude Code's default. This is only the shape of a plain token, not a list of models.
     */
    public static final Pattern MODEL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:@/\\[\\]-]{0,127}");
    public static final Set<String> EFFORTS = Set.of("low", "medium", "high", "xhigh", "max");
    /** The stability bounds: live minds on one server, closed ones kept for {@code list}, unacked deliveries per mind. */
    static final int MAX_LIVE = 1024, MAX_CLOSED = 64, MAX_INBOX = 512;

    /** What one delivery remembers of the calls made for it (redelivery shows them). */
    static final int MAX_EFFECTS = 20;
    public static final int MAX_BRIEF = 20_000, MAX_DROP = 64;

    /** What the rest of the server does when the registry moves (the status line, the away timer). Server or bridge thread. */
    public interface Told {
        /** The host took the person's line: it reached their mind. */
        default void taken(UUID person) {}

        /** The turn that read the person's line ended. */
        default void acked(UUID person) {}

        /** The person's line reached no mind that will read it (closed): never silent, they are told. */
        default void unheard(UUID person) {}

        /** The turn that read the person's line ended with nothing said or done for them, and no reply could go: they are told. */
        default void unanswered(UUID person) {}

        /** A hold or limit changed: status lines may show another place in line. */
        default void limits() {}
    }

    final Object lock = new Object();
    final Map<String, Mind> live = new LinkedHashMap<>();
    final Map<String, Mind> closed = new LinkedHashMap<>();
    private final Map<String, String> byToken = new HashMap<>();
    final Streams streams;
    final Scopes scopes;
    final LongSupplier clock;
    private final JsonFile file;
    volatile Told told = new Told() {};
    volatile Supplier<String> hostAgent = () -> "gm";
    /** {@code [minds] quiet_s}: the quiet window that gathers a person's lines in quick succession into one turn (unset: none). */
    volatile Supplier<Integer> quietS = () -> 0;
    volatile Supplier<Double> personBudget = () -> 0.0;
    volatile Powers powers = new Powers() {};
    final Host host;

    /**
     * #618: the powers the host enforces for a mind (box, web, unboxed engine), as the gate computes them like every
     * right of the mind ({@code Gate.powers}), and whether a person holds one themself ({@code lacks} on their lines).
     * Called under the registry's lock: the gate reads the policy and the table, never the registry's lock again.
     */
    public interface Powers {
        default List<String> of(ua.zentix.almighty.policy.Gate.MindCap cap) {
            return List.of();
        }

        default boolean personHolds(UUID person, String power) {
            return false;
        }

        /** Who can give a mind with these caps {@code power}, as a refusal's last sentence ("Ann can allow it."); null: unknown. */
        default String canAllow(ua.zentix.almighty.policy.Gate.MindCap cap, String power) {
            return null;
        }

        /** As {@link #canAllow} for a person's own rights. */
        default String canAllowPerson(UUID person, String power) {
            return null;
        }
    }

    /** {@code file} null: in memory only (GameTest, unit tests). */
    public Minds(java.nio.file.Path file, Streams streams, Scopes scopes, LongSupplier clock) {
        this.streams = streams;
        this.scopes = scopes;
        this.clock = clock;
        this.file = file == null ? null : new JsonFile(file, "minds", true);
        this.host = new Host(this);
        if (streams != null) streams.listen(unasked);
    }

    /** Kept to stop listening at {@link #close}. */
    private final java.util.function.Consumer<JsonObject> unasked = this::unasked;

    /**
     * Game 07.12 (B): the one routing point for changes the server made to work by itself. An event on any stream that
     * carries {@code unasked: true} and a {@code scope} (marked at its source: a rule turned off or failing, work held for a lost
     * right, a rule resumed, a job that ended with no call waiting, a bot the server removed) goes to the live mind whose
     * tree holds that scope, as a note on {@code mind/<m>} carrying nobody's authority ({@link Gate#asking}):
     * so without the fields its {@code untrusted} marker lists, which may quote somebody's words ({@code events} shows them).
     * Replies to calls and planned ends carry no mark, so they make no note. Any thread (the streams' listener).
     */
    private void unasked(JsonObject e) {
        try {
            routeUnasked(e);
        } catch (RuntimeException ex) {
            // Never into the appender's bookkeeping (a rule turning off, a job ending): the note is lost, said in the log.
            org.slf4j.LoggerFactory.getLogger(Minds.class).warn("Almighty: routing a server change to its mind: {}", ex.toString());
        }
    }

    private void routeUnasked(JsonObject e) {
        if (!(e.get("unasked") instanceof com.google.gson.JsonPrimitive u) || !u.isBoolean() || !u.getAsBoolean()) return;
        if (!(e.get("scope") instanceof com.google.gson.JsonPrimitive s) || !s.isString()) return;
        String scope = s.getAsString(), mind = null;
        synchronized (lock) {
            for (Mind m : live.values()) {
                if (ScopePaths.within(scope, m.root())) {
                    mind = m.name;
                    break;
                }
            }
        }
        if (mind == null) return;
        JsonObject event = e.deepCopy();
        event.remove("unasked");
        Words.strip(event);
        JsonObject note = new JsonObject();
        note.addProperty("type", "note");
        note.addProperty("origin", "note");
        note.addProperty("text", "Your work changed while no call of yours waited for it (" + said(event, scope) + ")");
        note.add("event", event);
        // Nobody wrote it: no actor rides on it, so the mind's owner stands (as for a timer or the server's own rule).
        note(mind, Streams.Source.SERVER, note, List.of());
    }

    /**
     * What an unasked event says, from its own fields with no per-type table (07.12b C: "rule.off in …" left the mind
     * guessing which rule): the type's head and the subject ({@code name}, else the field named after the head:
     * {@code job}, {@code rule}, {@code bot}; a head with no field of its own and a {@code kind} and {@code id}, as
     * {@code work.held}: that kind and id), the {@code change} it belongs to (what the call that started it answered with),
     * the scope, what happened ({@code state}, else {@code event}, else the
     * type's tail), then {@code reason} or {@code error} and its {@code line}. "rule chaos-autopilot in …/worker off:
     * 203.8 ms over 20 ticks", "job 38 in …/surprise-nuke failed: NullPointerException … (line 5)".
     */
    static String said(JsonObject event, String scope) {
        String type = text(event, "type");
        if (type == null) type = "event";
        int dot = type.indexOf('.');
        String head = dot < 0 ? type : type.substring(0, dot);
        String subject;
        if (!event.has(head) && text(event, "kind") != null && text(event, "id") != null) {
            // Work of some kind (work.held: kind and id, its name the person's): the work, not the person.
            head = text(event, "kind");
            subject = text(event, "id");
        } else {
            subject = text(event, "name");
            if (subject == null) subject = text(event, head);
        }
        String what = text(event, "state");
        if (what == null) what = text(event, "event");
        if (what == null && dot >= 0) what = type.substring(dot + 1);
        String why = text(event, "reason");
        if (why == null) why = text(event, "error");
        String line = text(event, "line");
        String change = text(event, "change");
        StringBuilder out = new StringBuilder(head);
        if (subject != null) out.append(' ').append(subject);
        if (change != null) out.append(" of change ").append(change);
        out.append(" in ").append(scope);
        if (what != null) out.append(' ').append(what);
        if (why != null) out.append(": ").append(why);
        if (line != null) out.append(" (line ").append(line).append(')');
        return out.toString();
    }

    /** A field as text when it is a string or number, else null. */
    private static String text(JsonObject o, String key) {
        return o.get(key) instanceof com.google.gson.JsonPrimitive p && !p.isBoolean() ? p.getAsString() : null;
    }

    /** Read the saved registry (after {@link #settings}). */
    public void load() {
        if (file != null) load(file.read());
    }

    public Host host() {
        return host;
    }

    public void told(Told t) {
        this.told = t;
    }

    /** The owner's settings: the agent the host runs as, the per-person budget. */
    public void settings(Supplier<String> hostAgent, Supplier<Double> personBudget) {
        this.hostAgent = hostAgent;
        this.personBudget = personBudget;
    }

    /** The owner's quiet window ({@code [minds] quiet_s}, {@link Host}): 0 hands every line over at once. */
    public void quiet(Supplier<Integer> seconds) {
        this.quietS = seconds;
    }

    long quietMs() {
        return quietS.get() * 1000L;
    }

    /** The owner's role for the game master ({@code knowledge/GmRoles}): a companion's brief carries it. */
    private volatile Supplier<String> role = () -> null;

    public void role(Supplier<String> role) {
        this.role = role;
    }

    /** Where a mind's powers and a person's own come from (the gate; GmServer). */
    public void powers(Powers p) {
        this.powers = p;
    }

    /** Under the lock: the powers the mind holds now (its caps and drops, the table as it stands). */
    List<String> powersOf(Mind m) {
        return List.copyOf(powers.of(cap(m)));
    }

    /** Under the lock: the host's start info for a mind, its powers now included (and remembered as told). */
    JsonObject info(Mind m) {
        JsonObject o = m.info();
        m.powers = powersOf(m);
        addPowers(o, m, m.powers);
        return o;
    }

    /**
     * Under the lock: {@code powers} on a host item, and {@code allow}: for each power the mind lacks, who can give it
     * (a refusal's last sentence), so the mind answers a request for it as the bridge answers a refused call (#618).
     */
    void addPowers(JsonObject item, Mind m, List<String> held) {
        JsonArray p = new JsonArray();
        held.forEach(p::add);
        item.add("powers", p);
        JsonObject allow = new JsonObject();
        var cap = cap(m);
        for (ua.zentix.almighty.policy.Node n : ua.zentix.almighty.policy.Gate.POWERS) {
            if (held.contains(n.id())) continue;
            String who = powers.canAllow(cap, n.id());
            if (who != null) allow.addProperty(n.id(), who);
        }
        item.add("allow", allow);
    }

    /** Under the lock: what the gate reads of a mind. */
    static Gate.MindCap cap(Mind m) {
        return new Gate.MindCap(m.capAgent, m.owner(), m.dropAll, m.name);
    }

    public String hostAgent() {
        return hostAgent.get();
    }

    // ---- tokens (C1) ----

    private static final SecureRandom RANDOM = new SecureRandom();

    static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A fresh token for {@code m} (the old one stops working at once). Under the lock. */
    void mint(Mind m) {
        if (m.tokenHash != null) byToken.remove(m.tokenHash);
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        m.token = HexFormat.of().formatHex(b);
        m.tokenHash = hash(m.token);
        byToken.put(m.tokenHash, m.name);
    }

    /**
     * The live mind whose bearer token the header carries, or null. A lookup by the token's SHA-256: the hash, not the
     * secret, is what the comparison sees.
     */
    public String authenticate(String header) {
        if (header == null || !header.startsWith("Bearer ")) return null;
        String given = header.substring("Bearer ".length()).strip();
        if (given.length() != 64) return null;
        String h = hash(given);
        synchronized (lock) {
            String name = byToken.get(h);
            Mind m = name == null ? null : live.get(name);
            return m != null && h.equals(m.tokenHash) ? name : null;
        }
    }

    // ---- open, set, close ----

    /** What a mind is opened with ({@link #open}); the caller computed who opens it and what it inherits. */
    public record Opening(String name, String opener, UUID person, String personName, String capAgent,
                          List<String> drop, Set<String> dropAll, String brief, String model, String effort, double budgetUsd,
                          long ttlMs, boolean batch, int batchS, String scope) {}

    /** What a mind's rights inherit (the gate's caps and the drops) and whom its own turns act as, by name; null for a mind not live. */
    public record Caps(String capAgent, Gate.Actor owner, Set<String> drop, String model) {}

    public Caps caps(String mind) {
        synchronized (lock) {
            Mind m = live.get(mind);
            return m == null ? null : new Caps(m.capAgent, m.owner(), m.dropAll, m.model);
        }
    }

    /** Under the lock: whom a call of its work that names nobody acts as ({@link #acting}). */
    static List<Gate.Actor> actingOf(Mind m) {
        // Its owner, a person, always bounds it (the mind never acts above whoever's request opened it or whom it serves).
        List<Gate.Actor> asking = Gate.asking(m.work);
        Gate.Actor owner = m.owner();
        if (!asking.isEmpty() && (owner.person() == null || asking.contains(owner))) return asking;
        List<Gate.Actor> out = new ArrayList<>(List.of(owner));
        out.addAll(asking);
        return out;
    }

    /** Whom a call of {@code mind} that names nobody acts as now ({@link Gate#asking}), its owner included. Empty for a mind not live. */
    public List<Gate.Actor> acting(String mind) {
        synchronized (lock) {
            Mind m = live.get(mind);
            return m == null ? List.of() : actingOf(m);
        }
    }

    /** The requests {@code mind}'s current work holds (P1, the gate's {@code work}), the one that started it first. */
    public List<Gate.Request> work(String mind) {
        synchronized (lock) {
            Mind m = live.get(mind);
            return m == null ? List.of() : List.copyOf(m.work);
        }
    }

    /**
     * Under the lock: a delivery is handed to the host. Work started while the mind was idle (no turn, no background
     * task, nothing handed unacked) is new; otherwise its request joins the work's, and none is merged into another. A
     * note nobody wrote (the server's) adds nobody: while nobody asks anything, the work is the owner's own turn.
     */
    void handed(Mind m, Mind.Delivery d) {
        boolean open = m.inbox.values().stream().anyMatch(x -> x != d && x.item > 0);
        if (m.idle && !open) m.work.clear();
        m.idle = false;
        Gate.Request q = new Gate.Request("line".equals(d.kind) ? Gate.Request.Kind.LINE : d.rule ? Gate.Request.Kind.RULE : Gate.Request.Kind.NOTE, d.by);
        // No bound but the people themselves: dropping one could drop a limit while their work still runs. The newest last.
        if (!d.by.isEmpty()) {
            boolean first = !m.work.isEmpty() && m.work.getFirst().equals(q);
            if (!first) {
                m.work.remove(q);
                m.work.add(q);
            }
        }
        saveSoon();
    }

    /** The host's word on whether a mind is busy (a turn runs or a background task lives): idle work ends at the next delivery. */
    void busy(Mind m, boolean busy) {
        m.idle = !busy;
    }

    public boolean isLive(String mind) {
        synchronized (lock) {
            return live.containsKey(mind);
        }
    }

    /** Live minds opened by this principal, or for this person (a person's limit counts what was opened for them). */
    public int openedBy(String principal, UUID person) {
        synchronized (lock) {
            int n = 0;
            for (Mind m : live.values()) {
                if (person != null ? person.equals(m.person) : principal.equals(m.opener) && m.person == null) n++;
            }
            return n;
        }
    }

    /** Open a mind: registered, given a token, and an {@code open} item for the host. */
    public JsonObject open(Opening o) throws RpcException {
        if (!NAME.matcher(o.name()).matches()) throw RpcException.badRequest("name: 1-48 lowercase letters, digits, - and _");
        Mind m;
        synchronized (lock) {
            if (live.containsKey(o.name())) throw RpcException.conflict("A live mind is already called " + o.name() + ": close it or pick another name");
            if (live.size() >= MAX_LIVE) throw new RpcException(429, "limit", "Already " + MAX_LIVE + " live minds on this server: close some");
            long now = clock.getAsLong();
            m = new Mind(o.name(), now);
            m.opener = o.opener();
            m.person = o.person();
            m.personName = o.personName();
            m.capAgent = o.capAgent();
            // Its opening request's turn is its owner's: the work starts as them.
            m.work.add(new Gate.Request(Gate.Request.Kind.NOTE, List.of(m.owner())));
            m.drop = List.copyOf(o.drop());
            m.dropAll = Set.copyOf(o.dropAll());
            m.brief = o.brief();
            m.model = o.model();
            m.effort = o.effort();
            m.budgetUsd = o.budgetUsd();
            m.expires = o.ttlMs() > 0 ? now + o.ttlMs() : 0;
            m.batch = o.batch();
            m.batchS = o.batchS();
            m.scope = o.scope();
            mint(m);
            closed.remove(m.name);
            live.put(m.name, m);
            host.control(host.open(m));
            saveSoon();
        }
        // A mind of this name before was closed with a fenced stop of its root (nobody is left to confirm it): the new
        // mind starts unfenced.
        if (scopes.exists(m.root())) scopes.lift(m.root());
        JsonObject out = describe(m);
        out.addProperty("opened", true);
        return out;
    }

    /** A change of a live mind ({@code set}); each null field is left as it is. */
    public record Change(String brief, String model, String effort, List<String> drop, Double budgetUsd, Long ttlMs, Boolean batch,
                         Integer batchS) {}

    public JsonObject set(String name, Change c) throws RpcException {
        Mind m;
        synchronized (lock) {
            m = live.get(name);
            if (m == null) throw RpcException.notFound("No live mind " + name);
            JsonObject item = new JsonObject();
            if (c.brief() != null) {
                m.brief = c.brief();
                item.addProperty("brief", m.brief);
            }
            if (c.model() != null) {
                m.model = c.model();
                item.addProperty("model", m.model);
            }
            if (c.effort() != null) {
                m.effort = c.effort();
                item.addProperty("effort", m.effort);
            }
            if (c.drop() != null) {
                // Only more: a drop is never given back (what the mind already learned stays learned).
                LinkedHashSet<String> all = new LinkedHashSet<>(m.drop);
                all.addAll(c.drop());
                m.drop = List.copyOf(all);
                LinkedHashSet<String> every = new LinkedHashSet<>(m.dropAll);
                every.addAll(c.drop());
                m.dropAll = Set.copyOf(every);
                JsonArray d = new JsonArray();
                m.drop.forEach(d::add);
                item.add("drop", d);
                // A dropped power leaves the box or the web now, not at the next look (#618).
                List<String> now = powersOf(m);
                if (!now.equals(m.powers)) {
                    m.powers = now;
                    addPowers(item, m, now);
                }
            }
            if (c.budgetUsd() != null) m.budgetUsd = c.budgetUsd();
            if (c.ttlMs() != null) m.expires = c.ttlMs() > 0 ? clock.getAsLong() + c.ttlMs() : 0;
            if (c.batch() != null) {
                m.batch = c.batch();
                item.addProperty("delivery", m.batch ? "batch" : "live");
            }
            if (c.batchS() != null) {
                m.batchS = c.batchS();
                item.addProperty("batch_s", m.batchS);
            }
            if (!item.isEmpty()) {
                item.addProperty("kind", "set");
                item.addProperty("mind", m.name);
                host.control(item);
            }
            saveSoon();
        }
        told.limits();
        return describe(m);
    }

    /**
     * Mark a mind closed (its token revoked, its inbox gone, a {@code close} item for the host); true if it was live.
     * Its scope's work stops with it: the caller stops {@code mind:<name>} on the server thread ({@code Scopes.stop}).
     */
    public boolean close(String name, String reason) {
        List<UUID> unheard = new ArrayList<>();
        synchronized (lock) {
            Mind m = live.remove(name);
            if (m == null) return false;
            m.state = Mind.State.CLOSED;
            if (m.tokenHash != null) byToken.remove(m.tokenHash);
            m.token = null;
            for (Mind.Delivery d : m.inbox.values()) if (d.person != null && "line".equals(d.kind)) unheard.add(d.person);
            m.inbox.clear();
            m.stops.clear();
            m.work.clear();
            closed.put(name, m);
            while (closed.size() > MAX_CLOSED) closed.remove(closed.keySet().iterator().next());
            JsonObject item = new JsonObject();
            item.addProperty("kind", "close");
            item.addProperty("mind", name);
            if (reason != null) item.addProperty("reason", reason);
            host.control(item);
            host.closed(name);
            saveSoon();
        }
        // Never silent: a line the closed mind never read is told to its person.
        for (UUID p : new LinkedHashSet<>(unheard)) told.unheard(p);
        told.limits();
        return true;
    }

    /** Minds whose end time passed (server thread, once a second): closed, their scope's work stopped. */
    public List<String> expired() {
        long now = clock.getAsLong();
        List<String> out = new ArrayList<>();
        synchronized (lock) {
            for (Mind m : live.values()) if (m.expires > 0 && now >= m.expires) out.add(m.name);
        }
        return out;
    }

    // ---- what a mind may see ----

    /** Whether {@code path} is hidden from the mind by a {@code file:<path>} drop (the file, or a folder above it). */
    public boolean hidden(String mind, String path) {
        Caps c = caps(mind);
        if (c == null) return false;
        for (String d : c.drop()) {
            if (!d.startsWith("file:")) continue;
            String p = d.substring(5);
            while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
            if (p.isEmpty() || path.equals(p) || path.startsWith(p + "/")) return true;
        }
        return false;
    }

    /** Whether the mind serves this person now: its owner, an actor of its current work, or the speaker of a line it holds. */
    public boolean serves(String mind, UUID person) {
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m == null) return false;
            if (person.equals(m.person)) return true;
            for (Gate.Request q : m.work) for (Gate.Actor a : q.by()) if (person.equals(a.person())) return true;
            for (Mind.Delivery d : m.inbox.values()) if (person.equals(d.person)) return true;
            return false;
        }
    }

    /** Background work of a mind, for a person: the mind's name and what a task was started for, or null where only that
     * it works is theirs to know. */
    public record Doing(String mind, String text) {}

    /** What {@link #doing} found: at most as many as asked for, and how many it left out. */
    public record Background(List<Doing> shown, int more) {}

    /**
     * What the minds that serve this person now ({@link #serves}) do in the background, at most {@code max} lines. A
     * task does not say who asked for it, so its text is shown only where all of the mind's work is this person's
     * ({@link #alone}); of a mind that works for others too, only that it works. The text is a model's and goes to chat,
     * so it is cleaned as a call's summary is ({@link ua.zentix.almighty.policy.Summary#clean}); one that spells the
     * server's own text is left out.
     */
    public Background doing(UUID person, int max) {
        List<Doing> shown = new ArrayList<>();
        int more = 0;
        synchronized (lock) {
            for (Mind m : live.values()) {
                if (m.tasks.isEmpty() || !serves(m.name, person)) continue;
                if (!alone(m, person)) {
                    if (shown.size() < max) shown.add(new Doing(m.name, null));
                    else more++;
                    continue;
                }
                for (com.google.gson.JsonElement e : m.tasks) {
                    if (shown.size() >= max) {
                        more++;
                        continue;
                    }
                    com.google.gson.JsonElement said = e.getAsJsonObject().get("description");
                    String text = said == null ? null : ua.zentix.almighty.policy.Summary.clean(said.getAsString());
                    if (text != null) shown.add(new Doing(m.name, text));
                }
            }
        }
        return new Background(shown, more);
    }

    /** Under the lock: nobody but {@code person} is behind the mind's current work and the lines it holds, the server's own
     * notes and rules included; with neither, the mind's own turns are its owner's. */
    private static boolean alone(Mind m, UUID person) {
        for (Gate.Request q : m.work) for (Gate.Actor a : q.by()) if (!person.equals(a.person())) return false;
        for (Mind.Delivery d : m.inbox.values()) {
            if (d.person != null ? !person.equals(d.person) : d.by.isEmpty() || !d.by.stream().allMatch(a -> person.equals(a.person()))) return false;
        }
        return !m.work.isEmpty() || !m.inbox.isEmpty() || person.equals(m.person);
    }

    // ---- lines and notes (C4) ----

    /** The companion mind's name for a person. */
    public static String companionName(String person) {
        return "companion-" + person.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
    }

    /**
     * The name of this person's companion: of the live one the route opened for them, whatever they were called then;
     * else {@code companion-<name>}, or, while that is somebody else's (a renamed player's, or two names that read alike),
     * {@code companion-<uuid>}.
     */
    public String companionOf(UUID person, String name) {
        synchronized (lock) {
            for (Mind m : live.values()) if (ROUTE.equals(m.opener) && person.equals(m.person)) return m.name;
            String mind = companionName(name);
            Mind m = live.get(mind);
            return m == null || !ROUTE.equals(m.opener) ? mind : "companion-" + person;
        }
    }

    /**
     * Which mind of its name a live mind is, or null when none is live: what a file keeps beside the name ({@code
     * FileAccess.Name}). A person's companion is the same one for as long as they are the same person, on every map; any
     * other mind ends when it closes, and one opened under its name later is another.
     */
    public String identity(String name) {
        return identity(name, n -> null);
    }

    /**
     * As above; a companion that is not open is known by its person: whom {@code person} finds
     * by name (never by one with {@code _}, which may stand for another letter: {@link #companionName}), else the one it last had.
     */
    public String identity(String name, java.util.function.Function<String, UUID> person) {
        if (name == null) return null;
        UUID last = null;
        synchronized (lock) {
            Mind m = live.get(name), was = closed.get(name);
            if (m != null) return ROUTE.equals(m.opener) && m.person != null ? m.person.toString() : name + "@" + m.opened;
            if (was != null && ROUTE.equals(was.opener)) last = was.person;
        }
        UUID whose = name.startsWith("companion-") && !name.contains("_") ? person.apply(name.substring("companion-".length())) : null;
        if (whose == null) whose = last;
        return whose == null ? null : whose.toString();
    }

    /**
     * The person's companion ({@link #companionOf}), opened the first time the owner's default route hands it a line
     * (a rule's deliver, {@code rules/RuleActions}; its rights: the host agent's floor; its root serves the person, so
     * their {@code /gm stop} stops its work; the owner's per-person budget on that root). Refused (the reason the
     * person is told): the name held by a mind the route did not open, or no room ({@code max_live}). Server thread.
     */
    public String companion(UUID person, String name) throws RpcException {
        String mind = companionOf(person, name);
        String root = "mind:" + mind;
        boolean open, renamed = false;
        synchronized (lock) {
            // Only the route's own companion takes the person's lines (the name is reserved for it: MindMethods).
            Mind m = live.get(mind);
            open = m != null;
            if (open && !ROUTE.equals(m.opener)) throw RpcException.conflict(mind + " is not the route's companion");
            if (open && !name.equals(m.personName)) {
                renamed = true;
                m.personName = name;
            }
        }
        if (renamed) {
            // The same person under a new name: their companion learns it.
            set(mind, new Change(companionBrief(name, role.get()), null, null, null, null, null, null, null));
            scopes.serve(root, person, name);
        }
        if (open) return mind;
        // Its owner is the person it serves: its own turns act as them, never above (P1).
        open(new Opening(mind, ROUTE, person, name, null, List.of(), Set.of(), companionBrief(name, role.get()), null, null, 0, 0,
                false, 60, null));
        scopes.serve(root, person, name);
        double budget = personBudget.get();
        if (budget > 0) scopes.budget(root, budget);
        return mind;
    }

    /**
     * A companion's brief: whom it serves, then the owner's role for the game master (the Companion template unless the
     * owner picked another, {@code config/almighty/roles/<host agent>.md}, a small file read when the companion opens),
     * so the owner's pick reaches every companion opened after it; within {@link #MAX_BRIEF} as any brief.
     */
    static String companionBrief(String person, String role) {
        String brief = "You are " + person + "'s companion game master on this server. Their lines to the game master reach you unless"
                + " a claiming rule takes them; answer with say to/" + person + ". Each of your calls acts with the rights of the person who"
                + " asked for it (the server tracks it; a call's result says as whom), never above theirs. Other players"
                + " have companions of their own, and a game several people share has one owner mind. Open a mind of its own for a"
                + " role that must think apart (a judge, a game's host), and close it when the role ends.";
        if (role == null || role.isBlank()) return brief;
        String whole = brief + "\n\n" + role.strip();
        return whole.length() <= MAX_BRIEF ? whole : whole.substring(0, MAX_BRIEF);
    }

    /**
     * A person's line delivered to {@code mind}: on {@code mind/<m>} as a {@code line} of origin {@code human}, kept until
     * the host acks it; the turn that reads it acts as the person (P1). Returns the delivery id, or null when the mind
     * is not live. {@code ticket}: the line's own, which keys its receipts and answer ({@link #lineTicket}); it is no
     * authority. Server thread.
     */
    public String line(String mind, UUID person, String name, long lineSeq, String ticket, String text, String via, JsonObject where) {
        return line(mind, person, name, lineSeq, ticket, text, via, where, null);
    }

    /** Where a person stands and what they look at ({@code PersonLines#place}): on their line's event and the host's item. */
    static final String[] PLACE = {"dimension", "x", "y", "z", "looking_at"};

    /** As above, with what touches the person now ({@link Touching}; null or empty: nothing), shown in the line's envelope. */
    public String line(String mind, UUID person, String name, long lineSeq, String ticket, String text, String via, JsonObject where,
                       JsonArray touching) {
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m == null) return null;
            JsonObject e = new JsonObject();
            e.addProperty("type", "line");
            e.addProperty("origin", "human");
            e.addProperty("player", name);
            e.addProperty("uuid", person.toString());
            if (via != null) e.addProperty("via", via);
            e.addProperty("text", text);
            e.addProperty("line", lineSeq);
            if (where != null) for (String k : PLACE) if (where.has(k)) e.add(k, where.get(k));
            if (touching != null && !touching.isEmpty()) e.add("touching", touching);
            // #618: the box and the web serve everyone the mind serves; the mind treats a speaker who lacks one like for.
            // With each, who can give it to that person, so a refusal says who can allow it (principle 4).
            JsonArray lacks = new JsonArray();
            JsonObject allow = new JsonObject();
            List<String> held = powersOf(m);
            for (ua.zentix.almighty.policy.Node n : ua.zentix.almighty.policy.Gate.LENT) {
                if (!held.contains(n.id()) || powers.personHolds(person, n.id())) continue;
                lacks.add(n.id());
                String who = powers.canAllowPerson(person, n.id());
                if (who != null) allow.addProperty(n.id(), who);
            }
            if (!lacks.isEmpty()) {
                e.add("lacks", lacks);
                e.add("allow", allow);
            }
            JsonArray untrusted = new JsonArray();
            untrusted.add("text");
            e.add("untrusted", untrusted);
            long seq = streams.append("mind/" + mind, Streams.Source.player(name), e);
            String id = "d" + seq;
            long now = clock.getAsLong();
            Mind.Delivery d = new Mind.Delivery(id, seq, "line", person, name, now);
            d.by = List.of(new Gate.Actor(person, name));
            d.ticket = ticket;
            add(m, d);
            if (m.readFrom.size() < MAX_INBOX) m.readFrom.add(person);
            saveSoon();
            host.changed();
            return id;
        }
    }

    /**
     * The one way a note reaches a mind (a {@code say} to it, a rule's deliver, a click, an answer, the server's own news):
     * {@code note} goes on {@code mind/<m>} from {@code source} and is kept until the host acks it. {@code by}: whose authority
     * it carries (P1: its writer, and whoever's words it holds, {@link Words}), kept on the event too, for a rule that hands
     * it on; empty: nobody's (a timer, the mind's own rule: its owner's own turn when it starts one). Returns its seq; when
     * the mind is not live the note stays on the stream and nobody reads it.
     */
    public long note(String mind, Streams.Source source, JsonObject note, List<Gate.Actor> by) {
        return note(mind, source, note, by, false);
    }

    /** As above; {@code rule}: a rule's note, its maker's standing order ({@link Gate.Request.Kind#RULE}). */
    public long note(String mind, Streams.Source source, JsonObject note, List<Gate.Actor> by, boolean rule) {
        long seq = streams.append("mind/" + mind, source, Words.by(note, by));
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m == null) return seq;
            Mind.Delivery d = new Mind.Delivery("d" + seq, seq, "note", null, null, clock.getAsLong());
            d.by = List.copyOf(new LinkedHashSet<>(by));
            d.rule = rule;
            add(m, d);
            saveSoon();
            host.changed();
            return seq;
        }
    }

    /** Under the lock: a delivery joins the inbox; past its bound the oldest not yet handed over goes (a flood of notes). */
    private void add(Mind m, Mind.Delivery d) {
        if (m.inbox.size() >= MAX_INBOX) {
            String drop = null;
            for (Mind.Delivery x : m.inbox.values()) if (x.item == 0) {
                drop = x.id;
                break;
            }
            if (drop == null) drop = m.inbox.keySet().iterator().next();
            Mind.Delivery gone = m.inbox.remove(drop);
            LOG.warn("Almighty: mind {}'s inbox is full ({}): {} dropped unread", m.name, MAX_INBOX, gone.id);
            if (gone.person != null && "line".equals(gone.kind)) told.unheard(gone.person);
        }
        m.inbox.put(d.id, d);
    }

    /**
     * The delivery a mind's call serves (C4: on its audit row and journal change, and its redelivery lists what was
     * done): the newest handed delivery of {@code person} ({@code null}: the newest handed one no person carries).
     */
    public String deliveryOf(String mind, UUID person) {
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m == null) return null;
            String out = null;
            for (Mind.Delivery d : m.inbox.values()) {
                if (d.item == 0) continue;
                boolean theirs = person == null ? d.by.stream().allMatch(a -> a.person() == null)
                        : d.by.stream().anyMatch(a -> person.equals(a.person()));
                if (theirs) out = d.id;
            }
            return out;
        }
    }

    /**
     * The ticket of {@code person}'s newest handed line to {@code mind}, or null: the key a call made for it answers the
     * line by (receipts, the "on it" line). A key, not a right: the gate never reads it for a mind (P1).
     */
    public String lineTicket(String mind, UUID person) {
        if (person == null) return null;
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m == null) return null;
            String out = null;
            for (Mind.Delivery d : m.inbox.values()) if (d.item > 0 && person.equals(d.person) && d.ticket != null) out = d.ticket;
            return out;
        }
    }

    /** A call with effects made for a delivery: its redelivery says it was done already. */
    public void effect(String mind, String delivery, String what) {
        synchronized (lock) {
            Mind m = live.get(mind);
            Mind.Delivery d = m == null ? null : m.inbox.get(delivery);
            if (d == null || d.effects.size() >= MAX_EFFECTS) return;
            d.effects.add(what);
            saveSoon();
        }
    }

    /**
     * A {@code say} of {@code mind} reached these people, whatever its {@code for}: their lines to it that the host
     * already has are answered ({@link Host#ack}). A line handed over while a turn runs is folded into that turn at its
     * next tool boundary (the {@code say} is one), so the turn that says this has read it; a line still waiting for the
     * host is not answered by it (its own turn answers it).
     */
    public void spoke(String mind, java.util.Collection<UUID> people) {
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m == null) return;
            for (Mind.Delivery d : m.inbox.values())
                if (d.person != null && "line".equals(d.kind) && d.item > 0 && people.contains(d.person)) d.spokenTo = true;
        }
    }

    // ---- scopes (C2) ----

    /**
     * When the live mind {@code name} was opened (epoch ms), or null when none is live: which mind of that name a grant
     * was written for (WP8; a mind opened again under the name later is another mind, and its people's grants do not
     * pass to it).
     */
    public Long openedAt(String name) {
        synchronized (lock) {
            Mind m = live.get(name);
            return m == null ? null : m.opened;
        }
    }

    /** The live minds by the scope they were opened in ({@code Scopes.Holder.live}); a default-route mind by its root. */
    public Map<String, String> scoped() {
        Map<String, String> out = new LinkedHashMap<>();
        synchronized (lock) {
            for (Mind m : live.values()) if (m.scope != null) out.put(m.name, m.scope);
        }
        return out;
    }

    /** Close the minds opened in a stopped scope ({@code Scopes.Holder.stop}); Scopes then stops their own trees. */
    public List<String> closeIn(Predicate<String> in, String why) {
        List<String> names = new ArrayList<>();
        synchronized (lock) {
            for (Mind m : live.values()) if (m.scope != null && in.test(m.scope)) names.add(m.name);
        }
        for (String n : names) close(n, why);
        return names;
    }

    /**
     * Whether a stop of {@code path} by {@code by} reaches a live mind other than the stopper (the path is in its own
     * tree): its host must read the stop, so the fence holds until it confirms ({@code host.stopped}).
     */
    public boolean reaches(String path, String by) {
        synchronized (lock) {
            for (Mind m : live.values()) if (ScopePaths.within(path, m.root()) && !m.root().equals(by)) return true;
            return false;
        }
    }

    /**
     * A scope stopped (server thread, after the stop): each live mind whose own tree it was in (other than the stopper's
     * own call) gets a {@code stop} item, and the scope's fence holds until that mind's host confirms it. {@code text}:
     * what the stop turned off, in words, for the stop line.
     */
    public void stopped(String path, UUID person, String by, String text) {
        synchronized (lock) {
            long now = clock.getAsLong();
            for (Mind m : live.values()) {
                if (!ScopePaths.within(path, m.root()) || m.root().equals(by)) continue;
                String id = "s" + Long.toString(now, 36) + "-" + Integer.toString(m.stops.size() + 1, 36);
                while (m.stops.containsKey(id)) id = id + "x";
                m.stops.put(id, new Mind.Stop(id, path, by, person, now, text));
            }
            saveSoon();
            host.changed();
        }
    }

    /** Whether a stop of {@code path} still waits for a host's confirmation (its fence holds until then). */
    public boolean stopPending(String path) {
        synchronized (lock) {
            for (Mind m : live.values()) for (Mind.Stop s : m.stops.values()) if (s.path.equals(path)) return true;
            return false;
        }
    }

    // ---- list ----

    /** The minds {@code visible} accepts (live, then recently closed): who opened them, state, model, spend, scope, live tasks. */
    public JsonArray list(Predicate<String> visible, Predicate<String> paused) {
        JsonArray out = new JsonArray();
        synchronized (lock) {
            for (Mind m : live.values()) if (visible.test(m.name)) out.add(describe(m, paused.test(m.name)));
            for (Mind m : closed.values()) if (visible.test(m.name)) out.add(describe(m, false));
        }
        return out;
    }

    /** Who opened the mind (principal), for {@code list}'s visibility; null when unknown. */
    public String opener(String mind) {
        synchronized (lock) {
            Mind m = live.containsKey(mind) ? live.get(mind) : closed.get(mind);
            return m == null ? null : m.opener;
        }
    }

    /** The person a mind was opened for (its owner), or null: nobody, or no such mind. */
    public UUID person(String mind) {
        synchronized (lock) {
            Mind m = live.containsKey(mind) ? live.get(mind) : closed.get(mind);
            return m == null ? null : m.person;
        }
    }

    JsonObject describe(Mind m) {
        synchronized (lock) {
            return describe(m, false);
        }
    }

    private JsonObject describe(Mind m, boolean paused) {
        JsonObject o = new JsonObject();
        o.addProperty("name", m.name);
        o.addProperty("state", m.state == Mind.State.CLOSED ? "closed" : paused ? "paused" : "live");
        o.addProperty("opener", m.opener);
        o.addProperty("owner", m.owner().toString());
        o.addProperty("model", m.model != null ? m.model : "default");
        if (m.effort != null) o.addProperty("effort", m.effort);
        o.addProperty("delivery", m.batch ? "batch" : "live");
        if (m.batch) o.addProperty("batch_s", m.batchS);
        JsonArray d = new JsonArray();
        m.drop.forEach(d::add);
        if (!d.isEmpty()) o.add("drop", d);
        o.addProperty("spend_usd", Math.round(m.spendUsd * 10_000) / 10_000.0);
        if (m.budgetUsd > 0) o.addProperty("budget_usd", m.budgetUsd);
        if (m.expires > 0) o.addProperty("expires", m.expires);
        o.addProperty("root", m.root());
        if (m.scope != null) o.addProperty("scope", m.scope);
        if (m.state == Mind.State.LIVE) {
            o.addProperty("inbox", m.inbox.size());
            // P1: whom a call that names nobody acts as now, and how many people's lines it has read:
            // a mind that read several people's words may be steered by any of them, whoever wakes it.
            JsonArray acting = new JsonArray();
            actingOf(m).forEach(a -> acting.add(a.toString()));
            o.add("acting_for", acting);
            if (m.readFrom.size() > 1) o.addProperty("read_lines_from", m.readFrom.size());
            if (!m.tasks.isEmpty()) o.add("tasks", m.tasks.deepCopy());
            String hold = host.hold(m);
            if (hold != null) o.addProperty("held", hold);
            String noBox = host.workspaceLimit(m.name);
            if (noBox != null) o.addProperty("workspace_limit", noBox);
        }
        return o;
    }

    // ---- persistence ----

    void saveSoon() {
        if (file != null) file.saveSoon(this::json);
    }

    JsonObject json() {
        synchronized (lock) {
            JsonObject o = new JsonObject();
            JsonArray all = new JsonArray();
            live.values().forEach(m -> all.add(m.json()));
            o.add("minds", all);
            JsonArray gone = new JsonArray();
            closed.values().forEach(m -> {
                JsonObject c = new JsonObject();
                c.addProperty("name", m.name);
                c.addProperty("opener", m.opener);
                c.addProperty("opened", m.opened);
                if (m.personName != null) c.addProperty("owner", m.personName);
                c.addProperty("spend_usd", m.spendUsd);
                gone.add(c);
            });
            o.add("closed", gone);
            o.add("host", host.json());
            return o;
        }
    }

    /**
     * The registry as saved: each live mind gets a fresh token (only hashes were kept; the host reads the new one), keeps
     * whom its work acts for, and every delivery the host had not acked goes again marked {@code redelivered}.
     */
    private void load(JsonObject o) {
        if (o == null) return;
        synchronized (lock) {
            if (o.get("minds") instanceof JsonArray all) {
                for (var e : all) {
                    try {
                        Mind m = Mind.from(e.getAsJsonObject());
                        if (m.state != Mind.State.LIVE) continue;
                        mint(m);
                        live.put(m.name, m);
                        host.token(m);
                    } catch (RuntimeException ex) {
                        LOG.warn("Almighty: skipping an unreadable mind in minds.json: {}", ex.toString());
                    }
                }
            }
            if (o.get("host") instanceof JsonObject h) host.load(h);
        }
    }

    /** Write what is pending now (server stop). */
    public void close() {
        if (streams != null) streams.unlisten(unasked);
        if (file != null) file.close(this::json);
    }
}
