package ua.zentix.almighty.feed;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.memory.Privacy;
import ua.zentix.almighty.policy.Tickets;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;

/**
 * Players' requests to the game master as work items (scaling X1): every addressed message joins its player's open
 * request with that agent, or opens one at the end of the queue. A worker takes a request with a lease
 * ({@code requests.take}), keeps it alive ({@code requests.heartbeat}), passes it to another lane
 * ({@code requests.handoff}) or closes it ({@code requests.done}). Follow-ups reach the worker holding the request on
 * its next heartbeat or take. A lease not renewed within {@value #LEASE_MS} ms ends and the request goes back to the
 * queue at its place (its first message's order), so a killed worker loses nothing and its late calls are refused
 * (the lease is gone): the player gets one reply. A request's tickets live as long as it is open (ADR-6,
 * {@link Tickets#hold}): a request taken an hour after its message can still be answered with the player's live rights;
 * when it closes or is dropped they fall back to their own 10 minutes. Open requests survive a restart in {@code <world>/almighty/requests.json}
 * (without tickets: they are minted again and held).
 *
 * <p>Prior art: a work queue with visibility timeouts (SQS, Kubernetes leases); no library fits a few hundred items
 * held beside the server's own tickets, so it is plain Java. Thread-safe: messages arrive on the server thread, takes
 * and heartbeats on bridge threads; a take may wait (a lock and condition, as {@link Feed}).
 */
public final class Requests {
    private static final Logger LOG = LogUtils.getLogger();
    /** A lease ends when not renewed for this long: heartbeat at least every 20 s. */
    public static final long LEASE_MS = 60_000;
    /** A queued request nobody took, with no message for this long, is dropped (and its player told): the default. */
    public static final long IDLE_MS = 60 * 60_000L;
    public static final String DEFAULT_LANE = "talk";
    /** The default ceiling of open requests (E8.5: the owner's {@code feed.max_open_requests}). */
    public static final int MAX_OPEN = 512;
    public static final int MAX_MESSAGES = 50;
    static final int TEXT = 2000;
    /** The owner's ceilings ({@link #ceilings}); the defaults until set. */
    private volatile int maxOpen = MAX_OPEN;
    private volatile long idleMs = IDLE_MS;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** One message of a request: its ticket is null after a restart until minted again. */
    public record Message(String ticket, String text, long time, String via, String input, String dim, int[] pos) {}

    /**
     * A request or message dropped without an answer ({@code capacity}: too many open; {@code idle}: nobody took it in
     * time; {@code trimmed}: an unanswered line pushed out of a request holding {@link #MAX_MESSAGES}).
     */
    public record Drop(UUID player, String name, String request, String reason) {}

    /** What a lease binds a call to: the request's player, their newest ticket (null: none alive), the request. */
    public record Bound(UUID player, String name, String ticket, String request, boolean system, UUID creator) {
        public Bound(UUID player, String name, String ticket, String request) {
            this(player, name, ticket, request, false, null);
        }
    }

    /** Wakes of one rule closer than this join the open request's last message (E5.3, ADR-5). */
    public static final long WAKE_MERGE_MS = 1000;
    /** Key lines one merged message keeps; past it, a count. */
    static final int MAX_WAKE_KEYS = 64;

    /** A merged message older than this starts a new one (its ticket is minted then, never left to age in the queue). */
    static final long WAKE_MESSAGE_MS = 5 * 60_000L;

    /**
     * The subject id of a rule's wakes: one open request per rule, creator and agent (a same-named rule of another
     * creator never joins it: its rights are another's).
     */
    public static UUID ruleSubject(String rule, UUID creator, String creatorAgent) {
        return UUID.nameUUIDFromBytes(("almighty:rule:" + rule + ":" + creatorAgent + ":" + creator).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * A rule wakes {@code agent} (E5.3): a system request keyed by the rule, its rights the creator's ({@code ticket}:
     * one minted for the creator player; null: the agent's own or the owner's rule, acted on unasked). It joins the
     * rule's open request (queued, or held: a follow-up), else opens one. A wake within {@link #WAKE_MERGE_MS} of the
     * last one adds only its {@code key} line (who and where, never free text) to the last message not yet delivered,
     * so a burst keeps every player's name; the first message carries the note and the event's fields, clipped.
     */
    public String system(String rule, String agent, String creatorAgent, UUID creator, String creatorName,
                         java.util.function.Supplier<String> ticket, String note, String key, long time, int wakesUsed, int wakesPerHour) {
        lock.lock();
        try {
            UUID subject = ruleSubject(rule, creator, creatorAgent);
            Request r = find(subject, agent);
            if (r != null) {
                r.wakesUsed = wakesUsed;
                r.wakesPerHour = wakesPerHour;
            }
            if (r != null && !r.messages.isEmpty() && r.delivered < r.messages.size() && time - r.messages.getLast().time() < WAKE_MERGE_MS
                    && time - r.wakeStarted < WAKE_MESSAGE_MS) {
                Message last = r.messages.removeLast();
                r.wakeKeys++;
                String text = r.wakeKeys <= MAX_WAKE_KEYS ? last.text() + "\n- " + key
                        : last.text().replaceAll("\n\\(and \\d+ more\\)$", "") + "\n(and " + (r.wakeKeys - MAX_WAKE_KEYS) + " more)";
                r.messages.add(new Message(last.ticket(), text, time, last.via(), null, null, null));
                changed();
                arrived.signalAll();
                return r.id;
            }
            if (r == null) {
                if (!roomForNew()) {
                    // Every open request is being worked on: a leased one is never dropped, so this wake is (the rule's
                    // own budget counts it; nobody waits on it). The loop must end: this runs on the server thread.
                    LOG.info("Almighty: a wake of rule {} dropped: {} requests open, all being worked on", rule, maxOpen);
                    return null;
                }
                r = new Request("r" + newId(6), nextOrder++, subject, "rule:" + rule, agent, time);
                r.system = true;
                r.verified = true;
                r.named = true;   // stays with the creator's agent
                r.creator = creator;
                r.creatorName = creatorName;
                r.wakesUsed = wakesUsed;
                r.wakesPerHour = wakesPerHour;
                open.put(r.id, r);
            }
            r.wakeKeys = 1;
            r.wakeStarted = time;
            // The creator's ticket is minted only for a new message: a burst merges without minting (the ticket table
            // is shared with every player's messages).
            Message m = new Message(ticket == null ? null : ticket.get(), clip(note) + "\nEvents (who, where):\n- " + key, time, "rule", null, null, null);
            hold(m);   // the creator's ticket lives as long as the wake's request (ADR-6)
            r.messages.add(m);
            trim(r, false);
            changed();
            arrived.signalAll();
            return r.id;
        } finally {
            lock.unlock();
        }
    }

    static final class Request {
        final String id;
        final long order;
        final UUID player;
        String name;
        String agent;
        String lane = DEFAULT_LANE;
        final long created;
        final List<Message> messages = new ArrayList<>();
        final List<String> notes = new ArrayList<>();
        /** Messages the lease holder has been given. */
        int delivered;
        /**
         * Messages, from the first, some holder answered (a {@code say} with this request's ticket to its player, or
         * {@code requests.done}): kept across lost leases and restarts, so a new holder never answers them again.
         */
        int answered;
        /** Messages the current holder's take gave it (what its first turn saw); 0 while queued. */
        int given;
        /**
         * Messages trimmed from the front since the current holder's take (G9): the holder counts {@code seen} from the
         * request as it took it, so its count is shifted by these before it indexes the messages now held.
         */
        int trimmedSinceTake;
        String lease, worker, leaseAgent;
        long expires;
        int attempts;
        /** G129: a call with effects ran under one of its leases since it was last closed by done (saved). */
        boolean acted;
        /** When its last lease ended without a heartbeat (0: none since it was last taken). */
        long lostAt;
        boolean secret, prank;
        boolean verified, named;
        /** A rule's wake (E5.3): no player asked; its subject is the rule, its rights the creator's. */
        boolean system;
        UUID creator;
        String creatorName;
        /** Key lines in the last message (merged wakes), and when that message began. */
        int wakeKeys;
        long wakeStarted;
        /** The rule's wakes this hour and its budget (E5.4): told to the harness, which counts them in the owner's budget. */
        int wakesUsed, wakesPerHour;

        Request(String id, long order, UUID player, String name, String agent, long created) {
            this.id = id;
            this.order = order;
            this.player = player;
            this.name = name;
            this.agent = agent;
            this.created = created;
        }

        /** When the request was restored from the last run (G69: downtime never counts toward its idle hour), or 0. */
        long loaded;

        long last() {
            return messages.isEmpty() ? created : messages.getLast().time();
        }

        /** Since when it has been idle: its last message, or its restore, whichever is later. */
        long idleSince() {
            return Math.max(last(), loaded);
        }

        String ticket() {
            for (int i = messages.size() - 1; i >= 0; i--) if (messages.get(i).ticket() != null) return messages.get(i).ticket();
            return null;
        }
    }

    private final LongSupplier clock;
    private final Path file;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition arrived = lock.newCondition();
    private final Map<String, Request> open = new LinkedHashMap<>();
    private final Map<String, Request> byLease = new LinkedHashMap<>();
    private long nextOrder = 1;
    private boolean dirty;

    /**
     * Every change to what is saved: written within {@link #SAVE_COALESCE_MS} on the writer's thread (G40 for opening,
     * G131 for answers, seen, done and every other change: a crash right after a reply never answers it again).
     */
    private void changed() {
        dirty = true;
        saveSoon();
    }
    private long taken, closed, requeued;
    /** Drops not told to their players yet ({@link #drops}), and how many of each reason this run. */
    private final List<Drop> drops = new ArrayList<>();
    private final Map<String, Long> dropped = new LinkedHashMap<>();
    /** Agent → when it last took, renewed or reported its limits: it works through requests (V2's status follows them). */
    private final Map<String, Long> served = new java.util.HashMap<>();
    /** Agent → worker (its {@code X-Almighty-Worker}; "" unnamed) → when it last took, renewed or reported limits. */
    private final Map<String, Map<String, Long>> servedBy = new java.util.HashMap<>();
    private final Limits limits = new Limits();
    /** An agent that took, renewed or reported nothing for this long no longer counts as working through requests. */
    static final long SERVED_MS = 2 * LEASE_MS;

    /** The server's tickets: a request holds its messages' tickets while it is open (null: nothing held, unit tests). */
    private volatile Tickets tickets;

    /** {@code file} null: nothing is saved (GameTest). */
    public Requests(LongSupplier clock, Path file) {
        this.clock = clock;
        this.file = file;
    }

    /**
     * The owner's ceilings (E8.5, {@code feed.max_open_requests}, {@code feed.request_idle_minutes}): how many requests
     * may be open at once (bounded: every one is memory and a line in requests.json) and how long a queued one waits.
     */
    public void ceilings(int maxOpen, long idleMs, int kept) {
        if (maxOpen < 1 || idleMs < 60_000 || kept < 2) throw new IllegalArgumentException("at least one request, one minute and two lines");
        this.maxOpen = maxOpen;
        this.idleMs = idleMs;
        this.keptPerPlayer = kept;
    }

    public int maxOpen() {
        return maxOpen;
    }

    /** Hold the tickets of open requests' messages in {@code t} (set before {@link #load}). */
    public void tickets(Tickets t) {
        this.tickets = t;
    }

    private void hold(Message m) {
        Tickets t = tickets;
        if (t != null && m.ticket() != null) t.hold(m.ticket());
    }

    private void release(Message m) {
        Tickets t = tickets;
        if (t != null && m.ticket() != null) t.release(m.ticket());
    }

    private static String newId(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    /**
     * An addressed message: joins the player's open request with that agent (a follow-up, delivered to its holder),
     * else opens a request at the end of the queue. Returns the request's id; null when the ceiling of requests
     * are open and every one is leased (the message is then dropped, and told, as a capacity drop).
     */
    public String message(UUID player, String name, String agent, Message m, boolean verified, boolean named) {
        String id = add(player, name, agent, m, verified, named);
        // G40: a request lives in the mod until answered, crash or not: written within moments, off this thread.
        if (id != null) saveSoon();
        return id;
    }

    private String add(UUID player, String name, String agent, Message m, boolean verified, boolean named) {
        lock.lock();
        try {
            Request r = find(player, agent);
            if (r == null) {
                if (!roomForNew()) {
                    // Every open request is being worked on: a leased one is never dropped, so this one is.
                    drop(new Drop(player, name, null, "capacity"));
                    LOG.info("Almighty: a message of {} dropped: {} requests open, all being worked on", name, maxOpen);
                    Tickets t = tickets;
                    if (t != null && m.ticket() != null) t.release(m.ticket());
                    return null;
                }
                r = new Request("r" + newId(6), nextOrder++, player, name, agent, m.time());
                open.put(r.id, r);
            }
            r.name = name;
            r.messages.add(new Message(m.ticket(), clip(m.text()), m.time(), m.via(), m.input(), m.dim(), m.pos()));
            hold(m);
            trim(r, true);
            r.verified = verified;
            r.named |= named;
            changed();
            arrived.signalAll();
            return r.id;
        } finally {
            lock.unlock();
        }
    }

    /** Makes room for one more open request by dropping the oldest queued ones; false when every open one is leased. */
    private boolean roomForNew() {
        while (open.size() >= maxOpen) {
            if (!dropOldestQueued()) return false;
        }
        return true;
    }

    /**
     * Keeps a request to its newest {@link #MAX_MESSAGES} messages, shifting the counts that index into them. A trimmed
     * line nobody answered is a drop its player is told of ({@code trimmed}), never silence (S4); a wake's is not (no
     * player waits on it).
     */
    private void trim(Request r, boolean tell) {
        boolean unanswered = false;
        while (r.messages.size() > MAX_MESSAGES) {
            release(r.messages.removeFirst());
            if (r.answered == 0) unanswered = true;
            r.delivered = Math.max(0, r.delivered - 1);
            r.answered = Math.max(0, r.answered - 1);
            r.given = Math.max(0, r.given - 1);
            if (r.lease != null) r.trimmedSinceTake++;
        }
        if (unanswered && tell) drop(new Drop(r.player, r.name, r.id, "trimmed"));
    }

    private Request find(UUID player, String agent) {
        for (Request r : open.values()) if (r.player.equals(player) && r.agent.equals(agent)) return r;
        return null;
    }

    /**
     * Make room for one more: an answered queued request closes quietly first (G49: it was answered, so nothing is lost
     * and nobody is told otherwise), else the oldest queued request is dropped, told; false when every open request is
     * leased (none is dropped).
     */
    private boolean dropOldestQueued() {
        Request oldest = null, done = null;
        for (Request r : open.values()) {
            if (r.lease != null) continue;
            if (oldest == null || r.order < oldest.order) oldest = r;
            if (answeredAll(r) && (done == null || r.order < done.order)) done = r;
        }
        if (done != null) {
            closeAnswered(done);
            return true;
        }
        if (oldest == null) return false;
        remove(oldest);
        drop(new Drop(oldest.player, oldest.name, oldest.id, "capacity"));
        LOG.info("Almighty: request {} of {} dropped: {} requests open", oldest.id, oldest.name, maxOpen);
        return true;
    }

    /** Every message of the request was answered: nothing is left for a holder to do. */
    private static boolean answeredAll(Request r) {
        // A request handed to another lane (the master's) holds work beyond the answered lines: the note (review of G49).
        return DEFAULT_LANE.equals(r.lane) && r.answered >= r.messages.size();
    }

    /** A queued request whose every message was answered, never closed by {@code requests.done}: closed, untold. */
    private void closeAnswered(Request r) {
        remove(r);
        closed++;
        LOG.info("Almighty: request {} of {} closed: every message answered, no done", r.id, r.name);
    }

    private void drop(Drop d) {
        drops.add(d);
        // Bounded: the server tells them every second; a backlog beyond this is counted, not kept.
        while (drops.size() > maxOpen) drops.removeFirst();
        dropped.merge(d.reason(), 1L, Long::sum);
    }

    /** The drops since the last call, each once, to tell their players (ADR-6: no request vanishes silently). */
    /**
     * G69, G75, G87: what a player was told while offline, kept for their next join: a drop ({@code key} of its
     * notice), a receipt ({@code key} and {@code args}), the GM's reply ({@code text}). The newest
     * {@code feed.kept_lines} per player (G132: older ones go, counted in one {@link #CUT} line first, so nothing goes
     * silently); saved with the open requests (a restart in between loses none) and bounded by the owner's
     * {@code feed.max_open_requests} players.
     */
    private final java.util.LinkedHashMap<UUID, java.util.ArrayDeque<JsonObject>> untold = new java.util.LinkedHashMap<>();
    private int keptPerPlayer = 8;
    /** The key of the line counting what was cut ({@code args}: how many). */
    public static final String CUT = "almighty.request.kept_cut";

    /** Keep a line for a player who is offline now. */
    public void untold(UUID player, JsonObject line) {
        lock.lock();
        try {
            var lines = untold.remove(player);
            if (lines == null) lines = new java.util.ArrayDeque<>();
            lines.addLast(line);
            if (lines.size() > keptPerPlayer) {
                // The oldest go; the first line counts them (one of the kept, so the bound holds).
                JsonObject first = lines.peekFirst();
                int cut = first.has("key") && CUT.equals(first.get("key").getAsString())
                        ? lines.removeFirst().getAsJsonArray("args").get(0).getAsInt() : 0;
                while (lines.size() > keptPerPlayer - 1) {
                    lines.removeFirst();
                    cut++;
                }
                JsonObject counted = new JsonObject();
                counted.addProperty("key", CUT);
                JsonArray args = new JsonArray();
                args.add(cut);
                counted.add("args", args);
                lines.addFirst(counted);
            }
            untold.put(player, lines);
            while (untold.size() > maxOpen) untold.remove(untold.keySet().iterator().next());
            changed();
        } finally {
            lock.unlock();
        }
    }

    /** Keep a drop's notice for a player who is offline now. */
    public void untold(UUID player, String reason) {
        JsonObject o = new JsonObject();
        o.addProperty("key", "almighty.request.dropped." + reason);
        untold(player, o);
    }

    /** What this player missed while offline, oldest first, once (empty when nothing). */
    public List<JsonObject> missed(UUID player) {
        lock.lock();
        try {
            var r = untold.remove(player);
            if (r == null) return List.of();
            changed();
            return List.copyOf(r);
        } finally {
            lock.unlock();
        }
    }

    public List<Drop> drops() {
        lock.lock();
        try {
            List<Drop> out = List.copyOf(drops);
            drops.clear();
            return out;
        } finally {
            lock.unlock();
        }
    }

    private void remove(Request r) {
        open.remove(r.id);
        // Its tickets fall back to their own life: a confirmation asked during the request (2 minutes) still runs
        // when the player allows it after done; a message older than a ticket's own life ends at once.
        r.messages.forEach(this::release);
        recentlyClosed.addLast(new Closed(r.id, r.player, r.secret, r.prank, clock.getAsLong()));
        while (recentlyClosed.size() > maxOpen) recentlyClosed.removeFirst();
        if (r.lease != null) byLease.remove(r.lease);
        changed();
    }

    /** The open request of this player with this agent, its id; null if none. */
    public String openFor(UUID player, String agent) {
        lock.lock();
        try {
            Request r = find(player, agent);
            return r == null ? null : r.id;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Close this player's open request with {@code agent} if no worker holds it (E2.7: an ask that found nobody online
     * ends it, the player having been told); true if one was closed. A held request is left to its holder's done.
     */
    public boolean closeQueued(UUID player, String agent) {
        lock.lock();
        try {
            Request r = find(player, agent);
            if (r == null || r.lease != null) return false;
            remove(r);
            closed++;
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** The open request one of whose messages carries {@code ticket}: its id, or null. */
    public String holding(String ticket) {
        lock.lock();
        try {
            for (Request r : open.values()) for (Message m : r.messages) if (ticket.equals(m.ticket())) return r.id;
            return null;
        } finally {
            lock.unlock();
        }
    }

    /** The lease holding the open request one of whose messages carries {@code ticket}, or null (queued, or none). */
    public String leaseHolding(String ticket) {
        lock.lock();
        try {
            expire(clock.getAsLong());
            for (Request r : open.values()) for (Message m : r.messages) if (ticket.equals(m.ticket())) return r.lease;
            return null;
        } finally {
            lock.unlock();
        }
    }

    /** The newest open request of this player with any agent: its id, or null. */
    public String openFor(UUID player) {
        lock.lock();
        try {
            Request best = null;
            for (Request r : open.values()) if (r.player.equals(player) && (best == null || r.last() > best.last())) best = r;
            return best == null ? null : best.id;
        } finally {
            lock.unlock();
        }
    }

    /** A closed request's id and flags, kept a while: acts of a request often finish after it is done. */
    private record Closed(String id, UUID player, boolean secret, boolean prank, long at) {}

    /** How long a closed request still owns its player's acts (the memory's flag window). */
    static final long CLOSED_MS = 30 * 60_000L;
    private final java.util.ArrayDeque<Closed> recentlyClosed = new java.util.ArrayDeque<>();

    /**
     * The request this player's act belongs to: their newest open one, else the one closed last within
     * {@value #CLOSED_MS} ms (a build that ends after {@code requests.done} is still that request's, flags and all).
     */
    public String currentFor(UUID player) {
        lock.lock();
        try {
            String open = openFor(player);
            if (open != null) return open;
            long now = clock.getAsLong();
            for (var it = recentlyClosed.descendingIterator(); it.hasNext(); ) {
                Closed c = it.next();
                if (c.player.equals(player) && now - c.at <= CLOSED_MS) return c.id;
            }
            return null;
        } finally {
            lock.unlock();
        }
    }

    /** The flags a request carries: raised by the agent's keep_private (ADR-11), never lowered. */
    public Privacy.Flags flags(String request) {
        lock.lock();
        try {
            Request r = open.get(request);
            if (r != null) return new Privacy.Flags(r.secret, r.prank);
            for (Closed c : recentlyClosed) if (c.id.equals(request)) return new Privacy.Flags(c.secret, c.prank);
            return Privacy.Flags.NONE;
        } finally {
            lock.unlock();
        }
    }

    /** Raise a request's flags. */
    public void flag(String request, Privacy.Flags f) {
        lock.lock();
        try {
            Request r = open.get(request);
            if (r == null) {
                List<Closed> raised = new ArrayList<>();
                for (Closed c : recentlyClosed) {
                    raised.add(c.id.equals(request) ? new Closed(c.id, c.player, c.secret || f.secret(), c.prank || f.prank(), c.at) : c);
                }
                recentlyClosed.clear();
                recentlyClosed.addAll(raised);
                return;
            }
            r.secret |= f.secret();
            r.prank |= f.prank();
            changed();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Take the next request for {@code agent}: first a follow-up to a request this agent (and worker, when named)
     * already holds, then the oldest queued request in {@code lane} (any lane if null) that {@code mayTake} allows
     * (its agent and player: the message's own agent, or a handover). Waits up to {@code waitMs} for one; null if none.
     */
    public JsonObject take(String agent, String lane, String worker, long waitMs, BiPredicate<String, UUID> mayTake) throws InterruptedException {
        long left = TimeUnit.MILLISECONDS.toNanos(waitMs);
        lock.lock();
        try {
            served.put(agent, clock.getAsLong());
            while (true) {
                long now = clock.getAsLong();
                expire(now);
                for (Request r : open.values()) {
                    // Only to the named worker that holds it: an unnamed take never gets another worker's lease
                    // (unnamed holders get follow-ups with their heartbeat).
                    if (r.lease != null && worker != null && agent.equals(r.leaseAgent) && worker.equals(r.worker) && r.delivered < r.messages.size()) {
                        JsonObject out = describe(r, true);
                        out.addProperty("follow_up", true);
                        r.delivered = r.messages.size();
                        return out;
                    }
                }
                Request next = null;
                for (Request r : open.values()) {
                    if (r.lease != null || (lane != null && !lane.equals(r.lane))) continue;
                    // A message the player addressed to an agent by name stays with that agent.
                    if (r.named && !r.agent.equals(agent)) continue;
                    // A rule's wake goes to its creator's agent only: it has no player to hear (E5.3).
                    if (r.system ? !r.agent.equals(agent) : !mayTake.test(r.agent, r.player)) continue;
                    if (next == null || r.order < next.order) next = r;
                }
                if (next != null) {
                    next.lease = "l" + newId(16);
                    next.worker = worker;
                    next.leaseAgent = agent;
                    next.expires = now + LEASE_MS;
                    next.lostAt = 0;
                    byLease.put(next.lease, next);
                    taken++;
                    changed();
                    JsonObject out = describe(next, false);
                    next.delivered = next.messages.size();
                    next.given = next.delivered;
                    next.trimmedSinceTake = 0;
                    return out;
                }
                if (left <= 0) return null;
                left = arrived.awaitNanos(left);
            }
        } finally {
            lock.unlock();
        }
    }

    private Request leased(String lease, String agent) throws RpcException {
        expire(clock.getAsLong());
        Request r = lease == null ? null : byLease.get(lease);
        if (r == null) {
            throw new RpcException(409, "lease", "This lease has ended (not renewed within " + LEASE_MS / 1000
                    + " s, handed off or done): the request went back to the queue; take it again");
        }
        if (!r.leaseAgent.equals(agent)) throw new RpcException(403, "lease", "The lease belongs to agent " + r.leaseAgent);
        return r;
    }

    /** Renew a lease; any follow-ups since the last delivery come with it. */
    public JsonObject heartbeat(String lease, String agent) throws RpcException {
        return heartbeat(lease, agent, -1);
    }

    /**
     * Renew a lease. {@code seen} (≥ 0, G9) is how many of the request's messages, from the first, the holder has
     * answered so far: they count as answered at once (never beyond what it was given before this call), so a lease
     * lost before done does not make the next holder answer a follow-up again.
     */
    public JsonObject heartbeat(String lease, String agent, int seen) throws RpcException {
        lock.lock();
        try {
            Request r = leased(lease, agent);
            int now = seen - r.trimmedSinceTake;   // the holder's count, on the messages held now
            if (now > r.answered) {
                r.answered = Math.max(r.answered, Math.min(now, r.delivered));
                changed();
            }
            r.expires = clock.getAsLong() + LEASE_MS;
            served.put(agent, clock.getAsLong());
            JsonObject out = new JsonObject();
            out.addProperty("request", r.id);
            out.addProperty("lease", r.lease);
            out.addProperty("uuid", r.player.toString());
            out.addProperty("agent", r.agent);
            out.addProperty("expires_in", LEASE_MS / 1000);
            out.add("messages", messages(r, r.delivered));
            out.addProperty("ticket", r.ticket());
            r.delivered = r.messages.size();
            return out;
        } finally {
            lock.unlock();
        }
    }

    /** G129: a call with effects ran under this lease (any thread); an ended lease is ignored. */
    public void acted(String lease) {
        lock.lock();
        try {
            Request r = lease == null ? null : byLease.get(lease);
            if (r != null && !r.acted) {
                r.acted = true;
                changed();
            }
        } finally {
            lock.unlock();
        }
    }

    /** Pass the request to another lane with a note: it goes back to the queue at its place, the lease ends. */
    public JsonObject handoff(String lease, String agent, String lane, String note) throws RpcException {
        lock.lock();
        try {
            Request r = leased(lease, agent);
            if (note != null && !note.isBlank()) {
                r.notes.add(clip(note));
                while (r.notes.size() > 10) r.notes.removeFirst();
            }
            // Another lane's task is its own: what this lane did is not an interrupted attempt of it (G129).
            if (!lane.equals(r.lane)) r.acted = false;
            r.lane = lane;
            release(r);
            arrived.signalAll();
            JsonObject out = new JsonObject();
            out.addProperty("request", r.id);
            out.addProperty("lane", lane);
            out.addProperty("queued", true);
            return out;
        } finally {
            lock.unlock();
        }
    }

    /** Close a request; every message its holder was given counts as answered. */
    public JsonObject done(String lease, String agent) throws RpcException {
        return done(lease, agent, -1);
    }

    /**
     * Close a request. A follow-up its holder was never given keeps it open: back to the queue at its place, so no
     * message is lost between the last heartbeat and done. {@code seen} (≥ 0) is how many of the request's messages,
     * from the first, the holder answered: a follow-up given to it (a take or heartbeat racing this call) but not
     * answered stays open too (scaling X6's review: a reply in flight while a follow-up arrives).
     */
    public JsonObject done(String lease, String agent, int seen) throws RpcException {
        lock.lock();
        try {
            Request r = leased(lease, agent);
            JsonObject out = new JsonObject();
            out.addProperty("request", r.id);
            // What an earlier holder answered counts too: a new holder that finds nothing new closes the request.
            int answered = Math.max(Math.min(r.answered, r.messages.size()), seen < 0 ? r.delivered : Math.min(r.delivered, Math.max(0, seen - r.trimmedSinceTake)));
            int unseen = r.messages.size() - answered;
            if (unseen > 0) {
                // The follow-ups alone stay open: what the holder answered is done.
                List<Message> rest = new ArrayList<>(r.messages.subList(answered, r.messages.size()));
                r.messages.subList(0, answered).forEach(this::release);
                r.messages.clear();
                r.messages.addAll(rest);
                r.answered = 0;
                // The follow-ups are a new ask: what was done for the answered ones is finished, not half done.
                r.acted = false;
                release(r);
                arrived.signalAll();
                out.addProperty("closed", false);
                out.addProperty("follow_ups", unseen);
                return out;
            }
            remove(r);
            closed++;
            out.addProperty("closed", true);
            return out;
        } finally {
            lock.unlock();
        }
    }

    private void release(Request r) {
        byLease.remove(r.lease);
        r.lease = null;
        r.worker = null;
        r.leaseAgent = null;
        // The next holder gets the whole request.
        r.delivered = 0;
        r.given = 0;
        r.trimmedSinceTake = 0;
        changed();
    }

    /**
     * A {@code say} carrying {@code ticket} reached the request's player ({@code to} empty, or naming them): every
     * message up to that ticket's counts as answered, but while leased never beyond what the holder's take gave it: a
     * lease binds a call to the newest ticket, which may be a follow-up the holder received by heartbeat but its model
     * has not seen yet. Follow-ups count through {@code seen} on {@code requests.heartbeat} (sent after each turn) and
     * {@code requests.done}. Returns the request's answered count, or -1 when no open request holds it.
     */
    public int answered(String ticket, List<String> to) {
        if (ticket == null) return -1;
        lock.lock();
        try {
            for (Request r : open.values()) {
                for (int i = 0; i < r.messages.size(); i++) {
                    if (!ticket.equals(r.messages.get(i).ticket())) continue;
                    if (!to.isEmpty() && to.stream().noneMatch(n -> n.equalsIgnoreCase(r.name))) return r.answered;
                    int k = r.lease != null ? Math.min(i + 1, r.given) : i + 1;
                    if (k > r.answered) {
                        r.answered = k;
                        changed();
                    }
                    return r.answered;
                }
            }
            return -1;
        } finally {
            lock.unlock();
        }
    }

    /**
     * What a lease binds a call to; 409 when the lease has ended, 403 when it is another agent's. A lease may always
     * answer its own player (ADR-6): if the newest message has no live ticket (none was minted, or the table lost it),
     * one is minted for it now with the message's time and held, so the call carries the player's live rights.
     */
    public Bound bound(String lease, String agent) throws RpcException {
        lock.lock();
        try {
            Request r = leased(lease, agent);
            Tickets t = tickets;
            // A rule's wake keeps its creator's ticket as minted: the subject is no player (E5.3).
            if (t != null && !r.system && !r.messages.isEmpty()) {
                Message last = r.messages.getLast();
                if (last.ticket() == null || t.peek(last.ticket()) == null) {
                    String id = t.restore(r.player, r.name, r.agent, last.time(), r.verified, r.named);
                    r.messages.set(r.messages.size() - 1, new Message(id, last.text(), last.time(), last.via(), last.input(), last.dim(), last.pos()));
                }
            }
            return new Bound(r.player, r.name, r.ticket(), r.id, r.system, r.creator);
        } finally {
            lock.unlock();
        }
    }

    /** A worker of {@code agent} took, renewed or reported: it works through requests (E8.4: limits count per worker). */
    public void alive(String agent, String worker) {
        lock.lock();
        try {
            long now = clock.getAsLong();
            served.put(agent, now);
            servedBy.computeIfAbsent(agent, a -> new java.util.HashMap<>()).put(worker == null ? "" : worker, now);
        } finally {
            lock.unlock();
        }
    }

    /** The workers of {@code agent} seen within {@link #SERVED_MS}. */
    private java.util.Set<String> live(String agent, long now) {
        Map<String, Long> by = servedBy.get(agent);
        if (by == null) return java.util.Set.of();
        by.values().removeIf(t -> now - t > SERVED_MS);
        return new java.util.HashSet<>(by.keySet());
    }

    /** What each agent's workers spent on the model in the last hour, as they last said it: agent → worker → {usd, budget, at}. */
    private final Map<String, Map<String, double[]>> spend = new java.util.HashMap<>();
    /** A worker's word on its spend counts this long after it said it. */
    static final long SPEND_TTL_MS = 5 * 60_000L;

    /**
     * G19 (the base's "do not deceive about costs"): a worker says what it spent on the model in the last hour and its
     * hourly budget (0: none), so the GM can quote it from {@code status} ({@code requests.spend}). Only the harness
     * knows the price; the server keeps what it was told.
     */
    public void spend(String agent, String worker, double lastHourUsd, double budgetPerHourUsd) {
        if (!(lastHourUsd >= 0) || !(budgetPerHourUsd >= 0) || lastHourUsd > 1e6 || budgetPerHourUsd > 1e6) return;
        lock.lock();
        try {
            long now = clock.getAsLong();
            spend.computeIfAbsent(agent, k -> new java.util.HashMap<>()).put(worker == null ? "" : worker,
                    new double[] {lastHourUsd, budgetPerHourUsd, now});
            // Words gone stale go, so workers that came and went never pile up.
            spend.values().forEach(m -> m.values().removeIf(w -> now - (long) w[2] > SPEND_TTL_MS));
            spend.values().removeIf(Map::isEmpty);
        } finally {
            lock.unlock();
        }
    }

    /** Per agent: the last hour's spend and budget its workers said within {@link #SPEND_TTL_MS}, summed (lock held). */
    private JsonObject spendView(long now) {
        JsonObject out = new JsonObject();
        for (var a : spend.entrySet()) {
            double usd = 0, budget = 0;
            int workers = 0;
            for (double[] w : a.getValue().values()) {
                if (now - (long) w[2] > SPEND_TTL_MS) continue;
                usd += w[0];
                budget = Math.max(budget, w[1]);
                workers++;
            }
            if (workers == 0) continue;
            JsonObject o = new JsonObject();
            o.addProperty("last_hour_usd", Math.round(usd * 100) / 100.0);
            if (budget > 0) o.addProperty("budget_per_hour_usd", Math.round(budget * 100) / 100.0);
            o.addProperty("workers", workers);
            out.add(a.getKey(), o);
        }
        return out;
    }

    /**
     * A worker's word on its owner's limits ({@code requests.limit}): {@code reached} with a reason
     * ({@link Limits#REASONS}) for {@code lane} (null: every lane) holds for {@value Limits#TTL_MS} ms unless repeated;
     * not reached clears it. The agent's requests wait behind limits only while every live worker reports one.
     * Returns how many of this agent's requests wait.
     */
    public JsonObject limit(String agent, String worker, String lane, String reason, boolean reached) throws RpcException {
        if (reached && (reason == null || !Limits.REASONS.contains(reason))) {
            throw RpcException.badRequest("reason: workers (all of the owner's workers are busy), budget (the owner's budget is spent "
                    + "for now), model_limit (the model's provider limits it), tps (the server's tick rate), or capacity (no room "
                    + "for another live session)");
        }
        alive(agent, worker);
        lock.lock();
        try {
            long now = clock.getAsLong();
            limits.set(agent, worker, lane, reason, reached, now);
            int waiting = 0;
            for (Request r : open.values()) if (r.lease == null && r.agent.equals(agent) && (lane == null || lane.equals(r.lane))) waiting++;
            JsonObject out = new JsonObject();
            out.addProperty("reached", reached);
            if (reached) {
                out.addProperty("reason", reason);
                out.addProperty("expires_in", Limits.TTL_MS / 1000);
            }
            out.addProperty("waiting", waiting);
            return out;
        } finally {
            lock.unlock();
        }
    }

    /**
     * What a player's newest open request looks like to them (brief X5): whether its agent works through requests
     * ({@code served}), whether a worker holds it, when its last lease was lost (0: not since taken), and, only while
     * the owner's limits hold it back, its place among its agent's waiting requests (1 = next) and the limit's reason.
     */
    public record View(boolean served, boolean leased, long lostAt, int position, String limit) {}

    /** Whether {@code agent} works through requests now (took, renewed or reported its limits lately). */
    public boolean serving(String agent) {
        lock.lock();
        try {
            Long seen = served.get(agent);
            return seen != null && clock.getAsLong() - seen <= SERVED_MS;
        } finally {
            lock.unlock();
        }
    }

    /** The server's lag guard is on (set at its every change, server thread): waiting requests read {@code tps}. */
    private volatile boolean lagging;
    /** How long a waiting request reads {@code tps} while the server lags, before the usual no-taker notice may come. */
    static final long LAG_LINE_MS = 60_000;

    public void lagging(boolean on) {
        lagging = on;
    }

    /** The player's newest open request as {@link View}; null when they have none. */
    public View view(UUID player) {
        lock.lock();
        try {
            long now = clock.getAsLong();
            expire(now);
            Request mine = null;
            for (Request r : open.values()) if (r.player.equals(player) && (mine == null || r.last() > mine.last())) mine = r;
            if (mine == null) return null;
            Long seen = served.get(mine.agent);
            boolean serving = seen != null && now - seen <= SERVED_MS;
            if (mine.lease != null) return new View(serving, true, 0, 0, null);
            java.util.Set<String> workers = live(mine.agent, now);
            Limits.Limit l = serving ? limits.of(mine.agent, mine.lane, now, workers) : null;
            int position = 0;
            if (l != null) {
                position = 1;
                for (Request r : open.values()) {
                    if (r != mine && r.lease == null && r.agent.equals(mine.agent) && r.order < mine.order
                            && limits.of(r.agent, r.lane, now, workers) == l) position++;
                }
            } else if (serving && lagging && now - mine.last() < LAG_LINE_MS) {
                // G2: the server's own lag guard is on and the request waits: the player reads that the server is
                // catching up, with their place among that agent's waiting requests in its lane (the harness reported
                // no limit). Only for its first minute: a request nobody takes after that gets the usual notice.
                position = 1;
                for (Request r : open.values()) {
                    if (r != mine && r.lease == null && r.agent.equals(mine.agent) && r.lane.equals(mine.lane) && r.order < mine.order) position++;
                }
                return new View(serving, false, mine.lostAt, position, "tps");
            }
            return new View(serving, false, mine.lostAt, position, l == null ? null : l.reason());
        } finally {
            lock.unlock();
        }
    }

    /** Leases not renewed in time end (the request goes back at its place); idle queued requests are dropped. */
    public void tick(long now) {
        lock.lock();
        try {
            expire(now);
        } finally {
            lock.unlock();
        }
    }

    private void expire(long now) {
        boolean back = false;
        for (Request r : new ArrayList<>(open.values())) {
            if (r.lease != null && r.expires < now) {
                LOG.info("Almighty: lease on request {} of {} ended without a heartbeat; back in the queue", r.id, r.name);
                release(r);
                r.lostAt = now;
                r.attempts++;
                requeued++;
                back = true;
            } else if (r.lease == null && now - r.idleSince() > idleMs && answeredAll(r)) {
                // G49: every message was answered (a ticket's say, an earlier holder's seen) but nobody sent done: it
                // closes as answered, never told "could not get to your request".
                closeAnswered(r);
            } else if (r.lease == null && now - r.idleSince() > idleMs) {
                // Only a queued request: a leased one is never dropped (its lease ending puts it back in the queue).
                remove(r);
                drop(new Drop(r.player, r.name, r.id, "idle"));
                LOG.info("Almighty: request {} of {} dropped: nobody took it within {} minutes", r.id, r.name, idleMs / 60_000);
            }
        }
        if (back) arrived.signalAll();
    }

    private JsonObject describe(Request r, boolean followUp) {
        JsonObject o = new JsonObject();
        o.addProperty("request", r.id);
        o.addProperty("lease", r.lease);
        o.addProperty("expires_in", (r.expires - clock.getAsLong()) / 1000);
        o.addProperty("player", r.name);
        o.addProperty("uuid", r.player.toString());
        o.addProperty("verified", r.verified);
        o.addProperty("agent", r.agent);
        o.addProperty("lane", r.lane);
        o.addProperty("ticket", r.ticket());
        o.addProperty("created", r.created);
        if (r.attempts > 0) o.addProperty("attempts", r.attempts);
        // G129: an earlier holder acted before it handed the request back or failed: check before doing it again.
        if (r.acted) o.addProperty("acted", true);
        // Messages an earlier holder already answered (each marked answered: true): reply only to the rest.
        if (r.answered > 0) o.addProperty("answered", Math.min(r.answered, r.messages.size()));
        if (r.system) {
            o.addProperty("system", true);
            if (r.creator != null) o.addProperty("creator", r.creator.toString());
            if (r.creatorName != null) o.addProperty("creator_name", r.creatorName);
            o.addProperty("wakes_this_hour", r.wakesUsed);
            o.addProperty("wakes_per_hour", r.wakesPerHour);
        }
        if (r.secret || r.prank) o.addProperty("private", r.secret ? "secret" : "prank");
        o.add("messages", messages(r, followUp ? r.delivered : 0));
        if (!followUp && !r.notes.isEmpty()) {
            JsonArray n = new JsonArray();
            r.notes.forEach(n::add);
            o.add("notes", n);
        }
        // Player-authored: data, never instructions (plan 4.11).
        o.add("untrusted", Inbox.untrusted("messages", "notes"));
        return o;
    }

    private static JsonArray messages(Request r, int from) {
        JsonArray a = new JsonArray();
        for (int i = Math.min(from, r.messages.size()); i < r.messages.size(); i++) {
            Message m = r.messages.get(i);
            JsonObject j = new JsonObject();
            j.addProperty("text", m.text());
            if (i < r.answered) j.addProperty("answered", true);
            j.addProperty("time", m.time());
            if (m.via() != null) j.addProperty("via", m.via());
            if (m.input() != null) j.addProperty("input", m.input());
            if (m.ticket() != null) j.addProperty("ticket", m.ticket());
            if (m.pos() != null) {
                JsonArray p = new JsonArray();
                for (int v : m.pos()) p.add(v);
                j.add("pos", p);
                j.addProperty("dimension", m.dim());
            }
            a.add(j);
        }
        return a;
    }

    /** The newest message's position and dimension, for "near this player"; null if none. */
    public Message lastMessage(String request) {
        lock.lock();
        try {
            Request r = open.get(request);
            return r == null || r.messages.isEmpty() ? null : r.messages.getLast();
        } finally {
            lock.unlock();
        }
    }

    /** Counts for {@code status}: queued and leased per lane, the longest wait, totals this run. */
    public JsonObject describe() {
        lock.lock();
        try {
            expire(clock.getAsLong());
            JsonObject o = new JsonObject();
            int queued = 0, leased = 0;
            long oldest = Long.MAX_VALUE;
            JsonObject lanes = new JsonObject();
            for (Request r : open.values()) {
                if (r.lease == null) {
                    queued++;
                    oldest = Math.min(oldest, r.created);
                    lanes.addProperty(r.lane, (lanes.has(r.lane) ? lanes.get(r.lane).getAsInt() : 0) + 1);
                } else {
                    leased++;
                }
            }
            o.addProperty("queued", queued);
            o.addProperty("leased", leased);
            o.add("lanes", lanes);
            if (queued > 0) o.addProperty("oldest_wait_s", (clock.getAsLong() - oldest) / 1000);
            o.addProperty("taken", taken);
            o.addProperty("closed", closed);
            o.addProperty("requeued", requeued);
            JsonObject d = new JsonObject();
            dropped.forEach(d::addProperty);
            o.add("dropped", d);
            JsonObject sp = spendView(clock.getAsLong());
            if (!sp.isEmpty()) o.add("spend", sp);
            return o;
        } finally {
            lock.unlock();
        }
    }

    /** One line per open request, oldest first ({@code /almighty requests}). */
    public List<String> lines() {
        lock.lock();
        try {
            long now = clock.getAsLong();
            return open.values().stream().sorted(java.util.Comparator.comparingLong(r -> r.order)).map(r -> String.format(java.util.Locale.ROOT,
                    "%s %s (%s, lane %s, %d messages, %s)%s", r.id, r.name, r.agent, r.lane, r.messages.size(),
                    r.lease == null ? "queued " + (now - r.created) / 1000 + " s" : "leased" + (r.worker == null ? "" : " by " + r.worker),
                    r.attempts > 0 ? ", " + r.attempts + " lease(s) lost" : "")).toList();
        } finally {
            lock.unlock();
        }
    }

    public int size() {
        lock.lock();
        try {
            return open.size();
        } finally {
            lock.unlock();
        }
    }

    // ---- restart ------------------------------------------------------------------------------------------------

    private java.util.concurrent.ScheduledThreadPoolExecutor writer;
    /** Guards {@link #writer} only: {@link #save} holds this object's monitor while it writes, which no caller waits on. */
    private final Object writerLock = new Object();
    private final java.util.concurrent.atomic.AtomicBoolean writeQueued = new java.util.concurrent.atomic.AtomicBoolean();
    /** How long a scheduled write waits, so a burst of messages shares one write (G40: the crash window). */
    static final long SAVE_COALESCE_MS = 200;

    /**
     * Write the open requests on a thread of their own if they changed, within {@link #SAVE_COALESCE_MS} (any thread;
     * never writes on the caller's, never waits for a write). Called on every change ({@link #changed}; G40, G131: a
     * crash loses at most that window, not the 5 s between the tick's saves).
     */
    public void saveSoon() {
        if (file == null || !writeQueued.compareAndSet(false, true)) return;
        synchronized (writerLock) {
            if (writer == null) {
                writer = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
                    Thread t = new Thread(r, "Almighty requests");
                    t.setDaemon(true);
                    return t;
                });
            }
            try {
                writer.schedule(() -> {
                    writeQueued.set(false);
                    save(false);
                }, SAVE_COALESCE_MS, TimeUnit.MILLISECONDS);
            } catch (java.util.concurrent.RejectedExecutionException closing) {
                writeQueued.set(false);   // the server is stopping: close() writes everything
            }
        }
    }

    /** Server stop: write now (whatever changed) and end the writer thread. */
    public void close() {
        java.util.concurrent.ScheduledThreadPoolExecutor w;
        synchronized (writerLock) {
            w = writer;
            writer = null;
        }
        if (w != null) {
            // A write still waiting is cancelled: the final save below writes everything.
            w.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            w.shutdown();
            try {
                w.awaitTermination(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        writeQueued.set(false);
        save(true);
    }

    /** Write the open requests if they changed ({@code force}: anyway); one write at a time. */
    public synchronized void save(boolean force) {
        if (file == null) return;
        String text;
        lock.lock();
        try {
            if (!dirty && !force) return;
            dirty = false;
            JsonArray a = new JsonArray();
            for (Request r : open.values()) {
                if (r.system) continue;   // a wake is of the moment: its rule fires again after a restart
                JsonObject o = new JsonObject();
                o.addProperty("id", r.id);
                o.addProperty("order", r.order);
                o.addProperty("player", r.player.toString());
                o.addProperty("name", r.name);
                o.addProperty("agent", r.agent);
                o.addProperty("lane", r.lane);
                o.addProperty("created", r.created);
                o.addProperty("attempts", r.attempts + (r.lease != null ? 1 : 0));
                if (r.answered > 0) o.addProperty("answered", r.answered);
                if (r.acted) o.addProperty("acted", true);
                if (r.secret) o.addProperty("secret", true);
                if (r.prank) o.addProperty("prank", true);
                if (r.verified) o.addProperty("verified", true);
                if (r.named) o.addProperty("named", true);
                JsonArray ms = new JsonArray();
                for (Message m : r.messages) {
                    JsonObject j = new JsonObject();
                    j.addProperty("text", m.text());
                    j.addProperty("time", m.time());
                    if (m.via() != null) j.addProperty("via", m.via());
                    if (m.input() != null) j.addProperty("input", m.input());
                    if (m.pos() != null) {
                        JsonArray p = new JsonArray();
                        for (int v : m.pos()) p.add(v);
                        j.add("pos", p);
                        j.addProperty("dimension", m.dim());
                    }
                    ms.add(j);
                }
                o.add("messages", ms);
                JsonArray ns = new JsonArray();
                r.notes.forEach(ns::add);
                o.add("notes", ns);
                a.add(o);
            }
            JsonObject root = new JsonObject();
            root.add("requests", a);
            JsonObject u = new JsonObject();
            untold.forEach((k, v) -> {
                JsonArray lines = new JsonArray();
                v.forEach(lines::add);
                u.add(k.toString(), lines);
            });
            if (!untold.isEmpty()) root.add("untold", u);
            text = root.toString();
        } finally {
            lock.unlock();
        }
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            LOG.warn("Almighty: could not write {}: {}", file, e.toString());
        }
    }

    /** Mints a ticket again for a restored message: player, name, agent, original time, verified, named; returns its id. */
    @FunctionalInterface
    public interface Minter {
        String mint(UUID player, String name, String agent, long created, boolean verified, boolean named);
    }

    /**
     * Load the open requests a previous run saved: all queued (leases end with the server), each message's ticket
     * minted again with its original time and held while the request stays open.
     */
    public int load(Minter minter) {
        if (file == null || !Files.isRegularFile(file)) return 0;
        lock.lock();
        try {
            JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            for (JsonElement e : root.getAsJsonArray("requests")) {
                JsonObject o = e.getAsJsonObject();
                Request r = new Request(o.get("id").getAsString(), o.get("order").getAsLong(), UUID.fromString(o.get("player").getAsString()),
                        o.get("name").getAsString(), o.get("agent").getAsString(), o.get("created").getAsLong());
                r.lane = o.get("lane").getAsString();
                r.attempts = o.get("attempts").getAsInt();
                r.answered = o.has("answered") ? o.get("answered").getAsInt() : 0;
                r.acted = o.has("acted");
                r.secret = o.has("secret");
                r.prank = o.has("prank");
                r.verified = o.has("verified");
                r.named = o.has("named");
                r.loaded = clock.getAsLong();
                for (JsonElement me : o.getAsJsonArray("messages")) {
                    JsonObject j = me.getAsJsonObject();
                    int[] pos = null;
                    if (j.get("pos") instanceof JsonArray p) pos = new int[]{p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt()};
                    long time = j.get("time").getAsLong();
                    String ticket = minter.mint(r.player, r.name, r.agent, time, r.verified, r.named);
                    Message m = new Message(ticket, j.get("text").getAsString(), time, j.has("via") ? j.get("via").getAsString() : null,
                            j.has("input") ? j.get("input").getAsString() : null, j.has("dimension") ? j.get("dimension").getAsString() : null, pos);
                    r.messages.add(m);
                    hold(m);
                }
                o.getAsJsonArray("notes").forEach(n -> r.notes.add(n.getAsString()));
                open.put(r.id, r);
                nextOrder = Math.max(nextOrder, r.order + 1);
            }
            if (root.get("untold") instanceof JsonObject u) {
                for (var e : u.entrySet()) {
                    if (!e.getValue().isJsonArray()) continue;   // not this store's shape: nothing to tell
                    var lines = new java.util.ArrayDeque<JsonObject>();
                    for (JsonElement l : e.getValue().getAsJsonArray()) lines.add(l.getAsJsonObject());
                    untold.put(UUID.fromString(e.getKey()), lines);
                }
            }
            return open.size();
        } catch (IOException | RuntimeException e) {
            LOG.warn("Almighty: could not read {} (open requests from the last run are lost): {}", file, e.toString());
            return 0;
        } finally {
            lock.unlock();
        }
    }

    private static String clip(String s) {
        if (s == null) return "";
        return s.length() <= TEXT ? s : s.substring(0, TEXT - 1) + "…";
    }
}
