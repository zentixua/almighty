package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.JsonFile;
import ua.zentix.almighty.policy.Tickets;
import ua.zentix.almighty.scope.ScopePaths;
import ua.zentix.almighty.scope.Scopes;
import ua.zentix.almighty.stream.Streams;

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
 * minds, its opener (and the person whose call opened it), brief, model, effort, what its opener dropped of its own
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
 * A person's line delivered to a mind lets that mind act {@code for} the person ({@link #resolveFor}) for
 * {@code [minds] ticket_minutes} after the line, no longer. The host protocol is {@link Host}.
 *
 * <p>Thread-safe: the bridge's threads (mind and host methods) and the server thread (lines, stops) share one lock.
 */
public final class Minds {
    private static final Logger LOG = LoggerFactory.getLogger(Minds.class);
    /** A mind's name: as it appears in {@code mind/<name>} and {@code mind:<name>}. */
    public static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,48}");
    /** The opener of a mind the owner's default route opened (a person's companion): the host agent's floor. */
    public static final String ROUTE = "route";
    /** The models a mind may name; empty means the opener's (a mind's own), else the host's default. */
    public static final Set<String> MODELS = Set.of("opus", "sonnet", "haiku");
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
    /** Ticket → delivery, for calls a mind made {@code for} a person (C4: the audit and the journal carry the delivery). */
    private final Map<String, String> ticketDelivery = new LinkedHashMap<>();
    final Streams streams;
    final Scopes scopes;
    final Tickets tickets;
    final LongSupplier clock;
    private final JsonFile file;
    volatile Told told = new Told() {};
    volatile Supplier<String> hostAgent = () -> "gm";
    volatile Supplier<Integer> ticketMinutes = () -> 30;
    /** {@code [minds] quiet_s}: the quiet window that gathers a person's lines in quick succession into one turn (unset: none). */
    volatile Supplier<Integer> quietS = () -> 0;
    volatile Supplier<Double> personBudget = () -> 0.0;
    volatile Predicate<UUID> verified = p -> false;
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
    public Minds(java.nio.file.Path file, Streams streams, Scopes scopes, Tickets tickets, LongSupplier clock) {
        this.streams = streams;
        this.scopes = scopes;
        this.tickets = tickets;
        this.clock = clock;
        this.file = file == null ? null : new JsonFile(file, "minds", true);
        this.host = new Host(this);
    }

    /** Read the saved registry (after {@link #settings} and {@link #verified}: restored tickets use them). */
    public void load() {
        if (file != null) load(file.read());
    }

    public Host host() {
        return host;
    }

    public void told(Told t) {
        this.told = t;
    }

    /** The owner's settings: the agent the host runs as, how long a delivered line lets a mind act for its person, the per-person budget. */
    public void settings(Supplier<String> hostAgent, Supplier<Integer> ticketMinutes, Supplier<Double> personBudget) {
        this.hostAgent = hostAgent;
        this.ticketMinutes = ticketMinutes;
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
        return List.copyOf(powers.of(new ua.zentix.almighty.policy.Gate.MindCap(m.capAgent, Set.copyOf(m.capPersons), m.dropAll)));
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
        var cap = new ua.zentix.almighty.policy.Gate.MindCap(m.capAgent, Set.copyOf(m.capPersons), m.dropAll);
        for (ua.zentix.almighty.policy.Node n : ua.zentix.almighty.policy.Gate.POWERS) {
            if (held.contains(n.id())) continue;
            String who = powers.canAllow(cap, n.id());
            if (who != null) allow.addProperty(n.id(), who);
        }
        item.add("allow", allow);
    }

    /** Whether a person's identity is verified (online mode): tickets minted again at a restart carry it. */
    public void verified(Predicate<UUID> v) {
        this.verified = v;
    }

    public String hostAgent() {
        return hostAgent.get();
    }

    long ticketMs() {
        return ticketMinutes.get() * 60_000L;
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
    public record Opening(String name, String opener, UUID person, String personName, String capAgent, Set<UUID> capPersons,
                          List<String> drop, Set<String> dropAll, String brief, String model, String effort, double budgetUsd,
                          long ttlMs, boolean batch, int batchS, String scope) {}

    /** What a mind's rights inherit (the gate's caps and the drops), by name; null for a mind not live. */
    public record Caps(String capAgent, Set<UUID> capPersons, Set<String> drop, String model) {}

    public Caps caps(String mind) {
        synchronized (lock) {
            Mind m = live.get(mind);
            return m == null ? null : new Caps(m.capAgent, Set.copyOf(m.capPersons), m.dropAll, m.model);
        }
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
            m.capPersons.addAll(o.capPersons());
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
            for (Mind.Line l : m.lines) ticketDelivery.remove(l.ticket());
            m.lines.clear();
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
            // Lines past ticket_minutes no longer let a mind act for their person.
            long cut = now - ticketMs();
            for (Mind m : live.values()) {
                for (var it = m.lines.iterator(); it.hasNext(); ) {
                    Mind.Line l = it.next();
                    if (l.time() >= cut) continue;
                    if (l.ticket() != null) ticketDelivery.remove(l.ticket());
                    it.remove();
                }
            }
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

    /** Whether the mind holds a line of this person it may still act for (it serves them now). */
    public boolean serves(String mind, UUID person) {
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m == null) return false;
            long now = clock.getAsLong();
            for (Mind.Line l : m.lines) if (l.person().equals(person) && now - l.time() < ticketMs()) return true;
            return false;
        }
    }

    // ---- lines and notes (C4) ----

    /** The companion mind's name for a person. */
    public static String companionName(String person) {
        return "companion-" + person.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_");
    }

    /**
     * The person's companion {@code companion-<name>}, opened the first time the owner's default route hands it a line
     * (a rule's deliver, {@code rules/RuleActions}; its rights: the host agent's floor; its root serves the person, so
     * their {@code /gm stop} stops its work; the owner's per-person budget on that root). Refused (the reason the
     * person is told): the name held by a mind the route did not open, or no room ({@code max_live}). Server thread.
     */
    public String companion(UUID person, String name) throws RpcException {
        String mind = companionName(name);
        synchronized (lock) {
            // Only the route's own companion takes the person's lines (the name is reserved for it: MindMethods).
            Mind m = live.get(mind);
            if (m != null) {
                if (ROUTE.equals(m.opener)) return mind;
                throw RpcException.conflict(mind + " is not the route's companion");
            }
        }
        open(new Opening(mind, ROUTE, null, null, null, Set.of(), List.of(), Set.of(), companionBrief(name, role.get()), null, null, 0, 0,
                false, 60, null));
        String root = "mind:" + mind;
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
                + " a claiming rule takes them; answer with say to/" + person + " and act for them with for: \"" + person + "\". Other players"
                + " have companions of their own, and a game several people share has one owner mind. Open a mind of its own for a"
                + " role that must think apart (a judge, a game's host), and close it when the role ends.";
        if (role == null || role.isBlank()) return brief;
        String whole = brief + "\n\n" + role.strip();
        return whole.length() <= MAX_BRIEF ? whole : whole.substring(0, MAX_BRIEF);
    }

    /**
     * A person's line delivered to {@code mind}: on {@code mind/<m>} as a {@code line} of origin {@code human}, kept until
     * the host acks it; its ticket lets the mind act for the person for {@code ticket_minutes}. Returns the delivery id,
     * or null when the mind is not live. Server thread.
     */
    public String line(String mind, UUID person, String name, long lineSeq, String ticket, String text, String via, JsonObject where) {
        return line(mind, person, name, lineSeq, ticket, text, via, where, null);
    }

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
            if (where != null) for (String k : new String[]{"dimension", "x", "y", "z"}) if (where.has(k)) e.add(k, where.get(k));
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
            add(m, new Mind.Delivery(id, seq, "line", person, name, now));
            if (ticket != null) {
                tickets.hold(ticket, now + ticketMs());
                ticketDelivery.put(ticket, id);
                while (ticketDelivery.size() > 65_536) ticketDelivery.remove(ticketDelivery.keySet().iterator().next());
            }
            // A line past its ticket hold no longer lets the mind act for its person: it goes (bounds the list).
            m.lines.removeIf(l -> now - l.time() >= ticketMs());
            while (m.lines.size() >= MAX_INBOX) m.lines.remove(0);   // a flood within the hold: the oldest goes
            m.lines.add(new Mind.Line(id, person, name, now, ticket));
            saveSoon();
            host.changed();
            return id;
        }
    }

    /**
     * A note already on {@code mind/<m>} (a {@code say} to the mind, a rule's deliver): kept until the host acks it. False
     * when the mind is not live (the note stays on the stream; nobody reads it).
     */
    public boolean noted(String mind, long seq) {
        return noted(mind, seq, null, null);
    }

    /**
     * A note from a rule a person's request made ({@code person}): the mind may act {@code for} that person on it, with
     * their rights as the cap (C4: a ticket held for {@code ticket_minutes}, as for their own line), so a note never
     * lets the mind act on the person's rule with more than the person's rights. Null person: a plain note.
     */
    public boolean noted(String mind, long seq, UUID person, String name) {
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m == null) return false;
            long now = clock.getAsLong();
            String id = "d" + seq;
            add(m, new Mind.Delivery(id, seq, "note", null, null, now));
            if (person != null && name != null) {
                String ticket = tickets.restore(person, name, hostAgent(), now, verified.test(person), false, now + ticketMs());
                ticketDelivery.put(ticket, id);
                while (ticketDelivery.size() > 65_536) ticketDelivery.remove(ticketDelivery.keySet().iterator().next());
                m.lines.removeIf(l -> now - l.time() >= ticketMs());
                while (m.lines.size() >= MAX_INBOX) m.lines.remove(0);
                m.lines.add(new Mind.Line(id, person, name, now, ticket));
            }
            saveSoon();
            host.changed();
            return true;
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

    /** A person {@code for} names, resolved for a mind's call (C4): the ticket of their newest live line delivered to it. */
    public record Binding(String ticket, String delivery, UUID person, String name) {}

    /**
     * {@code for: <person>} on a call of {@code mind}: the newest live ticket of that person's line delivered to it.
     * None: 403 {@code for}, naming the fix. Naming a person never widens rights: the ticket is the mod's, minted for
     * their own line.
     */
    public Binding resolveFor(String mind, String person) throws RpcException {
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m != null) {
                for (int i = m.lines.size() - 1; i >= 0; i--) {
                    Mind.Line l = m.lines.get(i);
                    if (!l.name().equalsIgnoreCase(person) || l.ticket() == null || tickets.peek(l.ticket()) == null) continue;
                    return new Binding(l.ticket(), l.delivery(), l.person(), l.name());
                }
            }
        }
        throw new RpcException(403, "for", "Not allowed: for " + person + ": no line of theirs reached you in the last "
                + ticketMinutes.get() + " minutes. Act for a person only while serving their line; " + person
                + " can allow more by a grant (their own rights, through a button they click), or the server's owner by"
                + " giving you the right itself").detail("for", person);
    }

    /**
     * The persons whose live lines this mind holds (06.12 session B1): for each, the binding of their newest live line,
     * newest person first. One person: a call without {@code for} serves that person's line by default; several: the
     * mind must name one, and a refusal names them.
     */
    public List<Binding> serving(String mind) {
        List<Binding> out = new ArrayList<>();
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m == null) return out;
            java.util.Set<UUID> seen = new java.util.HashSet<>();
            for (int i = m.lines.size() - 1; i >= 0; i--) {
                Mind.Line l = m.lines.get(i);
                if (l.ticket() == null || tickets.peek(l.ticket()) == null || !seen.add(l.person())) continue;
                out.add(new Binding(l.ticket(), l.delivery(), l.person(), l.name()));
            }
        }
        return out;
    }

    /**
     * Whether {@code ticket} is one of the tickets this mind's {@code for} resolved to (a confirmed call runs again with
     * its bound parameters: the ticket stands, it is not a name).
     */
    public boolean holdsTicket(String mind, String ticket) {
        synchronized (lock) {
            Mind m = live.get(mind);
            if (m == null) return false;
            for (Mind.Line l : m.lines) if (ticket.equals(l.ticket())) return true;
            return false;
        }
    }

    /** The delivery a ticket was minted for, if it was a line delivered to a mind; else null. */
    public String deliveryOf(String ticket) {
        if (ticket == null) return null;
        synchronized (lock) {
            return ticketDelivery.get(ticket);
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
        if (m.personName != null) o.addProperty("for", m.personName);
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
                if (m.personName != null) c.addProperty("for", m.personName);
                c.addProperty("spend_usd", m.spendUsd);
                gone.add(c);
            });
            o.add("closed", gone);
            o.add("host", host.json());
            return o;
        }
    }

    /**
     * The registry as saved: each live mind gets a fresh token (only hashes were kept; the host reads the new one), the
     * lines that still let it act for their people get fresh tickets held as long as the first ones would have lived,
     * and every delivery the host had not acked goes again marked {@code redelivered}.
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
                        long cut = clock.getAsLong() - ticketMs();
                        List<Mind.Line> fresh = new ArrayList<>();
                        for (Mind.Line l : m.lines) {
                            if (l.time() < cut) continue;
                            String t = tickets.restore(l.person(), l.name(), hostAgent.get(), l.time(), verified.test(l.person()), true,
                                    l.time() + ticketMs());
                            ticketDelivery.put(t, l.delivery());
                            fresh.add(new Mind.Line(l.delivery(), l.person(), l.name(), l.time(), t));
                        }
                        m.lines.clear();
                        m.lines.addAll(fresh);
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
        if (file != null) file.close(this::json);
    }
}
