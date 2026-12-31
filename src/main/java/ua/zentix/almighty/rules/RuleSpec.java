package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.script.Scripts;

import java.util.ArrayList;
import java.util.List;

/**
 * A parsed rule: its parameters as kept (for persistence and undo), its trigger, actions and limits, who made it and
 * when it expires; {@code file} names the owner's rule file it came from (null: made by a call). Made off the server thread,
 * its scripts compiled, without a look at the world; {@link Rules#add} makes it live.
 */
public record RuleSpec(JsonObject params, Trigger trigger, String name, int every, long limit, int priority, double budgetMs,
                       Keep keep, boolean claim, Declarative.Decl decl, Declarative.Creator creator, long expires, String file) {
    /** Priorities a rule may give itself; the owner's default route is -1000. */
    static final int MAX_PRIORITY = 100_000;
    /** What to tell of a {@code script} beside the steps. */
    public static final String SCRIPT = "script: a script is a step of then, [{\"script\": \"…\"}]; where it stood beside then it ran last";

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

    /**
     * Whether a rule of mind {@code mind} with these parameters only wakes that mind, once: at one moment
     * ({@code clock:at}) it hands it a note, and nothing else. It reaches nobody and reads nothing, so it needs only
     * {@code rules.timer}; one that comes again and again is a rule, since each time costs a turn.
     */
    public static boolean timer(JsonObject params, String mind) {
        String on = ua.zentix.almighty.platform.JsonFields.string(params, "on");
        if (mind == null || on == null || !on.strip().toLowerCase(java.util.Locale.ROOT).startsWith("clock:at")) return false;
        for (String k : List.of("script", "files", "claim")) {
            if (params.has(k) && !params.get(k).isJsonNull() && !params.get(k).equals(new com.google.gson.JsonPrimitive(false))) return false;
        }
        JsonElement then = params.get("then");
        List<JsonElement> acts = then instanceof JsonArray a ? a.asList() : then == null ? List.of() : List.of(then);
        return acts.size() == 1 && acts.getFirst() instanceof JsonObject o && java.util.Set.of("deliver", "note").containsAll(o.keySet())
                && ("mind/" + mind).equalsIgnoreCase(ua.zentix.almighty.platform.JsonFields.string(o, "deliver"));
    }

    /** Whether it fires once, at a moment within its life: that fire is due however late the tick, or the server, comes to it. */
    boolean dueInTime() {
        return trigger instanceof Trigger.Clock c && c.schedule().once() && c.schedule().first(expires) <= expires;
    }

    /** Whether it is its maker's own {@link #timer(JsonObject, String)}. */
    boolean timer() {
        return timer(params, creator.mind());
    }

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

    /** Whether it rests until somebody sets {@code paused: false} ({@code rule.set}). */
    public boolean paused() {
        return params.get("paused") instanceof com.google.gson.JsonPrimitive p && p.isBoolean() && p.getAsBoolean();
    }

    /** The same rule, resting or not. */
    RuleSpec paused(boolean on) {
        JsonObject p = params.deepCopy();
        if (on) p.addProperty("paused", true);
        else p.remove("paused");
        return of(p, creator, expires);
    }

    /** Whether it runs or asks as a command does. */
    public boolean commands() {
        return decl.commands() || trigger instanceof Trigger.Becomes;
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
        if (trigger instanceof Trigger.Bus || trigger instanceof Trigger.Becomes) return true;
        if (!(trigger instanceof Trigger.Stream s)) return false;
        String p = s.pattern();
        int slash = p.indexOf('/');
        String kind = slash < 0 ? p : p.substring(0, slash);
        if (kind.indexOf('*') >= 0 || kind.equals("game") || kind.equals("chat")) return true;
        if (!kind.equals("player")) return false;
        return creator == null || creator.name() == null || !creator.name().equalsIgnoreCase(s.person() == null ? "" : s.person());
    }

    public void close() {
        for (Declarative.Action a : decl.actions()) if (a.script() != null) a.script().close();
    }

    /** TTL of a rule made below owner: at most the owner's default, 7 days ([defaults] rule_ttl_days_below_owner). */
    static long ttlMaxMs() {
        return ua.zentix.almighty.policy.PolicyNumbers.live(ua.zentix.almighty.policy.PolicyNumbers.Key.RULE_TTL_DAYS_BELOW_OWNER) * 24 * 3_600_000;
    }

    /** A rule the owner made (the console, scripts, an owner's request): no TTL unless asked. */
    public static RuleSpec parse(Args a) throws RpcException {
        return parse(a, Declarative.Creator.OWNER, true, System.currentTimeMillis());
    }

    /** A saved rule: its creator and expiry come from the file (written by this server). */
    static RuleSpec saved(JsonObject params, long now) throws RpcException {
        Declarative.Creator creator = Declarative.Creator.from(params.get("creator"));
        // Parsed as the owner would (no TTL computed, no TTL limit): the expiry is the file's, verbatim.
        RuleSpec s = parse(new Args(Declarative.today(params)), creator, true, now, true);
        long expires = params.has("expires") ? params.get("expires").getAsLong() : 0;
        s.params().remove("expires");
        if (expires > 0) s.params().addProperty("expires", expires);
        return s.of(s.params(), creator, expires);
    }

    /** The same rule under this name, which its saved form has too. */
    RuleSpec named(String name) {
        params.addProperty("name", name);
        return new RuleSpec(params, trigger, name, every, limit, priority, budgetMs, keep, claim, decl, creator, expires, file);
    }

    /** The same rule in another scope of its creator's. */
    public RuleSpec of(Declarative.Creator creator) {
        return of(params, creator, expires);
    }

    /** The same rule of another creator. */
    RuleSpec of(JsonObject params, Declarative.Creator creator, long expires) {
        return new RuleSpec(params, trigger, name, every, limit, priority, budgetMs, keep, claim, decl, creator, expires, file);
    }

    /**
     * Parse and compile on the bridge thread without accessing the world. {@code creator} and the expiry are set by
     * the server ({@code owner}: no TTL unless {@code ttl_hours}; below owner at most 7 days), never by parameters.
     */
    public static RuleSpec parse(Args a, Declarative.Creator creator, boolean owner, long now) throws RpcException {
        return parse(a, creator, owner, now, false);
    }

    /** {@code from} with some fields given anew ({@code a}: the whole of it). It lives no longer than it did, {@code lives}: its time was given anew too; {@code on}: so was what it reacts to. */
    public static RuleSpec changed(RuleSpec from, Args a, boolean owner, long now, boolean on, boolean lives) throws RpcException {
        // The cap may be lower than when it was made, and nobody gave it a time now.
        if (!lives) a.raw().remove("ttl_hours");
        RuleSpec to = parse(a, from.creator(), owner, now, false, !on);
        if (lives) return to;
        long expires = to.expires() == 0 ? from.expires() : from.expires() == 0 ? to.expires() : Math.min(from.expires(), to.expires());
        try {
            firesInTime(to.trigger(), now, expires, to.params());
        } catch (RpcException e) {
            to.close();
            throw e;
        }
        JsonObject p = to.params().deepCopy();
        if (from.params().has("ttl_hours")) p.add("ttl_hours", from.params().get("ttl_hours"));
        p.remove("expires");
        if (expires > 0) p.addProperty("expires", expires);
        return to.of(p, to.creator(), expires);
    }

    /** One moment after the rule's own end would never come. */
    private static void firesInTime(Trigger trigger, long now, long expires, JsonObject params) throws RpcException {
        if (expires > 0 && trigger instanceof Trigger.Clock c && c.schedule().once() && c.schedule().first(now) > expires) {
            throw RpcException.badRequest("on: " + params.get("on").getAsString() + " is after the rule's own end (" + java.time.Instant.ofEpochMilli(expires) + "): it would never fire");
        }
    }

    /** {@code saved}: from a file of rules, so a time that has passed is one it missed. */
    static RuleSpec parse(Args a, Declarative.Creator creator, boolean owner, long now, boolean saved) throws RpcException {
        return parse(a, creator, owner, now, saved, saved);
    }

    /** {@code kept}: {@code on} was given long ago, so its time may have passed. */
    private static RuleSpec parse(Args a, Declarative.Creator creator, boolean owner, long now, boolean saved, boolean kept) throws RpcException {
        if (a.has("script")) throw RpcException.badRequest(SCRIPT);
        JsonObject params = new JsonObject();
        for (String key : List.of("on", "name", "every", "limit", "priority", "budget_ms", "persist", "when", "then", "ttl_hours",
                "claim", "missed", "file", "files", "paused")) {
            if (a.has(key)) params.add(key, a.raw().get(key));
        }
        Trigger trigger = Trigger.parse(a.string("on"), a.string("missed", null), now,
                n -> ua.zentix.almighty.platform.Platform.get().events().resolve(n));
        params.addProperty("on", Trigger.text(trigger, a.string("on")));
        if (!kept && trigger instanceof Trigger.Clock c && c.schedule().once() && c.schedule().first(now) < now - Schedule.GRACE_MS) {
            throw RpcException.badRequest("on: " + params.get("on").getAsString() + " is in the past");
        }
        JsonElement then = a.raw().get("then");
        Declarative.Decl decl = Declarative.parse(a.raw().get("when"), then, a.raw().get("files"));
        if (!saved) NeverFires.check(trigger, decl, a.caller());
        if (decl.cancels() && !(trigger instanceof Trigger.Bus)) throw RpcException.badRequest("then: cancel and alter act on a loader event; " + params.get("on").getAsString() + " is not one");
        if (decl.asks() && !(trigger instanceof Trigger.Bus)) throw RpcException.badRequest("then: an if on a command is asked while a loader event happens; " + params.get("on").getAsString() + " is over by then: a call and an if on its answer say it");
        boolean claim = a.bool("claim", false);
        // One way to say it: a rule that goes on has no such field.
        if (!a.bool("paused", false)) params.remove("paused");
        if (claim && !(trigger instanceof Trigger.Stream s && s.pattern().startsWith("player/"))) {
            throw RpcException.badRequest("claim: takes people's lines, so on is player/<name>, player/{p} or player/*");
        }
        if (claim && decl.actions("deliver").size() > 1) {
            throw RpcException.badRequest("claim: one deliver hands the line on (a person's line has one taker)");
        }
        if (claim && decl.late().stream().anyMatch(x -> x.kind().equals("deliver"))) {
            throw RpcException.badRequest("claim: the deliver hands the line on as it is said: put it before the first wait, call or repeat");
        }
        double maxHours = ttlMaxMs() / 3_600_000.0;
        double ttlHours = a.number("ttl_hours", owner ? 0 : maxHours, 0, owner ? 1e6 : maxHours);
        if (!owner && ttlHours <= 0) ttlHours = maxHours;
        long expires = ttlHours > 0 ? now + (long) (ttlHours * 3_600_000) : 0;
        if (!saved) firesInTime(trigger, now, expires, params);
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
        if (!owner) budget = Math.min(budget, ua.zentix.almighty.policy.PolicyNumbers.liveDecimal(ua.zentix.almighty.policy.PolicyNumbers.Key.RULE_BUDGET_MS_BELOW_OWNER));
        String file = a.string("file", null);
        Keep keep = file != null ? Keep.RUN : Keep.of(a.raw());
        if (keep == Keep.SERVER && name == null) throw RpcException.badRequest("name: a rule kept for the server needs one, to be found and removed on any map");
        List<Scripts.Compiled> compiled = new ArrayList<>();
        ua.zentix.almighty.flow.Flow<Declarative.Action> program;
        try {
            double ms = budget;
            program = decl.then().map(act -> {
                if (!act.kind().equals("script")) return act;
                if (!GmConfig.SCRIPTS_ENABLED.get()) throw Scripts.disabled();
                if (act.text().length() > Scripts.MAX_SCRIPT) throw RpcException.badRequest("script: at most " + Scripts.MAX_SCRIPT / 1024 + " KB");
                try {
                    Scripts.Compiled one = Scripts.compile("rule", act.text(), runLimitMs(ms));
                    compiled.add(one);
                    return act.compiled(one);
                } catch (Scripts.CompileError e) {
                    throw RpcException.badRequest("Rule script failed to compile: " + e.getMessage());
                }
            });
        } catch (RpcException e) {
            compiled.forEach(Scripts.Compiled::close);
            throw e;
        }
        return new RuleSpec(params, trigger, name, every, limit, priority, budget, keep, claim,
                decl.with(program), creator, expires, file);
    }

    /** One-run deadline: the whole window's budget, at least 50 ms and at most 10 s. */
    static long runLimitMs(double budgetMs) {
        return Math.min(10_000, Math.max(50, (long) Math.ceil(budgetMs * Rules.WINDOW)));
    }
}
