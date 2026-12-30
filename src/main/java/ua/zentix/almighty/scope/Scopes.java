package ua.zentix.almighty.scope;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * The ownership tree (gm-sessions C2): every rule, job, bot, bot program, prepared area, chat button, mind and journal
 * change a call makes joins the caller's current scope, so one game or task is listed, paused, stopped or undone as a
 * whole. A root per principal ({@link Caller#principal()}), children by path; each principal's current scope is set by
 * {@code open} and {@code use}. Artifacts carry the scope they joined as a stamp (a rule's creator, a job, a bot and its
 * programs, a lease, a button, a change's index entry); a {@link Holder} per kind lists and removes them by that stamp,
 * so the tree never keeps a second copy that could go stale. Kinds without a holder join by {@link #join}.
 *
 * <p>Stop is the hard off: a fence first (a call with effects acting in the stopped subtree is refused 409
 * {@code stopped}, in {@code Dispatch} for new calls and in {@code GmServer.onMain} for calls already in flight, by the
 * stop count {@link #seq} their change began at), then every holder removes the subtree's artifacts, all in one server
 * tick. What they changed stays until {@code scope undo}. Thread-safe: bridge threads read the fence, the server
 * thread stops and pauses.
 */
public final class Scopes {
    /** What can join a scope. */
    public enum Kind {
        RULE, JOB, BOT, PROGRAM, AREA, FORCED, BUTTON, MIND, CLIENT;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Kind of(String id) {
            for (Kind k : values()) if (k.id().equals(id)) return k;
            return null;
        }
    }

    /** One kind's artifacts, by the scope each carries. Server thread. */
    public interface Holder {
        /** Every live artifact: id → the scope it joined. */
        Map<String, String> live();

        /** Remove (cancel, release, expire) those whose scope {@code in} accepts; the ids removed. */
        List<String> stop(Predicate<String> in, String why);
    }

    /**
     * Told on the server thread when a stop ended: the integration appends the {@code stop} event (gm-sessions C3/C5:
     * the host interrupts the scope's minds). {@code person}: whose {@code /gm stop} it was, or null.
     */
    public interface Stopped {
        void stopped(String path, UUID person, String by, JsonObject removed);
    }

    /** The most scopes the tree keeps; beyond, the oldest stopped leaf goes first, then the oldest idle implicit one. */
    static final int MAX = 1000;
    /** How long an implicit scope stays unused before {@link #prune} may drop it (empty, a leaf, nobody's current). */
    static final long IDLE_MS = 60 * 60_000L;

    private final Map<String, Scope> tree = new TreeMap<>();
    /** Principal → its current scope (absent: its root). */
    private final Map<String, String> current = new HashMap<>();
    private final Map<Kind, Holder> holders = new EnumMap<>(Kind.class);
    private final LongSupplier clock;
    private final ua.zentix.almighty.platform.JsonFile file;
    private volatile Stopped stopped = (p, person, by, removed) -> { };
    /** Stops so far (this run): a change records it at begin; a stop after that fences the change's call. */
    private volatile long seq;
    /** How many scopes are fenced and paused: the per-call checks cost one volatile read while none is. */
    private volatile int fences, pauses;

    /** {@code file} null: kept in memory only (GameTest, unit tests). */
    public Scopes(java.nio.file.Path file, LongSupplier clock) {
        this.clock = clock;
        this.file = file == null ? null : new ua.zentix.almighty.platform.JsonFile(file, "scopes", false);
        if (this.file != null) load(this.file.read());
    }

    public void hold(Kind kind, Holder holder) {
        holders.put(kind, holder);
    }

    public void onStopped(Stopped listener) {
        this.stopped = listener;
    }

    public long seq() {
        return seq;
    }

    // ---- The caller's scope ----

    private static final ThreadLocal<String> ACTING = new ThreadLocal<>();

    /** Run {@code work} acting in {@code scope} (a chat button's click acts in the scope that minted the button). */
    public static <T, E extends Exception> T within(String scope, Dispatch.ThrowingSupplier<T, E> work) throws E {
        String previous = ACTING.get();
        if (scope == null) ACTING.remove();
        else ACTING.set(scope);
        try {
            return work.get();
        } finally {
            if (previous == null) ACTING.remove();
            else ACTING.set(previous);
        }
    }

    /** The scope {@link #within(String, Dispatch.ThrowingSupplier)} set on this thread, or null: for work that goes on on another. */
    public static String within() {
        return ACTING.get();
    }

    /** The principal's current scope (its root until it opens or uses another); the root is made on first use. */
    public synchronized String current(Caller caller) {
        String root = caller.principal();
        root(root, caller.name());
        return current.getOrDefault(root, root);
    }

    /**
     * The scope a new call of {@code caller} acts in: a button's own, else the caller's current; a call made for a
     * person ({@code for}) in a scope that does not serve them acts in its child {@code for-<name>}, which does. So a
     * {@code /gm stop} by that person stops exactly the work done for them (gm-sessions WP2).
     */
    public String acting(Caller caller) {
        String a = ACTING.get();
        if (a != null) return a;
        // A call carrying its own scope acts there (Dispatch resolved it, callScope); else the principal's current one.
        String at = caller.scope() != null ? caller.scope() : current(caller);
        return caller.requester() != null ? personal(at, caller.requester()) : at;
    }

    /**
     * The scope of something that comes back (an undo, a restart) and was made in {@code path}: that one while it is there and not
     * stopped, else the maker's own, serving {@code person}, so that their next stop reaches it.
     */
    public String back(String path, UUID person) {
        String root;
        synchronized (this) {
            if (exists(path) && !isStopped(path)) return path;
            root = root(ScopePaths.root(path), null).path;
        }
        return person == null ? root : personal(root, person);
    }

    /** Who a person is called in a scope's name (the server's profile cache); null when not known. */
    public void names(java.util.function.Function<UUID, String> names) {
        this.names = names;
    }

    private volatile java.util.function.Function<UUID, String> names = u -> null;

    /** {@code at}, or its child {@code for-<name>} serving {@code person} when {@code at} does not (made on first use). */
    private String personal(String at, UUID person) {
        String name;
        synchronized (this) {
            Scope s = tree.get(at);
            if (s == null || person.equals(s.serves) || ScopePaths.depth(at) >= ScopePaths.MAX_DEPTH) return at;
        }
        // Outside the lock: the name may be read from the server's profile cache.
        try {
            name = names.apply(person);
        } catch (RuntimeException e) {
            name = null;
        }
        synchronized (this) {
            String hex = person.toString().replace("-", "");
            String seg = name != null ? ScopePaths.forSegment(name) : null;
            String path = seg != null ? at + "/" + seg : null;
            Scope child = path != null ? tree.get(path) : null;
            if (path == null || child != null && !person.equals(child.serves)) {
                path = at + "/for-" + hex.substring(0, 28);
                child = tree.get(path);
            }
            if (child == null) {
                if (tree.size() >= MAX && !prune()) return at;
                child = new Scope(path, clock.getAsLong());
                Scope parent = tree.get(at);
                child.agent = parent != null ? parent.agent : null;
                child.personal = true;
                tree.put(path, child);
            } else if (child.state != Scope.State.STOPPED || child.fenced) {
                // Live or paused: acts there; stopped and fenced: the fence refuses the call.
                return path;
            }
            child.state = Scope.State.LIVE;
            child.joined.clear();
            child.adopters.clear();
            child.serves = person;
            child.servesName = name;
            recount();
            saveSoon();
            return path;
        }
    }

    /**
     * The scope whatever runs now joins: the running call's change (carried to the server thread and into its jobs,
     * and a rule's fire records into its rule's change), else the caller's current scope.
     */
    public String here() {
        Journal.Change c = Journal.current();
        if (c != null && c.scope != null) return c.scope;
        return acting(Dispatch.current());
    }

    private Scope root(String root, String agent) {
        Scope s = tree.get(root);
        if (s == null) {
            s = new Scope(root, clock.getAsLong());
            tree.put(root, s);
            saveSoon();
        }
        // Made by serve() before its agent called: the first call names it, so /almighty stop <agent> finds it.
        if (s.agent == null && agent != null) {
            s.agent = agent;
            saveSoon();
        }
        return s;
    }

    /**
     * The scope a call carrying {@code scope} acts in (game 07.12: a mind's subagents share its token, so the host gives
     * each its own scope per call): {@code given} resolved below the caller's root, or absolute in its own tree (400 in
     * another's). {@code effects}: the call has effects the fence would refuse (not a read, not cleanup or undo).
     * Stopped: 409 for such a call; a read or cleanup still runs there. Missing: made by such a call with its missing
     * parents, {@code serves} inherited, marked implicit, and nobody's current scope (a read makes nothing).
     */
    public synchronized String callScope(Caller caller, String given, boolean effects) throws RpcException {
        String root = caller.principal();
        String path = ScopePaths.resolve(root, given);
        if (!ScopePaths.root(path).equals(root)) {
            throw RpcException.badRequest("scope: a call acts in its own tree (" + root + "), not in " + ScopePaths.root(path));
        }
        root(root, caller.name());
        if (isStopped(path)) {
            if (!effects) return path;
            throw new RpcException(409, "stopped", "Scope " + path + " was stopped, and with it this work: nothing more happens in it"
                    + " (what it changed stays until scope undo; cleanup and undo still run). Report to whoever started you").detail("scope", path);
        }
        if (!effects) return path;
        long now = clock.getAsLong();
        boolean made = false;
        List<String> chain = new ArrayList<>();
        for (String p = path; !ScopePaths.isRoot(p); p = ScopePaths.parent(p)) chain.addFirst(p);
        for (String p : chain) {
            Scope s = tree.get(p);
            if (s == null) {
                if (tree.size() >= MAX && !prune()) {
                    throw new RpcException(429, "limit", "Already " + MAX + " scopes: stop and undo finished ones, they are pruned then");
                }
                s = new Scope(p, now);
                Scope parent = tree.get(ScopePaths.parent(p));
                s.agent = caller.name();
                s.serves = parent.serves;
                s.servesName = parent.servesName;
                s.implicit = true;
                tree.put(p, s);
                made = true;
            }
            s.used = now;
        }
        if (made) saveSoon();
        return path;
    }

    // ---- Checks on every call ----

    /** Whether a new call with effects by {@code caller} meets a fence (its acting scope, or one above, was stopped). */
    public boolean fenced(Caller caller) {
        if (fences == 0) return false;
        return fencedAt(acting(caller)) != null;
    }

    /** The fenced scope at or above {@code path}, or null. */
    public synchronized String fencedAt(String path) {
        for (String p = path; p != null; p = ScopePaths.parent(p)) {
            Scope s = tree.get(p);
            if (s != null && s.fenced) return p;
        }
        return null;
    }

    /** Whether a call whose change began at stop count {@code since} in {@code path} met a stop of it (or above) since. */
    public boolean stoppedSince(String path, long since) {
        if (path == null || since >= seq) return false;
        synchronized (this) {
            for (String p = path; p != null; p = ScopePaths.parent(p)) {
                Scope s = tree.get(p);
                if (s != null && s.stoppedAt > since) return true;
            }
            return false;
        }
    }

    /** Whether {@code path} (or a scope above it) is paused: its rules skip, jobs freeze, bot programs hold, buttons refuse. */
    public boolean paused(String path) {
        if (pauses == 0 || path == null) return false;
        synchronized (this) {
            for (String p = path; p != null; p = ScopePaths.parent(p)) {
                Scope s = tree.get(p);
                if (s != null && s.state == Scope.State.PAUSED) return true;
            }
            return false;
        }
    }

    /**
     * The scope a person or a mind knows {@code path} by: itself when somebody opened it, else the nearest one above that
     * was opened (or the root). The server makes the rest by itself: a subagent's own ({@link #callScope}) and the
     * {@code for-<name>} child of work done for a person ({@link #personal}). One whose paused state differs from the
     * scope above it keeps its own path.
     */
    public synchronized String opened(String path) {
        for (Scope s = tree.get(path); s != null && !ScopePaths.isRoot(path) && (s.implicit || s.personal); s = tree.get(path)) {
            String above = ScopePaths.parent(path);
            if (paused(above) != paused(path)) break;
            path = above;
        }
        return path;
    }

    /** Whether {@code path} (or a scope above it) is stopped. */
    public synchronized boolean isStopped(String path) {
        for (String p = path; p != null; p = ScopePaths.parent(p)) {
            Scope s = tree.get(p);
            if (s != null && s.state == Scope.State.STOPPED) return true;
        }
        return false;
    }

    /**
     * The person whose own stop fenced {@code path} (or a scope above it), or null when an agent, the owner's console or
     * a timer stopped it. The stopped work's one short reply to them still goes through the fence (gm-sessions C2: a stop
     * gets one human line), nothing else.
     */
    public synchronized String stopper(String path) {
        for (String p = path; p != null; p = ScopePaths.parent(p)) {
            Scope s = tree.get(p);
            if (s != null && s.fenced) return s.fenceFor == null ? null : s.stoppedBy;
        }
        return null;
    }

    /** The 409 a fenced call gets. */
    public static RpcException refusal(String scope) {
        return new RpcException(409, "stopped", "Scope " + scope + " was stopped: nothing more happens in it (what it changed"
                + " stays until scope undo); open or use another scope to go on")
                .detail("scope", scope);
    }

    // ---- open, use, pause, resume ----

    public synchronized boolean exists(String path) {
        return tree.containsKey(path);
    }

    /**
     * Open {@code path} (made with any missing parents) and make it {@code caller}'s current scope. A stopped scope
     * opens again empty. {@code serves}: the person of the call ({@code for}); else the parent's. Returns its description.
     */
    public synchronized JsonObject open(Caller caller, String path, UUID serves, String servesName) throws RpcException {
        return open(caller, path, serves, servesName, null);
    }

    /**
     * As {@link #open(Caller, String, UUID, String)}; {@code budgetUsd} (null: as it is) sets the scope's budget, also
     * on a scope already open: what its minds may spend with everything below it (gm-sessions WP3, a game's budget).
     */
    public synchronized JsonObject open(Caller caller, String path, UUID serves, String servesName, Double budgetUsd) throws RpcException {
        String root = ScopePaths.root(path);
        root(root, caller.name());
        if (ScopePaths.isRoot(path)) throw RpcException.badRequest("name: a root is not opened; open a scope below it (\"war\")");
        List<String> chain = new ArrayList<>();
        for (String p = path; !ScopePaths.isRoot(p); p = ScopePaths.parent(p)) chain.addFirst(p);
        boolean made = false;
        for (String p : chain) {
            Scope s = tree.get(p);
            if (s != null && s.state != Scope.State.STOPPED) continue;
            if (s == null) {
                if (tree.size() >= MAX && !prune()) {
                    throw new RpcException(429, "limit", "Already " + MAX + " scopes: stop and undo finished ones, they are pruned then");
                }
                s = new Scope(p, clock.getAsLong());
                tree.put(p, s);
            }
            made = true;
            s.implicit = false;
            s.state = Scope.State.LIVE;
            s.fenced = false;
            s.fenceFor = null;
            s.joined.clear();
            s.adopters.clear();
            s.agent = caller.name();
            Scope parent = tree.get(ScopePaths.parent(p));
            // The missing parents too: "war/battle" opened for Ann makes a war of hers.
            s.personal = false;
            s.serves = serves != null ? serves : parent.serves;
            s.servesName = serves != null ? servesName : parent.servesName;
        }
        if (budgetUsd != null) tree.get(path).budgetUsd = budgetUsd;
        tree.get(path).implicit = false;
        // Opened by the person it serves it is a scope like any other; anyone else's open does not take their part over.
        if (java.util.Objects.equals(serves, tree.get(path).serves)) tree.get(path).personal = false;
        // Opening in another principal's tree (an admin's, the owner's) makes the scope, not their current one; a call
        // acting in its own scope (a mind's subagent) makes it without moving its principal's.
        boolean own = root.equals(caller.principal()) && caller.scope() == null;
        if (own) current.put(root, path);
        recount();
        saveSoon();
        JsonObject out = describe(tree.get(path));
        out.addProperty("opened", made);
        out.addProperty("current", own);
        return out;
    }

    /** Make {@code path} the caller's current scope: it must exist and not be stopped (open it again for that). */
    public synchronized JsonObject use(Caller caller, String path) throws RpcException {
        String root = caller.principal();
        root(root, caller.name());
        Scope s = tree.get(path);
        if (s == null) throw RpcException.notFound("No scope " + path + ": open it first");
        if (isStopped(path)) {
            throw new RpcException(409, "stopped", "Scope " + path + " is stopped: open it again to start it anew").detail("scope", path);
        }
        if (!ScopePaths.root(path).equals(root)) throw RpcException.badRequest("name: your current scope is in your own tree (" + root + ")");
        // A call acting in its own scope (a mind's subagent) never moves its principal's current scope.
        boolean moves = caller.scope() == null;
        if (moves) {
            current.put(root, path);
            saveSoon();
        }
        JsonObject out = describe(s);
        out.addProperty("current", moves);
        if (!moves) out.addProperty("acting_in", caller.scope());
        return out;
    }

    public synchronized JsonObject pause(String path) throws RpcException {
        Scope s = live(path);
        s.state = Scope.State.PAUSED;
        recount();
        saveSoon();
        return describe(s);
    }

    public synchronized JsonObject resume(String path) throws RpcException {
        Scope s = live(path);
        s.state = Scope.State.LIVE;
        recount();
        saveSoon();
        return describe(s);
    }

    private Scope live(String path) throws RpcException {
        Scope s = tree.get(path);
        if (s == null) throw RpcException.notFound("No scope " + path);
        if (s.state == Scope.State.STOPPED) throw new RpcException(409, "stopped", "Scope " + path + " is stopped").detail("scope", path);
        return s;
    }

    // ---- whose it is ----

    /** Whether work at {@code path} made for {@code person} (null: nobody asked) is the caller's: {@code Gate.own}. */
    public interface Whose {
        boolean own(UUID person, String path);
    }

    /** A scope and the person it serves (null: nobody). */
    public record Served(String path, UUID person) {}

    /**
     * The first scope a stop or pause of {@code path} would reach that is not the caller's, or null when all of it is
     * (#755). A scope somebody opened is whose it serves (its adopters' too), or its opener's: {@code opener}, the
     * calling agent when nobody asks through it, ends the game it opened after its player's ticket ran out. So is all that lies below it:
     * a game ends with everybody's part in it. What nobody opened passes nothing on: a principal's root, one a call's own
     * {@code scope} made ({@link #callScope}, judged only while it holds work itself), and a person's {@code for-} part,
     * which is theirs alone. What is stopped holds nothing. 404 when there is no such scope and no work of a pruned one.
     * Server thread (the holders are read).
     */
    public Served others(String path, String opener, Whose whose) throws RpcException {
        java.util.Set<String> judged = work(path);
        if (judged.isEmpty() && !exists(path)) throw RpcException.notFound("No scope " + path);
        synchronized (this) {
            for (Scope s : subtree(path)) {
                if (s.state != Scope.State.STOPPED && !s.implicit) judged.add(s.path);
            }
            for (String p : judged) {
                Scope nearest = nearest(p);
                if (nearest != null && serves(nearest, p, whose) || inherited(p, opener, whose)) continue;
                return new Served(p, nearest == null ? null : nearest.serves);
            }
            return null;
        }
    }

    private static boolean serves(Scope s, String path, Whose whose) {
        return whose.own(s.serves, path) || s.adopters.stream().anyMatch(a -> whose.own(a, path));
    }

    /** Whether a scope at or above {@code path} that somebody opened is the caller's. Under the lock. */
    private boolean inherited(String path, String opener, Whose whose) {
        for (String p = path; !ScopePaths.isRoot(p); p = ScopePaths.parent(p)) {
            Scope s = tree.get(p);
            if (s == null || s.implicit || s.personal) continue;
            if (opener != null && opener.equals(s.agent) || serves(s, path, whose)) return true;
        }
        return false;
    }

    /** {@code path}'s scope; of a pruned one, the nearest above it, whose person it served. Under the lock. */
    private Scope nearest(String path) {
        Scope s = null;
        for (String p = path; p != null && s == null; p = ScopePaths.parent(p)) s = tree.get(p);
        return s;
    }

    // ---- stop and lift ----

    /**
     * The hard off for {@code path} and everything below it (server thread, one tick): fence, then each holder removes
     * the subtree's artifacts; a mind removed stops its own tree too. {@code fence}: new calls acting there stay refused
     * until {@link #lift} (or {@code person}'s next line, {@link #heard}); false lifts it at once, moving those acting
     * there to the nearest live scope above (calls already in flight stay refused either way). {@code by}: who stopped it.
     */
    public JsonObject stop(String path, UUID person, String by, boolean fence) throws RpcException {
        List<String> paths = new ArrayList<>();
        // A scope pruned while its work lives on (an implicit one, idle by its clock) is still that work's stamp: it
        // stops by name, made again for the stop (server thread: the holders are read here).
        if (!exists(path) && exists(ScopePaths.root(path)) && !work(path).isEmpty()) {
            synchronized (this) {
                for (String p = path; !ScopePaths.isRoot(p) && !tree.containsKey(p); p = ScopePaths.parent(p)) {
                    Scope s = new Scope(p, clock.getAsLong());
                    s.implicit = true;
                    tree.put(p, s);
                }
            }
        }
        synchronized (this) {
            if (!tree.containsKey(path)) throw RpcException.notFound("No scope " + path);
            long at = ++seq;
            for (Scope s : subtree(path)) {
                s.state = Scope.State.STOPPED;
                s.stoppedAt = at;
                s.stoppedTime = clock.getAsLong();
                s.stoppedBy = by;
                s.fenced = true;
                s.fenceFor = person;
                paths.add(s.path);
            }
            recount();
        }
        Predicate<String> in = p -> ScopePaths.within(p, path);
        String why = "scope " + path + " stopped" + (by == null ? "" : " by " + by);
        JsonObject removed = new JsonObject();
        List<String> minds = new ArrayList<>();
        for (Kind k : Kind.values()) {
            Holder h = holders.get(k);
            List<String> ids = new ArrayList<>();
            if (h != null) {
                try {
                    ids.addAll(h.stop(in, why));
                } catch (RuntimeException e) {
                    org.slf4j.LoggerFactory.getLogger(Scopes.class).warn("Almighty: stopping the {} of scope {}: {}", k.id(), path, e.toString());
                }
            }
            synchronized (this) {
                for (String p : paths) {
                    Scope s = tree.get(p);
                    LinkedHashSet<String> joined = s == null ? null : s.joined.remove(k);
                    if (joined != null && h == null) ids.addAll(joined);
                }
            }
            if (ids.isEmpty()) continue;
            if (k == Kind.MIND) minds.addAll(ids);
            JsonArray a = new JsonArray();
            ids.forEach(a::add);
            removed.add(k.id(), a);
        }
        // A mind of the stopped subtree is gone: whatever its own tree holds stops with it.
        for (String mind : minds) {
            String root = "mind:" + mind;
            if (exists(root) && !root.equals(path)) stop(root, person, by, fence);
        }
        if (!fence) lift(path);
        saveSoon();
        JsonObject out = new JsonObject();
        out.addProperty("stopped", path);
        JsonArray all = new JsonArray();
        paths.forEach(all::add);
        out.add("scopes", all);
        out.add("removed", removed);
        out.addProperty("fenced", fence);
        try {
            stopped.stopped(path, person, by, removed);
        } catch (RuntimeException ignored) {
            // A listener never undoes a stop.
        }
        return out;
    }

    /**
     * The fence of {@code path}'s subtree lifts (the host confirmed the stop was read, gm-sessions C5; or the person who
     * stopped it spoke again): new calls go on, those acting in a stopped scope move to the nearest live scope above. A
     * stopped root is live again, empty: a principal always has its root.
     */
    public synchronized void lift(String path) {
        for (Scope s : subtree(path)) {
            s.fenced = false;
            s.fenceFor = null;
        }
        Scope root = tree.get(path);
        if (root != null && ScopePaths.isRoot(path) && root.state == Scope.State.STOPPED) root.state = Scope.State.LIVE;
        for (var e : current.entrySet()) {
            String p = e.getValue();
            while (p != null && isStopped(p) && !ScopePaths.isRoot(p)) p = ScopePaths.parent(p);
            e.setValue(p);
        }
        current.values().removeIf(ScopePaths::isRoot);
        recount();
        saveSoon();
    }

    /**
     * {@code person} spoke to the GM again: fences their {@code /gm stop} put up lift, except those a mind's host has
     * not confirmed yet ({@link #keepFence}: they lift on {@code host.stopped}, gm-sessions C5).
     */
    public void heard(UUID person) {
        if (fences == 0) return;
        List<String> mine = new ArrayList<>();
        synchronized (this) {
            for (Scope s : tree.values()) if (s.fenced && person.equals(s.fenceFor)) mine.add(s.path);
        }
        // Asked outside the tree's lock: the registry takes its own lock, which may ask the tree (lock order: minds, scopes).
        mine.removeIf(keepFence);
        mine.forEach(this::lift);
    }

    /** Fences a person's next line does not lift: a stop a mind's host has still to read (WP3). */
    private volatile Predicate<String> keepFence = p -> false;

    public void keepFence(Predicate<String> keep) {
        this.keepFence = keep;
    }

    /** Set the budget of a scope (a root is made if missing): {@code usd} 0 removes it. */
    public synchronized void budget(String path, double usd) {
        Scope s = ScopePaths.isRoot(path) ? root(path, null) : tree.get(path);
        if (s == null) return;
        s.budgetUsd = Math.max(0, usd);
        saveSoon();
    }

    /**
     * The scope at or above {@code path} whose spend, with everything below it, reached its budget; null when none
     * (gm-sessions WP3: its minds' deliveries wait, and a {@code system} {@code limit} event names it).
     */
    public synchronized String overBudget(String path) {
        if (path == null) return null;
        for (String p = path; p != null; p = ScopePaths.parent(p)) {
            Scope s = tree.get(p);
            if (s == null || s.budgetUsd <= 0) continue;
            double total = 0;
            for (Scope below : subtree(p)) total += below.usd;
            if (total >= s.budgetUsd) return p;
        }
        return null;
    }

    /** The top scopes serving {@code person} that are not stopped (none below another): what their {@code /gm stop} stops. */
    public synchronized List<String> serving(UUID person) {
        List<String> out = new ArrayList<>();
        for (Scope s : tree.values()) {
            if (!person.equals(s.serves) && !s.adopters.contains(person) || s.state == Scope.State.STOPPED) continue;
            if (out.stream().anyMatch(o -> ScopePaths.within(s.path, o))) continue;
            out.add(s.path);
        }
        return out;
    }

    /** Makes sure of a root that work already joined (a rule kept for the server, on a map its agent has not called on). */
    public synchronized void known(String root) {
        root(root, root.startsWith("agent:") ? root.substring("agent:".length()) : null);
    }

    /** The roots acting through {@code agent} (null: every agent's but the server's own, {@code agent:internal}). */
    public synchronized List<String> roots(String agent) {
        List<String> out = new ArrayList<>();
        for (Scope s : tree.values()) {
            if (!ScopePaths.isRoot(s.path)) continue;
            if (agent != null ? agent.equals(s.agent) : !s.path.equals(Caller.INTERNAL.principal())) out.add(s.path);
        }
        return out;
    }

    /** A root serves a person (gm-sessions WP3: {@code mind:companion-<p>} serves {@code <p>}). */
    public synchronized void serve(String root, UUID person, String name) {
        Scope s = root(root, null);
        s.serves = person;
        s.servesName = name;
        saveSoon();
    }

    /**
     * Adopted work (06.12 P1, {@code /gm adopt}): the scope of a piece that moved to {@code person} serves them too, so
     * their {@code /gm stop} reaches it; the person it served keeps theirs (a stop only removes). Only that scope, never
     * its parent or siblings: an adopter takes over what they adopted, not the rest of someone's work. Unknown: left alone.
     */
    public synchronized void adopt(String path, UUID person) {
        Scope s = tree.get(path);
        if (s == null || person.equals(s.serves)) return;
        s.adopters.add(person);
        saveSoon();
    }

    // ---- what joins and what it costs ----

    /** An artifact of a kind without a {@link Holder} joins {@code path} (gm-sessions C2; minds until WP3 holds them). */
    public synchronized void join(String path, Kind kind, String id) {
        Scope s = tree.get(path);
        if (s == null) return;
        s.joined.computeIfAbsent(kind, k -> new LinkedHashSet<>()).add(id);
        saveSoon();
    }

    /** A joined artifact ended on its own. */
    public synchronized void left(String path, Kind kind, String id) {
        Scope s = tree.get(path);
        if (s == null || !s.joined.containsKey(kind)) return;
        s.joined.get(kind).remove(id);
        saveSoon();
    }

    /** Spend reported for minds working in {@code path} (USD, gm-sessions C5 {@code host.report}). */
    public synchronized void spend(String path, double usd) {
        Scope s = tree.get(path);
        if (s != null && usd > 0) {
            s.usd += usd;
            s.used = clock.getAsLong();
            saveSoon();
        }
    }

    /** Server tick time a rule or job of {@code path} used (saved with the next change of the tree). */
    public synchronized void ticks(String path, long nanos) {
        Scope s = path == null ? null : tree.get(path);
        if (s != null) {
            s.tickNanos += nanos;
            s.used = clock.getAsLong();
        }
    }

    // ---- list ----

    /**
     * The tree as {@code scope list} shows it (server thread: the holders' artifacts are read there): each scope
     * {@code visible} accepts with its state, the person it serves, who acts in it now, its items by kind, how many
     * of them run, spend and tick time (own and with everything below), and {@code changes} as {@code changesOf} gives.
     */
    public JsonArray list(Predicate<String> visible, java.util.function.Function<String, JsonObject> changesOf) {
        Map<Kind, Map<String, String>> live = new EnumMap<>(Kind.class);
        for (var e : holders.entrySet()) {
            try {
                live.put(e.getKey(), e.getValue().live());
            } catch (RuntimeException ex) {
                live.put(e.getKey(), Map.of());
            }
        }
        JsonArray out = new JsonArray();
        synchronized (this) {
            for (Scope s : tree.values()) {
                if (!visible.test(s.path)) continue;
                JsonObject d = describe(s);
                JsonObject items = new JsonObject();
                int running = 0;
                for (Kind k : Kind.values()) {
                    JsonArray ids = new JsonArray();
                    Map<String, String> l = live.get(k);
                    if (l != null) l.forEach((id, p) -> {
                        if (s.path.equals(p)) ids.add(id);
                    });
                    else if (s.joined.containsKey(k)) s.joined.get(k).forEach(ids::add);
                    running += ids.size();
                    if (!ids.isEmpty()) items.add(k.id(), ids);
                }
                d.add("items", items);
                d.addProperty("running", running);
                double usd = 0;
                long ns = 0;
                for (Scope below : subtree(s.path)) {
                    usd += below.usd;
                    ns += below.tickNanos;
                }
                if (usd > 0) d.addProperty("usd_total", usd);
                if (ns > 0) d.addProperty("tick_ms_total", ns / 1_000_000.0);
                JsonObject changes = changesOf.apply(s.path);
                if (changes != null) d.add("changes", changes);
                out.add(d);
            }
        }
        return out;
    }

    private JsonObject describe(Scope s) {
        JsonObject d = new JsonObject();
        d.addProperty("path", s.path);
        d.addProperty("state", s.state.id());
        d.addProperty("opened", s.opened);
        if (s.servesName != null || s.serves != null) d.addProperty("serves", s.servesName != null ? s.servesName : s.serves.toString());
        if (s.fenced) d.addProperty("fenced", true);
        if (s.state == Scope.State.STOPPED && s.stoppedBy != null) d.addProperty("stopped_by", s.stoppedBy);
        JsonArray actingHere = new JsonArray();
        String root = ScopePaths.root(s.path);
        if (current.getOrDefault(root, root).equals(s.path)) actingHere.add(root);
        if (!actingHere.isEmpty()) d.add("current_of", actingHere);
        if (s.usd > 0) d.addProperty("usd", s.usd);
        if (s.budgetUsd > 0) d.addProperty("budget_usd", s.budgetUsd);
        if (s.tickNanos > 0) d.addProperty("tick_ms", s.tickNanos / 1_000_000.0);
        return d;
    }

    /** {@code path} and every scope below it, parents first. Under the lock. */
    private List<Scope> subtree(String path) {
        List<Scope> out = new ArrayList<>();
        for (Scope s : ((TreeMap<String, Scope>) tree).tailMap(path, true).values()) {
            if (!ScopePaths.within(s.path, path)) {
                // TreeMap order puts "war-2" between "war" and "war/x" ('-' < '/'): skip, do not stop.
                if (s.path.startsWith(path)) continue;
                break;
            }
            out.add(s);
        }
        return out;
    }

    /**
     * Drop the oldest stopped leaf with nobody acting in it; else the oldest idle implicit leaf (a finished subagent's
     * scope: live, nothing joined, nobody's current, no call or tick of its work for {@link #IDLE_MS}; its holders' live
     * artifacts are read on the server thread only, so idleness stands in for "holds nothing": a rule or job of it
     * that runs keeps it used; one whose work lives on, unseen by its clock, still stops by name, {@link #stop}).
     * False when there is none. Under the lock.
     */
    boolean prune() {
        Scope oldest = null;
        for (Scope s : tree.values()) {
            if (s.state != Scope.State.STOPPED || ScopePaths.isRoot(s.path) || s.fenced || hasChild(s.path)) continue;
            if (oldest == null || s.stoppedTime < oldest.stoppedTime) oldest = s;
        }
        if (oldest == null) {
            long idle = clock.getAsLong() - IDLE_MS;
            for (Scope s : tree.values()) {
                if (!s.implicit || s.state != Scope.State.LIVE || s.used > idle || !s.joined.isEmpty() || s.budgetUsd > 0
                        || current.containsValue(s.path) || hasChild(s.path)) continue;
                if (oldest == null || s.used < oldest.used) oldest = s;
            }
        }
        if (oldest == null) return false;
        tree.remove(oldest.path);
        return true;
    }

    /** The scopes at or below {@code path} that a holder's live artifacts are stamped with, pruned ones too. Server thread. */
    private java.util.Set<String> work(String path) {
        java.util.Set<String> out = new java.util.TreeSet<>();
        for (Holder h : holders.values()) {
            try {
                for (String p : h.live().values()) if (ScopePaths.within(p, path)) out.add(p);
            } catch (RuntimeException ignored) {
                // A holder that cannot list holds nothing we can stop by name.
            }
        }
        return out;
    }

    private boolean hasChild(String path) {
        return tree.keySet().stream().anyMatch(p -> !p.equals(path) && ScopePaths.within(p, path));
    }

    private void recount() {
        int f = 0, p = 0;
        for (Scope s : tree.values()) {
            if (s.fenced) f++;
            if (s.state == Scope.State.PAUSED) p++;
        }
        fences = f;
        pauses = p;
    }

    // ---- persistence ----

    synchronized JsonObject json() {
        JsonObject o = new JsonObject();
        JsonArray all = new JsonArray();
        tree.values().forEach(s -> all.add(s.json()));
        o.add("scopes", all);
        JsonObject cur = new JsonObject();
        current.forEach(cur::addProperty);
        o.add("current", cur);
        return o;
    }

    private synchronized void load(JsonObject o) {
        if (o == null) return;
        if (o.get("scopes") instanceof JsonArray all) {
            for (var e : all) {
                try {
                    Scope s = Scope.from(e.getAsJsonObject());
                    tree.put(s.path, s);
                } catch (RuntimeException ex) {
                    org.slf4j.LoggerFactory.getLogger(Scopes.class).warn("Almighty: skipping an unreadable scope in scopes.json: {}", ex.toString());
                }
            }
        }
        if (o.get("current") instanceof JsonObject cur) {
            for (var e : cur.entrySet()) {
                String p = e.getValue().getAsString();
                if (tree.containsKey(p) && !isStopped(p)) current.put(e.getKey(), p);
            }
        }
        // A restart ends every call a fence refused, and every artifact but minds and saved rules (which stamp themselves).
        for (Scope s : tree.values()) {
            s.joined.keySet().removeIf(k -> k != Kind.MIND);
            if (ScopePaths.isRoot(s.path) && s.state == Scope.State.STOPPED) s.state = Scope.State.LIVE;
        }
        recount();
    }

    private void saveSoon() {
        if (file != null) file.saveSoon(this::json);
    }

    /** Write what is pending now (server stop). */
    public void close() {
        if (file != null) file.close(this::json);
    }
}
