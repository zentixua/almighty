package ua.zentix.almighty.act;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.GameProfileArgument;
import com.mojang.brigadier.context.StringRange;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Player names in the GM's commands, looked up before the command runs. A game profile argument ({@code whitelist},
 * {@code op}, {@code ban}, {@code pardon}, a mod's own) only keeps its name when it is parsed; as the command runs vanilla
 * asks the server's name cache, and that asks Mojang for a name it does not hold, on the server thread: 0.2 s
 * at best, 16 s while Mojang does not answer (measured: authlib tries three times, 5 s each). The names are read from vanilla's
 * parse by the argument's type; those the cache does not hold are asked for off the thread through the same cache, whose
 * answer (an offline-mode server's own profile too) the command then finds there.
 *
 * <p>A call waits for its names, then runs as ever ({@link #known}). A line of a rule or a {@code gm.sync} block has no call
 * that could wait: it runs as a job once they are known ({@link #later}). A name nobody has is not kept by
 * the cache, so vanilla would ask again: the command does not run, and the answer says so.
 */
public final class ProfileNames {
    /** How long a call waits for its names, as the other tools' default wait. */
    private static final int WAIT_SECONDS = 30;

    private ProfileNames() {}

    /** The names in one parsed command that running it would look up. Server thread. */
    static Set<String> unknown(MinecraftServer server, ParseResults<CommandSourceStack> parsed) {
        Set<String> out = new LinkedHashSet<>();
        if (!CommandWalk.complete(parsed)) return out;
        CommandWalk.read(CommandTree.of(server), parsed, new CommandWalk.Reader() {
            @Override
            public void argument(String name, Object value, StringRange range, boolean inExecute) {
                if (!(value instanceof GameProfileArgument.Result) || value instanceof GameProfileArgument.SelectorResult) return;
                String player = range.get(parsed.getReader().getString());
                if (!Mc.knowsProfile(server, player)) out.add(player);
            }
        });
        return out;
    }

    /** As {@link #unknown(MinecraftServer, ParseResults)} for command lines, with or without their slash. */
    static Set<String> unknown(MinecraftServer server, List<String> lines) {
        Set<String> out = new LinkedHashSet<>();
        CommandSourceStack source = server.createCommandSourceStack();
        for (String line : lines) out.addAll(unknown(server, CommandTree.of(server).parse(CommandWalk.unslash(line.strip()), source)));
        return out;
    }

    /** Thrown on the server thread before a call did anything: these names first. */
    private static final class Unknown extends RuntimeException {
        final transient Set<String> names;

        Unknown(Set<String> names) {
            super(null, null, false, false);
            this.names = names;
        }
    }

    /**
     * {@code run} on the server thread, once every player name in {@code lines} is known; in the same server task when they
     * are. Else it goes on later as the same call (caller, change, the approval it runs by), unless it was paused meanwhile;
     * a stop {@code onMain} sees itself.
     */
    public static <T> CompletableFuture<T> known(GmServer gm, List<String> lines, GmServer.MainCall<T> run) {
        Caller caller = Dispatch.current();
        Journal.Change change = Journal.current();
        Confirmations.Pending approved = Confirmations.running();
        return gm.onMain(() -> {
            Set<String> names = unknown(gm.server(), lines);
            if (!names.isEmpty()) throw new Unknown(names);
            return run.run();
        }).exceptionallyCompose(e -> !(cause(e) instanceof Unknown u) ? CompletableFuture.failedFuture(e)
                : lookUp(gm.server(), u.names).thenCompose(v -> Dispatch.as(caller, () -> Journal.with(change, () -> gm.onMain(() -> {
                    gm.refusePaused(caller);
                    return Confirmations.within(approved, run::run);
                })))));
    }

    /**
     * Asks for {@code names} off the server thread, one after another (each answer rewrites the cache's file). Fails with
     * 404 for a name nobody has and 503 when the answers take too long; what was found by then stays in the cache.
     */
    private static CompletableFuture<Void> lookUp(MinecraftServer server, Set<String> names) {
        CompletableFuture<Void> out = new CompletableFuture<>();
        Mc.ioPool().execute(() -> {
            List<String> nobody = new ArrayList<>();
            try {
                for (String name : names) {
                    if (out.isDone()) return;
                    if (Mc.findProfile(server, name) == null) nobody.add(name);
                }
            } catch (RuntimeException e) {
                out.completeExceptionally(e);
                return;
            }
            if (nobody.isEmpty()) out.complete(null);
            else out.completeExceptionally(RpcException.notFound("No player has the name " + String.join(", ", nobody)
                    + " (or Mojang did not answer): nothing ran"));
        });
        return out.orTimeout(WAIT_SECONDS, TimeUnit.SECONDS).exceptionallyCompose(e -> CompletableFuture.failedFuture(
                cause(e) instanceof java.util.concurrent.TimeoutException ? RpcException.unavailable("Mojang did not say within " + WAIT_SECONDS
                        + " s who " + String.join(", ", names) + " is: nothing ran. Try again later") : cause(e)));
    }

    private static Throwable cause(Throwable e) {
        return e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
    }

    /** The result of a line that waits for {@code names}: {@code run}, its own way to run, is called by a job once they are known. */
    static JsonObject later(GmServer gm, String command, Set<String> names, Supplier<JsonElement> run) {
        try {
            gm.jobs().admit();
        } catch (RpcException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        Job job = gm.jobs().submit(new NamesJob(command, lookUp(gm.server(), names), run));
        JsonObject out = new JsonObject();
        out.addProperty("command", command);
        out.addProperty("ok", true);
        out.addProperty("job", job.id());
        com.google.gson.JsonArray said = new com.google.gson.JsonArray();
        said.add("Looking up " + String.join(", ", names) + " off the tick first; job #" + job.id() + " then runs the command (job {id} has its result).");
        out.add("output", said);
        return out;
    }

    /** One command that waits for its names; a pause of its scope holds it, a stop of its scope cancels it ({@code effects}). */
    private static final class NamesJob extends Job {
        private final String command;
        private final CompletableFuture<Void> names;
        private final Supplier<JsonElement> run;
        private JsonElement result;

        NamesJob(String command, CompletableFuture<Void> names, Supplier<JsonElement> run) {
            super("command");
            this.command = command;
            this.names = names;
            this.run = run;
        }

        @Override
        public boolean effects() {
            return true;
        }

        @Override
        protected void step(Budget budget) {
            if (!names.isDone()) return;
            try {
                names.join();
            } catch (CompletionException e) {
                fail(String.valueOf(cause(e).getMessage()));
                return;
            }
            running();
            result = run.get();
            if (ua.zentix.almighty.policy.Decisions.failed(result)) fail("The command failed (result)");
            else finish();
        }

        @Override
        protected void release() {
            names.cancel(false);
        }

        @Override
        protected void details(JsonObject out) {
            out.addProperty("command", command);
            if (result != null) out.add("result", result);
        }
    }
}
