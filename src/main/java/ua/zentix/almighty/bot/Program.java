package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Bot program: steps from one {@code bot.act} call, running on bot ticks; instant steps run consecutively
 * within one tick (at most {@link #MAX_INSTANT}). A step error stops the program. Results contain one entry
 * for each completed step.
 */
final class Program {
    static final int MAX_INSTANT = 64;

    final long id;
    private final List<Steps.Step> steps;
    private final JsonArray results = new JsonArray();
    private final CompletableFuture<JsonObject> done = new CompletableFuture<>();
    private JsonObject out = new JsonObject();
    private int index;
    private String state = "queued", error;
    /** The call already returned without waiting: completion emits {@code bot_done} to the feed. */
    volatile boolean detached;

    /** The player whose request gave this program (the call's ticket), or null when the agent acted on its own. */
    final UUID requester;
    /** The agent whose call gave this program ({@code internal} for scripts and rules): its work is that agent's. */
    final String agent;
    /** The scope it joined ({@code scope/Scopes}): a stop of it cancels the program, a pause holds it in place. */
    final String scope;

    Program(long id, List<Steps.Step> steps, UUID requester, String agent, String scope) {
        this.id = id;
        this.steps = steps;
        this.requester = requester;
        this.agent = agent;
        this.scope = scope;
    }

    CompletableFuture<JsonObject> done() {
        return done;
    }

    /** Program tick; true means finished (all steps or an error). */
    boolean tick(Bot bot) {
        if (state.equals("cancelled")) return true;
        // What was refused before it is none of its steps'.
        if (state.equals("queued")) bot.takeRefusal();
        state = "running";
        int instant = 0;
        while (index < steps.size()) {
            if (bot.loading() && !(steps.get(index) instanceof Steps.Walking)) return false;
            ServerPlayer p = bot.player();
            boolean finished;
            try {
                finished = steps.get(index).tick(bot, p, out);
            } catch (Steps.Failed e) {
                out.addProperty("step", index);
                out.addProperty("error", e.getMessage());
                results.add(out);
                error = "step " + index + ": " + e.getMessage();
                state = "failed";
                return true;
            }
            // Removed mid-step (a rule triggered by this step replaced the programs).
            if (state.equals("cancelled")) return true;
            if (!finished) return false;
            // An act the rights refused while this step ran (its own, a held key's, an arrow's): it names the act, as in the inbox.
            Bot.Refusal refused = bot.takeRefusal();
            if (refused != null && !out.has("refused")) out.addProperty("refused", refused.text());
            out.addProperty("step", index);
            results.add(out);
            out = new JsonObject();
            index++;
            if (++instant >= MAX_INSTANT && index < steps.size()) return false;
        }
        state = "done";
        return true;
    }

    /** Remove the program (a new one with {@code replace}, bot left): the step releases resources it holds itself. */
    void cancel(Bot bot, String why) {
        if (index < steps.size() && state.equals("running")) {
            try {
                steps.get(index).cancel(bot, bot.player());
            } catch (RuntimeException e) {
                // Also removed during bot disconnection, when an error would crash the server tick; its channel is closed, so no key matters any more.
                error = why + " (the step failed to release what it held: " + e + ")";
                state = "cancelled";
                return;
            }
        }
        state = "cancelled";
        error = why;
    }

    void complete() {
        done.complete(describe());
    }

    JsonObject describe() {
        JsonObject o = new JsonObject();
        o.addProperty("program", id);
        o.addProperty("state", state);
        if (scope != null) o.addProperty("scope", scope);
        o.addProperty("steps_done", index);
        o.addProperty("steps", steps.size());
        if (error != null) o.addProperty("error", error);
        o.add("results", results.deepCopy());
        return o;
    }
}
