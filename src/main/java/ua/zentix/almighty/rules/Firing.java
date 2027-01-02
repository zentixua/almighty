package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.flow.Run;
import ua.zentix.almighty.stream.Words;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * One firing of a rule: what its program ({@link Declarative.Decl#then}) stands on and does. The first {@link Run#tick} runs
 * within the event, up to the first wait or call; {@link Rule#goOn} goes on with the rest, a tick at a time. Server thread.
 */
final class Firing implements Run.Host<Declarative.Action> {
    /** Ends a run whose failure is told already. */
    static final class Told extends Exception {
        Told() {
            super(null, null, false, false);
        }
    }

    private final Rule rule;
    /** The loader's event (null: a stream's, a time's). */
    final Object event;
    private final JsonObject fields;
    final LineClaims.Line line;
    /** Only its cancels: another run of the rule is still going, or nobody has logged in yet. */
    private final boolean cancels;
    final Run<Declarative.Action> run;
    /** Within the event: only then can it be stopped or changed. */
    boolean within = true;
    /** Ticks it has gone on for. */
    int lived;
    /** Whether a step of it did something. */
    boolean acted;
    /** Its creator is away, a command needs them and nothing was done before: the fire counts as none. */
    boolean away;
    /** What it is doing, for what its failure means. */
    Declarative.Action current;
    /** What its deliver made of a claimed line, and why one failed ({@link Rule.Fired}). */
    String delivery, mind, nobody, failure;
    /** Whether it kept an answer: its fields hold words the server knows no author of. */
    private boolean answers;
    /** What to tell the player whose act it stopped, and the commands that must end before it is known. */
    private boolean canceled, instead, answered, told;
    int waiting;

    Firing(Rule rule, Object event, JsonObject fields, LineClaims.Line line, boolean cancels) {
        this(rule, event, fields, line, cancels, rule.spec.decl().then());
    }

    /** {@code steps}: what it runs of the rule's program. */
    Firing(Rule rule, Object event, JsonObject fields, LineClaims.Line line, boolean cancels, ua.zentix.almighty.flow.Flow<Declarative.Action> steps) {
        this.rule = rule;
        this.event = event;
        this.fields = fields == null ? new JsonObject() : fields;
        this.line = line;
        this.cancels = cancels;
        this.run = new Run<>(steps, this);
        // A name an answer is kept under is never the event's field, also before the answer is there.
        rule.spec.decl().kept().forEach(this.fields::remove);
    }

    @Override
    public JsonObject fields() {
        return fields;
    }

    /** What its files hold is asked as they are now, not as they were at the event: another wrote one meanwhile, or an earlier step of its own. */
    @Override
    public JsonObject seen() throws Exception {
        // The steps that cancel run while the event happens, on what its conditions just read.
        if (cancels || rule.spec.decl().files().isEmpty()) return fields;
        try {
            rule.look(fields);
        } catch (Exception e) {
            // No action's failure: what it says may quote the file, which is somebody's words.
            current = null;
            throw e;
        }
        return fields;
    }

    @Override
    public void keep(String name, JsonElement result) {
        fields.add(name, result);
        answers = true;
    }

    /** An answer nobody has stops the act where the rule might have: what protects something never lets through what it could not judge. A right its creator lacks stops nothing. */
    @Override
    public boolean ask(Declarative.Action question) throws Exception {
        current = question;
        try {
            seen();
        } catch (RuntimeException e) {
            // A file it asks with that cannot be read.
            throw unknown(e);
        }
        try {
            return rule.rules.guard.ask(rule.spec.creator(), event, Declarative.fill(question.text(), fields, true));
        } catch (Declarative.Unsafe e) {
            throw unknown(new ua.zentix.almighty.bridge.RpcException(409, Asks.UNKNOWN, e.getMessage()));
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            if (e.code().equals(Asks.UNKNOWN)) throw unknown(e);
            // What fits no command, or makes a search too wide, came with the event: whoever caused it gets past nothing by that.
            if ((e.code().equals(Asks.UNREAD) || e.code().equals(Asks.WIDE) || e.code().equals(Asks.AREA)) && Declarative.hasFields(question.text())) throw unknown(new ua.zentix.almighty.bridge.RpcException(409, Asks.UNKNOWN, e.getMessage()));
            throw e;
        }
    }

    private Exception unknown(Exception e) {
        if (!canceled && !rule.spec.decl().actions("cancel").isEmpty() && rule.rules.bus.cancellable(event)
                && rule.rules.guard.cancel(rule.spec.creator(), event) == null) {
            rule.rules.bus.cancel(event);
            canceled = true;
        }
        return e;
    }

    @Override
    public Run.Doing start(Declarative.Action a) throws Exception {
        current = a;
        if (a.kind().equals("cancel")) {
            Object e = event;
            if (!rule.rules.bus.cancellable(e)) throw new IllegalStateException(rule.spec.on() + " cannot be canceled");
            String why = rule.rules.guard.cancel(rule.spec.creator(), e);
            if (why != null) throw new IllegalStateException("not canceled: " + why);
            rule.rules.bus.cancel(e);
            canceled = true;
            acted = true;
            return Run.Doing.DONE;
        }
        if (a.kind().equals("alter")) {
            // Where a cancel may.
            String why = rule.rules.guard.cancel(rule.spec.creator(), event);
            if (why != null) throw new IllegalStateException("not altered: " + why);
            var changes = Declarative.changes(a, seen());
            ua.zentix.almighty.script.Alter.apply(event, changes, rule.rules.guard.owner(rule.spec.creator()));
            acted = true;
            // The steps after it see the event as it is now.
            if (rule.spec.decl().fills()) {
                var altered = changes.stream().map(ua.zentix.almighty.script.Alter.Change::property).filter(p -> !rule.spec.decl().kept().contains(p)).toList();
                JsonObject now = ua.zentix.almighty.script.Json.fields(event, altered::contains);
                for (String p : altered) if (now.has(p)) fields.add(p, now.get(p));
            }
            return Run.Doing.DONE;
        }
        // What follows a call is late: no cancel stands there.
        if (cancels) return a.kind().equals("call") ? () -> false : Run.Doing.DONE;
        seen();
        // It records into the rule's journal change: what a script's commands write is undoable too.
        Object[] done = {null};
        Exception failed = rule.rules.guard.recorded(rule.spec.creator(), rule.label(), () -> {
            try {
                done[0] = act(a);
                return null;
            } catch (Exception e) {
                return e;
            }
        });
        if (failed != null) throw failed;
        answered = true;
        // A command that waits for a name did nothing yet.
        acted |= waiting == 0 || !a.kind().equals("command");
        // Too many emits, say, turned it off meanwhile.
        if (rule.off != null) throw new Told();
        return (Run.Doing) done[0];
    }

    private Run.Doing act(Declarative.Action a) throws Exception {
        Declarative.Creator c = rule.spec.creator();
        Guard guard = rule.rules.guard;
        Declarative.Decl decl = rule.spec.decl();
        switch (a.kind()) {
            case "call" -> {
                return guard.call(c, rule.label(), a.target(), Declarative.fillArgs(a.args(), fields));
            }
            case "say" -> guard.say(c, rule.label(), filled(a.deliveries(), !decl.files().isEmpty()), decl.saysFile() || answers ? Words.withUnknown(fields) : fields);
            case "command" -> command(a, Declarative.fill(a.text(), fields, true));
            case "deliver" -> deliver(a);
            case "file" -> guard.file(c, rule.label(), Declarative.fill(a.target(), fields, true), a.mode(), a.args() != null ? Declarative.fillEdit(a.args(), fields).toString() :
                    a.target().startsWith(Declarative.CLIENT) ? Declarative.fillJson(a.text(), fields) : Declarative.fill(a.text(), fields, false));
            case "script" -> {
                // Its own Java edits are not recorded (undo reverts what the GM's own operations recorded:
                // its commands are): the rule's change is partial.
                ua.zentix.almighty.audit.Journal.Change ran = ua.zentix.almighty.audit.Journal.current();
                if (ran != null) ran.scripted();
                String error = rule.script(a.script(), event != null && within ? event : fields, fields);
                if (error != null) {
                    failure = error;
                    throw new Told();
                }
                instead = true;
            }
            default -> throw new IllegalStateException("unknown action " + a.kind());
        }
        return Run.Doing.DONE;
    }

    /** Runs a command, or, when it names a player the server has to ask about first, leaves it to run once that is known: only it waits. */
    private void command(Declarative.Action a, String command) throws Exception {
        CompletableFuture<?> names = rule.rules.guard.waits(rule.spec.creator(), List.of(command));
        if (names == null) {
            instead |= rule.rules.guard.command(rule.spec.creator(), event, fields, command, rule.label());
            return;
        }
        rule.waits(this);
        names.whenCompleteAsync((v, e) -> {
            rule.late(this, a, e, () -> instead |= rule.rules.guard.command(rule.spec.creator(), event, fields, command, rule.label()));
            tell();
        }, rule.rules.server);
    }

    private void deliver(Declarative.Action a) throws Exception {
        Guard guard = rule.rules.guard;
        String to = Declarative.fill(a.target(), fields, true).substring(5).toLowerCase(Locale.ROOT);
        to = line != null ? guard.taker(to, line.person(), line.name()) : guard.taker(to, fields);
        // The event goes on as it came: a mind reads a file itself, and sees then who wrote it.
        JsonObject heard = fields;
        if (!rule.spec.decl().files().isEmpty()) {
            heard = new JsonObject();
            for (var x : fields.entrySet()) if (!x.getKey().equals(Declarative.FILES)) heard.add(x.getKey(), x.getValue());
        }
        if (answers) heard = Words.alsoUnknown(heard, rule.spec.decl().kept());
        String note = a.text() == null ? null : Declarative.fill(a.text(), fields, false);
        String d = guard.deliver(rule.spec.creator(), rule.label(), to, note, heard, line);
        if (line != null && delivery == null) {
            delivery = d;
            mind = to;
        }
    }

    /** A say's deliveries with their fields filled: text with any value, the address only with plain names and numbers. */
    private JsonArray filled(JsonArray deliveries, boolean files) throws Declarative.Unsafe {
        JsonArray out = new JsonArray();
        for (JsonElement d : deliveries) {
            JsonObject o = d.getAsJsonObject().deepCopy();
            String to = Declarative.fill(o.get("to").getAsString(), fields, true);
            o.addProperty("to", to);
            if (o.get("text") instanceof com.google.gson.JsonPrimitive t) {
                if (files && Declarative.fileToMind(to, t.getAsString())) throw new IllegalStateException(Declarative.FILE_TO_MIND);
                // Escaped for people (Markup.line parses a rule's line there, and shows an untagged one unescaped):
                // notes to minds and outside streams keep a player's words exactly as written.
                o.addProperty("text", to.startsWith("to/") ? Declarative.fillText(t.getAsString(), fields) : Declarative.fill(t.getAsString(), fields, false));
            }
            out.add(o);
        }
        return out;
    }

    /**
     * Tells the player whose act it stopped, once what came in its place within the event is known: a command that waits for a
     * name first, steps that go on after it count as something. A click that it answered is no act it stopped.
     */
    void tell() {
        if (!canceled || told || waiting > 0) return;
        told = true;
        if (answered && rule.rules.bus.click(event)) return;
        rule.rules.guard.canceled(rule.spec.creator(), event, rule.label(), instead || !run.over());
    }
}
