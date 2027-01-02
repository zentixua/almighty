package ua.zentix.almighty.rules;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.GameEvents;
import ua.zentix.almighty.platform.GameEvents.Priority;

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
 * <p>A person's line goes to one of the rules that claim it first ({@link #claims}).
 *
 * <p>A rule disables itself and appends {@code rule.off} to {@code system} on: its own work above {@code budget_ms} per
 * tick on average over the last 20 ticks or one script run computing longer than {@link RuleSpec#runLimitMs}, the third time, or
 * waiting past the budget again and again ({@link TimeBudget}); {@value #ERRORS_OFF} errors in a row; more
 * than {@value #EMITS_PER_SECOND} script emits in 20 ticks; a loader event off the server thread; its creator's rights
 * gone. The owner's declarative rule files (the default route) and rules that only cancel are the exception to the average time: past it they
 * stay on and append {@code rule.slow} at most once a minute. Everything runs on the server thread except parsing and
 * compilation ({@link RuleSpec#parse}, bridge thread).
 */
public final class Rules {
    private static final Logger LOG = LogUtils.getLogger();
    public static final int ERRORS_OFF = 10;
    public static final int EMITS_PER_SECOND = 200;
    /** Timing and emit counting window, in ticks. */
    static final int WINDOW = 20;
    /** Stream events waiting for the next tick beyond this many are dropped (logged): a flood never grows memory. */
    static final int MAX_PENDING = 20_000;

    final MinecraftServer server;
    final GameEvents bus;
    final ua.zentix.almighty.stream.Streams streams;
    final Map<String, Object> state;
    /** Where the rules of this world and those kept for the server ({@link RuleSpec.Keep}) are saved; null: nowhere. */
    private final Path store, serverStore;
    private final Map<Long, Rule> rules = new LinkedHashMap<>();
    /** The live rules, highest priority first (ties: newest first); rebuilt when the set changes. */
    private List<Rule> ordered = List.of();
    /** Saved rules that could not load at startup (scripts disabled, missing event): remain in the file until removed. */
    private final List<JsonObject> unloaded = new ArrayList<>();
    private long next = 1;
    private boolean loading;
    private final RuleState worldState, serverState;
    private final RuleFiles files = new RuleFiles();
    private final LineClaims claims = new LineClaims(this);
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

    /** Whose rule takes a person's line. */
    public LineClaims claims() {
        return claims;
    }

    /** The live rules, highest priority first. */
    List<Rule> ordered() {
        return ordered;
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
        for (Rule r : rules.values()) if (r.spec.keep() == RuleSpec.Keep.SERVER) out.add(r.spec.creator().scope());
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
            if (r.spec.persist() && r.ending == null) drop(r);
        }
        unloaded.clear();
        load();
    }

    /** Whether a saved spec is the server's. */
    private static boolean servers(JsonObject spec) {
        return RuleSpec.Keep.KEY.equals(ua.zentix.almighty.platform.JsonFields.string(spec, "persist"));
    }

    /** What is kept beside a rule's spec (its clock, who took their lines back) lasts as long as the rule. */
    RuleState state(RuleSpec s) {
        return s.keep() == RuleSpec.Keep.SERVER ? serverState : worldState;
    }

    /** Where it is kept that the server turned the rule off: an owner's file is read on every map. */
    RuleState offState(RuleSpec s) {
        return s.file() != null && serverStore != null ? serverState : state(s);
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

    /** The person joined again: the rule may take their lines again, wherever it is kept. */
    void unrelease(String rule, UUID person) {
        worldState.unrelease(rule, person);
        serverState.unrelease(rule, person);
    }

    /** A saved rule of this name that is not live, in the server's file or this world's; null when there is none. */
    private JsonObject unloaded(String name, boolean servers) {
        if (name == null) return null;
        for (JsonObject u : unloaded) if (name.equals(savedName(u)) && servers(u.getAsJsonObject("spec")) == servers) return u;
        return null;
    }

    /** Keeps {@code spec} in its file though it is not live here. */
    private void setAside(JsonObject spec, String why) {
        JsonObject d = new JsonObject();
        d.add("spec", spec.deepCopy());
        d.addProperty("error", why);
        unloaded.add(d);
    }

    private static final String OWN_HERE = "this world has its own rule of that name, which is used here";

    /** The loader's bus priority for a rule's priority: higher runs earlier among the bus's listeners too. */
    static Priority busPriority(int priority) {
        if (priority >= 100) return Priority.HIGHEST;
        if (priority >= 50) return Priority.HIGH;
        if (priority >= 10) return Priority.NORMAL;
        if (priority >= 1) return Priority.LOW;
        return Priority.LOWEST;
    }

    /** Add a rule (server thread), as the owner. The same name replaces the previous rule. */
    public JsonObject add(RuleSpec spec) throws RpcException {
        return add(spec, c -> true);
    }

    /** Add a rule; a same-named rule (or saved rule that did not load) is replaced only if {@code may} allows its creator. */
    public JsonObject add(RuleSpec given, java.util.function.Predicate<Declarative.Creator> may) throws RpcException {
        return add(given, may, true);
    }

    /** {@code told}: the running change records it; else whoever calls this does. */
    private JsonObject add(RuleSpec given, java.util.function.Predicate<Declarative.Creator> may, boolean told) throws RpcException {
        // Every rule has a name: it is removed by it, and what it keeps over a restart is kept under it (ids are this run's).
        RuleSpec spec = given.name() != null ? given : given.named(freeName());
        Rule old = spec.name() == null ? null : byName(spec.name());
        // What it replaces of its own home; one of the other home stays (this world's own of a name beside the server's).
        JsonObject savedBefore = spec.file() != null ? null : unloaded(spec.name(), spec.keep() == RuleSpec.Keep.SERVER);
        Rule rule = new Rule(this, next, spec);
        try {
            admit(spec, old, savedBefore, may);
            // What the server turned off stays off when it is read back unchanged; somebody who makes it anew turns it on.
            if (loading) rule.off = offState(spec).off(rule.label(), spec);
            if (loading) rule.so.addAll(offState(spec).so(rule.label(), spec));
            if (rule.off == null) rule.listen();
        } catch (RpcException e) {
            spec.close();
            throw e;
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
        if (!loading) offState(spec).on(rule.label(), spec);
        // A rule read back goes on counting towards its limit; a new one, also one that replaces another of the name, starts at none.
        if (loading && spec.persist()) rule.fired = state(spec).fired(rule.label());
        else if (spec.persist()) state(spec).fired(rule.label(), 0);
        boolean replacedSaved = savedBefore != null && unloaded.remove(savedBefore);
        rules.put(rule.id, rule);
        reorder();
        LOG.info("GM: rule {} on {}", rule.label(), spec.on());
        if (told && !loading && spec.file() == null) {
            RuleUndo.record("added", rule.id, spec.name(), spec.params(), old != null && old.ending == null ? old.spec.params() : null, savedBefore,
                    old == null ? 0 : old.fired, old == null ? null : old.off, old == null ? java.util.Set.of() : old.so);
        }
        if (spec.persist() || old != null && old.spec.persist() || replacedSaved) save();
        JsonObject out = rule.describe(false);
        out.addProperty("kept", spec.keep().said);
        return out;
    }

    /** The live rule of that name as it was given, for a change of it; {@code may}: whether the caller may, in its own words when not. */
    public RuleSpec given(String name, May may) throws RpcException {
        Rule rule = named(name, may);
        if (rule.ending != null) throw RpcException.conflict("Rule " + name + " is over (" + rule.ending + ") and only ends its program: add it anew");
        return rule.spec;
    }

    private Rule named(String name, May may) throws RpcException {
        Rule rule = byName(name);
        if (rule == null) throw RpcException.notFound("No such rule " + name + "; rule {action: \"list\"} shows them");
        if (!may.test(rule.spec.creator())) {
            throw new RpcException(403, "policy", "This rule was made for " + rule.spec.creator().describe() + ": only they, an admin or the owner let it rest");
        }
        if (rule.spec.file() != null) throw RpcException.conflict("Rule " + name + " is in an owner's file (" + rule.spec.file() + "): change it there");
        return rule;
    }

    /**
     * {@code to} in place of {@code from}: it counts on, and what it waits for goes on, unless {@code on} is another; a program under way ends.
     * Refused when the rule was changed or ended meanwhile.
     */
    public JsonObject change(RuleSpec from, RuleSpec to) throws RpcException {
        Rule old = byName(from.name());
        if (old == null || old.spec != from || old.ending != null) throw RpcException.conflict("Rule " + from.name() + " was changed meanwhile or is over: look again (rule list) and repeat");
        if ((from.keep() == RuleSpec.Keep.SERVER) != (to.keep() == RuleSpec.Keep.SERVER)) {
            throw RpcException.conflict("persist: a rule moves between this world and the server only as a new one: remove " + from.name() + " and add it with the persist you want");
        }
        if (to.limit() > 0 && to.limit() != from.limit() && old.fired >= to.limit()) {
            throw RpcException.badRequest("limit: it has fired " + old.fired + " times, and those count: give more, or remove the rule");
        }
        String off = old.off;
        change(old, to);
        RuleUndo.changed(from.name(), to.params(), from.params(), off);
        return byName(to.name()).describe(false);
    }

    private void change(Rule old, RuleSpec to) throws RpcException {
        RuleSpec from = old.spec;
        // What it was is told before the new one clears it.
        long fired = old.fired, nextFire = old.nextFire, lastTime = old.lastTime, lastRun = old.lastRun;
        java.util.Set<UUID> so = java.util.Set.copyOf(old.so);
        add(to, c -> true, false);
        Rule now = byName(to.name());
        now.fired = fired;
        now.lastRun = lastRun;
        if (from.on().equals(to.on())) now.waitsAs(old);
        if (to.persist()) state(to).fired(to.name(), fired);
        if (!from.on().equals(to.on())) return;
        if (nextFire >= 0 && to.trigger() instanceof Trigger.Clock) {
            now.nextFire = nextFire;
            state(to).next(to.name(), nextFire);
        }
        now.lastTime = lastTime;
        now.so.addAll(so);
        if (to.persist() && !so.isEmpty()) offState(to).so(to.name(), to, now.so);
    }

    /** Lets the rule of that name rest or go on, with the programs it has under way, one that is over and only ends its program too. */
    public JsonObject pause(String name, boolean on, May may) throws RpcException {
        Rule rule = named(name, may);
        RuleSpec from = rule.spec;
        if (from.paused() != on) {
            rest(rule, on);
            RuleUndo.changed(name, rule.spec.params(), from.params(), rule.off);
        }
        return rule.describe(false);
    }

    private void rest(Rule rule, boolean on) {
        rule.spec = rule.spec.paused(on);
        if (rule.spec.persist()) save();
    }

    /** Undo of a change (server thread): the rule as it was, counting on, if it is still as the change left it; a rule gone since stays gone. */
    Back changeBack(String name, JsonObject now, JsonObject was, String off) throws RpcException {
        Rule rule = byName(name);
        if (rule == null) return Back.GONE;
        // What was recorded before today's form is still the same rule.
        now = Declarative.today(now);
        was = Declarative.today(was);
        if (!rule.spec.params().equals(now)) return Back.CHANGED;
        String offNow = rule.off;
        JsonObject a = now.deepCopy(), b = was.deepCopy();
        a.remove("paused");
        b.remove("paused");
        if (a.equals(b) && !was.equals(now) && java.util.Objects.equals(off, rule.off)) {
            rest(rule, was.has("paused"));
        } else if (rule.ending != null) {
            return Back.GONE;
        } else {
            RuleSpec to = RuleSpec.saved(was.deepCopy(), clockMillis.getAsLong());
            if (to.limit() > 0 && rule.fired >= to.limit()) {
                to.close();
                throw RpcException.conflict("it has fired " + rule.fired + " times since, and its limit was " + to.limit());
            }
            change(rule, to);
            if (off != null) byName(name).backOff(off);
        }
        RuleUndo.changed(name, byName(name).spec.params(), now, offNow);
        return Back.DONE;
    }

    /** A name no rule has, live or saved. */
    private String freeName() {
        while (true) {
            String name = "rule-" + Integer.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextInt(0x100000, 0x1000000));
            if (byName(name) == null && unloaded(name, true) == null && unloaded(name, false) == null) return name;
        }
    }

    /** Refuses a rule whose name is another's or that is one too many. */
    private void admit(RuleSpec spec, Rule old, JsonObject savedBefore, java.util.function.Predicate<Declarative.Creator> may) throws RpcException {
        if (old != null && !may.test(old.spec.creator()) || !may.test(Declarative.Creator.OWNER)
                && (savedBefore != null || old == null && (unloaded(spec.name(), true) != null || unloaded(spec.name(), false) != null))) {
            throw new RpcException(403, "policy", "A rule named " + spec.name() + " was made for "
                    + (old != null && !may.test(old.spec.creator()) ? old.spec.creator().describe() : "the owner") + ": choose another name");
        }
        if (old != null && old.spec.keep() == RuleSpec.Keep.SERVER && spec.keep() != RuleSpec.Keep.SERVER && spec.file() == null) {
            throw RpcException.conflict("Rule " + spec.name() + " is kept for the server and acts on every map: to change it there, add it with persist \"server\";"
                    + " for this map alone choose another name");
        }
        // One's own timers have their own number, so nobody's fill the server's rules nor wait for a place among them.
        if (onlyTimer(spec)) {
            long most = ua.zentix.almighty.policy.PolicyNumbers.live(ua.zentix.almighty.policy.PolicyNumbers.Key.MAX_TIMERS_PER_MIND);
            long has = rules.values().stream().filter(r -> r != old && onlyTimer(r.spec) && r.spec.creator().mind().equals(spec.creator().mind())).count();
            if (has < most || loading) return;
            throw new RpcException(429, "limit", "Mind " + spec.creator().mind() + " has " + has + " timers waiting ([defaults] max_timers_per_mind): let one fire"
                    + " or remove one; at each you may set the next")
                    .detail("limit", new com.google.gson.JsonPrimitive(most))
                    .detail("used", new com.google.gson.JsonPrimitive(has));
        }
        long used = rules.values().stream().filter(r -> !onlyTimer(r.spec)).count();
        long maxRules = ua.zentix.almighty.policy.PolicyNumbers.live(ua.zentix.almighty.policy.PolicyNumbers.Key.MAX_RULES);
        if ((old == null || onlyTimer(old.spec)) && used >= maxRules) {
            // An owner default (policy.toml [defaults] max_rules): a 429 limit, so the refusal names who can raise it.
            throw new RpcException(429, "limit", "Already " + maxRules + " rules on the server ([defaults] max_rules): remove unused ones (rule remove)")
                    .detail("limit", new com.google.gson.JsonPrimitive(maxRules))
                    .detail("used", new com.google.gson.JsonPrimitive(used));
        }
    }

    /** A timer of somebody without the right to rules. */
    private boolean onlyTimer(RuleSpec spec) {
        return spec.timer() && !guard.owner(spec.creator()) && guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.RULES) != null;
    }

    /** Whether a caller may remove a rule of that creator; it may refuse in its own words. */
    @FunctionalInterface
    public interface May {
        boolean test(Declarative.Creator c) throws RpcException;
    }

    /** Remove by id or name; {@code may} says whether the caller may remove a rule of that creator (bound to its creator). */
    public JsonObject remove(Args a, May may) throws RpcException {
        Rule rule;
        String name = a.has("id") ? null : a.string("name", null);
        if (a.has("id")) rule = rules.get(a.longValue("id", 0, 1, Long.MAX_VALUE));
        else if (name != null) rule = byName(name);
        else throw RpcException.badRequest("rule remove: id or name");
        JsonObject saved = rule == null && name != null ? unloaded.stream().filter(u -> name.equals(savedName(u))).findFirst().orElse(null) : null;
        if (saved != null && !may.test(Declarative.Creator.OWNER)) {
            throw new RpcException(403, "policy", "A saved rule that did not load is removed by the owner or an admin");
        }
        if (rule != null && !may.test(rule.spec.creator())) {
            throw new RpcException(403, "policy", "This rule was made for " + rule.spec.creator().describe() + ": only they, an admin or the owner remove it");
        }
        if (saved != null) {
            unloaded.remove(saved);
            if (saved.get("spec").isJsonObject()) RuleUndo.record("removed", 0, name, saved.getAsJsonObject("spec"), null, saved, 0, null, java.util.Set.of());
            save();
            JsonObject out = new JsonObject();
            out.addProperty("removed", name);
            return out;
        }
        if (rule == null) throw RpcException.notFound("No such rule; rule {action: \"list\"} shows them");
        takenOut(rule);
        // An owner's file rule comes back at the next read: people's releases of it stay.
        if (rule.spec.file() == null) state(rule.spec).forget(rule.label());
        else offState(rule.spec).on(rule.label(), rule.spec);
        JsonObject out = new JsonObject();
        out.addProperty("removed", rule.id);
        if (rule.spec.keep() == RuleSpec.Keep.WORLD && unloaded(rule.spec.name(), true) != null) {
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
        spec = Declarative.today(spec);
        if (rule == null || !rule.spec.params().equals(spec)) rule = live(spec);
        if (rule == null) return name != null && byName(name) != null ? Back.CHANGED : Back.GONE;
        takenOut(rule);
        if (rule.spec.file() == null) state(rule.spec).fired(rule.label(), 0);
        return Back.DONE;
    }

    /** Drops a rule by somebody's act, which an undo brings back. */
    private void takenOut(Rule rule) {
        drop(rule);
        // One that is over was not taken out by this: an undo does not begin it anew.
        if (rule.ending != null) return;
        if (rule.spec.file() == null) RuleUndo.record("removed", rule.id, rule.spec.name(), rule.spec.params(), null, null, rule.fired, rule.off, rule.so);
        if (rule.spec.persist()) save();
    }

    /**
     * Undo of a remove (server thread): adds the rule back from its saved spec, with its own creator and expiry
     * (parsed as a saved rule). Null when it is back, else why not: its name is taken, it expired, or it no longer
     * parses here (scripts off, an event gone).
     */
    String putBack(JsonObject spec, long fired, String off, java.util.Set<UUID> so) {
        String name = ua.zentix.almighty.platform.JsonFields.string(spec, "name");
        Rule live = name == null ? null : byName(name);
        if (servers(spec) && live != null && live.spec.keep() == RuleSpec.Keep.WORLD && unloaded(name, true) == null) {
            setAside(spec, OWN_HERE);
            save();
            return null;
        }
        if (live != null || unloaded(name, servers(spec)) != null) return "its name is taken now";
        long now = clockMillis.getAsLong();
        try {
            if (spec.has("expires") && spec.get("expires").getAsLong() <= now) return "it has expired";
            add(RuleSpec.saved(spec.deepCopy(), now));
            Rule back = byName(name);
            if (back != null && !so.isEmpty()) {
                back.so.addAll(so);
                if (back.spec.persist()) offState(back.spec).so(name, back.spec, so);
            }
            if (back != null && off != null) back.backOff(off);
            // It goes on counting towards its limit, as it would have.
            if (back != null && back.spec.limit() > 0) {
                back.fired = fired;
                if (back.spec.persist()) state(back.spec).fired(name, fired);
            }
            return null;
        } catch (RpcException | RuntimeException e) {
            // A timer too many is no rule that waits for the server to know it: set aside, the next start would take it all the same.
            if (e instanceof RpcException r && r.status() == 429 && RuleSpec.timer(spec, Declarative.Creator.from(spec.get("creator")).mind())) return e.getMessage();
            // A saved rule that no longer loads here (scripts off, an event gone) stays saved, unloaded, as at startup.
            if (servers(spec) || !spec.has("persist") || spec.get("persist").isJsonPrimitive() && spec.get("persist").getAsBoolean()) {
                setAside(spec, e.getMessage());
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
        if (live != null && (!servers || live.spec.keep() == RuleSpec.Keep.SERVER) || unloaded(name, servers) != null) return "its name is taken now";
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

    private Rule live(JsonObject given) {
        JsonObject spec = Declarative.today(given);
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
            if (r.off != null || r.ending != null || r.spec.paused() || !r.spec.decl().cancels()) continue;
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

    // ---- the tick ----------------------------------------------------------------------------------------------

    /**
     * Each server tick: the stream events appended since the last tick to the rules on streams (a person's line only to
     * rules that do not claim: claims took it at once), times that fell due, and the rules every n ticks. Server thread.
     */
    public void tick() {
        long tick = server.getTickCount();
        for (Rule r : ordered) r.goOn(tick);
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
            r.startAgain(tick);
            // No copy of a purged file stays.
            r.forgetStaleFiles();
            if (!rules.containsKey(r.id) || r.expired(now) || r.off != null) continue;
            if (r.spec.trigger() instanceof Trigger.Clock c) clock(r, c, now);
            else if (r.spec.trigger() instanceof Trigger.Becomes b) r.look(b, tick);
            else if (r.spec.trigger() instanceof Trigger.DayTime d) {
                long time = ua.zentix.almighty.platform.Mc.dayTime(server.overworld()), last = r.lastTime;
                r.lastTime = time;
                if (last < 0 || !d.passed(last, time)) continue;
                JsonObject f = new JsonObject();
                f.addProperty("type", "time");
                f.addProperty("time", d.at());
                f.addProperty("day", Math.floorDiv(time, Trigger.DayTime.DAY));
                r.fire(null, f, null);
            } else if (r.spec.trigger() instanceof Trigger.Ticks t && tick % t.every() == 0) {
                JsonObject f = new JsonObject();
                f.addProperty("type", "tick");
                f.addProperty("tick", tick);
                r.fire(null, f, null);
            }
        }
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
            r.fire(null, fields(e, b), null);
        }
    }

    private void clock(Rule r, Trigger.Clock c, long now) {
        // Paused or held, it misses its times as if the server were down: what missed says of them holds once it goes on.
        if (now >= r.nextFire && r.nextFire >= 0 && !r.goes()) {
            r.rested = true;
            return;
        }
        Schedule.Due due = c.schedule().due(r.nextFire, now, c.missed(), r.rested ? 0 : Schedule.GRACE_MS);
        r.rested = false;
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
            r.fire(null, f, null);
        }
        if (due.next() < 0 && rules.containsKey(r.id)) r.ranOut("its time has come (" + r.spec.on() + ")");
    }

    // ---- loading and saving ------------------------------------------------------------------------------------

    /** The saved rules, this world's and the server's (server startup, server thread): failures go to the stream and log; other rules still load. */
    public void load() {
        boolean changed = load(store, false);
        changed |= load(serverStore, true);
        // Only once both are read: a save writes both files.
        if (changed) save();
    }

    /** Whether what it read is to be saved anew: a rule got a name, or was over. */
    private boolean load(Path store, boolean servers) {
        if (store == null || !Files.isRegularFile(store)) return false;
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
            return false;
        }
        loading = true;
        boolean changed = false;
        try {
            for (JsonElement e : saved) {
                try {
                    JsonObject o = e.getAsJsonObject();
                    // The file it lies in says whose it is, whatever a hand or an import wrote.
                    changed |= !o.has("name");
                    if (servers) o.addProperty("persist", RuleSpec.Keep.KEY);
                    else if (servers(o)) o.addProperty("persist", true);
                    Rule here = servers ? byName(ua.zentix.almighty.platform.JsonFields.string(o, "name")) : null;
                    if (here != null && here.ending == null) {
                        throw new IllegalStateException(OWN_HERE);
                    }
                    // Imported from another server whose creator agent has no token here: kept, never run.
                    if (o.get("unloaded") instanceof com.google.gson.JsonPrimitive why) throw new IllegalStateException(why.getAsString());
                    RuleSpec spec = RuleSpec.saved(o, clockMillis.getAsLong());
                    if (spec.limit() > 0 && spec.name() != null && state(spec).fired(spec.name()) >= spec.limit()) {
                        // Its last firing was used, and something else (it was turned off) kept it from ending.
                        spec.close();
                        state(spec).forget(spec.name());
                        changed = true;
                        continue;
                    }
                    add(spec);
                } catch (RpcException | RuntimeException ex) {
                    LOG.warn("Saved rule did not load: {}: {}", e, ex.getMessage());
                    JsonObject d = new JsonObject();
                    d.add("spec", e);
                    d.addProperty("error", ex.getMessage());
                    streams.append("system", ua.zentix.almighty.stream.Streams.Source.SERVER,
                            ua.zentix.almighty.stream.Words.unknown(ua.zentix.almighty.GmServer.typed("rule.error", d), "spec", "error"));
                    if (e.isJsonObject()) setAside(e.getAsJsonObject(), ex.getMessage());
                }
            }
        } finally {
            loading = false;
        }
        return changed;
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
                    add(RuleSpec.parse(new Args(Declarative.today(e.getValue())), Declarative.Creator.OWNER, true, now, true));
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
            if (r.spec.persist() && r.ending == null && (r.spec.keep() == RuleSpec.Keep.SERVER) == servers) list.add(r.spec.params());
        }
        for (JsonObject u : unloaded) if (servers(u.getAsJsonObject("spec")) == servers) list.add(u.get("spec"));
        // Most servers keep none: no empty file appears among the owner's.
        if (servers && list.isEmpty() && !Files.exists(store)) return;
        JsonObject root = new JsonObject();
        root.add("rules", list);
        String text = new GsonBuilder().serializeNulls().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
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
