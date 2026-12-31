package ua.zentix.almighty.bridge;

import com.google.common.hash.Hashing;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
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

        /** The call ended; done once its own hold on its change is released, and it answers only then: what comes next may undo it. */
        CompletableFuture<?> end(Object token);

        long id(Object token);

        /** Why the call's change is not fully undoable ({@code failed}, {@code truncated}), or null. */
        default String partial(Object token) {
            return null;
        }
    }

    private volatile Around around;

    public void around(Around a) {
        this.around = a;
    }

    /**
     * Principle 4: every refusal says who can allow it and why, in plain words. A refusal raised without them (a
     * zone, a content limit, a claim, a node) gets them here, at the one choke point, before the caller or any listener
     * sees it; {@code explain} fills what is missing and never replaces what a refusal says itself.
     */
    private volatile java.util.function.BiConsumer<Caller, RpcException> explain = (c, e) -> { };

    public void explain(java.util.function.BiConsumer<Caller, RpcException> explain) {
        this.explain = explain;
    }

    /**
     * A 429 from an owner default (an hourly quota, the prepared areas per agent, an owner limit over its window,
     * the rules on the server or the world notes; the questions waiting for players and admins, the jobs per worker
     * and agent, the calls per minute): explained as a policy refusal is, since the owner can raise it.
     */
    public static boolean ownerDefault(RpcException r) {
        return r.status() == 429 && OWNER_DEFAULTS.contains(r.code());
    }

    private static final java.util.Set<String> OWNER_DEFAULTS = java.util.Set.of("quota", "areas", "limit", "ask_limit", "jobs", "rate");

    private Throwable explained(Caller caller, JsonObject params, Throwable error) {
        Throwable cause = error instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : error;
        // A mind's refusal says whom the call acted as, as its results do: whichever layer refused it.
        if (cause instanceof RpcException r && r.status() == 403 && caller.mind() != null
                && (r.details() == null || !r.details().has("as"))) {
            try {
                String who = as.of(caller, params);
                if (who != null) r.detail("as", who);
            } catch (RuntimeException ignored) {
                // Saying whom never changes the outcome.
            }
        }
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

    /**
     * The caller with whose request it serves and who asked, worked out once per call: from the call's ticket
     * ({@code for}), or for a mind from its current work; unchanged when nobody asked or {@code for} is not valid (the
     * gate then refuses it). 403 for a {@code for} that names somebody else in a call whose request is already fixed.
     */
    @FunctionalInterface
    public interface Requester {
        Caller of(Caller caller, JsonObject params) throws RpcException;
    }

    private volatile Requester requester = (c, p) -> c;

    public void requester(Requester r) {
        this.requester = r;
    }

    /**
     * The delivery a call serves ({@code d<seq>}, the person's line on {@code mind/<m>} that {@code for} resolves
     * to), or null. The hook the mind registry sets once {@code for} names a person; until then nothing is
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
     * What a call's {@code for} means and which text a script's {@code path} names, settled before anything else reads
     * them. Returns the parameters to run with.
     */
    @FunctionalInterface
    public interface Binder {
        JsonObject bind(Caller caller, String method, JsonObject params) throws RpcException;
    }

    private volatile Binder binder = (c, m, p) -> p;

    public void binder(Binder b) {
        this.binder = b;
    }

    /**
     * Where a call carrying {@code scope} acts: the parameter resolved in the caller's own tree (made on first use,
     * refused when stopped and the call has effects, 400 in another principal's tree). Game 07.12: a mind's subagents
     * share its token, so where each acts travels with the call, as {@code for} does.
     */
    @FunctionalInterface
    public interface Scoper {
        String scope(Caller caller, String method, JsonObject params, String given) throws RpcException;
    }

    private volatile Scoper scoper = (c, m, p, s) -> null;

    public void scoper(Scoper s) {
        this.scoper = s;
    }

    /** Whom a mind's call acts as, in words ({@code Ann (member)}), said in its result as {@code as}; null: not said. */
    @FunctionalInterface
    public interface As {
        String of(Caller caller, JsonObject params);
    }

    private volatile As as = (c, p) -> null;

    public void as(As a) {
        this.as = a;
    }

    /** The parameters a method takes; null: not known, so none is refused as unknown. */
    private volatile java.util.function.Function<String, List<String>> takes = m -> null;

    public void takes(java.util.function.Function<String, List<String>> t) {
        this.takes = t;
    }

    /** A check on every call before it runs; throws to refuse. */
    @FunctionalInterface
    public interface Check {
        void check(Caller caller, String method, JsonObject params) throws RpcException;

        /** Whether it counts the call rather than decides it: not asked again when the call starts over ({@link Waits}). */
        default boolean once() {
            return false;
        }

        static Check once(Check count) {
            return new Check() {
                @Override
                public void check(Caller caller, String method, JsonObject params) throws RpcException {
                    count.check(caller, method, params);
                }

                @Override
                public boolean once() {
                    return true;
                }
            };
        }
    }

    static final long KEY_TTL_MS = 10 * 60_000;
    public static final int MAX_PARAMS_TEXT = 4096;

    /**
     * Parameters whose value never reaches a listener (the audit, its files, receipts): a file's text may be a person's
     * private memory or a secret role, and a purge must leave no copy behind. Listeners see its length instead.
     */
    static final Map<String, java.util.Set<String>> UNHEARD = Map.of("file", java.util.Set.of("text", "set", "old"),
            "client", java.util.Set.of("data"));

    /** {@code params} as listeners see them: {@link #UNHEARD} values replaced by their length. */
    static JsonObject heard(String method, JsonObject params) {
        if (params == null) return null;
        // A script read from a file: its path and version say which text ran, and the file's history keeps it.
        java.util.Set<String> hidden = ua.zentix.almighty.Api.SCRIPTS.contains(method) && params.has("path") ? java.util.Set.of("code") : UNHEARD.get(method);
        if (hidden == null || hidden.stream().noneMatch(params::has)) return params;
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
            Bridge.GSON.toJson(e, bounded);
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

    /** What stands for a call that is kept only to be recognised: a 16 MB one costs no more than a short one. */
    public static String digest(String text) {
        return Hashing.sha256().hashString(text, StandardCharsets.UTF_8).toString();
    }
    static final int MAX_KEY_LENGTH = 128;

    private final Map<String, Method> methods;
    private final List<Check> checks;
    private final java.util.function.BiPredicate<String, JsonObject> readOnly;
    private final java.util.concurrent.CopyOnWriteArrayList<Listener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final LongSupplier clockMillis;
    private final Map<String, Remembered> keys = new LinkedHashMap<>();

    private record Remembered(String call, CompletableFuture<JsonElement> result, long expires) {}

    /** Whether a method of this name exists (a script's {@code gm.call} tells a name that is neither tool nor method). */
    public boolean has(String name) {
        return methods.containsKey(name);
    }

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
        JsonObject bound;
        try {
            agentCaller = scoped(agentCaller, name, given);
            bound = binder.bind(agentCaller, name, given);
            if (agentCaller.agent() != null && (bound.has("for") || agentCaller.mind() != null || agentCaller.acts() != null)) {
                agentCaller = requester.of(agentCaller, bound);
            }
        } catch (RpcException e) {
            // A refused for is a refusal like any other: audited.
            tell(agentCaller, name, heard(name, given), listeners.isEmpty() ? "" : clipped(heard(name, given), MAX_PARAMS_TEXT), null, e, start, 0);
            throw e;
        }
        JsonObject p = bound;
        Caller caller = agentCaller;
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
            explained(caller, p, e);
            if (token != null) a.end(token);
            tell(caller, name, shown, text, null, e, start, change);
            throw e;
        }
        out = out.whenComplete((v, e) -> {
            if (e != null) explained(caller, p, e);
        });
        if (caller.mind() != null) {
            // Said in the result: the mind sees whose rights the call ran with, as the server worked it out. A
            // copy: a job's description is shared by every waiter.
            String who = as.of(caller, p);
            if (who != null) out = out.thenApply(v -> {
                if (!(v instanceof JsonObject o) || o.has("as")) return v;
                JsonObject marked = o.deepCopy();
                marked.addProperty("as", who);
                return marked;
            });
        }
        CompletableFuture<JsonElement> made = out;
        CompletableFuture<CompletableFuture<?>> ended = made.handle((v, e) -> {
            CompletableFuture<?> closed = token == null ? null : a.end(token);
            tell(caller, name, shown, text, v, e, start, change);
            return closed;
        });
        // Answered once the listeners heard it, with effects or without: what the caller does next (a click ends its ticket)
        // never runs before them.
        if (token == null) return ended.thenCompose(x -> made);
        // A change that is not fully undoable is said in the result: never a silent loss of undo. A copy: a
        // job's description is shared by every waiter.
        return ended.thenCompose(closed -> closed).thenCompose(x -> made).thenApply(v -> {
            String why = a.partial(token);
            if (why == null || !(v instanceof JsonObject o) || o.has("undo_partial")) return v;
            JsonObject marked = o.deepCopy();
            marked.addProperty("undo", "partial");
            marked.addProperty("undo_partial", ua.zentix.almighty.audit.Journal.partialWords(why));
            return marked;
        });
    }

    /**
     * The caller acting in the call's {@code scope}, when it carries one. The parameter stays in the call, so a call run
     * again after a confirmation acts in the same scope.
     */
    private Caller scoped(Caller caller, String name, JsonObject params) throws RpcException {
        JsonElement s = params.get("scope");
        if (s == null || s.isJsonNull()) return caller;
        if (!(s instanceof com.google.gson.JsonPrimitive p) || !p.isString()) {
            throw RpcException.badRequest("scope: the path of the scope this call acts in (set by a mind's host for its subagents)");
        }
        String path = scoper.scope(caller, name, params, p.getAsString());
        return path == null ? caller : caller.withScope(path);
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

    private void check(Caller caller, String name, JsonObject params, boolean again) throws RpcException {
        for (Check c : checks) if (!again || !c.once()) c.check(caller, name, params);
    }

    /** What a call may wait for one after another ({@link Waits}): the player names it needs, then the places it teleports to. */
    private static final int WAITS = 2;

    /** The checked method; one that first has to wait for something ({@link Waits}) starts over once it is there, its checks included. */
    private CompletableFuture<JsonElement> call(Method method, Caller caller, String name, JsonObject params, int waits) throws RpcException {
        return method.call(new Args(params, caller, name, takes.apply(name))).exceptionallyCompose(e -> !(cause(e) instanceof Waits w) ? CompletableFuture.failedFuture(e)
                : waits == 0 ? CompletableFuture.failedFuture(RpcException.unavailable(w.getMessage()))
                : w.until().thenComposeAsync(v -> {
                    try {
                        check(caller, name, params, true);
                        return call(method, caller, name, params, waits - 1);
                    } catch (RpcException | RuntimeException refused) {
                        return CompletableFuture.failedFuture(refused);
                    }
                }, w.on()));
    }

    /** What failed, without the future that carried it. */
    public static Throwable cause(Throwable e) {
        return e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
    }

    private CompletableFuture<JsonElement> run(Caller caller, String name, JsonObject params, String key) throws RpcException {
        Method method = methods.get(name);
        if (method == null) {
            throw RpcException.notFound("No method " + name + "; methods: " + String.join(", ", new TreeSet<>(methods.keySet())));
        }
        JsonObject p = params == null ? new JsonObject() : params;
        List<String> known = takes.apply(name);
        // Before the gate: nobody is asked to allow a call that would then be refused for its form.
        if (known != null) Args.check(name, p, known);
        check(caller, name, p, false);
        if (key != null && (key.isEmpty() || key.length() > MAX_KEY_LENGTH)) {
            throw RpcException.badRequest("key: 1 to " + MAX_KEY_LENGTH + " characters");
        }
        if (key == null || readOnly.test(name, p)) return call(method, caller, name, p, WAITS);
        String slot = caller.principal() + "\u0000" + key;
        // A digest, not the call itself: 1024 remembered 16 MB builds would fill the heap.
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
            String prefix = caller.principal() + "\u0000";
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
            call(method, caller, name, p, WAITS).whenComplete((v, e) -> {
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
