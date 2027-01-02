package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.flow.Flow;
import ua.zentix.almighty.flow.Run;
import ua.zentix.almighty.query.Fields;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bot program: the steps of one {@code bot.act} call, a {@link Flow} whose single steps are {@link Steps}, running on bot
 * ticks; instant steps run consecutively within one tick. A step error stops the program.
 *
 * <p>Its conditions see the bot's own state (what {@code bot} answers), {@code ticks} (since the program began), {@code last}
 * (the last step's result) and what steps kept with {@code as}; {@code {name.field}} in a step's text stands for such a kept
 * value. The answer holds one result for each step, by its place: of one done several times the latest, with {@code times}.
 */
final class Program implements Run.Host<Program.Leaf> {
    static final int MAX_STEPS = 256;
    /** What to do with a longer list: a script that reads only the limit sends the same again, and its bots stand still meanwhile. */
    private static final String SPLIT = " in one program (those inside if and repeat count too). Nothing of it was begun: split the list and send the rest as the next act,"
            + " without replace; it waits behind this one and begins as this one ends";
    /** Steps begun in one tick. */
    static final int MAX_INSTANT = 64;
    /** Creatures looked at in one tick before the next step waits for another: with it the worst tick beside 300 of them took 7 ms (GmBotProgramGameTests). */
    static final int MAX_LOOKED = 512;
    /** A kept value put into a step's text: nobody's words can become a command or a selector by it. */
    private static final Pattern FIELD = Pattern.compile("\\{([A-Za-z_][A-Za-z0-9_]*)((?:\\.[A-Za-z0-9_]+)*)}");
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9_:.\\-]{1,64}");

    /** One bot step as it was given, read anew each time it is done, and its place ({@code 2}, {@code 1.repeat.0}). */
    record Leaf(JsonObject given, String at) {}

    /** Reads and checks the steps (no world access: the bridge thread). */
    static Flow<Leaf> parse(JsonArray steps) throws RpcException {
        Flow<Leaf> flow = Flow.parse(steps, "actions", (step, at) -> {
            if (!(step instanceof JsonObject o)) throw RpcException.badRequest(at + ": expected an object, for example {\"hold\": \"forward\"}");
            try {
                Args a = new Args(o);
                Steps.step(a);
                a.nothingElse("", "a step is one action with its own fields; another action is the next step");
            } catch (RpcException x) {
                throw RpcException.badRequest(at + ": " + x.getMessage());
            }
            return new Leaf(o, at.substring("actions.".length()));
        }, MAX_STEPS, SPLIT);
        for (String name : flow.kept()) {
            if (name.equals("ticks") || name.equals("last") || Bot.LIGHT.contains(name) || Bot.HEAVY.contains(name)) {
                throw RpcException.badRequest("as: " + name + " is the bot's own field: another name");
            }
        }
        return flow;
    }

    final long id;
    private final Bot bot;
    private final Flow<Leaf> flow;
    private final Run<Leaf> run;
    private final Set<String> names;
    private final int steps;
    private final Map<String, JsonObject> results = new LinkedHashMap<>();
    private final JsonObject kept = new JsonObject();
    private final CompletableFuture<JsonObject> done = new CompletableFuture<>();
    private JsonObject last = new JsonObject();
    /** The step under way. */
    private Leaf now;
    private boolean walking;
    private int begun;
    /** Its own ticks: a pause of its scope does not count. */
    private long ticks;
    /** Whether its conditions ask for more than what is at hand ({@link Bot#LIGHT}), and whether it loops. */
    private final boolean all, loops;
    /** The bot's fields, worked out anew after each step and each tick. */
    private JsonObject seen;
    private JsonObject under = new JsonObject();
    private String state = "queued", error;
    /** The call already returned without waiting: completion emits {@code bot_done} to the feed. */
    volatile boolean detached;

    /** Whose call gave this program: a button it presses is bound by what they may do. */
    final Caller caller;
    /** The player whose request gave this program (the call's ticket), or null when the agent acted on its own. */
    final UUID requester;
    /** The agent whose call gave this program ({@code internal} for scripts and rules): its work is that agent's. */
    final String agent;
    /** The scope it joined ({@code scope/Scopes}): a stop of it cancels the program, a pause holds it in place. */
    final String scope;

    Program(long id, Bot bot, Flow<Leaf> flow, Caller caller, String scope) {
        this.id = id;
        this.bot = bot;
        this.flow = flow;
        this.caller = caller;
        requester = caller.requester();
        agent = caller.name();
        this.scope = scope;
        run = new Run<>(flow, this);
        names = flow.kept();
        steps = flow.leaves().size();
        all = flow.conditions().stream().flatMap(c -> c.paths().stream()).map(p -> p.split("\\.")[0])
                .anyMatch(p -> Bot.HEAVY.contains(p));
        boolean[] any = {false};
        flow.each(s -> any[0] |= s instanceof Flow.Repeat<Leaf>);
        loops = any[0];
    }

    CompletableFuture<JsonObject> done() {
        return done;
    }

    /** Program tick; true means finished (all steps or an error). */
    boolean tick() {
        if (state.equals("cancelled")) return true;
        if (state.equals("queued")) {
            // What was refused before it is none of its steps'.
            bot.takeRefusal();
        } else {
            ticks++;
        }
        state = "running";
        begun = 0;
        bot.looked = 0;
        seen = null;
        // Its keys would do nothing while its level loads; a way somewhere counts on.
        boolean first = now == null && flow.steps().getFirst() instanceof Flow.Do<Leaf>;
        if (waits() && !walking && !first) return false;
        try {
            boolean over = run.tick();
            // Removed mid-step (a rule triggered by this step replaced the programs).
            if (state.equals("cancelled")) return true;
            if (!over) return false;
        } catch (Steps.Failed | RpcException e) {
            if (state.equals("cancelled")) return true;
            under.addProperty("error", e.getMessage());
            result(now, under);
            error = "step " + now.at() + ": " + e.getMessage();
            state = "failed";
            return true;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            // No step throws another.
            throw new IllegalStateException(e);
        }
        state = "done";
        return true;
    }

    /**
     * Whether steps wait for the bot: its level loads, when its keys would do nothing, or it is dead and comes back by itself in
     * a program that loops, which outlives that.
     */
    private boolean waits() {
        return bot.loading() || loops && bot.autoRespawn && bot.player().isDeadOrDying();
    }

    @Override
    public JsonObject fields() {
        if (seen == null) seen = bot.fields(all);
        JsonObject o = seen;
        o.addProperty("ticks", ticks);
        o.add("last", last);
        for (var e : kept.entrySet()) o.add(e.getKey(), e.getValue());
        return o;
    }

    @Override
    public void keep(String name, JsonElement result) {
        kept.add(name, result);
    }

    @Override
    public Run.Doing start(Leaf leaf) throws RpcException {
        now = leaf;
        under = new JsonObject();
        Steps.Step step = Steps.step(new Args(filled(leaf.given()).getAsJsonObject()));
        JsonObject out = under;
        return new Run.Doing() {
            private boolean going;

            @Override
            public boolean ended() {
                if (!going && (bot.looked > MAX_LOOKED || ++begun > MAX_INSTANT)) return false;
                going = true;
                walking = step instanceof Steps.Walking;
                if (waits() && !walking) return false;
                seen = null;
                if (!step.tick(bot, bot.player(), out)) return false;
                walking = false;
                // An act the rights refused while this step ran (its own, a held key's, an arrow's): it names the act, as in the inbox.
                Bot.Refusal refused = bot.takeRefusal();
                if (refused != null && !out.has("refused")) out.addProperty("refused", refused.text());
                Program.this.result(leaf, out);
                return true;
            }

            @Override
            public JsonElement result() {
                return out;
            }

            @Override
            public void cancel() {
                walking = false;
                step.cancel(bot, bot.player());
            }
        };
    }

    /** What the loop's own steps hold is let go with it: a key held on would carry the bot away. */
    @Override
    public void left(Flow.Repeat<Leaf> loop) {
        Set<Controls.Key> keys = EnumSet.noneOf(Controls.Key.class);
        Flow.each(loop.steps(), s -> {
            if (!(s instanceof Flow.Do<Leaf> d) || !d.leaf().given().has("hold")) return;
            try {
                keys.addAll(Steps.keys(new Args(d.leaf().given()), "hold"));
            } catch (RpcException e) {
                throw new IllegalStateException(e);
            }
        });
        if (bot.online()) for (Controls.Key key : keys) bot.controls.release(bot.player(), key);
    }

    private void result(Leaf leaf, JsonObject out) {
        JsonObject before = results.get(leaf.at());
        JsonObject o = out.deepCopy();
        if (leaf.at().chars().allMatch(Character::isDigit)) o.addProperty("step", Integer.parseInt(leaf.at()));
        else o.addProperty("step", leaf.at());
        if (before != null) o.addProperty("times", before.has("times") ? before.get("times").getAsInt() + 1 : 2);
        results.put(leaf.at(), o);
        last = o;
    }

    /** The step with each {@code {name.field}} of a kept result filled in; a text without one stays as it is. */
    private JsonElement filled(JsonElement e) throws RpcException {
        if (names.isEmpty()) return e;
        if (e instanceof JsonObject o) {
            JsonObject out = new JsonObject();
            for (var x : o.entrySet()) out.add(x.getKey(), filled(x.getValue()));
            return out;
        }
        if (e instanceof JsonArray a) {
            JsonArray out = new JsonArray();
            for (JsonElement x : a) out.add(filled(x));
            return out;
        }
        if (!(e instanceof JsonPrimitive p) || !p.isString()) return e;
        Matcher m = FIELD.matcher(p.getAsString());
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            if (!names.contains(m.group(1))) {
                m.appendReplacement(out, Matcher.quoteReplacement(m.group()));
                continue;
            }
            JsonElement v = Fields.at(kept, m.group(1) + m.group(2));
            if (!(v instanceof JsonPrimitive value) || !SAFE.matcher(value.getAsString()).matches()) {
                throw new Steps.Failed(m.group() + (v == null ? ": no such value was kept" : ": only letters, digits and _ : . - are put into a step"));
            }
            m.appendReplacement(out, Matcher.quoteReplacement(value.getAsString()));
        }
        return new JsonPrimitive(m.appendTail(out).toString());
    }

    /** Remove the program (a new one with {@code replace}, bot left): the step releases resources it holds itself. */
    void cancel(String why) {
        boolean ran = state.equals("running");
        state = "cancelled";
        error = why;
        if (!ran) return;
        try {
            run.stop();
        } catch (RuntimeException e) {
            // Also removed during bot disconnection, when an error would crash the server tick; its channel is closed, so no key matters any more.
            error = why + " (the step failed to release what it held: " + e + ")";
        }
    }

    void complete() {
        done.complete(describe());
    }

    JsonObject describe() {
        JsonObject o = new JsonObject();
        o.addProperty("program", id);
        o.addProperty("state", state);
        if (scope != null) o.addProperty("scope", scope);
        o.addProperty("steps_done", results.values().stream().filter(r -> !r.has("error") || r.has("times")).count());
        o.addProperty("steps", steps);
        if (error != null) o.addProperty("error", error);
        JsonArray list = new JsonArray();
        for (JsonObject r : results.values()) list.add(r.deepCopy());
        o.add("results", list);
        return o;
    }
}
