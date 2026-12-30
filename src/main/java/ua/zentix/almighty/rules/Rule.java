package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.script.Json;
import ua.zentix.almighty.script.ScriptApi;
import ua.zentix.almighty.script.Scripts;
import ua.zentix.almighty.stream.Words;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * One live rule of {@link Rules}: its subscription (a loader event), counters, budget and state. A fire checks, in
 * order: off, pauses (all, its agent, its scope), the thread, {@code every}, expiry, the creator's rights (cached a
 * second), who may read a stream event, {@code when}; then runs {@code then} inside the rule's journal change. Fields
 * are server-thread only.
 */
final class Rule {
    private static final Logger LOG = LogUtils.getLogger();

    final Rules rules;
    final long id;
    private final String label;
    /** Its spec; replaced only by an adoption ({@link #adopt}), which changes its creator. Server thread. */
    RuleSpec spec;
    final ScriptApi api;
    Object listener;
    String off;
    long fired, emitted, errors;
    int errorsInRow;
    /** A clock rule's next fire time (epoch ms; -1: none left). */
    long nextFire = -1;

    long lastRun = Long.MIN_VALUE;
    /** Counting-window starts (tick number; one window before zero until the first) and error stream reporting. */
    long emitTick = -Rules.WINDOW, lastErrorTick = -Rules.WINDOW;
    /** Its {@code budget_ms} (an adoption keeps it). */
    private final TimeBudget time;
    /** An owner's file past its budget is told at most once per this many ticks (a minute). */
    static final long SLOW_EVERY = 1200;
    private long slowTick = -SLOW_EVERY;
    int windowEmits;
    boolean running;
    /** Asked its condition before, and which parts of its actions ran before: the first time of each is not timed. */
    private boolean asked;
    private final Set<Part> ran = java.util.EnumSet.noneOf(Part.class);
    /** Whether the run now going on is timed. */
    private boolean timed;
    volatile boolean wrongThread;
    /**
     * Bots controlled by the rule script ({@code act}, {@code send}): disabling the rule stops them.
     * Exhausting {@code limit} is planned completion: a started program continues and timed keys release themselves.
     */
    final Set<Bot> driven = Collections.newSetFromMap(new IdentityHashMap<>());

    Rule(Rules rules, long id, RuleSpec spec) {
        this.rules = rules;
        this.id = id;
        this.spec = spec;
        this.label = spec.name() != null ? spec.name() : "#" + id;
        this.time = new TimeBudget(spec.budgetMs());
        this.api = new ScriptApi(rules.server, true, this::emit, this::rests);
    }

    void listen() {
        if (spec.trigger() instanceof Trigger.Bus b) {
            listener = rules.bus.subscribe(b.event(), Rules.busPriority(spec.priority()), false, e -> fire(e, null, null, null));
        }
    }

    void unlisten() {
        if (listener != null) rules.bus.unsubscribe(listener);
        listener = null;
        spec.close();
    }

    /**
     * What a fire did: skipped (off, paused, every, rights, not readable), {@code when} did not hold, done (every action
     * ran), or failed (an action refused or errored: {@code nobody} and {@code error} say why). {@code delivery} and
     * {@code mind}: what its deliver of a claimed line made. {@code waits}: none of it is known yet, the rest of its actions
     * waits for its commands' names.
     */
    record Fired(boolean matched, boolean waits, boolean done, String delivery, String mind, String nobody, String error) {
        static final Fired SKIPPED = new Fired(false, false, false, null, null, null, null);
    }

    /** What the current fire's deliver made (a claimed line's delivery) and why one failed; reset at each fire. */
    private String delivery, deliveredTo, nobody, failure;

    /**
     * One fire: a loader {@code event} (its fields read when needed), or {@code fields} of a stream event, a time or a
     * tick count; {@code line}: the person's line this rule claims (null: a copy or no line). {@code late}: told what a
     * fire that {@link Fired#waits} did, once it did it.
     */
    Fired fire(Object event, JsonObject fields, LineClaims.Line line, Consumer<Fired> late) {
        if (off != null || running) return Fired.SKIPPED;
        Declarative.Creator creator = spec.creator();
        if (paused()) return Fired.SKIPPED;
        if (!rules.server.isSameThread()) {
            if (!wrongThread) {
                wrongThread = true;
                String thread = Thread.currentThread().getName();
                rules.server.execute(() -> turnOff("the event fired outside the server thread (" + thread + "); rules run only on the server thread"));
            }
            return Fired.SKIPPED;
        }
        if (event != null && ua.zentix.almighty.policy.Logins.atWork()) {
            for (var p : rules.bus.people(event)) if (!ua.zentix.almighty.policy.Logins.here(p)) return early(event, p);
        }
        long tick = rules.server.getTickCount();
        if (spec.every() > 0 && lastRun != Long.MIN_VALUE && tick - lastRun < spec.every()) return Fired.SKIPPED;
        if (spec.expires() > 0 && rules.clockMillis.getAsLong() >= spec.expires()) {
            ranOut("expired (made for " + creator.describe() + "; ttl_hours)");
            return Fired.SKIPPED;
        }
        time.window(tick);
        // Everything from here counts toward the budget, a non-matching condition too.
        TimeBudget.Start start = TimeBudget.Start.now();
        // Bound to its creator: the creator's rights, asked again at most once a second.
        if (!ownerMade()) {
            if (!mayStill(tick)) return Fired.SKIPPED;
            // A stream event only as the creator could read it with events.
            if (event == null && fields != null && fields.has("stream") && !rules.guard.reads(creator, fields, spec.claim())) return Fired.SKIPPED;
        } else if (heldFor != null && !heldSticky) {
            // The owner's again: the right is back, whether or not this fire's commands still wait for them.
            unhold();
        }
        if (event != null && !spec.decl().codeAlone()) {
            // A command the game master may not know of (TypedCommand) never reaches a rule through a loader's command
            // event; a script alone is the owner's code. What the rule reads of any other is Json.fields.
            var command = rules.bus.command(event);
            if (command != null && ua.zentix.almighty.feed.TypedCommand.readable(command.source(), command.text()) == null) return Fired.SKIPPED;
        }
        JsonObject seen = null;
        String unread = null, brief = null;
        try {
            seen = event != null ? seen(event) : sees(fields) ? fields : null;
        } catch (RpcException | Declarative.Unsafe | RuntimeException e) {
            unread = String.valueOf(e.getMessage());
            brief = quotes(e);
        }
        if (seen == null) {
            if (asked) time.charge(start, false);
            asked = true;
            if (unread != null) {
                delivery = deliveredTo = nobody = null;
                failure = unread;
                lastRun = tick;
                error(unread, brief, 0, false, tick);
            }
            if (off == null) overBudget(tick);
            return unread == null ? Fired.SKIPPED : fired(false);
        }
        lastRun = tick;
        JsonObject args = seen;
        CompletableFuture<?> waits = waits(args);
        boolean ok = run(event, args, line, tick, waits == null ? Part.ALL : Part.NOW, start);
        fired++;
        // What must happen within the event did; everything else, and what the rule says of it, once the names are known.
        boolean later = waits != null && ok;
        if (later) waits.whenCompleteAsync((v, e) -> goOn(event, args, line, e, late), rules.server);
        else if (ok && heldFor != null) unhold();
        Fired out = later ? new Fired(true, true, false, null, null, null, null) : fired(ok);
        if (off != null) return out;
        if (!overBudget(tick) && spec.limit() > 0 && fired >= spec.limit()) ranOut("limit = " + spec.limit() + " reached");
        return out;
    }

    /**
     * A loader event's fields when {@code when} holds for it, else null. An event may come many times a tick and mostly about
     * something else, so the conditions are asked of the properties they name, and the rest is read only for a fire that
     * fills something from it.
     */
    private JsonObject seen(Object event) throws RpcException, Declarative.Unsafe {
        Declarative.Decl d = spec.decl();
        JsonObject f = d.asked().isEmpty() ? new JsonObject() : Json.fields(event, d::asks);
        if (!Declarative.matches(d.whenEvent(), f)) return null;
        if (d.fills()) f = Json.fields(event);
        return filesHold(f) ? f : null;
    }

    /**
     * Whether {@code when} holds for {@code f}, the event's fields, to which the rule's files are added as {@code files}. They
     * are read only once the conditions on the event itself hold: a rule on a frequent event reads for those it is about,
     * and at most once a second, however many of them come ({@link #files}).
     */
    boolean sees(JsonObject f) throws RpcException, Declarative.Unsafe {
        return Declarative.matches(spec.decl().whenEvent(), f) && filesHold(f);
    }

    private boolean filesHold(JsonObject f) throws RpcException, Declarative.Unsafe {
        Declarative.Decl d = spec.decl();
        if (d.files().isEmpty()) return true;
        Map<String, String> paths = new java.util.LinkedHashMap<>();
        for (var e : d.files().entrySet()) paths.put(e.getKey(), Declarative.fill(e.getValue(), f, true));
        Files files = this.files.get(paths);
        if (files == null || stale(files)) this.files.put(paths, files = files(paths));
        if (files.failed() instanceof RpcException e) throw e;
        if (files.failed() instanceof RuntimeException e) throw e;
        f.add(Declarative.FILES, files.read().get(Declarative.FILES));
        return files.holds();
    }

    /** What the rule's files held ({@code files}, as its conditions see it) and whether its conditions on them hold, or why they could not be read. */
    private record Files(JsonObject read, boolean holds, Exception failed, List<String> paths, long version, long policy, long tick) {}

    /**
     * What it read, by the paths a fire filled in: a file may be long (milliseconds to read) and
     * its event frequent. Kept until one of those files or the policy changes, else for a second, as the creator's rights are
     * ({@link #creatorLacks}): only what passes the file tool by (an edit on the disk, an import, the undo of a change) waits
     * for that. A guard past its budget keeps it for the whole second, as nothing else holds down what it reads.
     */
    private final Map<Map<String, String>, Files> files = new java.util.HashMap<>();
    /** When a guard was last past its budget. */
    private long pastTick = -Rules.WINDOW;

    private boolean stale(Files f) {
        long tick = rules.server.getTickCount();
        if (tick - f.tick() >= Rules.WINDOW) return true;
        return tick - pastTick >= Rules.WINDOW && (f.version() != version(f.paths()) || f.policy() != ua.zentix.almighty.policy.Policies.CHANGES.get());
    }

    private long version(List<String> paths) {
        long sum = 0;
        for (String p : paths) sum += rules.guard.fileVersion(p);
        return sum;
    }

    /** Each tick: nothing stale stays in memory, a purged file's text above all. */
    void forgetStaleFiles() {
        if (!files.isEmpty()) files.values().removeIf(this::stale);
    }

    private Files files(Map<String, String> paths) {
        JsonObject read = new JsonObject(), whole = new JsonObject();
        // Before the read: a write in between is seen as one after it.
        List<String> names = new ArrayList<>();
        for (String p : paths.values()) {
            try {
                names.add(ua.zentix.almighty.documents.FileTree.clean(p, false));
            } catch (RpcException noPath) {
                // The read says so.
            }
        }
        long version = version(names), policy = ua.zentix.almighty.policy.Policies.CHANGES.get(), tick = rules.server.getTickCount();
        try {
            for (var e : paths.entrySet()) read.add(e.getKey(), Declarative.content(e.getValue(), rules.guard.read(spec.creator(), e.getValue())));
        } catch (RpcException | RuntimeException e) {
            return new Files(null, false, e, names, version, policy, tick);
        }
        whole.add(Declarative.FILES, read);
        return new Files(whole, Declarative.matches(spec.decl().whenFiles(), whole), null, names, version, policy, tick);
    }

    /** The {@link #error} brief of a failed {@link #sees}: a refusal and an unsafe field name only plain names, any other error may quote what a file holds. */
    private static String quotes(Exception e) {
        return e instanceof RpcException || e instanceof Declarative.Unsafe ? null : e.getClass().getSimpleName();
    }

    /**
     * An event of a player who has not logged in ({@code policy/Logins}) is none for a rule, a script's too: it would act for
     * a stranger under somebody's name. The event of a join waits for the login. A plain cancel stops the act all the same,
     * and nobody is told: a rule that protects something has no way round it.
     */
    private Fired early(Object event, net.minecraft.server.level.ServerPlayer p) {
        if (rules.bus.joins(event)) {
            ua.zentix.almighty.policy.Logins.whenHere(p, () -> {
                // It may have been removed meanwhile.
                if (rules.has(id)) fire(event, null, null, null);
            });
        } else if (spec.decl().cancels() && rules.bus.cancellable(event)) {
            // Within its budget as any fire: the condition may read files, and whoever sends this event may send many.
            long tick = rules.server.getTickCount();
            time.window(tick);
            TimeBudget.Start start = TimeBudget.Start.now();
            try {
                if (seen(event) != null && rules.guard.cancel(spec.creator(), event) == null) rules.bus.cancel(event);
            } catch (RpcException | Declarative.Unsafe | RuntimeException e) {
                error(e.getMessage(), quotes(e), 0, false, tick);
            }
            if (asked) time.charge(start, false);
            asked = true;
            if (off == null) overBudget(tick);
        }
        return Fired.SKIPPED;
    }

    /**
     * What the last run did. A line handed on is taken, even when a later action failed (reported as the rule's error): the
     * next claimer must not get it too (exactly one taker).
     */
    private Fired fired(boolean ok) {
        return new Fired(true, false, ok || delivery != null, delivery, deliveredTo, ok ? null : nobody, ok ? null : failure);
    }

    /** Which of its actions a fire runs: all, or, when it waits for names, first what {@link #now} says and then the rest. */
    private enum Part { ALL, NOW, REST }

    /** Whether an action works only within a loader's event: stopping it, and a script, which may stop or change it. */
    private static boolean now(Declarative.Action a, Object event) {
        return a.kind().equals("cancel") || event != null && a.kind().equals("script");
    }

    /** What this fire has to know before its commands are decided ({@link Guard#waits}); null: nothing. */
    private CompletableFuture<?> waits(JsonObject fields) {
        if (!spec.decl().commands()) return null;
        List<String> commands = new ArrayList<>();
        try {
            for (Declarative.Action a : spec.decl().actions("command")) commands.add(Declarative.fill(a.text(), fields, true));
        } catch (Declarative.Unsafe | RuntimeException e) {
            // Its action says so when it runs.
            return null;
        }
        return rules.guard.waits(spec.creator(), commands);
    }

    /** {@code part} of the fire's actions, recorded into the rule's journal change and timed from {@code start}. */
    private boolean run(Object event, JsonObject args, LineClaims.Line line, long tick, Part part, TimeBudget.Start start) {
        running = true;
        // The first run links Groovy's calls, however often the condition was asked before it.
        timed = !ran.add(part);
        delivery = deliveredTo = nobody = failure = null;
        try {
            // Every fire records into the rule's journal change: a script's writes are undoable too.
            return rules.guard.recorded(spec.creator(), label(), () -> act(event, args, line, tick, part));
        } finally {
            running = false;
            if (timed) time.charge(start, true);
            if (spec.creator().scope() != null) rules.spent.accept(spec.creator().scope(), start.held());
        }
    }

    /**
     * A fire that waited goes on (server thread): the rest of its actions, decided now, unless the rule may no longer act or
     * what it waited for failed ({@code e}). Then the act it stopped is only stopped.
     */
    private void goOn(Object event, JsonObject args, LineClaims.Line line, Throwable e, Consumer<Fired> late) {
        TimeBudget.Start start = TimeBudget.Start.now();
        long tick = rules.server.getTickCount();
        time.window(tick);
        String rests = rests();
        boolean ok = false;
        if (rests == null && e == null) {
            ok = run(event, args, line, tick, Part.REST, start);
            if (ok && heldFor != null && rules.has(id)) unhold();
        } else {
            delivery = deliveredTo = nobody = null;
            failure = rests != null ? rests : (e instanceof CompletionException && e.getCause() != null ? e.getCause() : e).getMessage();
            if (spec.decl().cancels()) rules.guard.canceled(spec.creator(), event, label(), event != null && spec.scripts());
            // A rule that rests skips its fire, as ever; one that ended by itself is not there to show why.
            if (rests == null || ranOut) error(failure, null, 0, false, tick);
        }
        Fired out = fired(ok);
        if (off == null && rules.has(id)) overBudget(tick);
        if (late != null) late.accept(out);
    }

    /** Whether a pause holds the rule now. */
    private boolean paused() {
        Declarative.Creator creator = spec.creator();
        // Pause of all: scripts stop, and so does every rule an agent made, an owner-floor agent's
        // too; only the console's, internal and the owner's file rules (no agent) keep running.
        if (rules.paused.getAsBoolean() && (spec.scripts() || creator.agent() != null)) return true;
        // One agent paused: its rules stop too (the console's and internal rules have no agent).
        if (creator.agent() != null && rules.agentPaused.test(creator.agent())) return true;
        // Its scope paused (scope pause): skipped until resume.
        return rules.scopePaused.test(creator.scope());
    }

    /** Whether the creator (not the owner) still has the rights for this rule; the rule is held while they do not. */
    private boolean mayStill(long tick) {
        Declarative.Creator creator = spec.creator();
        // Lost rights hold the rule: it waits, told once, and goes on when they come back or someone
        // adopts it; a refusal of what it ran (sticky) waits for a change of the policy or roles first.
        String lost = creatorLacks(tick);
        if (lost != null) {
            if (creator.player() != null && !ua.zentix.almighty.policy.Nodes.known(creator.player())) {
                // Away, and the permission plugin has not answered for them yet (#693): nothing is lost, ask again.
                ownerChecked = false;
                return false;
            }
            // One that ended while a fire waited is no longer there to be held.
            if (rules.has(id)) hold(creator.describe() + " may no longer have this rule: " + lost, false);
            return false;
        }
        if (heldFor != null) {
            if (heldSticky && heldChanges == ua.zentix.almighty.policy.Policies.CHANGES.get()) return false;
            // A refusal's hold is tried again after a change and released only once the rule runs: a change that
            // did not help holds it again without telling anyone a second time.
            if (!heldSticky) unhold();
        }
        return true;
    }

    /** Set when the rule ended by itself after a fire (its limit, its time): what that fire waits for still runs. */
    private boolean ranOut;

    void ranOut(String reason) {
        ranOut = true;
        end(reason);
    }

    /** Why a fire that waited may do no more: what kept the rule from firing now would, but its own end; null when it may go on. */
    private String rests() {
        if (off != null) return "the rule was turned off: " + off;
        if (!ranOut && !rules.has(id)) return "the rule was removed";
        if (paused()) return "the rule is paused";
        return ownerMade() || mayStill(rules.server.getTickCount()) ? null : "its creator may no longer have this rule";
    }

    /**
     * Turns the rule off past its budget; true when it did. The owner's declarative rule files are the owner's
     * policy, as the settings are, and the default route among them carries every person's line to their companion: a
     * burst of lines (one player flooding /gm) must not switch the game master off for everyone. Past its budget such a
     * file stays on and is told once a minute ({@code system} {@code rule.slow}, the log). A file with a script is code
     * that can hold the tick: it turns off as any rule does. A rule that only cancels protects
     * something, so it stays on too, until it alone would take whole ticks: a server it stops protects nobody.
     */
    private boolean overBudget(long tick) {
        String reason = time.over(tick);
        if (reason == null) return false;
        if (spec.decl().guards()) {
            pastTick = tick;
            if (time.wholeTicks()) {
                turnOff(reason + "; a rule that only cancels stays on past its budget, but this one alone takes every tick whole: give it a narrower on or when");
                return true;
            }
        }
        if (spec.file() != null && !spec.scripts() || spec.decl().guards()) {
            if (tick - slowTick >= SLOW_EVERY) {
                String stays = "it stays on" + (spec.file() != null ? ": edit or remove " + spec.file() + " to change it"
                        : ", as it only cancels: a narrower on or when makes it cheaper");
                LOG.warn("GM rule {} is slow: {}; {}", label(), reason, stays);
                JsonObject d = who();
                d.addProperty("reason", reason + "; " + stays);
                if (spec.file() != null) d.addProperty("file", spec.file());
                // Its owning mind may have made it too wide: it hears so once, not every minute.
                if (slowTick < 0) d.addProperty("unasked", true);
                slowTick = tick;
                post("system", "rule.slow", d);
            }
            return false;
        }
        turnOff(reason);
        return true;
    }

    long checkedTick = -Rules.WINDOW, checkedChanges = -1;
    String lacking;
    boolean ownerChecked, owner;

    /** Whether the rule's creator is the owner now (asked once a second with the rights). */
    boolean ownerMade() {
        if (spec.creator().agent() == null) return true;
        // No server (a unit test's copy): one moment, the cache kept until the policy changes.
        long tick = rules.server == null ? 0 : rules.server.getTickCount();
        if (!ownerChecked || tick - checkedTick >= Rules.WINDOW || checkedChanges != ua.zentix.almighty.policy.Policies.CHANGES.get()) creatorLacks(tick);
        return owner;
    }

    /**
     * The creator's rights for this rule, cached for one second or until the policy or a role changes (permission
     * lookups are not free per event; a permission plugin's change is seen within a second).
     */
    private String creatorLacks(long tick) {
        long changes = ua.zentix.almighty.policy.Policies.CHANGES.get();
        if (ownerChecked && tick - checkedTick < Rules.WINDOW && checkedChanges == changes) return lacking;
        checkedTick = tick;
        checkedChanges = changes;
        ownerChecked = true;
        Guard guard = rules.guard;
        owner = guard.owner(spec.creator());
        byGrant = false;
        if (owner) return lacking = null;
        lacking = guard.lacks(spec.creator(), spec.scripts() ? ua.zentix.almighty.policy.Node.ENGINE : ua.zentix.almighty.policy.Node.RULES);
        // Kept past its world: only while they may keep one so.
        if (lacking == null && spec.keep() == RuleSpec.Keep.SERVER) lacking = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.RULES_SERVER);
        if (lacking == null && !spec.decl().files().isEmpty()) lacking = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.KNOWLEDGE);
        if (lacking == null && spec.decl().commands()) lacking = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.COMMAND);
        if (lacking == null && spec.writesFields()) {
            String no = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS);
            // A claim fires only on its person's own lines (never a copy): their join covers where those lines say
            // they stand, as it covers the lines themselves (claimHeld).
            if (no != null && joinable()) byGrant = true;
            else lacking = no;
        }
        if (lacking == null && !spec.decl().actions("file").isEmpty()) lacking = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.FILES_WRITE);
        if (lacking == null && spec.claim()) {
            String person = ((Trigger.Stream) spec.trigger()).person();
            if (person == null || spec.creator().name() == null || !person.equalsIgnoreCase(spec.creator().name())) {
                String no = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.OBSERVE_LINES);
                // One person's lines without observe.lines: claimed only while that person's lines grant lives (their
                // join), checked at each line by claimHeld, so it never turns the rule off; everyone's needs the right.
                if (no != null && joinable()) byGrant = true;
                else lacking = no;
            }
        }
        return lacking;
    }

    /** Whether this is a claim on one person's lines ({@code player/<name>}), which that person's join may cover. */
    boolean joinable() {
        return spec.claim() && ((Trigger.Stream) spec.trigger()).person() != null;
    }

    /**
     * Whether this claim on one person's lines stands on their lines grant: its creator lacks a right it needs
     * ({@code observe.lines}, {@code observe.players} for what the line hands on), which their join covers.
     */
    boolean byGrant;

    /**
     * Whether this rule takes its person's lines now: any rule that is not a claim, the owner's, one whose creator
     * holds the right to (their own lines, observe.lines), else while the person's live {@code lines} grant reaches its
     * creator ({@link Guard#linesGranted}: their join; read at every line, so a leave or the grant's end stops it at
     * the very next line). Server thread.
     */
    boolean claimHeld() {
        if (!spec.claim() || spec.file() != null || ownerMade()) return true;
        return !byGrant || rules.guard.linesGranted(spec.creator(), ((Trigger.Stream) spec.trigger()).person());
    }

    /** A planned end (limit, expiry, a scope's stop, a time that came): removed from the list and the file. */
    void end(String reason) {
        rules.held.release("rule", label());
        rules.drop(this);
        rules.state(spec).forget(label());
        JsonObject d = who();
        d.addProperty("reason", reason);
        post("system", "rule.off", d);
        // Bookkeeping, not the act of the call that happened to make it fire: history, no change pointer and no rule
        // action recorded, so undoing that call never brings an ended rule back.
        if (spec.persist()) rules.save();
    }

    /** Declarative actions, in order; a refused or failed action is a rule error (10 in a row turn it off). True: all ran. */
    private boolean act(Object event, JsonObject fields, LineClaims.Line line, long tick, Part part) {
        Declarative.Creator c = spec.creator();
        Guard guard = rules.guard;
        Declarative.Action current = null;
        // The rest follows a first part that ran whole.
        boolean canceled = part == Part.REST && spec.decl().cancels(), instead = part == Part.REST && event != null && spec.scripts(), told = part != Part.NOW, answered = false;
        try {
            for (Declarative.Action a : spec.decl().then()) {
                if (part != Part.ALL && now(a, event) != (part == Part.NOW)) continue;
                current = a;
                switch (a.kind()) {
                    case "cancel" -> {
                        if (!rules.bus.cancellable(event)) throw new IllegalStateException(spec.on() + " cannot be canceled");
                        String why = guard.cancel(c, event);
                        if (why != null) throw new IllegalStateException("not canceled: " + why);
                        rules.bus.cancel(event);
                        canceled = true;
                    }
                    case "say" -> guard.say(c, label(), filled(a.deliveries(), fields, !spec.decl().files().isEmpty()),
                            spec.decl().saysFile() ? Words.withUnknown(fields) : fields);
                    case "command" -> instead |= guard.command(c, event, fields, Declarative.fill(a.text(), fields, true), label());
                    case "deliver" -> {
                        String mind = Declarative.fill(a.target(), fields, true).substring(5).toLowerCase(Locale.ROOT);
                        if (line != null) mind = guard.taker(mind, line.person(), line.name());
                        else mind = guard.taker(mind, fields);
                        // The event goes on as it came: a mind reads a file itself, and sees then who wrote it.
                        JsonObject heard = fields;
                        if (!spec.decl().files().isEmpty()) {
                            heard = new JsonObject();
                            for (var x : fields.entrySet()) if (!x.getKey().equals(Declarative.FILES)) heard.add(x.getKey(), x.getValue());
                        }
                        String note = a.text() == null ? null : Declarative.fill(a.text(), fields, false);
                        String d = guard.deliver(c, label(), mind, note, heard, line);
                        if (line != null && delivery == null) {
                            delivery = d;
                            deliveredTo = mind;
                        }
                    }
                    case "file" -> guard.file(c, label(), Declarative.fill(a.target(), fields, true), a.mode(),
                            a.target().startsWith(Declarative.CLIENT) ? Declarative.fillJson(a.text(), fields) : Declarative.fill(a.text(), fields, false));
                    case "script" -> {
                        // Its own Java edits are not recorded (undo reverts what the GM's own operations recorded:
                        // its commands are): the rule's change is partial.
                        ua.zentix.almighty.audit.Journal.Change ran = ua.zentix.almighty.audit.Journal.current();
                        if (ran != null) ran.scripted();
                        // A failed run is the rule's error (its line, a timeout); the actions after it do not run.
                        if (!script(a.script(), event != null ? event : fields, fields, tick)) {
                            told = true;
                            return false;
                        }
                        instead = true;
                    }
                    default -> throw new IllegalStateException("unknown action " + a.kind());
                }
                answered |= !a.kind().equals("cancel");
                if (off != null) {
                    told = true;
                    return false;
                }
            }
            if (part != Part.NOW) errorsInRow = 0;
            return true;
        } catch (RpcException e) {
            told = true;
            failure = e.getMessage();
            JsonObject details = e.details() != null ? e.details() : new JsonObject();
            // Its creator is away and this command needs them (#693): the fire is skipped, no error of the rule's, which
            // ten in a row would turn off; it runs again once they are back.
            if (details.has(ua.zentix.almighty.act.Absent.AWAY)) return false;
            if (details.get(Guard.NOBODY) instanceof com.google.gson.JsonPrimitive n) nobody = n.getAsString();
            // A refusal for the creator's rights turns the rule off, but only for a command without fields: one with
            // fields may be refused for what a fire filled in (another player triggered it), which is an error.
            if (details.has(Guard.TURNS_OFF) && current != null && current.kind().equals("command") && !Declarative.hasFields(current.text()) && rules.has(id)) {
                hold(spec.creator().describe() + " may no longer have this rule: " + e.getMessage(), true);
            } else {
                // What a refusal quotes was filled with plain names and numbers, but for a say's text.
                error(e.getMessage(), current != null && current.kind().equals("say") ? "say refused (" + e.status() + " " + e.code() + ")" : null, 0, false, tick);
            }
        } catch (Declarative.Unsafe | RuntimeException e) {
            // Unsafe names the field, never its value; why a cancel is refused quotes nobody.
            told = true;
            failure = e.getMessage();
            // A client may put anything into a click: what fits no command is told, but its sender does not turn the rule off with it.
            if (e instanceof Declarative.Unsafe && event != null && rules.bus.click(event)) errorsInRow = 0;
            error(e.getMessage(), e instanceof Declarative.Unsafe || current != null && current.kind().equals("cancel") ? null : e.getClass().getSimpleName(), 0, false, tick);
        } finally {
            // Told once its actions ended (a first part's only when it failed: nothing follows it): whether something came in
            // place of what it stopped. A click that it answered is no act it stopped.
            if (canceled && told && !(answered && rules.bus.click(event))) guard.canceled(c, event, label(), instead);
        }
        return false;
    }

    /** A say's deliveries with their fields filled: text with any value, the address only with plain names and numbers. */
    private static JsonArray filled(JsonArray deliveries, JsonObject fields, boolean files) throws Declarative.Unsafe {
        JsonArray out = new JsonArray();
        for (JsonElement d : deliveries) {
            JsonObject o = d.getAsJsonObject().deepCopy();
            String to = Declarative.fill(o.get("to").getAsString(), fields == null ? new JsonObject() : fields, true);
            o.addProperty("to", to);
            if (o.get("text") instanceof com.google.gson.JsonPrimitive t) {
                if (files && Declarative.fileToMind(to, t.getAsString())) throw new IllegalStateException(Declarative.FILE_TO_MIND);
                // Escaped for people (Markup.line parses a rule's line there, and shows an untagged one unescaped):
                // notes to minds and outside streams keep a player's words exactly as written.
                boolean parsed = to.startsWith("to/");
                JsonObject f = fields == null ? new JsonObject() : fields;
                o.addProperty("text", parsed ? Declarative.fillText(t.getAsString(), f) : Declarative.fill(t.getAsString(), f, false));
            }
            out.add(o);
        }
        return out;
    }

    /** A script action, with the bots it drives; false after a failed run (reported). */
    private boolean script(Scripts.Compiled script, Object event, JsonObject fields, long tick) {
        // Do not retain a departed bot (a new login is a different object) until the rule ends.
        driven.removeIf(b -> !b.online());
        Set<Bot> outer = Bot.driving(driven);
        Scripts.Result r;
        try {
            Object e = event instanceof JsonObject o ? Json.toJava(Words.shown(o)) : event;
            Object files = spec.decl().files().isEmpty() ? Map.of() : Json.toJava(fields.get(Declarative.FILES));
            r = Scripts.run(script, Map.of("event", e == null ? Map.of() : e, "server", rules.server, "gm", api, "state", rules.state, "rule", id,
                    Declarative.FILES, files));
        } finally {
            Bot.driving(outer);
            // If disabled mid-run (emit overflow), also stop bots the script began controlling afterward.
            if (off != null) stopDriven(off);
        }
        if (!r.ok()) {
            failure = r.message();
            error(r.message(), r.brief(), r.line(), r.computedTooLong(), tick);
        }
        return r.ok();
    }

    /** The error its owning mind was last told of, whether that was since the rule last worked, when it may hear of the next, and the wait after that one (ticks). */
    private String toldError;
    private boolean toldThis;
    private long toldNext, toldWait = SLOW_EVERY;
    private static final long TOLD_WAIT_MAX = 24L * 3600 * 20;

    /**
     * {@code brief}: the error without what it may quote (an exception's text can hold any player's words), for the note to
     * the owning mind, which carries nobody's authority; null when {@code message} quotes nothing.
     */
    private void error(String message, String brief, int line, boolean computedTooLong, long tick) {
        errors++;
        errorsInRow++;
        if (errorsInRow == 1) toldThis = false;
        // A guard stays on, as past its budget, and says so below.
        if (errorsInRow >= Rules.ERRORS_OFF && !spec.decl().guards()) {
            String last = Rules.ERRORS_OFF + " errors in a row, last: ", at = line > 0 ? " (line " + line + ")" : "";
            turnOff(last + message + at, brief == null ? null : last + brief + at);
            return;
        }
        // A run stopped at its deadline is an error; one that computed until then also passed the budget, unless it was the
        // first, which links Groovy's calls. One that waited, or that pauses held up, turns the rule off as errors do.
        if (computedTooLong && timed) time.cut(message);
        // Report an error at most once per second: frequent events can produce hundreds.
        if (tick - lastErrorTick < Rules.WINDOW) return;
        lastErrorTick = tick;
        JsonObject d = who();
        d.addProperty("error", message);
        if (line > 0) d.addProperty("line", line);
        d.addProperty("errors", errors);
        if (brief != null) {
            d.addProperty("reason", brief);
            Words.unknown(d, "error");
        }
        // The rule goes on, but what it was to do is not done, and nobody waits for its answer: its owning mind hears it
        // (Minds.unasked) when the rule begins to fail or fails in another way; the next time after a minute, then ten, up to
        // a day, so one that fails now and then does not keep waking it. A run cut short while Groovy linked is no news.
        String said = (brief != null ? brief : message) + ":" + line;
        if (!computedTooLong && tick >= toldNext && (!toldThis || !said.equals(toldError))) {
            // Quiet for longer than the longest wait: it begins again.
            if (tick - toldNext >= TOLD_WAIT_MAX) toldWait = SLOW_EVERY;
            toldError = said;
            toldThis = true;
            toldNext = tick + toldWait;
            toldWait = Math.min(TOLD_WAIT_MAX, toldWait * 10);
            d.addProperty("unasked", true);
        }
        post("system", "rule.error", d);
    }

    /** A script's {@code gm.emit}: a {@code game/emit} event with the rule as its source. */
    void emit(Json.Read data) {
        long tick = rules.server.getTickCount();
        if (tick - emitTick >= Rules.WINDOW) {
            emitTick = tick;
            windowEmits = 0;
        }
        if (++windowEmits > Rules.EMITS_PER_SECOND) {
            if (off == null) turnOff("more than " + Rules.EMITS_PER_SECOND + " emits in " + Rules.WINDOW + " ticks: narrow the condition or set every");
            return;
        }
        emitted++;
        JsonObject d = who();
        post("game/emit", "emit", Words.emitted(d, data, rules.guard.authors(spec.creator())));
    }

    /** Why it is held (its creator lost a right it needs), or null; {@link Rules#held}. */
    String heldFor;
    /** Held for a refusal of what it ran: it waits for the policy or roles to change ({@link ua.zentix.almighty.policy.Policies#CHANGES}). */
    boolean heldSticky;
    long heldChanges;

    /** Held: skipped until its creator's rights come back or someone adopts it; the person and the admins are told once. */
    void hold(String reason, boolean sticky) {
        heldSticky = sticky;
        heldChanges = ua.zentix.almighty.policy.Policies.CHANGES.get();
        if (reason.equals(heldFor)) return;
        heldFor = reason;
        LOG.info("GM rule {} held: {}", label(), reason);
        JsonObject d = who();
        d.addProperty("reason", reason);
        post("system", "rule.held", d);
        Declarative.Creator c = spec.creator();
        rules.held.hold(new ua.zentix.almighty.scope.Held.Item("rule", label(), c.scope(), c.player(), c.name(), reason));
    }

    void unhold() {
        if (heldFor == null) return;
        heldFor = null;
        heldSticky = false;
        rules.held.release("rule", label());
        JsonObject d = who();
        // Nothing else tells the resume (its hold was told by work.held): its owning mind hears it.
        d.addProperty("unasked", true);
        post("system", "rule.resumed", d);
    }

    /**
     * Adopted ({@code /gm adopt}): it acts as {@code creator} from now on, in the scope it joined, when the new
     * creator holds what it needs (the same check as at each fire); else it stays as it was and the answer says why.
     */
    String adopt(Declarative.Creator creator) {
        RuleSpec old = spec;
        JsonObject params = spec.params().deepCopy();
        params.add("creator", creator.json());
        spec = new RuleSpec(params, spec.trigger(), spec.name(), spec.every(), spec.limit(), spec.priority(), spec.budgetMs(),
                spec.keep(), spec.claim(), spec.decl(), creator, spec.expires(), spec.file());
        ownerChecked = false;
        // What it reads is what the new one may.
        files.clear();
        String lacks = ownerMade() ? null : lacking;
        if (lacks != null) {
            spec = old;
            ownerChecked = false;
            return lacks;
        }
        // A refusal of what it ran is tried as the adopter at its next fire, and released once it runs.
        if (heldSticky) heldChanges = -1;
        else unhold();
        return null;
    }

    /** Disable: unsubscribe from the bus, keep in the list with a reason (visible in the list); a persisted rule loads on restart. */
    void turnOff(String reason) {
        turnOff(reason, null);
    }

    /** {@code brief}: the reason without what it may quote ({@link #error}); null when it quotes nothing. */
    private void turnOff(String reason, String brief) {
        if (off != null) return;
        off = reason;
        if (listener != null) rules.bus.unsubscribe(listener);
        listener = null;
        LOG.warn("GM rule {} turned off: {}", label(), reason);
        JsonObject d = who();
        d.addProperty("reason", brief != null ? brief : reason);
        if (brief != null) {
            d.addProperty("error", reason);
            Words.unknown(d, "error");
        }
        JsonArray stopped = stopDriven(reason);
        if (!stopped.isEmpty()) d.add("bots_stopped", stopped);
        // The server turned it off by itself (budget, errors, flood): its owning mind hears it (Minds.unasked).
        d.addProperty("unasked", true);
        post("system", "rule.off", d);
    }

    /** Dead man's switch: autopilot bots release the last input (otherwise nose-down control sends an aircraft into the sea). */
    JsonArray stopDriven(String reason) {
        JsonArray stopped = new JsonArray();
        for (Bot bot : driven) {
            if (!bot.online()) continue;
            bot.stop("rule " + (spec.name() != null ? "\"" + spec.name() + "\"" : "#" + id) + " turned off: " + reason);
            stopped.add(bot.name());
        }
        driven.clear();
        return stopped;
    }

    /** An event of this rule on {@code stream}, its source the rule. */
    void post(String stream, String type, JsonObject d) {
        rules.streams.append(stream, ua.zentix.almighty.stream.Streams.Source.rule(label()), ua.zentix.almighty.GmServer.typed(type, d));
    }

    JsonObject who() {
        JsonObject d = new JsonObject();
        d.addProperty("rule", id);
        if (spec.name() != null) d.addProperty("name", spec.name());
        if (spec.creator().scope() != null) d.addProperty("scope", spec.creator().scope());
        return d;
    }

    /** Its name, else {@code #id}. */
    String label() {
        return label;
    }

    /** {@code then} with each script action's code replaced by {@code true}. */
    private static JsonArray withoutScripts(JsonArray then) {
        JsonArray out = new JsonArray();
        for (com.google.gson.JsonElement a : then) {
            if (a instanceof JsonObject o && o.has("script")) {
                JsonObject brief = o.deepCopy();
                brief.addProperty("script", true);
                out.add(brief);
            } else out.add(a);
        }
        return out;
    }

    /** Another creator's claiming rule as anyone sees it (rule list): who claims whose lines, not what it does. */
    JsonObject brief() {
        JsonObject out = new JsonObject();
        if (spec.name() != null) out.addProperty("name", spec.name());
        out.addProperty("on", spec.on());
        out.addProperty("claim", true);
        out.addProperty("priority", spec.priority());
        out.addProperty("creator", spec.creator().describe());
        if (spec.file() != null) out.addProperty("file", spec.file());
        out.addProperty("state", off != null ? "off" : heldFor != null ? "held" : "on");
        return out;
    }

    /**
     * The rule as its creator and admins see it. {@code detail} (three searches of the disk for a turned-off
     * rule's text) adds its script text: a top-level {@code script} as written, and each {@code {script}} of
     * {@code then} with its code; without it {@code script} is whether one runs and {@code then} shows {@code script:
     * true} in place of each body.
     */
    JsonObject describe(boolean detail) {
        JsonObject out = who();
        out.addProperty("on", spec.on());
        if (spec.trigger() instanceof Trigger.Bus b) {
            out.addProperty("event", b.event().name());
            out.addProperty("mod", b.event().mod());
        }
        out.addProperty("state", off != null ? "off" : heldFor != null ? "held" : "on");
        if (off != null) out.addProperty("reason", off);
        else if (heldFor != null) out.addProperty("reason", heldFor);
        if (detail && spec.params().get("script") instanceof com.google.gson.JsonPrimitive code) out.add("script", code);
        else out.addProperty("script", spec.scripts());
        if (spec.params().has("when")) out.add("when", spec.params().get("when"));
        if (spec.params().has("files")) out.add("files", spec.params().get("files"));
        if (spec.params().get("then") instanceof JsonArray then) out.add("then", detail ? then : withoutScripts(then));
        if (spec.claim()) {
            out.addProperty("claim", true);
            Set<java.util.UUID> back = rules.released(label());
            if (!back.isEmpty()) out.addProperty("released_by", back.size());
        }
        out.addProperty("priority", spec.priority());
        out.addProperty("creator", spec.creator().describe());
        if (spec.file() != null) out.addProperty("file", spec.file());
        if (spec.expires() > 0) out.addProperty("expires", java.time.Instant.ofEpochMilli(spec.expires()).toString());
        if (nextFire >= 0 && spec.trigger() instanceof Trigger.Clock) out.addProperty("next", java.time.Instant.ofEpochMilli(nextFire).toString());
        if (spec.every() > 0) out.addProperty("every", spec.every());
        if (spec.limit() > 0) out.addProperty("limit", spec.limit());
        out.addProperty("budget_ms", spec.budgetMs());
        if (spec.keep() == RuleSpec.Keep.SERVER) out.addProperty("persist", RuleSpec.Keep.KEY);
        else if (spec.persist()) out.addProperty("persist", true);
        out.addProperty("fired", fired);
        if (emitted > 0) out.addProperty("emitted", emitted);
        out.addProperty("errors", errors);
        return out;
    }
}
