package ua.zentix.almighty.rules;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.GameEvents;
import ua.zentix.almighty.platform.GameEvents.Priority;
import ua.zentix.almighty.script.Scripts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * GM rules: the one reactive mechanism. A rule reacts to a stream event, a loader event, a time
 * or every n ticks ({@link Trigger}), tests {@code when} on the event's fields and runs {@code then} in order
 * ({@link Declarative}) as its creator, re-checked at every fire ({@link Guard}). Loader events fire in their own
 * tick; stream events fire on the server thread in the tick after their append ({@link #tick}); times and tick
 * counts are checked every tick.
 *
 * <p>Rules are also the one router of people's lines ({@link #take}): for a line on {@code player/<p>} the claiming
 * rules that match ({@code claim}, ordered by {@code priority}, ties to the newest) are tried in turn, and the first
 * whose {@code when} holds and whose actions succeed takes it; non-claiming rules get a copy (as any stream event).
 * The owner's default route is a claiming rule shipped as a file ({@link RuleFiles}: {@code default-route.json},
 * priority -1000). Nobody taking a line is the caller's to tell the person (never silent, never double).
 *
 * <p>A rule disables itself and appends {@code rule.off} to {@code system} on: its own work above {@code budget_ms} per
 * tick on average over the last 20 ticks or one script run computing longer than {@link #runLimitMs}, the third time, or
 * waiting past the budget again and again ({@link TimeBudget}); {@value #ERRORS_OFF} errors in a row; more
 * than {@value #EMITS_PER_SECOND} script emits in 20 ticks; a loader event off the server thread; its creator's rights
 * gone. The owner's declarative rule files (the default route) and rules that only cancel are the exception to the average time: past it they
 * stay on and append {@code rule.slow} at most once a minute. Everything runs on the server thread except parsing and
 * compilation ({@link #parse}, bridge thread).
 */
public final class Rules {
    private static final Logger LOG = LogUtils.getLogger();
    public static final int ERRORS_OFF = 10;
    public static final int EMITS_PER_SECOND = 200;
    /** Timing and emit counting window, in ticks. */
    static final int WINDOW = 20;
    /** Maximum script text size (one-shot and rule). */
    public static final int MAX_SCRIPT = 64 * 1024;
    /** Stream events waiting for the next tick beyond this many are dropped (logged): a flood never grows memory. */
    static final int MAX_PENDING = 20_000;
    /** Priorities a rule may give itself; the owner's default route is -1000. */
    static final int MAX_PRIORITY = 100_000;

    final MinecraftServer server;
    final GameEvents bus;
    final ua.zentix.almighty.stream.Streams streams;
    final Map<String, Object> state;
    /** Where the rules of this world and those kept for the server ({@link Keep}) are saved; null: nowhere. */
    private final Path store, serverStore;
    private final Map<Long, Rule> rules = new LinkedHashMap<>();
    /** The live rules, highest priority first (ties: newest first); rebuilt when the set changes. */
    private List<Rule> ordered = List.of();
    /** Saved rules that could not load at startup (scripts disabled, missing event): remain in the file until removed. */
    private final List<JsonObject> unloaded = new ArrayList<>();
    private long next = 1;
    private boolean loading;
    private RuleUndo undoLog;
    private final RuleState worldState, serverState;
    private final RuleFiles files = new RuleFiles();
    /** Stream events appended since the last tick, for the rules on streams; any thread adds, the server thread drains. */
    private final java.util.concurrent.ConcurrentLinkedQueue<JsonObject> pending = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final java.util.concurrent.atomic.AtomicInteger pendingSize = new java.util.concurrent.atomic.AtomicInteger();
    private volatile boolean onStreams;
    private volatile boolean droppedLogged;

    /** While true (the owner paused every agent), rules with a script or an agent creator do not run: the red button stops autopilots too. */
    java.util.function.BooleanSupplier paused = () -> false;
    Guard guard = Guard.OPEN;
    /** Work held for lost rights, shared with the jobs; the server sets its own (notices). */
    ua.zentix.almighty.scope.Held held = new ua.zentix.almighty.scope.Held();

    public void held(ua.zentix.almighty.scope.Held held) {
        this.held = held;
    }
    java.util.function.LongSupplier clockMillis = System::currentTimeMillis;
    /** Whether an agent is paused (one agent, or all): its rules do not run meanwhile. */
    java.util.function.Predicate<String> agentPaused = agent -> false;
    /** Whether a scope is paused ({@code scope pause}): its rules skip their fires meanwhile. */
    java.util.function.Predicate<String> scopePaused = s -> false;
    /** Told the server tick time each fire used, by its rule's scope. */
    java.util.function.ObjLongConsumer<String> spent = (s, n) -> { };

    /** Who rules act for, asked at every fire (GmServer: the gate, zones and claims). */
    public void guard(Guard guard, java.util.function.LongSupplier clockMillis) {
        this.guard = guard;
        this.clockMillis = clockMillis;
    }

    /** Where rule actions are recorded for undo: the server's own rules only, never a test's copy. */
    public void undoLog(RuleUndo undoLog) {
        this.undoLog = undoLog;
    }

    public void paused(java.util.function.BooleanSupplier paused) {
        this.paused = paused;
    }

    public void agentPaused(java.util.function.Predicate<String> agentPaused) {
        this.agentPaused = agentPaused;
    }

    public void scopes(java.util.function.Predicate<String> paused, java.util.function.ObjLongConsumer<String> spent) {
        this.scopePaused = paused;
        this.spent = spent;
    }

    public Rules(MinecraftServer server, GameEvents bus, ua.zentix.almighty.stream.Streams streams, Map<String, Object> state, Path store) {
        this(server, bus, streams, state, store, null);
    }

    /** {@code store}: this world's {@code rules.json}; {@code serverStore}: the server's, read in every world. */
    public Rules(MinecraftServer server, GameEvents bus, ua.zentix.almighty.stream.Streams streams, Map<String, Object> state, Path store, Path serverStore) {
        this.server = server;
        this.bus = bus;
        this.streams = streams;
        this.state = state;
        this.store = store;
        this.serverStore = serverStore;
        this.worldState = new RuleState(store == null ? null : store.resolveSibling("rules.state.json"));
        this.serverState = new RuleState(serverStore == null ? null : serverStore.resolveSibling("rules.state.json"));
        streams.listen(listener);
    }

    /** Kept to stop listening at {@link #stop} (a test's copy goes; the streams stay). */
    private final java.util.function.Consumer<JsonObject> listener = this::appended;

    /** A stream event was appended (any thread): kept for the next tick when a rule listens to streams. */
    private void appended(JsonObject e) {
        if (!onStreams) return;
        if (pendingSize.incrementAndGet() > MAX_PENDING) {
            pendingSize.decrementAndGet();
            if (!droppedLogged) {
                droppedLogged = true;
                LOG.warn("Almighty rules: more than {} stream events in one tick; the rest are not seen by rules", MAX_PENDING);
            }
            return;
        }
        pending.add(e);
    }

    /**
     * A scope's stop: every rule whose scope {@code in} accepts ends now (its listener gone, the bots it drove stopped,
     * a {@code rule.off} event with the reason), as at its limit: nothing it did is undone here (that is
     * {@code scope undo}). Returns the names (or {@code #id}) removed. Server thread.
     */
    public List<String> removeIn(java.util.function.Predicate<String> in, String reason) {
        List<String> names = new ArrayList<>();
        for (Rule r : List.copyOf(rules.values())) {
            if (!in.test(r.spec.creator().scope())) continue;
            r.stopDriven(reason);
            r.end(reason);
            names.add(r.label());
        }
        // The server's that only waits here (this world has its own of the name) would go on with the next map.
        boolean gone = unloaded.removeIf(u -> {
            JsonObject spec = u.getAsJsonObject("spec");
            if (!servers(spec) || !in.test(scope(spec))) return false;
            names.add(savedName(u));
            return true;
        });
        if (gone) save();
        return names;
    }

    /**
     * {@code /gm adopt}: the held rules in {@code path} and below act as {@code person} from now on, each
     * only if they hold what it needs. Server thread. {@code adopted}: labels; {@code refused}: label and why.
     */
    public JsonObject adopt(String path, String agentOf, UUID person, String name) {
        JsonArray adopted = new JsonArray(), refused = new JsonArray(), scopes = new JsonArray();
        for (Rule r : List.copyOf(rules.values())) {
            Declarative.Creator c = r.spec.creator();
            if (r.heldFor == null || c.scope() == null || !ua.zentix.almighty.scope.ScopePaths.within(c.scope(), path)) continue;
            String why = r.adopt(new Declarative.Creator(c.agent() != null ? c.agent() : agentOf, person, name, c.scope()));
            if (why == null) {
                adopted.add(r.label());
                if (!scopes.contains(new com.google.gson.JsonPrimitive(c.scope()))) scopes.add(c.scope());
            } else {
                JsonObject o = new JsonObject();
                o.addProperty("rule", r.label());
                o.addProperty("why", why);
                refused.add(o);
            }
        }
        if (!adopted.isEmpty()) save();
        JsonObject out = new JsonObject();
        out.add("adopted", adopted);
        out.add("refused", refused);
        out.add("scopes", scopes);
        return out;
    }

    /** A saved rule's scope as text: one that did not load may name its creator in no readable way, and a stop goes on. */
    private static String scope(JsonObject spec) {
        return spec.get("creator") instanceof JsonObject c ? ua.zentix.almighty.platform.JsonFields.string(c, "scope") : null;
    }

    /** The scopes the rules kept for the server are in, those that only wait here too. Server thread. */
    public java.util.Set<String> serverScopes() {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (Rule r : rules.values()) if (r.spec.keep() == Keep.SERVER) out.add(r.spec.creator().scope());
        for (JsonObject u : unloaded) if (servers(u.getAsJsonObject("spec"))) out.add(scope(u.getAsJsonObject("spec")));
        out.remove(null);
        return out;
    }

    /** Live rules by name (or {@code #id}), with the scope each joined (a scope's list). Server thread. */
    public Map<String, String> scoped() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Rule r : rules.values()) if (r.off == null && r.spec.creator().scope() != null) out.put(r.label(), r.spec.creator().scope());
        return out;
    }

    /**
     * Declares each rules.json as the server's live document: an undo of a change that wrote it ({@code undo
     * {change}}) re-creates the persisted rules from the restored file, on the server thread. Called by the server for
     * its own rules only: another instance on the same file (a test's copy) must not take the reload over.
     */
    public void declareDocument() {
        for (Path file : new Path[] {store, serverStore}) {
            if (file == null) continue;
            ua.zentix.almighty.documents.DocumentStore.at(file.toAbsolutePath().getParent()).register(file.getFileName().toString(), null, () -> {
                if (server == null || server.isSameThread()) reloadPersisted();
                else server.execute(this::reloadPersisted);
                return null;
            }, true);
        }
    }

    /** Re-reads the persisted rules (server thread): those from the file replace the persisted ones live; others stay. */
    void reloadPersisted() {
        for (Rule r : List.copyOf(rules.values())) {
            if (r.spec.persist()) drop(r);
        }
        unloaded.clear();
        load();
    }

    /** How long a rule lasts, as {@code persist} says: false this run, true (the default) this world, "server" every world. */
    public enum Keep {
        RUN("until the server restarts"),
        WORLD("with this world: a new map starts without it (persist: \"server\" keeps a rule on every map)"),
        SERVER("with the server: this world and every new one");

        static final String KEY = "server";
        /** The answer to {@code rule.add}: what may be promised of it. */
        final String said;

        Keep(String said) {
            this.said = said;
        }

        /** Of a rule's parameters, given or saved. */
        public static Keep of(JsonObject params) throws RpcException {
            JsonElement p = params.get("persist");
            if (p == null || p.isJsonNull()) return WORLD;
            if (p instanceof com.google.gson.JsonPrimitive v) {
                if (v.isBoolean()) return v.getAsBoolean() ? WORLD : RUN;
                if (v.isString() && v.getAsString().equals(KEY)) return SERVER;
            }
            throw RpcException.badRequest("persist: true (this world), \"server\" (every world) or false (until the server restarts)");
        }
    }

    /** Whether a saved spec is the server's. */
    private static boolean servers(JsonObject spec) {
        return Keep.KEY.equals(ua.zentix.almighty.platform.JsonFields.string(spec, "persist"));
    }

    /** What is kept beside a rule's spec (its clock, who took their lines back) lasts as long as the rule. */
    RuleState state(Spec s) {
        return s.keep() == Keep.SERVER ? serverState : worldState;
    }

    /**
     * Who took their lines back from the rule of this name, wherever it was kept then: a rule that moves between the world
     * and the server, or back by an undo, never takes them again by that.
     */
    java.util.Set<UUID> released(String rule) {
        java.util.Set<UUID> out = new java.util.LinkedHashSet<>(worldState.released(rule));
        out.addAll(serverState.released(rule));
        return out;
    }

    /** A saved rule of this name that is not live, in the server's file or this world's; null when there is none. */
    private JsonObject unloaded(String name, boolean servers) {
        if (name == null) return null;
        for (JsonObject u : unloaded) if (name.equals(savedName(u)) && servers(u.getAsJsonObject("spec")) == servers) return u;
        return null;
    }

    /** Keeps {@code spec} in its file though another rule has its name here. */
    private void setAside(JsonObject spec, String why) {
        JsonObject d = new JsonObject();
        d.add("spec", spec.deepCopy());
        d.addProperty("error", why);
        unloaded.add(d);
    }

    private static final String OWN_HERE = "this world has its own rule of that name, which is used here";

    /**
     * A parsed rule: its parameters as kept (for persistence and undo), its trigger, actions and limits, who made it and
     * when it expires; {@code file} names the owner's rule file it came from (null: made by a call).
     */
    public record Spec(JsonObject params, Trigger trigger, String name, int every, long limit, int priority, double budgetMs,
                       Keep keep, boolean claim, Declarative.Decl decl, Declarative.Creator creator, long expires, String file) {
        /** Whether it is saved: a restart finds it again. */
        public boolean persist() {
            return keep != Keep.RUN;
        }

        /** {@code on} as kept. */
        public String on() {
            return params.get("on").getAsString();
        }

        /**
         * Whether fires hand on where players are (a deliver, or a filled say, command or file beyond who): only for
         * events that carry other players' places (a loader event, {@code game/*}, {@code chat}); people's own lines
         * and the other streams are filtered by who may read them ({@link Guard#reads}).
         */
        public boolean writesFields() {
            return places(trigger, creator) && decl.fillsFields();
        }

        public boolean scripts() {
            return decl.scripts();
        }

        /**
         * Whether a trigger's events may carry other players' places: a loader event, or a stream pattern whose kind
         * is a glob or {@code game}, {@code chat} or {@code player} (a glob such as {@code g*} reaches {@code game/...};
         * a person's own lines, {@code player/<their name>}, are theirs).
         */
        static boolean places(Trigger trigger, Declarative.Creator creator) {
            if (trigger instanceof Trigger.Bus) return true;
            if (!(trigger instanceof Trigger.Stream s)) return false;
            String p = s.pattern();
            int slash = p.indexOf('/');
            String kind = slash < 0 ? p : p.substring(0, slash);
            if (kind.indexOf('*') >= 0 || kind.equals("game") || kind.equals("chat")) return true;
            if (!kind.equals("player")) return false;
            return creator == null || creator.name() == null || !creator.name().equalsIgnoreCase(s.person() == null ? "" : s.person());
        }

        void close() {
            for (Declarative.Action a : decl.then()) if (a.script() != null) a.script().close();
        }
    }

    /** TTL of a rule made below owner: at most the owner's default, 7 days ([defaults] rule_ttl_days_below_owner). */
    static long ttlMaxMs() {
        return ua.zentix.almighty.policy.Policy.Defaults.live().ruleTtlMs();
    }

    /** A rule the owner made (the console, scripts, an owner's request): no TTL unless asked. */
    public static Spec parse(Args a) throws RpcException {
        return parse(a, Declarative.Creator.OWNER, true, System.currentTimeMillis());
    }

    /** A saved rule: its creator and expiry come from the file (written by this server). */
    static Spec saved(JsonObject params, long now) throws RpcException {
        Declarative.Creator creator = Declarative.Creator.from(params.get("creator"));
        // Parsed as the owner would (no TTL computed, no TTL limit): the expiry is the file's, verbatim.
        Spec s = parse(new Args(params), creator, true, now, true);
        long expires = params.has("expires") ? params.get("expires").getAsLong() : 0;
        s.params().remove("expires");
        if (expires > 0) s.params().addProperty("expires", expires);
        return new Spec(s.params(), s.trigger(), s.name(), s.every(), s.limit(), s.priority(), s.budgetMs(), s.keep(), s.claim(), s.decl(),
                creator, expires, s.file());
    }

    /**
     * Parse and compile on the bridge thread without accessing the world. {@code creator} and the expiry are set by
     * the server ({@code owner}: no TTL unless {@code ttl_hours}; below owner at most 7 days), never by parameters.
     */
    public static Spec parse(Args a, Declarative.Creator creator, boolean owner, long now) throws RpcException {
        return parse(a, creator, owner, now, false);
    }

    private static Spec parse(Args a, Declarative.Creator creator, boolean owner, long now, boolean saved) throws RpcException {
        JsonObject params = new JsonObject();
        for (String key : List.of("on", "script", "name", "every", "limit", "priority", "budget_ms", "persist", "when", "then", "ttl_hours",
                "claim", "missed", "file", "files")) {
            if (a.has(key)) params.add(key, a.raw().get(key));
        }
        Trigger trigger;
        try {
            trigger = Trigger.parse(a.string("on"), a.string("missed", null), now,
                    n -> unchecked(() -> ua.zentix.almighty.platform.Platform.get().events().resolve(n)));
        } catch (Bad b) {
            throw b.e;
        }
        params.addProperty("on", Trigger.text(trigger, a.string("on")));
        if (!saved && trigger instanceof Trigger.Clock c && c.schedule().once() && c.schedule().first(now) < now - Schedule.GRACE_MS) {
            throw RpcException.badRequest("on: " + params.get("on").getAsString() + " is in the past");
        }
        // One rule lever: a script is an action of the declarative rule ({"script": code} in then); the
        // top-level script runs alone, or last after then.
        JsonElement then = a.raw().get("then");
        if (a.has("script")) {
            JsonArray list = new JsonArray();
            if (then != null && then.isJsonArray()) list.addAll(then.getAsJsonArray().deepCopy());
            else if (then != null) list.add(then.deepCopy());
            JsonObject s = new JsonObject();
            s.addProperty("script", a.string("script"));
            list.add(s);
            then = list;
        }
        Declarative.Decl decl = Declarative.parse(a.raw().get("when"), then, a.raw().get("files"));
        if (decl.cancels() && !(trigger instanceof Trigger.Bus)) throw RpcException.badRequest("then: cancel stops a loader event; " + params.get("on").getAsString() + " is not one");
        boolean claim = a.bool("claim", false);
        if (claim && !(trigger instanceof Trigger.Stream s && s.pattern().startsWith("player/"))) {
            throw RpcException.badRequest("claim: takes people's lines, so on is player/<name>, player/{p} or player/*");
        }
        double maxHours = ttlMaxMs() / 3_600_000.0;
        double ttlHours = a.number("ttl_hours", owner ? 0 : maxHours, 0, owner ? 1e6 : maxHours);
        if (!owner && ttlHours <= 0) ttlHours = maxHours;
        long expires = ttlHours > 0 ? now + (long) (ttlHours * 3_600_000) : 0;
        if (creator.agent() != null || creator.scope() != null) params.add("creator", creator.json());
        if (expires > 0) params.addProperty("expires", expires);
        String name = a.string("name", null);
        // A plain token: the name reaches players inside the server's own lines (a cancel, whoami, /gm who),
        // so it may never carry a line break, a format code or anything that could pose as the server's voice.
        if (name != null && !name.matches("[A-Za-z0-9_.:-]{1,64}")) throw RpcException.badRequest("name: 1 to 64 letters, digits, _ . : -");
        int every = a.integer("every", 0, 0, 72_000);
        long limit = a.longValue("limit", 0, 0, 1_000_000_000L);
        int priority = a.integer("priority", 0, -MAX_PRIORITY, MAX_PRIORITY);
        // Below owner a rule holds the tick no longer than a script may: 20 x budget_ms within 50 ms.
        double budget = a.number("budget_ms", 5, 0.1, 1000);
        if (!owner) budget = Math.min(budget, ua.zentix.almighty.policy.Policy.Defaults.live().ruleBudgetMsBelowOwner());
        String file = a.string("file", null);
        Keep keep = file != null ? Keep.RUN : Keep.of(a.raw());
        if (keep == Keep.SERVER && name == null) throw RpcException.badRequest("name: a rule kept for the server needs one, to be found and removed on any map");
        List<Declarative.Action> actions = new ArrayList<>();
        try {
            for (Declarative.Action act : decl.then()) {
                if (!act.kind().equals("script")) {
                    actions.add(act);
                    continue;
                }
                if (!GmConfig.SCRIPTS_ENABLED.get()) throw scriptsOff();
                if (act.text().length() > MAX_SCRIPT) throw RpcException.badRequest("script: at most " + MAX_SCRIPT / 1024 + " KB");
                try {
                    actions.add(act.compiled(Scripts.compile("rule", act.text(), runLimitMs(budget))));
                } catch (Scripts.CompileError e) {
                    throw RpcException.badRequest("Rule script failed to compile: " + e.getMessage());
                }
            }
        } catch (RpcException e) {
            for (Declarative.Action done : actions) if (done.script() != null) done.script().close();
            throw e;
        }
        if (claim && decl.actions("deliver").size() > 1) {
            throw RpcException.badRequest("claim: one deliver hands the line on (a person's line has one taker)");
        }
        return new Spec(params, trigger, name, every, limit, priority, budget, keep, claim,
                decl.with(List.copyOf(actions)), creator, expires, file);
    }

    private interface Io<T> {
        T get() throws RpcException;
    }

    private static <T> T unchecked(Io<T> io) {
        try {
            return io.get();
        } catch (RpcException e) {
            throw new Bad(e);
        }
    }

    private static final class Bad extends RuntimeException {
        final RpcException e;

        Bad(RpcException e) {
            super(e.getMessage());
            this.e = e;
        }
    }

    /** The loader's bus priority for a rule's priority: higher runs earlier among the bus's listeners too. */
    static Priority busPriority(int priority) {
        if (priority >= 100) return Priority.HIGHEST;
        if (priority >= 50) return Priority.HIGH;
        if (priority >= 10) return Priority.NORMAL;
        if (priority >= 1) return Priority.LOW;
        return Priority.LOWEST;
    }

    /** One-run deadline: the whole window's budget, at least 50 ms and at most 10 s. */
    static long runLimitMs(double budgetMs) {
        return Math.min(10_000, Math.max(50, (long) Math.ceil(budgetMs * WINDOW)));
    }

    public static RpcException scriptsOff() {
        return RpcException.unavailable("Scripts are disabled: scripts.enabled = false in " + ua.zentix.almighty.policy.ConfigFiles.SETTINGS_WHERE);
    }

    /** Add a rule (server thread), as the owner. The same name replaces the previous rule. */
    public JsonObject add(Spec spec) throws RpcException {
        return add(spec, c -> true);
    }

    /** Add a rule; a same-named rule (or saved rule that did not load) is replaced only if {@code may} allows its creator. */
    public JsonObject add(Spec spec, java.util.function.Predicate<Declarative.Creator> may) throws RpcException {
        Rule old = spec.name() == null ? null : byName(spec.name());
        // What it replaces of its own home; one of the other home stays (this world's own of a name beside the server's).
        JsonObject savedBefore = spec.file() != null ? null : unloaded(spec.name(), spec.keep() == Keep.SERVER);
        if (old != null && !may.test(old.spec.creator()) || !may.test(Declarative.Creator.OWNER)
                && (savedBefore != null || old == null && (unloaded(spec.name(), true) != null || unloaded(spec.name(), false) != null))) {
            spec.close();
            throw new RpcException(403, "policy", "A rule named " + spec.name() + " was made for "
                    + (old != null && !may.test(old.spec.creator()) ? old.spec.creator().describe() : "the owner") + ": choose another name");
        }
        if (old != null && old.spec.keep() == Keep.SERVER && spec.keep() != Keep.SERVER && spec.file() == null) {
            spec.close();
            throw RpcException.conflict("Rule " + spec.name() + " is kept for the server and acts on every map: to change it there, add it with persist \"server\";"
                    + " for this map alone choose another name");
        }
        int maxRules = ua.zentix.almighty.policy.Policy.Defaults.live().maxRules();
        if (old == null && rules.size() >= maxRules) {
            spec.close();
            // An owner default (policy.toml [defaults] max_rules): a 429 limit, so the refusal names who can raise it.
            throw new RpcException(429, "limit", "Already " + maxRules + " rules on the server ([defaults] max_rules): remove unused ones (rule remove)")
                    .detail("limit", new com.google.gson.JsonPrimitive(maxRules))
                    .detail("used", new com.google.gson.JsonPrimitive(rules.size()));
        }
        Rule rule = new Rule(this, next, spec);
        try {
            rule.listen();
        } catch (IllegalArgumentException e) {
            spec.close();
            throw RpcException.badRequest("The event bus does not accept " + spec.on() + ": " + e.getMessage());
        }
        next++;
        if (old != null) drop(old);
        // Kept elsewhere from now on: a person's take-back of their lines goes along (and stays, for an undo).
        if (old != null && state(old.spec) != state(spec)) for (UUID person : released(rule.label())) state(spec).release(rule.label(), person);
        // A rule file wins while it is there; the saved rule of its name stays saved.
        if (old != null && old.spec.persist() && spec.file() != null) setAside(old.spec.params(), "the rule file " + spec.file() + " has that name, and is used");
        if (spec.trigger() instanceof Trigger.Clock c) {
            // A rule read back at a restart keeps its next fire time (a time that fell meanwhile is missed); a new one starts now.
            Long kept = loading || spec.file() != null ? state(spec).next(rule.label()) : null;
            rule.nextFire = kept != null ? kept : c.schedule().first(clockMillis.getAsLong());
            state(spec).next(rule.label(), rule.nextFire);
        }
        boolean replacedSaved = savedBefore != null && unloaded.remove(savedBefore);
        rules.put(rule.id, rule);
        reorder();
        LOG.info("GM: rule {} on {}", rule.label(), spec.on());
        if (undoLog != null && !loading && spec.file() == null) {
            undoLog.record("added", rule.id, spec.name(), spec.params(), old != null ? old.spec.params() : null, savedBefore);
        }
        if (spec.persist() || old != null && old.spec.persist() || replacedSaved) save();
        JsonObject out = rule.describe(false);
        out.addProperty("kept", spec.keep().said);
        return out;
    }

    /** Remove by id or name (server thread), as the owner. */
    public JsonObject remove(Args a) throws RpcException {
        return remove(a, c -> true);
    }

    /** Remove by id or name; {@code may} says whether the caller may remove a rule of that creator (bound to its creator). */
    public JsonObject remove(Args a, java.util.function.Predicate<Declarative.Creator> may) throws RpcException {
        Rule rule;
        String name = a.has("id") ? null : a.string("name", null);
        if (a.has("id")) rule = rules.get(a.longValue("id", 0, 1, Long.MAX_VALUE));
        else if (name != null) rule = byName(name);
        else throw RpcException.badRequest("rule remove: id or name");
        if (rule == null && name != null && !may.test(Declarative.Creator.OWNER)
                && unloaded.stream().anyMatch(u -> name.equals(savedName(u)))) {
            throw new RpcException(403, "policy", "A saved rule that did not load is removed by the owner or an admin");
        }
        if (rule != null && !may.test(rule.spec.creator())) {
            throw new RpcException(403, "policy", "This rule was made for " + rule.spec.creator().describe() + ": only they, an admin or the owner remove it");
        }
        JsonObject saved = rule == null && name != null ? unloaded.stream().filter(u -> name.equals(savedName(u))).findFirst().orElse(null) : null;
        if (saved != null) {
            unloaded.remove(saved);
            if (undoLog != null && saved.get("spec").isJsonObject()) undoLog.record("removed", 0, name, saved.getAsJsonObject("spec"), null, saved);
            save();
            JsonObject out = new JsonObject();
            out.addProperty("removed", name);
            return out;
        }
        if (rule == null) throw RpcException.notFound("No such rule; rule {action: \"list\"} shows them");
        drop(rule);
        // An owner's file rule comes back at the next read: people's releases of it stay.
        if (rule.spec.file() == null) state(rule.spec).forget(rule.label());
        if (undoLog != null && rule.spec.file() == null) undoLog.record("removed", rule.id, rule.spec.name(), rule.spec.params(), null, null);
        if (rule.spec.persist()) save();
        JsonObject out = new JsonObject();
        out.addProperty("removed", rule.id);
        if (rule.spec.keep() == Keep.WORLD && unloaded(rule.spec.name(), true) != null) {
            out.addProperty("note", "the server keeps a rule of that name too: it acts here again from the next start; remove it as well if it should not");
        }
        if (rule.spec.file() != null) out.addProperty("note", "an owner's rule file (" + rule.spec.file() + "): it is back when the file changes or the server starts");
        return out;
    }

    /** What {@link #takeBack} found. */
    enum Back { DONE, GONE, CHANGED }

    /**
     * Undo of an add (server thread): removes rule {@code id} (this run) or the rule named {@code name} while it
     * holds exactly {@code spec}; gone already is no conflict, a same-named rule with another spec is.
     */
    Back takeBack(long id, String name, JsonObject spec) {
        Rule rule = rules.get(id);
        // Ids are this run's (a restart or reload numbers rules again): else the live rule holding exactly that spec.
        if (rule == null || !rule.spec.params().equals(spec)) rule = live(spec);
        if (rule == null) return name != null && byName(name) != null ? Back.CHANGED : Back.GONE;
        drop(rule);
        if (undoLog != null) undoLog.record("removed", rule.id, rule.spec.name(), rule.spec.params(), null, null);
        if (rule.spec.persist()) save();
        return Back.DONE;
    }

    /**
     * Undo of a remove (server thread): adds the rule back from its saved spec, with its own creator and expiry
     * (parsed as a saved rule). Null when it is back, else why not: its name is taken, it expired, or it no longer
     * parses here (scripts off, an event gone).
     */
    String putBack(JsonObject spec) {
        String name = ua.zentix.almighty.platform.JsonFields.string(spec, "name");
        Rule live = name == null ? null : byName(name);
        if (servers(spec) && live != null && live.spec.keep() == Keep.WORLD && unloaded(name, true) == null) {
            setAside(spec, OWN_HERE);
            save();
            return null;
        }
        if (live != null || unloaded(name, servers(spec)) != null) return "its name is taken now";
        long now = clockMillis.getAsLong();
        try {
            if (spec.has("expires") && spec.get("expires").getAsLong() <= now) return "it has expired";
            add(saved(spec.deepCopy(), now));
            return null;
        } catch (RpcException | RuntimeException e) {
            // A saved rule that no longer loads here (scripts off, an event gone) stays saved, unloaded, as at startup.
            if (servers(spec) || !spec.has("persist") || spec.get("persist").isJsonPrimitive() && spec.get("persist").getAsBoolean()) {
                JsonObject d = new JsonObject();
                d.add("spec", spec.deepCopy());
                d.addProperty("error", e.getMessage());
                unloaded.add(d);
                save();
                return "back as unloaded: " + e.getMessage();
            }
            return e.getMessage();
        }
    }

    /**
     * Undo of the removal of a saved rule that did not load: it goes back to the unloaded list as it was (an
     * imported rule's never-run marker included), never live. Null when it is back, else why not.
     */
    String putBackUnloaded(JsonObject entry) {
        String name = savedName(entry);
        boolean servers = servers(entry.getAsJsonObject("spec"));
        Rule live = name == null ? null : byName(name);
        if (live != null && (!servers || live.spec.keep() == Keep.SERVER) || unloaded(name, servers) != null) return "its name is taken now";
        if (unloaded.stream().anyMatch(u -> u.equals(entry))) return null;
        unloaded.add(entry.deepCopy());
        save();
        return null;
    }

    /** The saved form of live rule {@code id} (tests). */
    JsonObject spec(long id) {
        return rules.get(id).spec.params().deepCopy();
    }

    /** Whether a live rule holds exactly {@code spec} (as saved: creator and expiry included). */
    boolean isLive(JsonObject spec) {
        return live(spec) != null;
    }

    private Rule live(JsonObject spec) {
        for (Rule r : rules.values()) {
            if (r.spec.params().equals(spec)) return r;
        }
        return null;
    }

    /**
     * The live rules whose actions cancel an event, as {@code [rule, event, creator]}: what can stop a
     * player here, for {@code /almighty whoami}. A script rule that cancels by its own code is not known here. Server thread.
     */
    public List<String[]> cancelling() {
        List<String[]> out = new ArrayList<>();
        for (Rule r : rules.values()) {
            if (r.off != null || !r.spec.decl().cancels()) continue;
            out.add(new String[] {r.label(), r.spec.on(), r.spec.creator().describe()});
        }
        return out;
    }

    /** Every rule in full (the owner's view: {@code /almighty}, tests). */
    public JsonArray describe() {
        return describe(c -> true, true);
    }

    /**
     * The rules a caller sees ({@code rule list}): those {@code mine} accepts (made for them; every rule for an admin),
     * and every rule that claims people's lines, so a mind can see who routes whose lines. A turned-off rule is listed
     * once, with {@code state: off} and its reason ({@code ordered} keeps it). {@code detail}: with script text
     * ({@link Rule#describe}). Server thread.
     */
    public JsonArray describe(java.util.function.Predicate<Declarative.Creator> mine, boolean detail) {
        JsonArray out = new JsonArray();
        for (Rule r : ordered) {
            if (mine.test(r.spec.creator())) out.add(r.describe(detail));
            else if (r.spec.claim()) out.add(r.brief());
        }
        if (mine.test(Declarative.Creator.OWNER)) {
            for (JsonObject u : unloaded) {
                JsonObject d = new JsonObject();
                if (savedName(u) != null) d.addProperty("name", savedName(u));
                d.addProperty("state", "unloaded");
                d.add("error", u.get("error"));
                d.add("spec", u.get("spec"));
                out.add(d);
            }
        }
        return out;
    }

    // ---- people's lines ----------------------------------------------------------------------------------------

    /**
     * A person's line as a claiming rule hands it on: who, the line's seq on {@code player/<p>}, its ticket, text,
     * how it came ({@code via}) and where they stood.
     */
    public record Line(UUID person, String name, long seq, String ticket, String text, String via, JsonObject where) {}

    /**
     * Who took a line: the rule (its name or {@code #id}) and the delivery its deliver made (null: it took the line
     * without handing it to a mind); or nobody ({@code rule} null), with why ({@code nobody}: {@code route} when no
     * claiming rule matched, {@code host}, {@code mind}, else {@code error}) and the last error.
     */
    public record Taken(String rule, String delivery, String mind, String nobody, String error) {}

    /** The claiming rules that may take a line on {@code stream}, in order: highest priority first, ties to the newest. */
    private List<Rule> claimers(String stream, UUID person) {
        List<Rule> out = new ArrayList<>();
        String lower = stream.toLowerCase(java.util.Locale.ROOT);
        for (Rule r : ordered) {
            if (!r.spec.claim() || r.off != null || !(r.spec.trigger() instanceof Trigger.Stream s)) continue;
            if (Trigger.bind(s.pattern(), lower) == null) continue;
            // The owner's rule files are never released (a release kept under the name of an earlier rule does not count).
            if (person != null && r.spec.file() == null && released(r.label()).contains(person)) continue;
            // A claim that stands on the person's join holds only while their lines grant lives.
            if (!r.claimHeld()) continue;
            out.add(r);
        }
        return out;
    }

    /**
     * A person joined again (a new {@code lines} grant, their own click): the claims on their lines that this grant
     * reaches ({@code covers}: its creator acts where the new grant's grantee is) take them again if they had taken
     * their lines back from them ({@link #release}, {@link #left}), so a leave and a new join of the same game hears them
     * again; a join of another game never undoes a take-back from this one. Returns how many. Server thread.
     */
    public int joined(UUID person, String name, java.util.function.Predicate<Declarative.Creator> covers) {
        if (person == null || name == null) return 0;
        String stream = "player/" + name.toLowerCase(java.util.Locale.ROOT);
        int n = 0;
        for (Rule r : ordered) {
            if (!r.spec.claim() || r.off != null || r.spec.file() != null || !(r.spec.trigger() instanceof Trigger.Stream s)) continue;
            if (Trigger.bind(s.pattern(), stream) == null || !released(r.label()).contains(person)) continue;
            if (!r.byGrant || !covers.test(r.spec.creator())) continue;
            worldState.unrelease(r.label(), person);
            serverState.unrelease(r.label(), person);
            n++;
        }
        return n;
    }

    /**
     * The fields a rule on a stream sees: the event's, the pattern's bindings, and {@code from} on a person's line. An object of
     * its own, but what the fields hold is the stream's: a fire copies what it changes.
     */
    static JsonObject fields(JsonObject event, Map<String, String> bindings) {
        JsonObject f = new JsonObject();
        event.entrySet().forEach(e -> f.add(e.getKey(), e.getValue()));
        bindings.forEach((k, v) -> {
            if (!f.has(k)) f.addProperty(k, v);
        });
        String stream = event.get("stream").getAsString();
        if (stream.startsWith("player/") && !f.has("from") && f.get("player") instanceof com.google.gson.JsonPrimitive p) f.add("from", p);
        return f;
    }

    /**
     * The mind the line on {@code stream} would go to (the first claiming rule whose {@code when} holds: its first
     * deliver, filled), or null: named on the line before it is appended, so the stream's reader knows whose it is.
     * {@code event}: the line's fields with {@code stream}. Server thread.
     */
    public String target(String stream, JsonObject event, UUID person) {
        for (Rule r : claimers(stream, person)) {
            Trigger.Stream s = (Trigger.Stream) r.spec.trigger();
            JsonObject f = fields(event, Trigger.bind(s.pattern(), stream.toLowerCase(java.util.Locale.ROOT)));
            try {
                if (!r.sees(f)) continue;
            } catch (RpcException | Declarative.Unsafe | RuntimeException e) {
                // It will fail the same way when it is asked to take the line, which then goes to the next.
                continue;
            }
            for (Declarative.Action a : r.spec.decl().actions("deliver")) {
                try {
                    String mind = Declarative.fill(a.target(), f, true).substring(5).toLowerCase(java.util.Locale.ROOT);
                    return person == null ? mind : guard.taker(mind, person, stream.substring("player/".length()));
                } catch (Declarative.Unsafe e) {
                    return null;
                }
            }
            return null;
        }
        return null;
    }

    /**
     * The one taker of a person's line (exactly one): the claiming rules matching
     * {@code stream} in order ({@link #claimers}); the first whose {@code when} holds and whose actions all succeed
     * takes it, its deliver handing the line on with the person's ticket. A claimer whose actions fail passes it to the
     * next, also when it first had to wait for a name. Nobody: {@link Taken#rule} null, and the caller tells the person.
     * {@code event}: the line as appended; {@code taken}: told once, at once unless a claimer waits. Server thread.
     */
    public void take(String stream, JsonObject event, Line line, java.util.function.Consumer<Taken> taken) {
        take(stream, event, line, new java.util.HashSet<>(), "route", null, taken);
    }

    private void take(String stream, JsonObject event, Line line, java.util.Set<Long> tried, String nobody, String error,
                      java.util.function.Consumer<Taken> taken) {
        for (Rule r : claimers(stream, line.person())) {
            if (!tried.add(r.id)) continue;
            Trigger.Stream s = (Trigger.Stream) r.spec.trigger();
            JsonObject f = fields(event, Trigger.bind(s.pattern(), stream.toLowerCase(java.util.Locale.ROOT)));
            Rule.Fired fired = r.fire(null, f, line, late -> {
                if (late.done()) taken.accept(new Taken(r.label(), late.delivery(), late.mind(), null, null));
                else take(stream, event, line, tried, late.nobody() != null ? late.nobody() : "error", late.error(), taken);
            });
            if (fired.waits()) return;
            if (fired.done()) {
                taken.accept(new Taken(r.label(), fired.delivery(), fired.mind(), null, null));
                return;
            }
            if (fired.matched()) {
                nobody = fired.nobody() != null ? fired.nobody() : "error";
                error = fired.error();
            }
        }
        taken.accept(new Taken(null, null, null, nobody, error));
    }

    /**
     * The rules that claim a person's lines ({@code /gm who}, a line's {@code touching}), each {@code [rule, on, creator,
     * priority, "owner" for the owner's rule files else "", the creator's mind or ""]}, highest first;
     * those the person took their lines back from are left out.
     */
    public List<String[]> claiming(UUID person, String name) {
        List<String[]> out = new ArrayList<>();
        for (Rule r : claimers("player/" + name, person)) {
            out.add(new String[] {r.label(), r.spec.on(), r.spec.creator().describe(), String.valueOf(r.spec.priority()),
                    r.spec.file() != null ? "owner" : "", r.spec.creator().mind() != null ? r.spec.creator().mind() : ""});
        }
        return out;
    }

    /**
     * A person takes their lines back from a claiming rule (their consent: always allowed, {@code /gm who}): the rule
     * no longer claims this person's lines; others' stay as they were. False when no such rule claims them, or it is
     * the owner's own rule file (the default route): taking a line away from every mind would leave the person unheard,
     * with nothing to give it back.
     */
    public boolean release(String rule, UUID person, String name) {
        for (Rule r : claimers("player/" + name, person)) {
            if (!r.label().equals(rule) || r.spec.file() != null) continue;
            state(r.spec).release(r.label(), person);
            return true;
        }
        return false;
    }

    /**
     * A person left a game or mind ({@code /gm leave}, {@code Grants.onLeave}): every claiming rule made in
     * {@code target} (a scope path) or below it no longer takes their lines, as if they had taken them back
     * ({@link #release}); rules made elsewhere and other people's lines stay. Repeated calls change nothing more.
     * Returns how many rules let go. Server thread.
     */
    public int left(UUID person, String name, String target) {
        if (person == null || name == null || target == null) return 0;
        int n = 0;
        for (Rule r : claimers("player/" + name, person)) {
            String scope = r.spec.creator().scope();
            if (scope == null || !(scope.equals(target) || scope.startsWith(target + "/"))) continue;
            state(r.spec).release(r.label(), person);
            n++;
        }
        return n;
    }

    // ---- the tick ----------------------------------------------------------------------------------------------

    /**
     * Each server tick: the stream events appended since the last tick to the rules on streams (a person's line only to
     * rules that do not claim: claims took it at once), times that fell due, and the rules every n ticks. Server thread.
     */
    public void tick() {
        long tick = server.getTickCount();
        if (pendingSize.get() > 0) {
            List<JsonObject> events = new ArrayList<>();
            for (JsonObject e; (e = pending.poll()) != null; ) {
                pendingSize.decrementAndGet();
                events.add(e);
            }
            droppedLogged = false;
            events.sort(Comparator.comparingLong(e -> e.get("seq").getAsLong()));
            for (JsonObject e : events) streamEvent(e);
        }
        long now = clockMillis.getAsLong();
        for (Rule r : List.copyOf(ordered)) {
            // No copy of a purged file stays.
            r.forgetStaleFiles();
            if (r.off != null || !rules.containsKey(r.id)) continue;
            if (r.spec.trigger() instanceof Trigger.Clock c) clock(r, c, now);
            else if (r.spec.trigger() instanceof Trigger.Ticks t && tick % t.every() == 0) {
                JsonObject f = new JsonObject();
                f.addProperty("type", "tick");
                f.addProperty("tick", tick);
                r.fire(null, f, null, null);
            }
        }
    }

    private void streamEvent(JsonObject e) {
        String stream = e.get("stream").getAsString();
        boolean line = stream.startsWith("player/");
        JsonObject source = e.getAsJsonObject("source");
        String rule = "rule".equals(source.get("kind").getAsString()) ? source.get("name").getAsString() : null;
        List<String> names = Trigger.Stream.names(e);
        for (Rule r : List.copyOf(ordered)) {
            if (r.off != null || !(r.spec.trigger() instanceof Trigger.Stream s) || line && r.spec.claim()) continue;
            // A rule never hears what it said itself (its rule.error, its line): no loop through its own output.
            if (r.label().equals(rule) || !rules.containsKey(r.id)) continue;
            Map<String, String> b = s.match(names);
            if (b == null) continue;
            r.fire(null, fields(e, b), null, null);
        }
    }

    private void clock(Rule r, Trigger.Clock c, long now) {
        Schedule.Due due = c.schedule().due(r.nextFire, now, c.missed());
        if (due.next() == r.nextFire) return;
        long scheduled = r.nextFire;
        r.nextFire = due.next();
        if (due.next() >= 0) state(r.spec).next(r.label(), due.next());
        for (int i = 0; i < due.fires() && r.off == null && rules.containsKey(r.id); i++) {
            JsonObject f = new JsonObject();
            f.addProperty("type", "clock");
            f.addProperty("time", now);
            f.addProperty("scheduled", java.time.Instant.ofEpochMilli(scheduled).toString());
            if (due.missed() > 0) f.addProperty("missed", due.missed());
            r.fire(null, f, null, null);
        }
        if (due.next() < 0 && rules.containsKey(r.id)) r.ranOut("its time has come (" + r.spec.on() + ")");
    }

    // ---- loading and saving ------------------------------------------------------------------------------------

    /** The saved rules, this world's and the server's (server startup, server thread): failures go to the stream and log; other rules still load. */
    public void load() {
        load(store, false);
        load(serverStore, true);
    }

    private void load(Path store, boolean servers) {
        if (store == null || !Files.isRegularFile(store)) return;
        JsonArray saved;
        try {
            saved = JsonParser.parseString(Files.readString(store, StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("rules");
            if (saved == null) throw new IllegalStateException("no rules list");
        } catch (IOException | RuntimeException e) {
            // The next save will rewrite the file: move the corrupt one aside.
            Path bad = store.resolveSibling(store.getFileName() + ".bad");
            LOG.error("GM rules could not be read from {}; the file was moved to {}", store, bad, e);
            try {
                Files.move(store, bad, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException ex) {
                LOG.error("Could not move {}", store, ex);
            }
            return;
        }
        loading = true;
        try {
            for (JsonElement e : saved) {
                try {
                    // The file it lies in says whose it is, whatever a hand or an import wrote.
                    if (e.isJsonObject() && servers) e.getAsJsonObject().addProperty("persist", Keep.KEY);
                    else if (e.isJsonObject() && servers(e.getAsJsonObject())) e.getAsJsonObject().addProperty("persist", true);
                    if (servers && e.isJsonObject() && byName(ua.zentix.almighty.platform.JsonFields.string(e.getAsJsonObject(), "name")) != null) {
                        throw new IllegalStateException(OWN_HERE);
                    }
                    // Imported from another server whose creator agent has no token here: kept, never run.
                    if (e.isJsonObject() && e.getAsJsonObject().get("unloaded") instanceof com.google.gson.JsonPrimitive why) {
                        throw new IllegalStateException(why.getAsString());
                    }
                    add(saved(e.getAsJsonObject(), clockMillis.getAsLong()));
                } catch (RpcException | RuntimeException ex) {
                    LOG.warn("Saved rule did not load: {}: {}", e, ex.getMessage());
                    JsonObject d = new JsonObject();
                    d.add("spec", e);
                    d.addProperty("error", ex.getMessage());
                    streams.append("system", ua.zentix.almighty.stream.Streams.Source.SERVER,
                            ua.zentix.almighty.stream.Words.unknown(ua.zentix.almighty.GmServer.typed("rule.error", d), "spec", "error"));
                    if (e.isJsonObject()) unloaded.add(d.deepCopy());
                }
            }
        } finally {
            loading = false;
        }
    }

    /**
     * The owner's rule files ({@link RuleFiles}), read again when the data or {@code ownerDir} changed (at most every
     * 2 s): a file's rule is added or replaced as the owner's, one gone from the files is removed. Server thread.
     */
    public void files(net.minecraft.server.packs.resources.ResourceManager resources, Path ownerDir, long now) {
        Map<String, JsonObject> found = files.changed(resources, ownerDir, now);
        if (found == null) return;
        for (Rule r : List.copyOf(rules.values())) if (r.spec.file() != null) drop(r);
        loading = true;
        try {
            for (var e : found.entrySet()) {
                try {
                    add(parse(new Args(e.getValue()), Declarative.Creator.OWNER, true, now, true));
                } catch (RpcException | RuntimeException ex) {
                    LOG.warn("Almighty rules: {} ({}) did not load: {}", e.getKey(), e.getValue().get("file"), ex.getMessage());
                    JsonObject d = new JsonObject();
                    d.addProperty("name", e.getKey());
                    d.add("file", e.getValue().get("file"));
                    d.addProperty("error", ex.getMessage());
                    streams.append("system", ua.zentix.almighty.stream.Streams.Source.SERVER, ua.zentix.almighty.stream.Words.unknown(ua.zentix.almighty.GmServer.typed("rule.error", d), "error"));
                }
            }
        } finally {
            loading = false;
        }
    }

    /** Server shutdown: remove rules from the bus (static, so it outlives singleplayer worlds), write the rules' state. */
    public void stop() {
        for (Rule r : List.copyOf(rules.values())) r.unlisten();
        rules.clear();
        ordered = List.of();
        onStreams = false;
        streams.unlisten(listener);
        worldState.close();
        serverState.close();
    }

    private Rule byName(String name) {
        for (Rule r : rules.values()) {
            if (r.spec.name() != null && r.spec.name().equals(name)) return r;
        }
        return null;
    }

    void drop(Rule rule) {
        held.release("rule", rule.label());
        rule.unlisten();
        rule.driven.clear();
        rules.remove(rule.id);
        reorder();
    }

    /** Whether rule {@code id} is still live in the list (a fire may have removed it). */
    boolean has(long id) {
        return rules.containsKey(id);
    }

    private void reorder() {
        List<Rule> list = new ArrayList<>(rules.values());
        list.sort(Comparator.comparingInt((Rule r) -> -r.spec.priority()).thenComparingLong(r -> -r.id));
        ordered = List.copyOf(list);
        onStreams = list.stream().anyMatch(r -> r.spec.trigger() instanceof Trigger.Stream);
        if (!onStreams) {
            pending.clear();
            pendingSize.set(0);
        }
    }

    private static String savedName(JsonObject unloaded) {
        return ua.zentix.almighty.platform.JsonFields.string(unloaded.getAsJsonObject("spec"), "name");
    }

    void save() {
        if (loading) return;
        save(store, false);
        save(serverStore, true);
    }

    private void save(Path store, boolean servers) {
        if (store == null) return;
        JsonArray list = new JsonArray();
        for (Rule r : rules.values()) {
            if (r.spec.persist() && (r.spec.keep() == Keep.SERVER) == servers) list.add(r.spec.params());
        }
        for (JsonObject u : unloaded) if (servers(u.getAsJsonObject("spec")) == servers) list.add(u.get("spec"));
        // Most servers keep none: no empty file appears among the owner's.
        if (servers && list.isEmpty() && !Files.exists(store)) return;
        JsonObject root = new JsonObject();
        root.add("rules", list);
        String text = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
        // Through the folder's document store (atomic, history kept), but without a file pointer: rules are lever state,
        // undone by the action's inverse (RuleUndo), so restoring the file too would undo twice.
        ua.zentix.almighty.documents.DocumentStore.unrecorded(() -> {
            try {
                ua.zentix.almighty.documents.DocumentStore.at(store.toAbsolutePath().getParent()).save(store.getFileName().toString(), text);
            } catch (IOException | ua.zentix.almighty.documents.DocumentStore.Invalid | ua.zentix.almighty.documents.DocumentStore.Conflict e) {
                LOG.error("GM rules could not be saved to {}", store, e);
            }
        });
    }
}
