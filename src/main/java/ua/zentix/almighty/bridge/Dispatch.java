package ua.zentix.almighty.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongSupplier;

/**
 * The one choke point between transports and methods: {@code /rpc}, the MCP endpoint and in-process callers all
 * call {@link #invoke}. Checks that apply to every call (the deny list, later the gate and audit) run here in order,
 * so no transport can bypass them.
 *
 * <p>Idempotency: a call may carry a key; a repeat of the same key by the same agent within
 * {@value #KEY_TTL_MS} ms gets the first call's result (waiting for it if it is still running) instead of running
 * again — a retry after a 504 does not run a command twice. The same key with a different call is refused (409).
 * Keys matter only for calls with effects: read-only methods simply run again (their results, images included, are
 * never kept), and a call that failed forgets its key, so a retry runs it afresh.
 */
public final class Dispatch {
    /** Told about every call once it ends (audit): result or error, and how long it took. */
    @FunctionalInterface
    public interface Listener {
        /**
         * {@code paramsText}: the parameters as JSON, clipped to {@value #MAX_PARAMS_TEXT} characters (made on the
         * calling thread); {@code change}: the change journal's id for this call's writes (0: none).
         */
        void ended(Caller caller, String method, JsonObject params, String paramsText, JsonElement result, Throwable error,
                   long nanos, long change);
    }

    /** Wraps every call with effects (the change journal): open before it runs, run inside, close when it ends. */
    public interface Around {
        Object begin(Caller caller, String method, JsonObject params);

        <T, E extends Exception> T within(Object token, ThrowingSupplier<T, E> work) throws E;

        void end(Object token);

        long id(Object token);

        /** Why the call's change is not fully undoable ({@code failed}, {@code truncated}), or null (E0.11). */
        default String partial(Object token) {
            return null;
        }
    }

    private volatile Around around;

    public void around(Around a) {
        this.around = a;
    }

    /**
     * Principle 4 (G18): every refusal says who can allow it and why, in plain words. A refusal raised without them (a
     * zone, a content limit, a claim, a node) gets them here, at the one choke point, before the caller or any listener
     * sees it; {@code explain} fills what is missing and never replaces what a refusal says itself.
     */
    private volatile java.util.function.BiConsumer<Caller, RpcException> explain = (c, e) -> { };

    public void explain(java.util.function.BiConsumer<Caller, RpcException> explain) {
        this.explain = explain;
    }

    /**
     * G34: a 429 from an owner default (an hourly quota, the prepared areas per agent, an owner limit over its window,
     * the rules on the server or the world notes; G56: the questions waiting for players and admins, the jobs per worker
     * and agent, the calls per minute): explained as a policy refusal is, since the owner can raise it.
     */
    public static boolean ownerDefault(RpcException r) {
        return r.status() == 429 && OWNER_DEFAULTS.contains(r.code());
    }

    private static final java.util.Set<String> OWNER_DEFAULTS = java.util.Set.of("quota", "areas", "limit", "ask_limit", "jobs", "rate");

    private Throwable explained(Caller caller, Throwable error) {
        Throwable cause = error instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : error;
        if (cause instanceof RpcException r && (r.status() == 403 && "policy".equals(r.code()) || ownerDefault(r))) {
            try {
                explain.accept(caller, r);
            } catch (RuntimeException ignored) {
                // Explaining never changes the outcome.
            }
        }
        return error;
    }

    /** The caller whose call is running on this thread: set while a method parses here, carried to the server thread
     * by {@code GmServer.onMain}, so jobs, bots and the change journal know which agent acts. */
    private static final ThreadLocal<Caller> CURRENT = new ThreadLocal<>();

    public static Caller current() {
        Caller c = CURRENT.get();
        return c == null ? Caller.INTERNAL : c;
    }

    /** Run {@code work} as {@code caller}, restoring the previous caller after. */
    public static <T, E extends Exception> T as(Caller caller, ThrowingSupplier<T, E> work) throws E {
        Caller previous = CURRENT.get();
        CURRENT.set(caller);
        try {
            return work.get();
        } finally {
            if (previous == null) CURRENT.remove();
            else CURRENT.set(previous);
        }
    }

    @FunctionalInterface
    public interface ThrowingSupplier<T, E extends Exception> {
        T get() throws E;
    }

    /** Who asked, from the call's ticket ({@code for}); null if none or not valid (the gate then refuses it). */
    @FunctionalInterface
    public interface Requester {
        java.util.UUID of(Caller caller, JsonObject params);
    }

    private volatile Requester requester = (c, p) -> null;

    public void requester(Requester r) {
        this.requester = r;
    }

    /**
     * C4: the delivery a call serves ({@code d<seq>}, the person's line on {@code mind/<m>} that {@code for} resolves
     * to), or null. The hook the mind registry (WP3) sets once {@code for} names a person; until then nothing is
     * delivered to a mind and every call answers null. Read with {@link #deliveryOf}; the audit row and journal change
     * carry it there.
     */
    @FunctionalInterface
    public interface Delivery {
        String of(Caller caller, JsonObject params);
    }

    private volatile Delivery delivery = (c, p) -> null;

    public void delivery(Delivery d) {
        this.delivery = d;
    }

    /** The delivery this call serves ({@link Delivery}), or null. */
    public String deliveryOf(Caller caller, JsonObject params) {
        return delivery.of(caller, params);
    }

    /**
     * What a lease ({@code requests.take}) binds a call to (scaling X2): the request's player and their newest live
     * ticket (null when it expired). Throws 409 when the lease has ended, 403 when it is another agent's.
     */
    @FunctionalInterface
    public interface Leases {
        Binding bind(Caller caller, String lease) throws RpcException;
    }

    /** {@code system}: a wake of the agent's own (or the owner's) rule, which acts unasked (E5.3). */
    public record Binding(java.util.UUID player, String name, String ticket, boolean system) {
        public Binding(java.util.UUID player, String name, String ticket) {
            this(player, name, ticket, false);
        }
    }

    private volatile Leases leases;

    /**
     * G129: a call with effects ran under this lease and succeeded ({@code (lease, method)}): its request's work may
     * stand half done if the holder fails, so the server keeps that with the request (a restarted runner learns it from
     * {@code requests.take}).
     */
    private volatile java.util.function.BiConsumer<String, String> leaseActed = (lease, method) -> { };

    public void leaseActed(java.util.function.BiConsumer<String, String> c) {
        this.leaseActed = c;
    }

    public void leases(Leases l) {
        this.leases = l;
    }

    /**
     * The lease holding the open request one of whose messages carries a ticket (G39), or null: queued, closed, or
     * not a request's ticket (a chat button's), or a call the server runs again after a player's confirmation.
     */
    @FunctionalInterface
    public interface Held {
        String lease(String ticket);
    }

    private volatile Held held = t -> null;

    public void held(Held h) {
        this.held = h;
    }

    /** Methods that act on the lease itself: the lease is their subject, not a binding. */
    static final Set<String> LEASE_SUBJECT = Set.of("requests.take", "requests.heartbeat", "requests.handoff", "requests.done");

    /**
     * A call carrying {@code lease} acts only as that request's player (scaling X2): {@code for} is derived from the
     * lease (the request's newest ticket); a {@code for} naming another player's message is 400
     * {@code wrong_requester}; an ended lease is refused, so a worker whose lease ran out cannot answer twice, and an old
     * lease beside a ticket of the request another lease holds now is 409 {@code lease} too (G39). A call with no lease
     * answers by ticket as before: a harness that works by ticket (the chat channel takes and answers in one session)
     * is its own single worker, and the runner's turns always carry their lease and never see the ticket.
     */
    private JsonObject bindLease(Caller caller, String method, JsonObject p) throws RpcException {
        if (caller.agent() == null || LEASE_SUBJECT.contains(method)) return p;
        if (!p.has("lease") || p.get("lease").isJsonNull()) return p;
        if (!p.get("lease").isJsonPrimitive() || !p.get("lease").getAsJsonPrimitive().isString()) {
            throw RpcException.badRequest("lease: the lease string requests.take gave");
        }
        Leases l = leases;
        if (l == null) throw RpcException.unavailable("Requests are not running");
        Binding b = l.bind(caller, p.get("lease").getAsString());
        JsonObject bound = p.deepCopy();
        // Bound: for carries the request from here on. A call kept for a player's confirmation runs again after the
        // worker closed the request, when the lease no longer exists (ADR-6).
        bound.remove("lease");
        if (p.has("for") && !p.get("for").isJsonNull()) {
            java.util.UUID named = p.get("for").isJsonPrimitive() ? requester.of(caller, p) : null;
            if (!b.player().equals(named)) {
                throw new RpcException(400, "wrong_requester", "for is not a message of " + b.name()
                        + ", whose request this lease holds: a lease acts only for its own player");
            }
            heldElsewhere(p, p.get("lease").getAsString());
            return bound;
        }
        if (b.ticket() == null && b.system()) return bound;   // a wake of the agent's own rule: the agent acts unasked
        if (b.ticket() == null) {
            throw new RpcException(403, "ticket", "The request has no live ticket: ask " + b.name() + " to repeat");
        }
        bound.addProperty("for", b.ticket());
        return bound;
    }

    /** G39: {@code for} names a message of a request a lease other than {@code own} holds now → 409 {@code lease}. */
    private void heldElsewhere(JsonObject p, String own) throws RpcException {
        if (!p.has("for") || !p.get("for").isJsonPrimitive() || !p.get("for").getAsJsonPrimitive().isString()) return;
        String holder = held.lease(p.get("for").getAsString());
        if (holder != null && !holder.equals(own)) {
            throw new RpcException(409, "lease", "Another worker holds this player's request now (this turn's lease ended"
                    + " or it never held it): it answers them; stop here");
        }
    }

    /** A check on every call before it runs; throws to refuse. */
    @FunctionalInterface
    public interface Check {
        void check(Caller caller, String method, JsonObject params) throws RpcException;
    }

    static final long KEY_TTL_MS = 10 * 60_000;
    public static final int MAX_PARAMS_TEXT = 4096;

    /**
     * Parameters whose value never reaches a listener (the audit, its files, receipts): a file's text may be a person's
     * private memory or a secret role, and a purge must leave no copy behind (WP5). Listeners see its length instead.
     */
    static final Map<String, java.util.Set<String>> UNHEARD = Map.of("file", java.util.Set.of("text"));

    /** {@code params} as listeners see them: {@link #UNHEARD} values replaced by their length. */
    static JsonObject heard(String method, JsonObject params) {
        java.util.Set<String> hidden = UNHEARD.get(method);
        if (hidden == null || params == null || hidden.stream().noneMatch(params::has)) return params;
        JsonObject out = params.deepCopy();
        for (String k : hidden) {
            if (out.get(k) instanceof com.google.gson.JsonPrimitive v && v.isString()) {
                out.addProperty(k, "(" + v.getAsString().length() + " characters, not kept)");
            } else if (out.has(k)) {
                out.addProperty(k, "(not kept)");
            }
        }
        return out;
    }
    private static final com.google.gson.Gson GSON = new com.google.gson.GsonBuilder().disableHtmlEscaping().create();

    /** JSON text of {@code e}, stopping after {@code max} characters: a 16 MB build costs no more than 4 KB here. */
    public static String clipped(JsonElement e, int max) {
        StringBuilder out = new StringBuilder();
        Appendable bounded = new Appendable() {
            private Appendable add(CharSequence s) {
                if (out.length() + s.length() > max) {
                    out.append(s, 0, Math.max(0, max - out.length()));
                    throw new Full();
                }
                out.append(s);
                return this;
            }

            @Override
            public Appendable append(CharSequence s) {
                return add(s == null ? "null" : s);
            }

            @Override
            public Appendable append(CharSequence s, int start, int end) {
                return add((s == null ? "null" : s).subSequence(start, end));
            }

            @Override
            public Appendable append(char c) {
                return add(String.valueOf(c));
            }
        };
        try {
            GSON.toJson(e, bounded);
            return out.toString();
        } catch (Full | com.google.gson.JsonIOException full) {
            return out + "…";
        }
    }

    private static final class Full extends RuntimeException {
        Full() {
            super(null, null, false, false);
        }
    }
    static final int MAX_KEYS = 1024;
    static final int MAX_KEYS_PER_AGENT = 256;

    private static String digest(String text) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(h);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
    static final int MAX_KEY_LENGTH = 128;

    private final Map<String, Method> methods;
    private final List<Check> checks;
    private final java.util.function.BiPredicate<String, JsonObject> readOnly;
    private final java.util.concurrent.CopyOnWriteArrayList<Listener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final LongSupplier clockMillis;
    private final Map<String, Remembered> keys = new LinkedHashMap<>();

    private record Remembered(String call, CompletableFuture<JsonElement> result, long expires) {}

    public Dispatch(Map<String, Method> methods) {
        this(methods, List.of(), (m, p) -> false);
    }

    /** {@code readOnly}: whether a call (method and parameters) has no effects; idempotency keys are ignored for it. */
    public Dispatch(Map<String, Method> methods, List<Check> checks, java.util.function.BiPredicate<String, JsonObject> readOnly) {
        this(methods, checks, readOnly, System::currentTimeMillis);
    }

    Dispatch(Map<String, Method> methods, List<Check> checks, java.util.function.BiPredicate<String, JsonObject> readOnly,
             LongSupplier clockMillis) {
        this.methods = Map.copyOf(methods);
        this.checks = List.copyOf(checks);
        this.readOnly = readOnly;
        this.clockMillis = clockMillis;
    }

    /** Call a method as {@code caller}; parse errors and refusals throw at once, server-thread errors complete the future. */
    public CompletableFuture<JsonElement> invoke(Caller caller, String name, JsonObject params) throws RpcException {
        return invoke(caller, name, params, null);
    }

    public void listen(Listener l) {
        listeners.add(l);
    }

    public boolean readOnly(String method, JsonObject params) {
        return readOnly.test(method, params);
    }

    /** As {@link #invoke(Caller, String, JsonObject)}, with an idempotency key (null: none). */
    public CompletableFuture<JsonElement> invoke(Caller agentCaller, String name, JsonObject params, String key) throws RpcException {
        long start = System.nanoTime();
        JsonObject given = params == null ? new JsonObject() : params;
        JsonObject p;
        try {
            p = bindLease(agentCaller, name, given);
        } catch (RpcException e) {
            // A refused lease is a refusal like any other: audited.
            tell(agentCaller, name, heard(name, given), listeners.isEmpty() ? "" : clipped(heard(name, given), MAX_PARAMS_TEXT), null, e, start, 0);
            throw e;
        }
        Caller caller = agentCaller.agent() != null && agentCaller.requester() == null && p.has("for")
                ? agentCaller.withRequester(requester.of(agentCaller, p)) : agentCaller;
        // Made here (a bridge thread): the call may end on the server thread, which should not serialize a big plan.
        JsonObject shown = heard(name, p);
        String text = listeners.isEmpty() ? "" : clipped(shown, MAX_PARAMS_TEXT);
        Around a = around;
        Object token = a != null && !readOnly.test(name, p) ? a.begin(caller, name, p) : null;
        long change = token == null ? 0 : a.id(token);
        CompletableFuture<JsonElement> out;
        try {
            out = as(caller, () -> token == null ? run(caller, name, p, key) : a.within(token, () -> run(caller, name, p, key)));
        } catch (RpcException | RuntimeException e) {
            explained(caller, e);
            if (token != null) a.end(token);
            tell(caller, name, shown, text, null, e, start, change);
            throw e;
        }
        out = out.whenComplete((v, e) -> {
            if (e != null) explained(caller, e);
        });
        String acting = given.get("lease") instanceof com.google.gson.JsonPrimitive l && !LEASE_SUBJECT.contains(name) && !readOnly.test(name, p)
                ? l.getAsString() : null;
        out.whenComplete((v, e) -> {
            if (token != null) a.end(token);
            if (e == null && acting != null) leaseActed.accept(acting, name);
            tell(caller, name, shown, text, v, e, start, change);
        });
        if (token == null) return out;
        // A change that is not fully undoable is said in the result (E0.11): never a silent loss of undo. A copy: a
        // job's description is shared by every waiter.
        return out.thenApply(v -> {
            String why = a.partial(token);
            if (why == null || !(v instanceof JsonObject o) || o.has("undo_partial")) return v;
            JsonObject marked = o.deepCopy();
            marked.addProperty("undo", "partial");
            marked.addProperty("undo_partial", ua.zentix.almighty.audit.Journal.partialWords(why));
            return marked;
        });
    }

    private void tell(Caller caller, String name, JsonObject p, String text, JsonElement result, Throwable error, long start, long change) {
        Throwable cause = error instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : error;
        for (Listener l : listeners) {
            try {
                l.ended(caller, name, p, text, result, cause, System.nanoTime() - start, change);
            } catch (RuntimeException ignored) {
                // A listener never breaks a call.
            }
        }
    }

    private CompletableFuture<JsonElement> run(Caller caller, String name, JsonObject params, String key) throws RpcException {
        Method method = methods.get(name);
        if (method == null) {
            throw RpcException.notFound("No method " + name + "; methods: " + String.join(", ", new TreeSet<>(methods.keySet())));
        }
        JsonObject p = params == null ? new JsonObject() : params;
        for (Check c : checks) c.check(caller, name, p);
        if (key != null && (key.isEmpty() || key.length() > MAX_KEY_LENGTH)) {
            throw RpcException.badRequest("key: 1 to " + MAX_KEY_LENGTH + " characters");
        }
        if (key == null || readOnly.test(name, p)) return method.call(new Args(p, caller));
        String slot = caller.name() + "\u0000" + key;
        // A digest, not the call itself (stability audit M1): 1024 remembered 16 MB builds would fill the heap.
        // The agent's summary is words about the call, not the call: a retry may word it differently.
        JsonObject same = p;
        if (p.has("summary")) {
            same = p.deepCopy();
            same.remove("summary");
        }
        String call = digest(name + "\u0000" + same);
        CompletableFuture<JsonElement> mine = new CompletableFuture<>();
        synchronized (keys) {
            long now = clockMillis.getAsLong();
            keys.values().removeIf(r -> r.expires < now);
            Remembered seen = keys.get(slot);
            if (seen != null) {
                if (!seen.call.equals(call)) throw RpcException.conflict("key " + key + " was already used for a different call");
                return seen.result.thenApply(JsonElement::deepCopy);
            }
            while (keys.size() >= MAX_KEYS) keys.remove(keys.keySet().iterator().next());
            // Each agent keeps at most its share: one agent's keys never push out another's retry protection.
            String prefix = caller.name() + "\u0000";
            int own = 0;
            for (String k : keys.keySet()) if (k.startsWith(prefix)) own++;
            if (own >= MAX_KEYS_PER_AGENT) {
                for (var it = keys.keySet().iterator(); it.hasNext(); ) {
                    if (it.next().startsWith(prefix)) {
                        it.remove();
                        break;
                    }
                }
            }
            keys.put(slot, new Remembered(call, mine, now + KEY_TTL_MS));
        }
        try {
            method.call(new Args(p, caller)).whenComplete((v, e) -> {
                if (e != null) {
                    synchronized (keys) {
                        keys.remove(slot);
                    }
                    mine.completeExceptionally(e);
                } else {
                    mine.complete(v);
                }
            });
        } catch (RpcException | RuntimeException e) {
            // Refused before it ran: forget the key, so a corrected retry with it may run.
            synchronized (keys) {
                keys.remove(slot);
            }
            throw e;
        }
        // The first caller gets the result itself; only repeats get copies (above).
        return mine;
    }

    public Set<String> names() {
        return methods.keySet();
    }
}
