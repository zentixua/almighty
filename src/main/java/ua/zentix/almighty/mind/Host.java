package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.stream.Streams;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The host protocol (gm-sessions C5) over the registry ({@link Minds}): what {@code host.poll} hands the host agent
 * ({@code open}, {@code set}, {@code close}, {@code line}, {@code note}, {@code stop} items), and what the host says
 * back ({@code host.minds}, {@code host.session}, {@code host.ack}, {@code host.report}, {@code host.stopped},
 * {@code host.limit}).
 *
 * <p>The cursor: each item gets the next number; {@code host.poll {after}} forgets the items up to {@code after} (the
 * host saved past them) and answers the rest again, then new ones, so an answer lost on the way is sent again. The
 * mod keeps the host's last {@code after} with the registry (an {@code after} left out reads from there). A delivery
 * stays in its mind's inbox until {@code host.ack}; {@code host.minds} means the host (re)started: every unacked
 * delivery and every unconfirmed stop goes again (deliveries marked {@code redelivered}, with what calls made for them
 * already did).
 *
 * <p>Holds: a mind's deliveries wait while its root or the scope it was opened in (or one above) is paused, while it is
 * over its own budget or a scope above it is over its budget ({@code system} {@code limit} event, told once per hold),
 * and a batch mind's until its batch is due. A stop passes every hold. Guarded by the registry's lock.
 */
public final class Host {
    /** How long a {@code host.limit} without {@code until}, a later ack or a busy report holds a person's place in line, at most. */
    static final long LIMIT_MS = 30 * 60_000;
    /** The latest {@code until} a {@code host.limit} may name: a provider's weekly limit is the longest hold there is. */
    static final long LIMIT_UNTIL_MAX_MS = 8L * 24 * 3600_000;
    /** The host counts as present within this long of its last call. */
    static final long PRESENT_MS = 60_000;
    public static final Set<String> LIMITS = Set.of("budget", "model_limit", "limit", "failed", "workspace");
    /** How often a poll looks whether a live mind's powers changed (a table edit, a role change, a reload). */
    static final long POWERS_MS = 2_000;
    /** The longest a stream of lines is gathered, in quiet windows from its first line ({@link #gathering}). */
    static final int QUIET_MAX = 4;

    private final Minds minds;
    /** Control items not yet numbered ({@code open}, {@code set}, {@code close}). */
    private final List<JsonObject> control = new ArrayList<>();
    /** Numbered items the host has not passed yet ({@code after}): answered again by the next poll. */
    private final TreeMap<Long, JsonObject> sent = new TreeMap<>();
    private long seq, cursor;
    private volatile long seenAt;
    /** {@code until}: when the host says the hold lifts (epoch ms), 0 when it does not know. */
    private record Limit(String reason, long at, long until) {
        boolean over(long now) {
            return until > 0 ? now >= until : now - at >= LIMIT_MS;
        }
    }
    /** The host's word on what holds a mind's lines ({@code ""}: all of them). */
    private final Map<String, Limit> limits = new HashMap<>();
    /**
     * #618: the host's word that it cannot build a box ({@code host.limit workspace}), by mind ({@code ""}: every
     * mind), with its detail (why and the fix). Lines still flow (the minds keep the bridge), so it holds no one. It
     * stays until the host says the box works again ({@code host.limit workspace} with an empty detail, for the same
     * mind or none) or, for one mind, that mind closes. In memory only: the host sends it again after every gap.
     */
    private final Map<String, String> noBox = new HashMap<>();
    private long powersAt;

    Host(Minds minds) {
        this.minds = minds;
    }

    /** Under the lock: an {@code open} item: what the host starts the mind with, its token and powers included. */
    JsonObject open(Mind m) {
        JsonObject o = minds.info(m);
        o.addProperty("kind", "open");
        return o;
    }

    /**
     * Under the lock: a {@code set} item with {@code powers} for each live mind whose powers changed since the host was
     * told (#618), looked at once per {@value #POWERS_MS} ms: a rights-table edit or reload, a role change of its opener
     * or the persons capping it reach the host within that, whatever moved them.
     */
    private void powers(long now) {
        if (now - powersAt < POWERS_MS) return;
        powersAt = now;
        for (Mind m : minds.live.values()) {
            // A mind loaded from disk was never told (null): the host learns its powers now, not at its next start.
            List<String> p = minds.powersOf(m);
            if (p.equals(m.powers)) continue;
            m.powers = p;
            JsonObject item = new JsonObject();
            item.addProperty("kind", "set");
            item.addProperty("mind", m.name);
            minds.addPowers(item, m, p);
            control.add(item);
        }
    }

    /** Under the lock: why the host builds no box for this mind ({@code host.limit workspace}), or null. */
    String workspaceLimit(String mind) {
        return noBox.get(mind);
    }

    /** Why the host builds no box for any mind ({@code host.limit workspace} without a mind), or null. */
    public String workspaceLimit() {
        synchronized (minds.lock) {
            return noBox.get("");
        }
    }

    /** Under the lock: a control item for the next poll. */
    void control(JsonObject item) {
        control.add(item);
        changed();
    }

    /** Under the lock: a closed mind's limit holds no one any more. */
    void closed(String mind) {
        limits.remove(mind);
        noBox.remove(mind);
    }

    /** Under the lock: a standing poll looks again. */
    void changed() {
        minds.lock.notifyAll();
    }

    /** Whether the host made a call lately (the away notice is not told while it works through the minds). */
    public boolean present() {
        return seenAt > 0 && minds.clock.getAsLong() - seenAt < PRESENT_MS;
    }

    private void seen() {
        seenAt = minds.clock.getAsLong();
    }

    // ---- host.poll ----

    /** {@code host.poll {after, wait}}: {@code {next, items}}, waiting up to {@code waitMs} for an item. */
    public JsonObject poll(Long after, long waitMs) throws InterruptedException {
        seen();
        long deadline = System.nanoTime() + waitMs * 1_000_000;
        List<UUID> taken = new ArrayList<>();
        JsonObject out;
        synchronized (minds.lock) {
            long from = after != null ? after : cursor;
            if (from > seq) seq = from;   // a host ahead of a lost minds.json: number on from its cursor
            sent.headMap(from, true).clear();
            if (from != cursor) {
                cursor = from;
                minds.saveSoon();
            }
            JsonArray items;
            while (true) {
                items = gather(taken);
                long left = deadline - System.nanoTime();
                if (!items.isEmpty() || left <= 0) break;
                // Holds lift with time (a quiet window or a batch falls due, a budget is raised): look again every 250 ms.
                minds.lock.wait(Math.max(1, Math.min(250, left / 1_000_000)));
            }
            out = new JsonObject();
            out.addProperty("next", seq);
            out.add("items", items);
        }
        for (UUID p : taken) minds.told.taken(p);
        return out;
    }

    /** Under the lock: the items not passed yet, then new ones (control first, then each mind's stops and deliveries). */
    private JsonArray gather(List<UUID> taken) {
        long now = minds.clock.getAsLong();
        powers(now);
        for (JsonObject c : control) sent.put(++seq, c);
        control.clear();
        for (Mind m : minds.live.values()) {
            for (Mind.Stop s : m.stops.values()) {
                if (s.item > 0) continue;
                JsonObject o = new JsonObject();
                o.addProperty("kind", "stop");
                o.addProperty("mind", m.name);
                o.addProperty("stop", s.id);
                if (s.by != null) o.addProperty("by", s.by);
                o.addProperty("time", s.time);
                o.addProperty("text", s.text);
                s.item = ++seq;
                sent.put(s.item, o);
            }
            if (m.inbox.isEmpty() || held(m)) continue;
            boolean pending = m.inbox.values().stream().anyMatch(d -> d.item == 0);
            if (!pending) continue;
            if (m.batch && now - m.lastBatch < m.batchS * 1000L) continue;
            if (!m.batch && gathering(m, now)) continue;
            if (m.batch) m.lastBatch = now;
            for (Mind.Delivery d : m.inbox.values()) {
                if (d.item > 0) continue;
                d.item = ++seq;
                minds.handed(m, d);
                sent.put(d.item, item(m, d));
                if (d.person != null) taken.add(d.person);
            }
            minds.saveSoon();
        }
        JsonArray out = new JsonArray();
        sent.values().forEach(out::add);
        return out;
    }

    /**
     * Under the lock: a live mind's pending deliveries wait while a person's line came less than the quiet window
     * ({@code [minds] quiet_s}) ago, so lines sent in quick succession (a long thought typed as several 256-character
     * lines) go out in one poll and the host hands them over as one turn. A steady stream waits at most
     * {@value #QUIET_MAX} windows from its first line. Lines handed over before a restart are older than the window:
     * they go at once.
     */
    private boolean gathering(Mind m, long now) {
        long quiet = minds.quietMs();
        if (quiet <= 0) return false;
        long first = Long.MAX_VALUE, last = Long.MIN_VALUE;
        for (Mind.Delivery d : m.inbox.values()) {
            if (d.item > 0 || d.person == null || !"line".equals(d.kind)) continue;
            first = Math.min(first, d.time);
            last = Math.max(last, d.time);
        }
        return last != Long.MIN_VALUE && now - last < quiet && now - first < quiet * QUIET_MAX;
    }

    /** The item for a delivery: the event's own words and source, what was done for it already when it goes again. */
    private JsonObject item(Mind m, Mind.Delivery d) {
        JsonObject e = minds.streams.get(d.seq);
        // Another world's streams (a copied minds.json) number other events the same.
        if (e != null && !e.get("stream").getAsString().equals("mind/" + m.name)) e = null;
        JsonObject o = new JsonObject();
        o.addProperty("kind", d.kind);
        o.addProperty("mind", m.name);
        o.addProperty("delivery", d.id);
        if (e != null) {
            o.add("source", e.get("source"));
            if (e.has("via")) o.add("via", e.get("via"));
            // As they spoke, so also on a redelivery: it says what "here" and "this" in the text were.
            for (String k : Minds.PLACE) if (e.has(k)) o.add(k, e.get(k));
            // What touched the person when the line came; after a restart it may be stale, so a redelivery leaves it out.
            if (e.has("touching") && !d.redelivered) o.add("touching", e.get("touching"));
            // Which of the mind's lent powers the speaker lacks (#618): kept on a redelivery, a warning is never dropped.
            if (e.has("lacks")) o.add("lacks", e.get("lacks"));
            if (e.has("allow")) o.add("allow", e.get("allow"));
            o.addProperty("time", e.get("time").getAsLong());
            String text = e.get("text") instanceof JsonPrimitive t ? t.getAsString()
                    : e.has("component") ? e.get("component").toString() : "";
            o.addProperty("text", text);
            if (e.has("rule")) o.add("rule", e.get("rule"));
        } else {
            JsonObject src = new JsonObject();
            src.addProperty("kind", "server");
            src.addProperty("name", "server");
            o.add("source", src);
            o.addProperty("time", d.time);
            o.addProperty("text", "(this line is no longer in the streams: it was older than their retention)");
        }
        if (d.redelivered) o.addProperty("redelivered", true);
        if (!d.effects.isEmpty()) {
            JsonArray fx = new JsonArray();
            for (String s : d.effects) {
                JsonObject f = new JsonObject();
                f.addProperty("summary", s);
                fx.add(f);
            }
            o.add("effects", fx);
        }
        return o;
    }

    // ---- holds ----

    /** Under the lock: why a mind's deliveries wait now ({@code paused}, {@code budget}, {@code budget:<scope>}), or null. */
    String hold(Mind m) {
        if (minds.scopes.paused(m.root()) || m.scope != null && minds.scopes.paused(m.scope)) return "paused";
        if (m.budgetUsd > 0 && m.spendUsd >= m.budgetUsd) return "budget";
        String over = minds.scopes.overBudget(m.root());
        if (over == null && m.scope != null) over = minds.scopes.overBudget(m.scope);
        return over == null ? null : "budget:" + over;
    }

    /** Under the lock: whether a mind's deliveries wait; a budget hold is told on {@code system} once per hold. */
    private boolean held(Mind m) {
        String h = hold(m);
        if (h != null && h.startsWith("budget") && !h.equals(m.toldHold)) {
            m.toldHold = h;
            JsonObject e = new JsonObject();
            e.addProperty("type", "limit");
            e.addProperty("reason", "budget");
            e.addProperty("mind", m.name);
            if (h.startsWith("budget:")) e.addProperty("scope", h.substring(7));
            else e.addProperty("budget_usd", m.budgetUsd);
            minds.streams.append("system", Streams.Source.SERVER, e);
            minds.saveSoon();
            minds.told.limits();
        } else if (h == null && m.toldHold != null) {
            m.toldHold = null;
            minds.saveSoon();
        }
        return h != null;
    }

    /**
     * What a person's status line shows: whether the host took their line, else their place in line and what holds it;
     * {@code until} (epoch ms, 0: unknown) names the hold, {@code leftMs} is how long it has left by the registry's clock.
     */
    public record Waiting(boolean taken, int position, String limit, long until, long leftMs) {
        public Waiting(boolean taken, int position, String limit) {
            this(taken, position, limit, 0, 0);
        }
    }

    /** The person's newest unacked line to a mind, as their status line reads it; null when none is unacked. */
    public Waiting waiting(UUID person) {
        long now = minds.clock.getAsLong();
        synchronized (minds.lock) {
            limits.values().removeIf(l -> l.over(now));
            record Held(long seq, UUID person, String reason, long until) {}
            List<Held> all = new ArrayList<>();
            boolean any = false, taken = false;
            for (Mind m : minds.live.values()) {
                String why = hold(m);
                long until = 0;
                Limit l = limits.get(m.name) != null ? limits.get(m.name) : limits.get("");
                if (why == null && l != null) {
                    why = l.reason;
                    until = l.until;
                    // A mind's own limit without an end, under the same global one with an end: that end holds it.
                    Limit global = limits.get("");
                    if (until <= 0 && global != null && global.reason.equals(l.reason)) until = global.until;
                }
                for (Mind.Delivery d : m.inbox.values()) {
                    if (d.person == null || !"line".equals(d.kind)) continue;
                    if (why != null) all.add(new Held(d.seq, d.person, why, until));
                    if (!d.person.equals(person)) continue;
                    any = true;
                    if (why == null && d.item > 0 && present()) taken = true;   // a host gone quiet no longer has it: told, never "thinking" for ever
                }
            }
            if (!any) return null;
            all.sort(Comparator.comparingLong(Held::seq));
            for (int i = 0; i < all.size(); i++) {
                Held h = all.get(i);
                if (!h.person.equals(person)) continue;
                String r = h.reason.startsWith("budget") ? "budget" : h.reason.equals("limit") ? "capacity" : h.reason;
                return new Waiting(false, i + 1, r, h.until, h.until > 0 ? h.until - now : 0);
            }
            return new Waiting(taken, 0, null, 0, 0);
        }
    }

    // ---- what the host says ----

    private Mind mind(String name) throws RpcException {
        Mind m = minds.live.get(name);
        if (m == null) throw RpcException.notFound("No live mind " + name);
        return m;
    }

    /**
     * {@code host.minds}: every live mind's start info, token included. The host (re)started: every unacked delivery
     * and every unconfirmed stop goes again with the next poll.
     */
    public JsonArray minds() {
        seen();
        JsonArray out = new JsonArray();
        synchronized (minds.lock) {
            control.clear();
            sent.clear();
            for (Mind m : minds.live.values()) {
                out.add(minds.info(m));
                for (Mind.Delivery d : m.inbox.values()) {
                    if (d.item > 0) d.redelivered = true;
                    d.item = 0;
                }
                for (Mind.Stop s : m.stops.values()) s.item = 0;
                m.lastBatch = 0;
            }
            minds.saveSoon();
            changed();
        }
        return out;
    }

    public void session(String mind, String id) throws RpcException {
        seen();
        synchronized (minds.lock) {
            mind(mind).sessionId = id;
            minds.saveSoon();
        }
    }

    /** A person whose line a turn read and ended with nothing said or done for them ({@link #ack}). */
    public record Unanswered(UUID person, String name) {}

    /**
     * The turn that read {@code deliveries} ended: they leave the inbox (a repeat is answered the same: an ack may be
     * lost). Several are the lines the host handed over together as one turn (one person's, gathered by the quiet
     * window). The person whose lines the turn left with nothing for them (no line of the mind reached them, no call
     * made for any of them) comes back as {@link Unanswered}, once: the caller answers them ({@link MindMethods}), so a
     * line never ends in silence.
     */
    public Unanswered ack(String mind, List<String> deliveries) throws RpcException {
        seen();
        UUID person = null, silentPerson = null;
        String silentName = null;
        boolean answered = false;
        synchronized (minds.lock) {
            Mind m = mind(mind);
            limits.remove(mind);
            limits.remove("");
            for (String delivery : deliveries) {
                Mind.Delivery d = m.inbox.remove(delivery);
                if (d == null) continue;
                if (d.item > 0) sent.remove(d.item);
                if ("line".equals(d.kind) && d.person != null) {
                    // One person's lines (the host gathers by person); another's line in the list is answered on its own.
                    if (person != null && !person.equals(d.person)) {
                        if (d.effects.isEmpty() && !d.spokenTo && d.personName != null) minds.told.unanswered(d.person);
                        else minds.told.acked(d.person);
                        continue;
                    }
                    if (!d.effects.isEmpty() || d.spokenTo || d.personName == null) answered = true;
                    if (person == null) person = d.person;
                    if (silentName == null && d.personName != null) {
                        silentPerson = d.person;
                        silentName = d.personName;
                    }
                }
                minds.saveSoon();
            }
        }
        Unanswered silent = null;
        if (!answered && silentName != null) silent = new Unanswered(silentPerson, silentName);
        else if (person != null) minds.told.acked(person);
        minds.told.limits();
        return silent;
    }

    /** How an {@link Unanswered} line ended: the mind's reply reached the person, or they were told it did not. */
    public void answered(UUID person, boolean replied) {
        if (replied) minds.told.acked(person);
        else minds.told.unanswered(person);
    }

    /**
     * {@code host.report}: the mind's live tasks (the full set), what it spent since the last report (USD), and whether
     * it is busy (a turn runs or a background task lives). Work goes on as whom it acts for until the
     * host says the mind is idle (P1): a background task keeps the authority of the turn that started it.
     */
    public void report(String mind, JsonArray tasks, double spendUsd, boolean busy) throws RpcException {
        seen();
        synchronized (minds.lock) {
            Mind m = mind(mind);
            m.tasks = tasks.deepCopy();
            minds.busy(m, busy || !tasks.isEmpty());
            if (spendUsd > 0) {
                m.spendUsd += spendUsd;
                // Rolls up the tree (C2): the mind's own root, and the scope it was opened in (the game it serves).
                minds.scopes.spend(m.root(), spendUsd);
                if (m.scope != null) minds.scopes.spend(m.scope, spendUsd);
            }
            // A busy report says a turn or task runs: whatever held the mind has passed, unless the host named a later
            // end. An idle report (after a turn the provider refused, the minute's egress) lifts nothing (game 08.12).
            Limit l = limits.get(mind);
            if (busy && l != null && l.until <= minds.clock.getAsLong()) limits.remove(mind);
            held(m);
            minds.saveSoon();
            changed();
        }
        minds.told.limits();
    }

    /**
     * {@code host.stopped}: the mind's turn that read the stop ended. The stop's fence lifts once no other mind still
     * has it to read. Returns the path whose fence may lift, or null.
     */
    public String stopped(String mind, String stop) throws RpcException {
        seen();
        String path;
        synchronized (minds.lock) {
            Mind m = minds.live.get(mind);
            Mind.Stop s = m == null ? null : m.stops.remove(stop);
            if (s == null) return null;   // confirmed before, or the mind closed: nothing holds
            if (s.item > 0) sent.remove(s.item);
            minds.saveSoon();
            path = s.path;
        }
        return minds.stopPending(path) ? null : path;
    }

    /**
     * {@code host.limit}: what holds the host back ({@code budget}: its hourly cap, {@code model_limit}: the provider,
     * {@code limit}: no room under {@code max_live}, {@code failed}: a mind's process keeps failing). On {@code system}
     * as a {@code limit} event; the people whose lines wait read which limit and their place in line. {@code workspace}
     * (#618): the host builds no box, for one mind or every one ({@code detail}: why and the fix); the minds keep the
     * bridge and their lines flow, so it holds no one's place in line: the owner reads it on {@code system} and in
     * {@code /almighty minds}, the mind in its first note (the host's). An empty or missing {@code detail} says the
     * box works again and clears it.
     */
    public void limit(String reason, String mind, String detail) throws RpcException {
        limit(reason, mind, detail, 0);
    }

    /**
     * As {@link #limit(String, String, String)}, with {@code until}: when the host knows the hold lifts (the provider's
     * reset, the hourly budget's free time; epoch ms, 0: unknown). The hold then lasts until that time (game 08.12: a
     * weekly model limit was cleared by the host's next report and the owner read "thinking…" for minutes), and the
     * people whose lines wait are told how long ({@code Status}).
     */
    public void limit(String reason, String mind, String detail, long until) throws RpcException {
        seen();
        if (!LIMITS.contains(reason)) throw RpcException.badRequest("reason: budget, model_limit, limit, failed or workspace");
        long now = minds.clock.getAsLong();
        long ends = until > now ? Math.min(until, now + LIMIT_UNTIL_MAX_MS) : 0;
        boolean cleared = reason.equals("workspace") && (detail == null || detail.isBlank());
        synchronized (minds.lock) {
            if (mind != null) mind(mind);
            String key = mind == null ? "" : mind;
            if (cleared) {
                // The box works again; nothing was told, nothing to clear.
                if (noBox.remove(key) == null) return;
            } else if (reason.equals("workspace")) {
                noBox.put(key, detail);
            } else {
                limits.put(key, new Limit(reason, now, ends));
            }
        }
        if (cleared) {
            JsonObject e = new JsonObject();
            e.addProperty("type", "limit");
            e.addProperty("reason", reason);
            e.addProperty("cleared", true);
            if (mind != null) e.addProperty("mind", mind);
            minds.streams.append("system", new Streams.Source("agent", minds.hostAgent()), e);
            return;
        }
        JsonObject e = new JsonObject();
        e.addProperty("type", "limit");
        e.addProperty("reason", reason);
        if (mind != null) e.addProperty("mind", mind);
        if (detail != null) e.addProperty("detail", detail);
        if (ends > 0) e.addProperty("until", ends);
        minds.streams.append("system", new Streams.Source("agent", minds.hostAgent()), e);
        minds.told.limits();
    }

    // ---- persistence ----

    JsonObject json() {
        JsonObject o = new JsonObject();
        o.addProperty("seq", seq);
        o.addProperty("cursor", cursor);
        return o;
    }

    void load(JsonObject o) {
        if (o.get("seq") instanceof JsonElement s) seq = s.getAsLong();
        if (o.get("cursor") instanceof JsonElement c) cursor = c.getAsLong();
    }

    /** Under the lock: a live mind's token was minted again at a restart; the host learns it (also from {@code host.minds}). */
    void token(Mind m) {
        JsonObject item = new JsonObject();
        item.addProperty("kind", "set");
        item.addProperty("mind", m.name);
        item.addProperty("token", m.token);
        control.add(item);
    }
}
