package ua.zentix.almighty.rules;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.platform.GameEvents;
import ua.zentix.almighty.platform.GameEvents.Priority;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.script.Json;
import ua.zentix.almighty.script.ScriptApi;
import ua.zentix.almighty.script.Scripts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * GM rules: reactions to any game-bus event directly on the server, in the same tick. Without a script, event
 * properties enter the feed ({@code emit}); with a script, Groovy receives {@code event}, {@code gm.emit} writes
 * to the feed, and {@code event.canceled = true} cancels cancelable events. A rule disables itself and emits
 * {@code rule.off} on: average time above {@code budget_ms} per tick over the last 20 ticks; one run longer than
 * {@link #runLimitMs} (aborted by the script deadline; the first such abort is only an error);
 * {@value #ERRORS_OFF} consecutive errors; more than {@value #EMITS_PER_SECOND} feed entries in 20 ticks;
 * an event off the server thread. Disabling stops bots controlled by its script ({@code bot.act},
 * {@code bot.send}): programs removed, keys released. Exclude the first run from timing: Groovy links calls then
 * (up to tens of ms). Time is wall-clock: a GC pause during a run counts, so average rather than judging one tick.
 * Everything runs on the server thread except parsing and compilation, which use the bridge thread
 * ({@link #parse}); the rest uses {@code GmServer.onMain}.
 */
public final class Rules {
    private static final Logger LOG = LogUtils.getLogger();
    public static final int ERRORS_OFF = 10;
    static final int EMITS_PER_SECOND = 200;
    /** Timing and feed-entry counting window, in ticks. */
    static final int WINDOW = 20;
    /** Maximum script text size (one-shot and rule). */
    public static final int MAX_SCRIPT = 64 * 1024;

    private final MinecraftServer server;
    private final GameEvents bus;
    private final ua.zentix.almighty.stream.Streams streams;
    private final Map<String, Object> state;
    private final Path store;
    private final Map<Long, Rule> rules = new LinkedHashMap<>();
    /** Saved rules that could not load at startup (scripts disabled, missing event): remain in the file until removed. */
    private final List<JsonObject> unloaded = new ArrayList<>();
    private long next = 1;
    private boolean loading;
    private RuleUndo undoLog;

    /** While true (the owner paused every agent), rules with a script or an agent creator do not run: the red button stops autopilots too. */
    private java.util.function.BooleanSupplier paused = () -> false;

    private Guard guard = Guard.OPEN;
    /** Wake histories by rule name and creator (E5.4), kept across a rule's replacement; server thread. */
    private final Map<String, WakeBudget> wakeBudgets = new java.util.HashMap<>();
    private java.util.function.LongSupplier clockMillis = System::currentTimeMillis;

    /** Who rules act for, asked at every fire (GmServer: the gate, zones and claims). */
    public void guard(Guard guard, java.util.function.LongSupplier clockMillis) {
        this.guard = guard;
        this.clockMillis = clockMillis;
    }

    /** Where rule actions are recorded for undo (E5.2): the server's own rules only, never a test's copy. */
    public void undoLog(RuleUndo undoLog) {
        this.undoLog = undoLog;
    }

    public void paused(java.util.function.BooleanSupplier paused) {
        this.paused = paused;
    }

    /** Whether an agent is paused (one agent, or all): its rules do not run meanwhile. */
    private java.util.function.Predicate<String> agentPaused = agent -> false;

    public void agentPaused(java.util.function.Predicate<String> agentPaused) {
        this.agentPaused = agentPaused;
    }

    /** F9 (design 3.5): while the lag guard is on, rules made below the owner pause (the owner's own go on). */
    private java.util.function.BooleanSupplier lagging = () -> false;

    public void lagging(java.util.function.BooleanSupplier lagging) {
        this.lagging = lagging;
    }

    /**
     * The lag guard turned on (F9): the rules made below the owner pause, and the bots they drive stop now, as at a
     * rule's end (dead man's switch: an autopilot paused mid-flight would keep its keys held). Returns the paused
     * rules' names (or ids) and the bots stopped. Server thread.
     */
    public JsonObject pauseForLag() {
        JsonArray names = new JsonArray(), bots = new JsonArray();
        for (Rule r : rules.values()) {
            if (r.off != null || r.ownerMade()) continue;
            names.add(r.spec.name() != null ? r.spec.name() : "#" + r.id);
            r.stopDriven("paused while the server lags").forEach(bots::add);
        }
        JsonObject out = new JsonObject();
        out.add("paused_rules", names);
        if (!bots.isEmpty()) out.add("bots_stopped", bots);
        return out;
    }

    /**
     * A scope's stop: every rule whose scope {@code in} accepts ends now (its listener gone, the bots it drove stopped,
     * a {@code rule.off} event with the reason), as at its limit: nothing it did is undone here (that is
     * {@code scope undo}). Returns the names (or {@code #id}) removed. Server thread.
     */
    public List<String> removeIn(java.util.function.Predicate<String> in, String reason) {
        List<String> names = new java.util.ArrayList<>();
        for (Rule r : List.copyOf(rules.values())) {
            if (!in.test(r.spec.creator().scope())) continue;
            r.stopDriven(reason);
            r.end(reason);
            names.add(r.label());
        }
        return names;
    }

    /** Live rules by name (or {@code #id}), with the scope each joined (a scope's list). Server thread. */
    public Map<String, String> scoped() {
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (Rule r : rules.values()) if (r.off == null && r.spec.creator().scope() != null) out.put(r.label(), r.spec.creator().scope());
        return out;
    }

    /** Whether a scope is paused ({@code scope pause}): its rules skip their fires meanwhile. */
    private java.util.function.Predicate<String> scopePaused = s -> false;
    /** Told the server tick time each fire used, by its rule's scope. */
    private java.util.function.ObjLongConsumer<String> spent = (s, n) -> { };

    public void scopes(java.util.function.Predicate<String> paused, java.util.function.ObjLongConsumer<String> spent) {
        this.scopePaused = paused;
        this.spent = spent;
    }

    public Rules(MinecraftServer server, GameEvents bus, ua.zentix.almighty.stream.Streams streams, Map<String, Object> state, Path store) {
        this.server = server;
        this.bus = bus;
        this.streams = streams;
        this.state = state;
        this.store = store;
    }

    /**
     * Declares rules.json as the server's live document (E4.3): an undo of a change that wrote it ({@code undo
     * {change}}) re-creates the persisted rules from the restored file, on the server thread. Called by the server for
     * its own rules only: another instance on the same file (a test's copy) must not take the reload over.
     */
    public void declareDocument() {
        if (store != null) {
            ua.zentix.almighty.documents.DocumentStore.at(store.toAbsolutePath().getParent()).register(store.getFileName().toString(), null, () -> {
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

    /** Parsed rule: original parameters (for persistence), event and script. */
    public record Spec(JsonObject params, GameEvents.Found event, String code, Scripts.Compiled script, String name, int every,
                       long limit, Priority priority, boolean canceled, double budgetMs, boolean persist,
                       Declarative.Decl decl, Declarative.Creator creator, long expires) {
        /** Whether fires write the event's fields to the feed: no script, and no then or a then with emit. */
        public boolean writesFields() {
            // A wake hands the agent who and where (names, UUIDs, places), as emit does.
            return decl == null ? code == null : decl.emits() || !decl.actions("wake").isEmpty() || decl.fillsFields();
        }
    }

    /** TTL of a rule made below owner (plan 4.12): at most the owner's default, 7 days (E2.8, [defaults] rule_ttl_days_below_owner). */
    static long ttlMaxMs() {
        return ua.zentix.almighty.policy.Policy.Defaults.live().ruleTtlMs();
    }

    /** A rule the owner made (the console, scripts, an owner's request): no TTL unless asked. */
    public static Spec parse(Args a) throws RpcException {
        return parse(a, Declarative.Creator.OWNER, true, System.currentTimeMillis());
    }

    /** A saved rule: its creator and expiry come from the file (written by this server). */
    static Spec saved(JsonObject params, long now) throws RpcException {
        Args a = new Args(params);
        Declarative.Creator creator = Declarative.Creator.from(params.get("creator"));
        // Parsed as the owner would (no TTL computed, no TTL limit): the expiry is the file's, verbatim.
        Spec s = parse(a, creator, true, now);
        long expires = params.has("expires") ? params.get("expires").getAsLong() : 0;
        s.params().remove("expires");
        if (expires > 0) s.params().addProperty("expires", expires);
        return new Spec(s.params(), s.event(), s.code(), s.script(), s.name(), s.every(), s.limit(), s.priority(), s.canceled(),
                s.budgetMs(), s.persist(), s.decl(), creator, expires);
    }

    /**
     * Parse and compile on the bridge thread without accessing the world. {@code creator} and the expiry are set by
     * the server ({@code owner}: no TTL unless {@code ttl_hours}; below owner at most 7 days), never by parameters.
     */
    public static Spec parse(Args a, Declarative.Creator creator, boolean owner, long now) throws RpcException {
        JsonObject params = new JsonObject();
        for (String key : List.of("event", "script", "name", "every", "limit", "priority", "canceled", "budget_ms", "persist",
                "when", "then", "ttl_hours", "wakes_per_hour")) {
            if (a.has(key)) params.add(key, a.raw().get(key));
        }
        // One rule lever (E5.1, ADR-5): a script is an action of the declarative rule ("script" in then; alone, or last
        // when then names no place for it), with when beside it and every action run as the creator in the rule's change.
        Declarative.Decl decl = Declarative.parse(a.raw().get("when"), a.has("script") && !a.has("then") ? scriptOnly() : a.raw().get("then"));
        if (a.has("script") && !decl.scripts()) {
            List<Declarative.Action> then = new java.util.ArrayList<>(decl.then());
            then.add(new Declarative.Action("script", null, null, null));
            decl = new Declarative.Decl(decl.when(), List.copyOf(then));
        }
        if (decl != null && decl.scripts() && !a.has("script")) throw RpcException.badRequest("then: \"script\" needs the rule's script (script: code)");
        double maxHours = ttlMaxMs() / 3_600_000.0;
        double ttlHours = a.number("ttl_hours", owner ? 0 : maxHours, 0, owner ? 1e6 : maxHours);
        if (!owner && ttlHours <= 0) ttlHours = maxHours;
        long expires = ttlHours > 0 ? now + (long) (ttlHours * 3_600_000) : 0;
        if (creator.agent() != null || creator.scope() != null) params.add("creator", creator.json());
        if (expires > 0) params.addProperty("expires", expires);
        GameEvents.Found event = ua.zentix.almighty.platform.Platform.get().events().resolve(a.string("event"));
        String name = a.string("name", null);
        // A plain token (G22 review): the name reaches players inside the server's own lines (a cancel, whoami), so it may
        // never carry a line break, a format code or anything that could pose as the server's voice.
        if (name != null && !name.matches("[A-Za-z0-9_.:-]{1,64}")) throw RpcException.badRequest("name: 1 to 64 letters, digits, _ . : -");
        int every = a.integer("every", 0, 0, 72_000);
        long limit = a.longValue("limit", 0, 0, 1_000_000_000L);
        Priority priority;
        try {
            priority = Priority.valueOf(a.string("priority", "lowest").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw RpcException.badRequest("priority: highest, high, normal, low or lowest");
        }
        boolean canceled = a.bool("canceled", false);
        // Below owner (plan 4.11) a rule holds the tick no longer than a script may: 20 x budget_ms within 50 ms.
        double budget = a.number("budget_ms", 5, 0.1, 1000);
        if (!owner) budget = Math.min(budget, ua.zentix.almighty.policy.Policy.Defaults.live().ruleBudgetMsBelowOwner());
        boolean persist = a.bool("persist", false);
        // A rule may ask for fewer wakes an hour than the owner allows, never more (E5.4): bounded here, capped by the
        // owner's value at every fire, so a saved rule still loads after the owner lowers it.
        if (a.has("wakes_per_hour")) a.integer("wakes_per_hour", 0, 0, 3600);
        String code = a.string("script", null);
        Scripts.Compiled script = null;
        if (code != null) {
            if (!GmConfig.SCRIPTS_ENABLED.get()) throw scriptsOff();
            if (code.length() > MAX_SCRIPT) throw RpcException.badRequest("script: at most " + MAX_SCRIPT / 1024 + " KB");
            try {
                script = Scripts.compile("rule", code, runLimitMs(budget));
            } catch (Scripts.CompileError e) {
                throw RpcException.badRequest("Rule script failed to compile: " + e.getMessage());
            }
        }
        return new Spec(params, event, code, script, name, every, limit, priority, canceled, budget, persist, decl, creator, expires);
    }

    private static com.google.gson.JsonArray scriptOnly() {
        com.google.gson.JsonArray then = new com.google.gson.JsonArray();
        then.add("script");
        return then;
    }

    /** One-run deadline: the whole window's budget, at least 50 ms and at most 10 s. */
    static long runLimitMs(double budgetMs) {
        return Math.min(10_000, Math.max(50, (long) Math.ceil(budgetMs * WINDOW)));
    }

    public static RpcException scriptsOff() {
        return RpcException.unavailable("Scripts are disabled: scripts.enabled = false in config/almighty-common.toml");
    }

    /** Add a rule (server thread), as the owner. The same name replaces the previous rule. */
    public JsonObject add(Spec spec) throws RpcException {
        return add(spec, c -> true);
    }

    /** Add a rule; a same-named rule (or saved rule that did not load) is replaced only if {@code may} allows its creator. */
    public JsonObject add(Spec spec, java.util.function.Predicate<Declarative.Creator> may) throws RpcException {
        Rule old = spec.name() == null ? null : byName(spec.name());
        if (old != null && !may.test(old.spec.creator())
                || old == null && spec.name() != null && !may.test(Declarative.Creator.OWNER) && unloaded.stream().anyMatch(u -> spec.name().equals(savedName(u)))) {
            if (spec.script() != null) spec.script().close();
            throw new RpcException(403, "policy", "A rule named " + spec.name() + " was made for "
                    + (old != null ? old.spec.creator().describe() : "the owner") + ": choose another name");
        }
        int maxRules = ua.zentix.almighty.policy.Policy.Defaults.live().maxRules();
        if (old == null && rules.size() >= maxRules) {
            if (spec.script() != null) spec.script().close();
            // An owner default (policy.toml [defaults] max_rules): a 429 limit, so the refusal names who can raise it (G56).
            throw new RpcException(429, "limit", "Already " + maxRules + " rules on the server ([defaults] max_rules): remove unused ones (rule.remove)")
                    .detail("limit", new com.google.gson.JsonPrimitive(maxRules))
                    .detail("used", new com.google.gson.JsonPrimitive(rules.size()));
        }
        Rule rule = new Rule(next, spec);
        try {
            rule.listen();
        } catch (IllegalArgumentException e) {
            if (spec.script() != null) spec.script().close();
            throw RpcException.badRequest("The event bus does not accept " + spec.event().name() + ": " + e.getMessage());
        }
        next++;
        if (old != null) drop(old);
        JsonObject savedBefore = spec.name() == null ? null : unloaded.stream().filter(u -> spec.name().equals(savedName(u))).findFirst().orElse(null);
        boolean replacedSaved = savedBefore != null && unloaded.remove(savedBefore);
        rules.put(rule.id, rule);
        LOG.info("GM: rule #{} on {}{}", rule.id, spec.event().name(), spec.code() == null ? "" : ", script:\n" + spec.code());
        if (undoLog != null && !loading) {
            undoLog.record("added", rule.id, spec.name(), spec.params(), old != null ? old.spec.params() : null, savedBefore);
        }
        if (spec.persist() || old != null && old.spec.persist() || replacedSaved) save();
        return rule.describe();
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
        else throw RpcException.badRequest("rule.remove: id or name");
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
        if (rule == null) throw RpcException.notFound("No such rule; the list is in rules");
        drop(rule);
        if (undoLog != null) undoLog.record("removed", rule.id, rule.spec.name(), rule.spec.params(), null, null);
        if (rule.spec.persist()) save();
        JsonObject out = new JsonObject();
        out.addProperty("removed", rule.id);
        return out;
    }

    /** What {@link #takeBack} found. */
    enum Back { DONE, GONE, CHANGED }

    /**
     * Undo of an add (E5.2, server thread): removes rule {@code id} (this run) or the rule named {@code name} while it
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
     * Undo of a remove (E5.2, server thread): adds the rule back from its saved spec, with its own creator and expiry
     * (parsed as a saved rule). Null when it is back, else why not: its name is taken, it expired, or it no longer
     * parses here (scripts off, an event gone).
     */
    String putBack(JsonObject spec) {
        String name = ua.zentix.almighty.platform.JsonFields.string(spec, "name");
        if (name != null && (byName(name) != null || unloaded.stream().anyMatch(u -> name.equals(savedName(u))))) return "its name is taken now";
        long now = clockMillis.getAsLong();
        try {
            if (spec.has("expires") && spec.get("expires").getAsLong() <= now) return "it has expired";
            add(saved(spec.deepCopy(), now));
            return null;
        } catch (RpcException | RuntimeException e) {
            // A saved rule that no longer loads here (scripts off, an event gone) stays saved, unloaded, as at startup.
            if (spec.has("persist") && spec.get("persist").isJsonPrimitive() && spec.get("persist").getAsBoolean()) {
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
     * Undo of the removal of a saved rule that did not load (E5.2): it goes back to the unloaded list as it was (an
     * imported rule's never-run marker included), never live. Null when it is back, else why not.
     */
    String putBackUnloaded(JsonObject entry) {
        String name = savedName(entry);
        if (name != null && (byName(name) != null || unloaded.stream().anyMatch(u -> name.equals(savedName(u))))) return "its name is taken now";
        if (unloaded.stream().anyMatch(u -> u.equals(entry))) return null;
        unloaded.add(entry.deepCopy());
        save();
        return null;
    }

    /** Whether a live rule holds exactly {@code spec} (as saved: creator and expiry included). */
    boolean isLive(JsonObject spec) {
        return live(spec) != null;
    }

    /** The live rule holding exactly {@code spec}, or null. */
    private Rule live(JsonObject spec) {
        for (Rule r : rules.values()) {
            if (r.spec.params().equals(spec)) return r;
        }
        return null;
    }

    /**
     * G22 (principle 7): the live rules whose actions cancel an event, as {@code [rule, event, creator]}: what can stop a
     * player here, for {@code /almighty whoami}. A script rule that cancels by its own code is not known here. Server thread.
     */
    public List<String[]> cancelling() {
        List<String[]> out = new java.util.ArrayList<>();
        for (Rule r : rules.values()) {
            if (r.off != null || r.spec.decl() == null || !r.spec.decl().cancels()) continue;
            out.add(new String[] {r.spec.name() != null ? r.spec.name() : "#" + r.id, r.spec.event().name(), r.spec.creator().describe()});
        }
        return out;
    }

    public JsonArray describe() {
        JsonArray out = new JsonArray();
        for (Rule r : rules.values()) out.add(r.describe());
        for (JsonObject u : unloaded) {
            JsonObject d = new JsonObject();
            if (savedName(u) != null) d.addProperty("name", savedName(u));
            d.addProperty("state", "unloaded");
            d.add("error", u.get("error"));
            d.add("spec", u.get("spec"));
            out.add(d);
        }
        return out;
    }

    /** Saved rules for this world (server startup, server thread): failures go to feed and log; other rules still load. */
    public void load() {
        if (!Files.isRegularFile(store)) return;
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
                    // Imported from another server whose creator agent has no token here (E4.4): kept, never run.
                    if (e.isJsonObject() && e.getAsJsonObject().get("unloaded") instanceof com.google.gson.JsonPrimitive why) {
                        throw new IllegalStateException(why.getAsString());
                    }
                    Spec spec = saved(e.getAsJsonObject(), clockMillis.getAsLong());
                    add(spec);
                } catch (RpcException | RuntimeException ex) {
                    LOG.warn("Saved rule did not load: {}: {}", e, ex.getMessage());
                    JsonObject d = new JsonObject();
                    d.add("spec", e);
                    d.addProperty("error", ex.getMessage());
                    streams.append("system", ua.zentix.almighty.stream.Streams.Source.SERVER, ua.zentix.almighty.GmServer.typed("rule.error", d));
                    if (e.isJsonObject()) unloaded.add(d.deepCopy());
                }
            }
        } finally {
            loading = false;
        }
    }

    /** Server shutdown: remove rules from the bus (static, so it outlives singleplayer worlds). */
    public void stop() {
        for (Rule r : List.copyOf(rules.values())) r.unlisten();
        rules.clear();
    }

    private Rule byName(String name) {
        for (Rule r : rules.values()) {
            if (name.equals(r.spec.name())) return r;
        }
        return null;
    }

    private void drop(Rule rule) {
        rule.unlisten();
        rule.driven.clear();
        rules.remove(rule.id);
    }

    private static String savedName(JsonObject unloaded) {
        return ua.zentix.almighty.platform.JsonFields.string(unloaded.getAsJsonObject("spec"), "name");
    }

    private void save() {
        if (loading) return;
        JsonArray list = new JsonArray();
        for (Rule r : rules.values()) {
            if (r.spec.persist()) list.add(r.spec.params());
        }
        for (JsonObject u : unloaded) list.add(u.get("spec"));
        JsonObject root = new JsonObject();
        root.add("rules", list);
        String text = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
        // Through the world's document store (atomic, history kept), but without a file pointer: rules are lever state,
        // undone by the action's inverse (RuleUndo, ADR-5), so restoring the file too would undo twice.
        ua.zentix.almighty.documents.DocumentStore.unrecorded(() -> {
            try {
                ua.zentix.almighty.documents.DocumentStore.at(store.toAbsolutePath().getParent()).save(store.getFileName().toString(), text);
            } catch (IOException | ua.zentix.almighty.documents.DocumentStore.Invalid | ua.zentix.almighty.documents.DocumentStore.Conflict e) {
                LOG.error("GM rules could not be saved to {}", store, e);
            }
        });
    }

    /** One rule: subscription, counters, budget. Fields are server-thread only. */
    private final class Rule {
        final long id;
        final Spec spec;
        final ScriptApi api;
        Object listener;
        String off;
        long fired, emitted, errors;
        int errorsInRow;

        long lastRun = Long.MIN_VALUE;
        /** Counting-window starts (tick number; one window before zero until the first) and error feed reporting. */
        long timeTick = -WINDOW, timeNanos, emitTick = -WINDOW, lastErrorTick = -WINDOW;
        int windowEmits;
        boolean running, warm;
        volatile boolean wrongThread;
        /**
         * Bots controlled by the rule script ({@code act}, {@code send}): disabling the rule stops them.
         * Exhausting {@code limit} is planned completion: a started program continues and timed keys release themselves.
         */
        final Set<Bot> driven = Collections.newSetFromMap(new IdentityHashMap<>());

        Rule(long id, Spec spec) {
            this.id = id;
            this.spec = spec;
            this.api = new ScriptApi(server, true, this::emit);
        }

        void listen() {
            listener = bus.subscribe(spec.event(), spec.priority(), spec.canceled(), this::fire);
        }

        void unlisten() {
            if (listener != null) bus.unsubscribe(listener);
            listener = null;
            if (spec.script() != null) spec.script().close();
        }

        void fire(Object event) {
            if (off != null || running) return;
            // Pause of all (hard rule 2, E0.8): scripts stop, and so does every rule an agent made, an owner-floor agent's
            // too; only the console's and internal rules (no agent) keep running.
            if (paused.getAsBoolean() && (spec.script() != null || spec.creator().agent() != null)) return;
            // One agent paused: its rules stop too (the console's and internal rules have no agent).
            if (spec.creator().agent() != null && agentPaused.test(spec.creator().agent())) return;
            // Its scope paused (scope pause): skipped until resume.
            if (scopePaused.test(spec.creator().scope())) return;
            if (!server.isSameThread()) {
                if (!wrongThread) {
                    wrongThread = true;
                    String thread = Thread.currentThread().getName();
                    server.execute(() -> turnOff("the event fired outside the server thread (" + thread + "); rules run only on the server thread"));
                }
                return;
            }
            // Lagging (on a world deciding by effect): rules made below the owner wait until the server catches up (F9).
            if (lagging.getAsBoolean() && !ownerMade()) return;
            long tick = server.getTickCount();
            if (spec.every() > 0 && lastRun != Long.MIN_VALUE && tick - lastRun < spec.every()) return;
            if (spec.expires() > 0 && clockMillis.getAsLong() >= spec.expires()) {
                end("expired (made for " + spec.creator().describe() + "; ttl_hours)");
                return;
            }
            if (tick - timeTick >= WINDOW) {
                timeTick = tick;
                timeNanos = 0;
            }
            // Everything from here counts toward the budget, a non-matching condition too.
            long start = System.nanoTime();
            // Bound to its creator (plan 4.12): the creator's rights, asked again at most once a second.
            if (!ownerMade()) {
                String lost = creatorLacks(tick);
                if (lost != null) {
                    turnOff(spec.creator().describe() + " may no longer have this rule: " + lost);
                    return;
                }
            }
            // Players' private messages (and /gm, /almighty) never reach a rule without a script: its output would
            // put their text in the feed, which the feed itself never shows (FeedListeners.privateCommand).
            // A script alone is the owner's code; any other action (emit, say, command) could carry the text out.
            if (spec.script() == null || spec.decl().needsFields()) {
                String command = bus.command(event);
                if (command != null && ua.zentix.almighty.feed.FeedListeners.privateCommand(server, command)) return;
            }
            JsonObject fields = null;
            if (spec.decl() != null && !spec.decl().when().isEmpty()) {
                fields = Json.fields(event);
                if (!Declarative.matches(spec.decl().when(), fields)) {
                    if (warm) timeNanos += System.nanoTime() - start;
                    warm = true;
                    if (timeNanos > spec.budgetMs() * 1e6 * WINDOW) {
                        turnOff(String.format(Locale.ROOT, "%.1f ms over %d ticks with a budget of %.1f ms per tick (budget_ms)", timeNanos / 1e6, WINDOW, spec.budgetMs()));
                    }
                    return;
                }
            }
            lastRun = tick;
            running = true;
            // Every fire records into the rule's journal change (E3.5): a script's writes are undoable too.
            Declarative.Creator creator = spec.creator();
            String label = label();
            try {
                if (spec.decl() != null) {
                    // A script alone reads no fields: they are not built for it (they cost the rule's budget).
                    JsonObject f = fields != null ? fields : spec.decl().needsFields() ? Json.fields(event) : null;
                    guard.recorded(creator, label, () -> {
                        act(event, f, tick);
                        return null;
                    });
                } else {
                    emit(Json.fields(event));
                }
            } finally {
                running = false;
                long used = System.nanoTime() - start;
                if (warm) timeNanos += used;
                if (spec.creator().scope() != null) spent.accept(spec.creator().scope(), used);
                warm = true;
                fired++;
            }
            if (off != null) return;
            if (timeNanos > spec.budgetMs() * 1e6 * WINDOW) {
                turnOff(String.format(Locale.ROOT, "%.1f ms over %d ticks with a budget of %.1f ms per tick (budget_ms)", timeNanos / 1e6, WINDOW, spec.budgetMs()));
            } else if (spec.limit() > 0 && fired >= spec.limit()) {
                end("limit = " + spec.limit() + " reached");
            }
        }

        long checkedTick = -WINDOW, checkedChanges = -1;
        String lacking;
        boolean ownerChecked, owner;

        /** Whether the rule's creator is the owner now (asked once a second with the rights). */
        private boolean ownerMade() {
            if (spec.creator().agent() == null) return true;
            long tick = server.getTickCount();
            if (!ownerChecked || tick - checkedTick >= WINDOW || checkedChanges != ua.zentix.almighty.policy.Policies.CHANGES.get()) creatorLacks(tick);
            return owner;
        }

        /**
         * The creator's rights for this rule, cached for one second or until the policy or a role changes (permission
         * lookups are not free per event; a permission plugin's change is seen within a second).
         */
        private String creatorLacks(long tick) {
            long changes = ua.zentix.almighty.policy.Policies.CHANGES.get();
            if (ownerChecked && tick - checkedTick < WINDOW && checkedChanges == changes) return lacking;
            checkedTick = tick;
            checkedChanges = changes;
            ownerChecked = true;
            owner = guard.owner(spec.creator());
            if (owner) return lacking = null;
            lacking = guard.lacks(spec.creator(), spec.script() != null ? ua.zentix.almighty.policy.Node.ENGINE : ua.zentix.almighty.policy.Node.RULES);
            if (lacking == null && spec.decl() != null && spec.decl().commands()) lacking = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.COMMAND);
            if (lacking == null && spec.writesFields()) lacking = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS);
            return lacking;
        }

        /** A planned end (limit, expiry): removed from the list and the file. */
        private void end(String reason) {
            drop(this);
            JsonObject d = who();
            d.addProperty("reason", reason);
            post("system", "rule.off", d);
            // Bookkeeping, not the act of the call that happened to make it fire: history, no change pointer and no rule
            // action recorded (E4.3, E5.2), so undoing that call never brings an ended rule back.
            if (spec.persist()) save();
        }

        /** Declarative actions, in order; a refused or failed action is a rule error (10 in a row turn it off). */
        private void act(Object event, JsonObject fields, long tick) {
            Declarative.Creator c = spec.creator();
            Declarative.Action current = null;
            try {
                for (Declarative.Action a : spec.decl().then()) {
                    current = a;
                    switch (a.kind()) {
                        case "cancel" -> {
                            if (!bus.cancellable(event)) throw new IllegalStateException(spec.event().name() + " cannot be canceled");
                            String why = guard.cancel(c, event);
                            if (why != null) throw new IllegalStateException("not canceled: " + why);
                            bus.cancel(event);
                            guard.canceled(c, event, spec.name() != null ? spec.name() : "#" + id);
                        }
                        case "emit" -> emit(fields);
                        case "say" -> guard.say(c, spec.name() != null ? spec.name() : "#" + id, Declarative.fill(a.text(), fields, false),
                                a.to() == null ? null : Declarative.fill(a.to(), fields, true), a.style());
                        case "command" -> guard.command(c, event, Declarative.fill(a.text(), fields, true), spec.name() != null ? spec.name() : "#" + id);
                        case "wake" -> {
                            // A wake is a model turn the owner pays for: past the hour's budget the rule turns off (E5.4).
                            int perHour = wakesPerHour();
                            long now = clockMillis.getAsLong();
                            WakeBudget wakeBudget = wakeBudget();
                            if (!wakeBudget.take(now, perHour)) {
                                turnOff("wake_budget: more than " + perHour + " wakes in an hour (wakes_per_hour)");
                                return;
                            }
                            guard.wake(c, spec.name() != null ? spec.name() : "#" + id, Declarative.fill(a.text(), fields, false),
                                    Declarative.key(fields), fields, wakeBudget.used(now), perHour);
                        }
                        case "script" -> {
                            // Its own Java edits are not recorded (undo reverts what the GM's own operations recorded:
                            // its commands are): the rule's change is partial.
                            ua.zentix.almighty.audit.Journal.Change ran = ua.zentix.almighty.audit.Journal.current();
                            if (ran != null) ran.scripted();
                            // A failed run is the rule's error (its line, a timeout); the actions after it do not run.
                            if (!script(event, tick)) return;
                        }
                        default -> throw new IllegalStateException("unknown action " + a.kind());
                    }
                    if (off != null) return;
                }
                errorsInRow = 0;
            } catch (RpcException e) {
                // A refusal for the creator's rights turns the rule off, but only for a command without fields: one with
                // fields may be refused for what a fire filled in (another player triggered it), which is an error.
                if (e.details().has(Guard.TURNS_OFF) && current != null && !Declarative.hasFields(current.text())) {
                    turnOff(spec.creator().describe() + " may no longer have this rule: " + e.getMessage());
                } else {
                    error(e.getMessage(), 0, false, tick);
                }
            } catch (Declarative.Unsafe | RuntimeException e) {
                error(e.getMessage(), 0, false, tick);
            }
        }

        /**
         * This rule's wakes over the last hour, kept by name and creator (E5.4): a rule added again under its name
         * keeps the count (else re-adding would reset the budget); an unnamed rule's by its id.
         */
        private WakeBudget wakeBudget() {
            Declarative.Creator c = spec.creator();
            String key = (spec.name() != null ? spec.name() : "#" + id) + "|" + c.agent() + "|" + c.player();
            return wakeBudgets.computeIfAbsent(key, k -> new WakeBudget());
        }

        /** The owner's wakes an hour, or the rule's own when it asked for fewer (E5.4). */
        private int wakesPerHour() {
            int owner = GmConfig.RULE_WAKES_PER_HOUR.get();
            JsonElement own = spec.params().get("wakes_per_hour");
            return own != null && own.isJsonPrimitive() ? Math.min(owner, own.getAsInt()) : owner;
        }

        /** The rule's script as an action (E5.1), with the bots it drives; false after a failed run (reported). */
        private boolean script(Object event, long tick) {
            // Do not retain a departed bot (a new login is a different object) until the rule ends.
            driven.removeIf(b -> !b.online());
            Set<Bot> outer = Bot.driving(driven);
            Scripts.Result r;
            try {
                r = Scripts.run(spec.script(), Map.of("event", event, "server", server, "gm", api, "state", state, "rule", id));
            } finally {
                Bot.driving(outer);
                // If disabled mid-run (feed overflow), also stop bots the script began controlling afterward.
                if (off != null) stopDriven(off);
            }
            if (!r.ok()) error(r.message(), r.line(), r.timedOut(), tick);
            return r.ok();
        }

        private void error(String message, int line, boolean timedOut, long tick) {
            errors++;
            errorsInRow++;
            if (errorsInRow >= ERRORS_OFF) {
                turnOff(ERRORS_OFF + " errors in a row, last: " + message + (line > 0 ? " (line " + line + ")" : ""));
                return;
            }
            // The first run may spend its deadline linking Groovy calls: its abort is an error; the second disables the rule.
            if (timedOut && warm) {
                turnOff(message + " (budget_ms)");
                return;
            }
            // Report an error to the feed at most once per second: frequent events can produce hundreds.
            if (tick - lastErrorTick < WINDOW) return;
            lastErrorTick = tick;
            JsonObject d = who();
            d.addProperty("error", message);
            if (line > 0) d.addProperty("line", line);
            d.addProperty("errors", errors);
            post("system", "rule.error", d);
        }

        void emit(JsonElement data) {
            long tick = server.getTickCount();
            if (tick - emitTick >= WINDOW) {
                emitTick = tick;
                windowEmits = 0;
            }
            if (++windowEmits > EMITS_PER_SECOND) {
                if (off == null) turnOff("more than " + EMITS_PER_SECOND + " feed entries in " + WINDOW + " ticks: narrow the condition or set every");
                return;
            }
            emitted++;
            JsonObject d = who();
            d.add("data", data);
            post("game/emit", "emit", d);
        }

        /** Disable: unsubscribe from the bus, keep in the list with a reason (visible in rules); a persisted rule loads on restart. */
        void turnOff(String reason) {
            if (off != null) return;
            off = reason;
            if (listener != null) bus.unsubscribe(listener);
            listener = null;
            LOG.warn("GM rule #{} turned off: {}", id, reason);
            JsonObject d = who();
            d.addProperty("reason", reason);
            JsonArray stopped = stopDriven(reason);
            if (!stopped.isEmpty()) d.add("bots_stopped", stopped);
            post("system", "rule.off", d);
        }

        /** Dead man's switch: autopilot bots release the last input (otherwise nose-down control sends an aircraft into the sea). */
        private JsonArray stopDriven(String reason) {
            JsonArray stopped = new JsonArray();
            for (Bot bot : driven) {
                if (!bot.online()) continue;
                bot.stop("rule " + (spec.name() != null ? "\"" + spec.name() + "\"" : "#" + id) + " turned off: " + reason);
                stopped.add(bot.name());
            }
            driven.clear();
            return stopped;
        }

        /** An event of this rule on {@code stream}, its source the rule (C3). */
        void post(String stream, String type, JsonObject d) {
            streams.append(stream, ua.zentix.almighty.stream.Streams.Source.rule(spec.name() != null ? spec.name() : "#" + id), ua.zentix.almighty.GmServer.typed(type, d));
        }

        JsonObject who() {
            JsonObject d = new JsonObject();
            d.addProperty("rule", id);
            if (spec.name() != null) d.addProperty("name", spec.name());
            return d;
        }

        /** Its name, else {@code #id}. */
        String label() {
            return spec.name() != null ? spec.name() : "#" + id;
        }

        JsonObject describe() {
            JsonObject out = who();
            if (spec.creator().scope() != null) out.addProperty("scope", spec.creator().scope());
            out.addProperty("event", spec.event().name());
            out.addProperty("mod", spec.event().mod());
            out.addProperty("state", off == null ? "on" : "off");
            if (off != null) out.addProperty("reason", off);
            out.addProperty("script", spec.code() != null);
            if (spec.decl() != null) {
                out.add("when", spec.params().get("when"));
                out.add("then", spec.params().get("then"));
            }
            if (spec.creator().agent() != null) out.addProperty("for", spec.creator().describe());
            if (spec.expires() > 0) out.addProperty("expires", java.time.Instant.ofEpochMilli(spec.expires()).toString());
            if (spec.every() > 0) out.addProperty("every", spec.every());
            if (spec.limit() > 0) out.addProperty("limit", spec.limit());
            out.addProperty("priority", spec.priority().name().toLowerCase(Locale.ROOT));
            if (spec.canceled()) out.addProperty("canceled", true);
            out.addProperty("budget_ms", spec.budgetMs());
            if (spec.persist()) out.addProperty("persist", true);
            out.addProperty("fired", fired);
            out.addProperty("emitted", emitted);
            out.addProperty("errors", errors);
            return out;
        }
    }
}
