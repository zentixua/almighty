package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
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
import java.util.UUID;
import java.util.concurrent.CompletionException;

/**
 * One live rule of {@link Rules}: its subscription (a loader event), counters, budget and state. A fire checks, in
 * order: off, pauses (all, its agent, its scope), the thread, {@code every}, expiry, the creator's rights (cached a
 * second), who may read a stream event, {@code when}; then runs {@code then} ({@link Firing}) inside the rule's journal change.
 *
 * <p>A program that waits goes on after its event ({@link #goOn}), one at a time for each player events are about: while it does, a further event
 * about them only runs the rule's cancels, so a rule that protects something always does. It stands still while the rule is paused, and ends with
 * the rule (removed, off, expired, its creator's rights gone, its scope stopped), or after {@link #MAX_LIFE} ticks. Fields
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
    /** A clock rule was paused or held when a time of it came: those times are missed, however short ago. */
    boolean rested;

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
    /** The runs that go on after their events, by the player the event was about ("": none). */
    private final Map<String, Firing> going = new java.util.LinkedHashMap<>();
    /** Runs of one rule at a time: each may hold a thread for its call and an answer it keeps. */
    static final int MAX_RUNS = 16;
    /** Its commands that wait for a player's name ({@link Firing}). */
    private int waiting;
    /**
     * Why it is over (its limit, its time), while what it began still goes on; null: it is not. Until that ends it stays in the list,
     * so it can be seen, removed and replaced, but takes no event and is not saved.
     */
    String ending;
    /** The programs of earlier events go on now, and when a failure of one last counted towards {@link Rules#ERRORS_OFF}. */
    private boolean after;
    private long rowTick = -Rules.WINDOW;
    /** How many events were not acted on, as a run about the same player went on or {@link #MAX_RUNS} did. */
    private long busy;
    /** Ticks a program may go on for (an hour): one meant to go on for longer is a rule on {@code clock:}, which a restart does not end. */
    static final int MAX_LIFE = 72_000;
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
        this.label = spec.name();
        this.time = new TimeBudget(spec.budgetMs());
        this.api = new ScriptApi(rules.server, true, this::emit, this::rests);
    }

    void listen() {
        if (spec.trigger() instanceof Trigger.Bus b) {
            listener = rules.bus.subscribe(b.event(), Rules.busPriority(spec.priority()), false, e -> fire(e, null, null));
        }
    }

    void unlisten() {
        if (listener != null) rules.bus.unsubscribe(listener);
        listener = null;
        stopGoing();
        spec.close();
    }

    /** Ends what goes on after its events, if anything does. */
    void stopGoing() {
        List<Firing> all = List.copyOf(going.values());
        going.clear();
        for (Firing f : all) f.run.stop();
    }

    /** Whom an event is about, so that one player's run does not hold up another's; "" when it names nobody. */
    private String about(Object event, JsonObject fields) {
        if (event != null) {
            var p = rules.bus.player(event);
            if (p != null) return p.getUUID().toString();
            var people = rules.bus.people(event);
            if (!people.isEmpty()) return people.getFirst().getUUID().toString();
            // A mob's death or hurt is about the player who did it.
            var by = rules.bus.behind(event);
            return by == null ? "" : by.getUUID().toString();
        }
        return fields.get("uuid") instanceof com.google.gson.JsonPrimitive id ? id.getAsString() : "";
    }

    /** One that is over ends once nothing it began goes on. */
    private void settle() {
        if (ending != null && going.isEmpty() && waiting == 0 && rules.has(id)) end(ending);
    }

    /**
     * What a fire did: skipped (off, paused, every, rights, not readable, busy with an earlier one), {@code when} did not hold,
     * done (every action within the event ran), or failed (an action refused or errored: {@code nobody} and {@code error} say why).
     * {@code delivery} and {@code mind}: what its deliver of a claimed line made.
     */
    record Fired(boolean matched, boolean done, String delivery, String mind, String nobody, String error) {
        static final Fired SKIPPED = new Fired(false, false, null, null, null, null);
    }

    /**
     * One fire: a loader {@code event} (its fields read when needed), or {@code fields} of a stream event, a time or a
     * tick count; {@code line}: the person's line this rule claims (null: a copy or no line).
     */
    Fired fire(Object event, JsonObject fields, LineClaims.Line line) {
        if (off != null || running || ending != null) return Fired.SKIPPED;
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
        if (expired(rules.clockMillis.getAsLong())) return Fired.SKIPPED;
        time.window(tick);
        // Everything from here counts toward the budget, a non-matching condition too.
        TimeBudget.Start start = TimeBudget.Start.now();
        // Bound to its creator: the creator's rights, asked again at most once a second.
        if (!ownerMade()) {
            if (!mayStill(tick)) {
                if (creator.player() != null && !ua.zentix.almighty.policy.Nodes.known(creator.player())) keepStart(event, fields, tick);
                return Fired.SKIPPED;
            }
            // A stream event only as the creator could read it with events.
            if (event == null && fields != null && fields.has("stream")) {
                if (!rules.guard.reads(creator, fields, spec.claim())) return Fired.SKIPPED;
                fields = rules.guard.shown(creator, fields);
            }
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
                lastRun = tick;
                error(unread, brief, 0, false, tick);
            }
            if (off == null) overBudget(tick);
            return unread == null ? Fired.SKIPPED : new Fired(true, false, null, null, null, unread);
        }
        String about = spec.decl().goesOn() ? about(event, seen) : "";
        if (going.containsKey(about) || going.size() >= MAX_RUNS) {
            busy++;
            if (event != null && spec.decl().cancels()) cancels(event, seen, tick, true);
            Fired handed = line == null ? Fired.SKIPPED : handOn(seen, line, tick, start);
            if (line == null) time.charge(start, true);
            if (off == null) overBudget(tick);
            return handed;
        }
        long ranBefore = lastRun;
        lastRun = tick;
        Firing f = new Firing(this, event, seen, line, false);
        Go went = go(f, Part.EVENT, tick, start);
        f.within = false;
        // The start is offered again within its hour whatever every says; any other event tries at most once per every.
        if (f.away && isStart(fields)) lastRun = ranBefore;
        // A fire skipped because its creator is away is none.
        if (!f.away) fired++;
        firedAway = f.away;
        if (f.away && f.waiting == 0) keepStart(event, fields, tick);
        if (spec.limit() > 0 && spec.persist() && rules.has(id)) rules.state(spec).fired(label(), fired);
        if (went != Go.FAILED && f.waiting == 0 && heldFor != null) unhold();
        if (went == Go.ON) going.put(about, f);
        f.tell();
        // A line handed on is taken, even when a later action failed (reported as the rule's error): the next claimer must not
        // get it too (exactly one taker).
        boolean ok = went != Go.FAILED;
        Fired out = new Fired(true, ok || f.delivery != null, f.delivery, f.mind, ok ? null : f.nobody, ok ? null : f.failure);
        if (off != null) return out;
        if (!overBudget(tick) && spec.limit() > 0 && fired >= spec.limit()) ranOut("limit = " + spec.limit() + " reached");
        return out;
    }

    /**
     * A line of somebody whose earlier program still goes on: who takes a person's lines takes this one too. Only the way to the
     * deliver is run, nothing beside or after it; a line that does not get there is not taken, and the next claimer is asked.
     */
    private Fired handOn(JsonObject seen, LineClaims.Line line, long tick, TimeBudget.Start start) {
        var way = spec.decl().then().upTo(a -> a.kind().equals("deliver"));
        if (way == null) {
            time.charge(start, true);
            return Fired.SKIPPED;
        }
        int row = errorsInRow;
        Firing f = new Firing(this, null, seen, line, false, way);
        Go went = go(f, Part.EVENT, tick, start);
        f.within = false;
        f.run.stop();
        // That it could hand a line on says nothing of the program that fails later.
        if (went != Go.FAILED) errorsInRow = row;
        if (f.delivery == null) return went == Go.FAILED ? new Fired(true, false, null, null, f.nobody, f.failure) : Fired.SKIPPED;
        lastRun = tick;
        fired++;
        if (spec.limit() > 0 && spec.persist() && rules.has(id)) rules.state(spec).fired(label(), fired);
        Fired out = new Fired(true, true, f.delivery, f.mind, null, null);
        if (off == null && spec.limit() > 0 && fired >= spec.limit()) ranOut("limit = " + spec.limit() + " reached");
        return out;
    }

    /** The server's start, not acted on yet as nobody could say what its creator may, or as they are away, and when it is given up. */
    private JsonObject start;
    private long startUntil;

    /** A start comes once: unlike other events it is not over by the time the permission plugin has answered. */
    private void keepStart(Object event, JsonObject fields, long tick) {
        if (event != null || start != null || !isStart(fields)) return;
        start = fields;
        if (startUntil == 0) startUntil = tick + MAX_LIFE;
    }

    private static boolean isStart(JsonObject fields) {
        return fields != null && "server".equals(ua.zentix.almighty.platform.JsonFields.string(fields, "stream")) && "start".equals(ua.zentix.almighty.platform.JsonFields.string(fields, "type"));
    }

    /** The start {@code old} still waits with, for the rule that took its place. */
    void waitsAs(Rule old) {
        start = old.start;
        startUntil = old.startUntil;
    }

    /** Once a second: a start that waits is offered again, for an hour. */
    void startAgain(long tick) {
        if (start == null || tick % Rules.WINDOW != 0 || !rules.has(id) || off != null || ending != null) return;
        JsonObject fields = start;
        start = null;
        if (tick >= startUntil) {
            outage("the server's start was not acted on: " + spec.creator().describe() + " was away for an hour, or the permission plugin did not answer for them", tick);
            return;
        }
        // At rest, held, cooling down or busy it keeps.
        boolean cools = spec.every() > 0 && lastRun != Long.MIN_VALUE && tick - lastRun < spec.every();
        if (paused() || heldFor != null || cools || running || !going.isEmpty()) start = fields;
        else fire(null, fields, null);
        if (start == null) startUntil = 0;
    }

    /** Runs only the cancels a firing on {@code event} would reach: all a rule does of an event while it is not to act on it. {@code told}: as any cancel is. */
    private void cancels(Object event, JsonObject seen, long tick, boolean told) {
        Firing f = new Firing(this, event, seen, null, true);
        try {
            f.run.tick();
        } catch (Exception e) {
            if (told) failed(f, f.current, e, tick);
        } finally {
            f.run.stop();
        }
        if (told) f.tell();
    }

    /** The programs of earlier events go on, once a tick (server thread). */
    void goOn(long tick) {
        // Paused: they stand still, their waits and their life too.
        if (going.isEmpty() || paused()) return;
        after = true;
        try {
            for (var e : List.copyOf(going.entrySet())) {
                // One of them may have ended or paused the rest.
                if (paused()) break;
                if (going.get(e.getKey()) == e.getValue()) goOn(e.getKey(), e.getValue(), tick);
            }
        } finally {
            after = false;
        }
        settle();
    }

    private void goOn(String about, Firing f, long tick) {
        String rests = rests();
        if (rests == null && spec.expires() > 0 && rules.clockMillis.getAsLong() >= spec.expires()) rests = "the rule expired (ttl_hours)";
        if (rests == null && ++f.lived > MAX_LIFE) {
            rests = "it went on for an hour (" + MAX_LIFE + " ticks): what goes on for longer is a rule on clock:every, which also outlives a restart";
        }
        if (rests != null) {
            if (f.lived > MAX_LIFE) drop(about, f);
            else stopGoing();
            // A rule that was turned off, removed or is held says so itself.
            if (off == null && heldFor == null) error("its program was stopped: " + rests, null, 0, false, tick);
            return;
        }
        time.window(tick);
        TimeBudget.Start start = TimeBudget.Start.now();
        Go went;
        try {
            // What its files hold is asked as they are now, not as they were at the event.
            if (!spec.decl().files().isEmpty()) look(f.fields());
            went = go(f, Part.AFTER, tick, start);
        } catch (RpcException | Declarative.Unsafe | RuntimeException e) {
            time.charge(start, true);
            error(e.getMessage(), quotes(e), 0, false, tick);
            went = Go.FAILED;
        }
        if (went != Go.ON) drop(about, f);
        if (off == null) overBudget(tick);
    }

    /** One run is over. */
    private void drop(String about, Firing f) {
        going.remove(about, f);
        f.run.stop();
    }

    /**
     * A loader event's fields when {@code when} holds for it, else null. An event may come many times a tick and mostly about
     * something else, so the conditions are asked of the properties they name, and the rest is read only for a fire that
     * fills something from it.
     */
    private JsonObject seen(Object event) throws RpcException, Declarative.Unsafe {
        Declarative.Decl d = spec.decl();
        JsonObject f = d.asked().isEmpty() ? new JsonObject() : Json.fields(event, d::asks);
        if (!d.whenEvent().holds(f)) return null;
        if (d.fills()) f = Json.fields(event);
        return filesHold(f) ? f : null;
    }

    /**
     * Whether {@code when} holds for {@code f}, the event's fields, to which the rule's files are added as {@code files}. They
     * are read only once the conditions on the event itself hold: a rule on a frequent event reads for those it is about,
     * and at most once a second, however many of them come ({@link #files}).
     */
    boolean sees(JsonObject f) throws RpcException, Declarative.Unsafe {
        return spec.decl().whenEvent().holds(f) && filesHold(f);
    }

    private boolean filesHold(JsonObject f) throws RpcException, Declarative.Unsafe {
        Declarative.Decl d = spec.decl();
        return d.files().isEmpty() || look(f).holds() && d.whenBoth().holds(f);
    }

    /** Adds what the rule's files hold now to {@code f}, the event's fields. */
    private Files look(JsonObject f) throws RpcException, Declarative.Unsafe {
        Declarative.Decl d = spec.decl();
        Map<String, String> paths = new java.util.LinkedHashMap<>();
        for (var e : d.files().entrySet()) paths.put(e.getKey(), Declarative.fill(e.getValue(), f, true));
        Files files = this.files.get(paths);
        if (files == null || stale(files)) this.files.put(paths, files = files(paths));
        if (files.failed() instanceof RpcException e) throw e;
        if (files.failed() instanceof RuntimeException e) throw e;
        f.add(Declarative.FILES, files.read().get(Declarative.FILES));
        return files;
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
        return new Files(whole, spec.decl().whenFiles().holds(whole), null, names, version, policy, tick);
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
                if (rules.has(id)) fire(event, null, null);
            });
        } else if (spec.decl().cancels()) {
            // Within its budget as any fire: the condition may read files, and whoever sends this event may send many.
            long tick = rules.server.getTickCount();
            time.window(tick);
            TimeBudget.Start start = TimeBudget.Start.now();
            try {
                JsonObject seen = seen(event);
                if (seen != null) cancels(event, seen, tick, false);
            } catch (RpcException | Declarative.Unsafe | RuntimeException e) {
                error(e.getMessage(), quotes(e), 0, false, tick);
            }
            if (asked) time.charge(start, false);
            asked = true;
            if (off == null) overBudget(tick);
        }
        return Fired.SKIPPED;
    }

    /** Which part of a program a tick runs: within its event, or after it. */
    private enum Part { EVENT, AFTER }

    /** How a tick of a program ended. */
    private enum Go { ON, DONE, FAILED }

    /** {@code f} goes on as far as it can this tick, timed from {@code start}. */
    private Go go(Firing f, Part part, long tick, TimeBudget.Start start) {
        running = true;
        // The first run links Groovy's calls, however often the condition was asked before it.
        timed = !ran.add(part);
        try {
            if (!f.run.tick()) return Go.ON;
            // A command of it that still waits, or failed after its name was asked, is part of it.
            if (f.waiting == 0 && f.failure == null) errorsInRow = 0;
            return Go.DONE;
        } catch (Exception e) {
            failed(f, f.current, e, tick);
            return Go.FAILED;
        } finally {
            running = false;
            if (timed) time.charge(start, true);
            if (spec.creator().scope() != null) rules.spent.accept(spec.creator().scope(), start.held());
        }
    }

    /** {@code f} begins to wait for a player's name. */
    void waits(Firing f) {
        waiting++;
        f.waiting++;
    }

    /** The command {@code a}, which waited for a player's name, and only it, may run now (server thread); {@code e}: the name cannot be known. */
    void late(Firing f, Declarative.Action a, Throwable e, Late work) {
        waiting--;
        f.waiting--;
        long tick = rules.server.getTickCount();
        time.window(tick);
        TimeBudget.Start start = TimeBudget.Start.now();
        String rests = rests();
        // The commands of many programs that wait for a name fail side by side too.
        boolean outer = after;
        after |= spec.decl().late().contains(a);
        try {
            lateNow(f, a, e, work, rests, tick, start);
        } finally {
            after = outer;
        }
        if (off == null && rules.has(id)) overBudget(tick);
        settle();
    }

    private void lateNow(Firing f, Declarative.Action a, Throwable e, Late work, String rests, long tick, TimeBudget.Start start) {
        if (rests == null && e == null) {
            running = true;
            try {
                rules.guard.recorded(spec.creator(), label(), () -> {
                    try {
                        work.run();
                        if (heldFor != null && rules.has(id)) unhold();
                        if (f.waiting == 0 && f.failure == null && f.run.over()) errorsInRow = 0;
                    } catch (Exception x) {
                        failed(f, a, x, tick);
                    }
                    return null;
                });
            } finally {
                running = false;
                time.charge(start, true);
            }
        } else if (rests == null || ending != null && rules.has(id)) {
            // A rule that rests skips its fire, as ever; one that ended by itself is not there to show why.
            f.failure = rests != null ? rests : String.valueOf(e.getMessage());
            error(rests != null ? rests : (e instanceof CompletionException && e.getCause() != null ? e.getCause() : e).getMessage(), null, 0, false, tick);
        }
    }

    interface Late {
        void run() throws Exception;
    }

    /** Whether a pause holds the rule now. */
    private boolean paused() {
        if (spec.paused()) return true;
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
            // One that is over is not there to be held.
            if (ending == null) hold(creator.describe() + " may no longer have this rule: " + lost, false);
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

    /** Whether its {@code ttl_hours} are over: then it ends, whether or not an event came. */
    boolean expired(long now) {
        if (spec.expires() <= 0 || now < spec.expires()) return false;
        // A moment within its life is still due, however late the tick, or the server, comes to it; one paused or held is over.
        if (spec.dueInTime() && goes()) return false;
        // At rest its programs would never come to their end.
        if (spec.paused()) {
            stopGoing();
            settle();
            if (!rules.has(id)) return true;
        }
        ranOut("expired (made for " + spec.creator().describe() + "; ttl_hours)");
        return true;
    }

    /** Whether it would act on what comes now: not off, over, paused, or held for a right its creator lacks. */
    boolean goes() {
        return off == null && ending == null && !paused() && (ownerMade() || mayStill(rules.server == null ? 0 : rules.server.getTickCount()));
    }

    /** It is over by itself (its limit, its time): what it began still goes on to its end, then it is gone. */
    void ranOut(String reason) {
        if (ending != null) return;
        if (going.isEmpty() && waiting == 0) {
            end(reason);
            return;
        }
        ending = reason;
        if (listener != null) rules.bus.unsubscribe(listener);
        listener = null;
        // A restart finds it over.
        rules.state(spec).forget(label());
        if (spec.persist()) rules.save();
    }

    /** Why a fire that waited may do no more: what kept the rule from firing now would, but its own end; null when it may go on. */
    private String rests() {
        if (off != null) return "the rule was turned off: " + off;
        if (!rules.has(id)) return "the rule was removed";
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
        // The owner lacks nothing but what the opener of the mind that made it took from that, maybe since.
        if (owner) {
            lacking = spec.creator().mind() == null ? null : spec.scripts() ? guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.ENGINE)
                    : spec.decl().sets() ? guard.kept(spec.creator()) : null;
            return lacking;
        }
        lacking = guard.lacks(spec.creator(), spec.scripts() ? ua.zentix.almighty.policy.Node.ENGINE : ua.zentix.almighty.policy.Node.RULES);
        if (lacking != null && spec.timer()) lacking = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.RULES_TIMER);
        // Kept past its world: only while they may keep one so.
        if (lacking == null && spec.keep() == RuleSpec.Keep.SERVER) lacking = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.RULES_SERVER);
        if (lacking == null && !spec.decl().files().isEmpty()) lacking = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.KNOWLEDGE);
        if (lacking == null && spec.commands()) lacking = guard.lacks(spec.creator(), ua.zentix.almighty.policy.Node.COMMAND);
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

    /** A refused or failed action ends the firing and is a rule error (10 in a row turn it off). */
    private void failed(Firing f, Declarative.Action current, Exception failure, long tick) {
        String kind = current == null ? "" : current.kind();
        switch (failure) {
            case Firing.Told told -> { }
            case RpcException e -> {
                f.failure = e.getMessage();
                JsonObject details = e.details() != null ? e.details() : new JsonObject();
                // Its creator is away and this command needs them (#693): the fire is skipped, no error of the rule's, which
                // ten in a row would turn off; it runs again once they are back.
                if (details.has(ua.zentix.almighty.act.Absent.AWAY)) {
                    // None only when nothing was done before it; what was begun counts.
                    f.away = f.within && !f.acted;
                    // One with no other firing to come (its one time, the last of its limit): its mind hears what was not done.
                    boolean last = f.within ? spec.limit() > 0 && fired + 1 >= spec.limit() : ending != null;
                    if (spec.trigger() instanceof Trigger.Clock c && c.schedule().once() || last && !f.away || (!f.away || f.waiting > 0) && f.event == null && isStart(f.fields())) error(e.getMessage(), null, 0, false, tick);
                    return;
                }
                if (details.get(Guard.NOBODY) instanceof com.google.gson.JsonPrimitive n) f.nobody = n.getAsString();
                if (details.has(Guard.NOBODY) || e.code().equals(Asks.UNKNOWN)) {
                    // No host, no mind could open, or a place it asks about is not loaded.
                    outage(e.getMessage(), tick);
                    return;
                }
                // A refusal for the creator's rights turns the rule off, but only for a command without fields: one with
                // fields may be refused for what a fire filled in (another player triggered it), which is an error.
                if (details.has(Guard.TURNS_OFF) && (kind.equals("command") && !Declarative.hasFields(current.text()) || kind.equals(Asks.KIND)) && rules.has(id)) {
                    hold(spec.creator().describe() + " may no longer have this rule: " + e.getMessage(), true);
                } else {
                    // What a refusal quotes was filled with plain names and numbers, but for a say's text.
                    error(e.getMessage(), kind.equals("say") ? "say refused (" + e.status() + " " + e.code() + ")" : null, 0, false, tick);
                }
            }
            default -> {
                // Unsafe names the field, never its value; why a cancel is refused quotes nobody.
                f.failure = failure.getMessage();
                boolean unsafe = failure instanceof Declarative.Unsafe;
                // A client may put anything into a click: what fits no command is told, but its sender does not turn the rule off with it.
                if (unsafe && f.event != null && rules.bus.click(f.event)) errorsInRow = 0;
                error(failure.getMessage(), unsafe || Declarative.WITHIN.contains(kind) ? null : failure.getClass().getSimpleName(), 0, false, tick);
            }
        }
    }

    /** A script action, with the bots it drives; why it failed (reported), or null. */
    String script(Scripts.Compiled script, Object event, JsonObject fields) {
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
            error(r.message(), r.brief(), r.line(), r.computedTooLong(), rules.server.getTickCount());
        }
        return r.ok() ? null : r.message();
    }

    /** An error that is not the rule's doing: told, but it never turns it off. */
    private void outage(String message, long tick) {
        int row = errorsInRow;
        errorsInRow = Math.min(row, Rules.ERRORS_OFF - 2);
        error(message, null, 0, false, tick);
        errorsInRow = Math.max(row, 1);
    }

    /**
     * For whom what it waits for was so when it was last asked ({@link Trigger.Becomes}; of no player: {@link #NOBODY_ASKED}); one who
     * left stays, so that coming back is no news. Kept over a restart as the rule is.
     */
    final Set<UUID> so = new java.util.HashSet<>();
    private static final UUID NOBODY_ASKED = new UUID(0, 0);
    /** That it is asked where its creator may not ask was said; again only after an answer. */
    private boolean refusedSaid;
    /** The code of what it could not tell last, and when that was said. */
    private String unsure;
    private long unsureTick;
    /** Held because its question was refused, not a command of it. */
    private boolean heldAsking;
    /** Its last fire was skipped as its creator is away. */
    private boolean firedAway;
    /** The world's time when it was last looked at ({@link Trigger.DayTime}); -1: not yet. */
    long lastTime = -1;

    /** Asks whether what it waits for is so now, and fires for whom it has become so since it was last asked. */
    void look(Trigger.Becomes b, long tick) {
        if (running || !goes()) return;
        time.window(tick);
        TimeBudget.Start start = TimeBudget.Start.now();
        List<net.minecraft.server.level.ServerPlayer> now = new ArrayList<>();
        RpcException why = null;
        boolean changed = false;
        try {
            Guard.Asker asker = rules.guard.asker(spec.creator(), b.question());
            List<net.minecraft.server.level.ServerPlayer> of = new ArrayList<>();
            if (asker.ofEach()) of.addAll(rules.server.getPlayerList().getPlayers());
            else of.add(null);
            RpcException refused = null;
            int answers = 0;
            for (var p : of) {
                if (p != null && !ua.zentix.almighty.policy.Logins.here(p)) continue;
                UUID who = p == null ? NOBODY_ASKED : p.getUUID();
                boolean is;
                try {
                    is = asker.is(p);
                    answers++;
                } catch (RpcException e) {
                    if (e.status() != 403) {
                        // What nobody knows leaves it as it was.
                        why = e;
                        continue;
                    }
                    // Where its creator may not ask, it is not so for them.
                    refused = e;
                    is = false;
                }
                if (!is) changed |= so.remove(who);
                else if (!so.contains(who)) now.add(p);
            }
            if (answers > 0) refusedSaid = false;
            // Everybody in the lobby is no fault to repeat.
            else if (why == null && !refusedSaid) why = refused;
            if (heldFor != null && heldAsking) unhold();
        } catch (RpcException e) {
            if (e.details() != null && e.details().has(Guard.TURNS_OFF)) {
                hold(spec.creator().describe() + " may no longer have this rule: " + e.getMessage(), true);
                heldAsking = true;
            } else {
                why = e;
            }
        } catch (RuntimeException e) {
            error(e.getMessage(), e.getClass().getSimpleName(), 0, false, tick);
        }
        if (asked) time.charge(start, false);
        asked = true;
        if (spec.creator().scope() != null) rules.spent.accept(spec.creator().scope(), start.held());
        // Said when it begins and then once a minute, not at every tick it stays so.
        if (why != null && (!why.code().equals(unsure) || tick - unsureTick >= 1200)) {
            unsureTick = tick;
            unsure = why.code();
            refusedSaid |= why.status() == 403;
            outage(why.getMessage(), tick);
        } else if (why == null && tick - unsureTick >= 1200) {
            unsure = null;
        }
        if (off == null) overBudget(tick);
        for (var p : now) {
            // The fire before may have ended, paused or held it.
            if (off != null || ending != null || !rules.has(id) || !goes()) break;
            UUID who = p == null ? NOBODY_ASKED : p.getUUID();
            // Its turn comes once every allows it and an earlier program is over, if it is still so.
            if (spec.every() > 0 && lastRun != Long.MIN_VALUE && tick - lastRun < spec.every()) break;
            if (going.containsKey(p == null ? "" : who.toString()) || going.size() >= MAX_RUNS) continue;
            so.add(who);
            firedAway = false;
            fire(null, became(p), null);
            if (firedAway) so.remove(who);
            else changed = true;
        }
        if (changed && (spec.persist() || spec.file() != null) && rules.has(id)) {
            TimeBudget.Start saving = TimeBudget.Start.now();
            rules.offState(spec).so(label(), spec, so);
            time.charge(saving, false);
        }
    }

    private static JsonObject became(net.minecraft.server.level.ServerPlayer p) {
        JsonObject f = new JsonObject();
        f.addProperty("type", "becomes");
        if (p == null) return f;
        f.addProperty("player", Mc.name(p.getGameProfile()));
        f.addProperty("uuid", p.getUUID().toString());
        f.addProperty("x", p.getBlockX());
        f.addProperty("y", p.getBlockY());
        f.addProperty("z", p.getBlockZ());
        f.addProperty("dimension", Mc.id(p.level().dimension()).toString());
        return f;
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
        // Runs that go on side by side meet one passing fault together: that is one failure in the row, not one for each player.
        if (!after || tick - rowTick >= Rules.WINDOW) {
            errorsInRow++;
            if (after) rowTick = tick;
        }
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
        // (mind/News) when the rule begins to fail or fails in another way; the next time after a minute, then ten, up to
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
        heldAsking = false;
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
        spec = spec.of(params, creator, spec.expires());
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
        stopGoing();
        LOG.warn("GM rule {} turned off: {}", label(), reason);
        JsonObject d = who();
        d.addProperty("reason", brief != null ? brief : reason);
        if (brief != null) {
            d.addProperty("error", reason);
            Words.unknown(d, "error");
        }
        JsonArray stopped = stopDriven(reason);
        if (!stopped.isEmpty()) d.add("bots_stopped", stopped);
        // The server turned it off by itself (budget, errors, flood): its owning mind hears it (mind/News).
        d.addProperty("unasked", true);
        post("system", "rule.off", d);
        if (kept() && rules.has(id)) rules.offState(spec).off(label(), spec, reason);
        settle();
    }

    /**
     * Whether it stays off over a restart: a saved rule, or a script in one of the owner's files. The files without a script are
     * the owner's standing order (the default route among them, which nobody could bring back): they start anew.
     */
    private boolean kept() {
        return spec.persist() || spec.file() != null && spec.scripts();
    }

    /** It was off when it was taken out, and comes back so (an undo). */
    void backOff(String reason) {
        off = reason;
        if (listener != null) rules.bus.unsubscribe(listener);
        listener = null;
        if (kept()) rules.offState(spec).off(label(), spec, reason);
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
    private static JsonElement withoutScripts(JsonElement then) {
        if (then instanceof JsonArray a) {
            JsonArray out = new JsonArray();
            a.forEach(x -> out.add(withoutScripts(x)));
            return out;
        }
        if (!(then instanceof JsonObject o)) return then;
        JsonObject out = new JsonObject();
        for (var x : o.entrySet()) {
            // Steps within an if or a repeat; an if's own condition and a call's arguments stay as they are.
            if (x.getKey().equals("script")) out.addProperty("script", true);
            else out.add(x.getKey(), java.util.Set.of("then", "else", "repeat").contains(x.getKey()) ? withoutScripts(x.getValue()) : x.getValue());
        }
        return out;
    }

    /** Another creator's claiming rule as anyone sees it (rule list): who claims whose lines, not what it does. */
    JsonObject brief() {
        JsonObject all = describe(false), out = new JsonObject();
        for (String k : List.of("name", "on", "claim", "priority", "creator", "file", "state")) if (all.has(k)) out.add(k, all.get(k));
        return out;
    }

    /**
     * The rule as its creator and admins see it. {@code script}: whether one runs; {@code detail} (three searches of the disk for
     * a turned-off rule's text) shows the code of each among {@code then}, else {@code script: true} in place of it.
     */
    JsonObject describe(boolean detail) {
        JsonObject out = who();
        out.addProperty("on", spec.on());
        if (spec.trigger() instanceof Trigger.Bus b) {
            out.addProperty("event", b.event().name());
            out.addProperty("mod", b.event().mod());
        }
        out.addProperty("state", off != null ? "off" : ending != null ? "ending" : heldFor != null ? "held" : spec.paused() ? "paused" : "on");
        if (off != null) out.addProperty("reason", off);
        else if (ending != null) out.addProperty("reason", ending + "; its program goes on to its end");
        else if (heldFor != null) out.addProperty("reason", heldFor);
        out.addProperty("script", spec.scripts());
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
        if (!going.isEmpty()) out.addProperty("running", going.size());
        if (busy > 0) out.addProperty("busy", busy);
        if (emitted > 0) out.addProperty("emitted", emitted);
        out.addProperty("errors", errors);
        return out;
    }
}
