package ua.zentix.almighty.command;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.audit.RevertReport;
import ua.zentix.almighty.audit.Undo;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Prompts;
import ua.zentix.almighty.work.Job;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * The undo commands of /almighty: undo a change or a request's changes, undo since, cancel a job.
 */
public final class UndoCommands {
    private UndoCommands() {}

    /**
     * {@code /almighty undo since <time> [agent|all] [force]}: {@code time} is a duration back from now ({@code 30m},
     * {@code 1h30m}, {@code 2d}) or the last {@code HH:MM} in the policy's timezone. Every change of that agent (or of
     * every agent) since then, newest first; one summary line when the last one ends.
     */
    static int undoSince(CommandSourceStack source, String time, String agent, boolean force) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        long since;
        java.time.Duration back = ua.zentix.almighty.policy.Roles.parse(time);
        if (back != null) {
            since = System.currentTimeMillis() - back.toMillis();
        } else {
            try {
                since = ua.zentix.almighty.policy.RoleCalls.until(time.replace('.', ':'), gm.policies().current().timezone(), java.time.Instant.now()) - 86_400_000L;
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                source.sendFailure(Component.literal("Since when: a duration (30m, 1h30m, 2d) or a time of day (12.30, or \"12:30\" in quotes), not " + time));
                return 0;
            }
        }
        String who = agent == null || agent.equals("all") ? null : agent;
        gm.audit().owner(source.getTextName(), "undo since", time + " " + (who == null ? "all" : who) + (force ? " force" : ""));
        String what = (who == null ? "every agent's changes" : "agent " + who + "'s changes") + " since " + time;
        source.sendSuccess(() -> Component.literal("Undoing " + what + ", newest first…"), true);
        gm.undo().undoSince(since, who, force).whenComplete((r, e) -> source.getServer().execute(() -> {
            if (e != null) {
                source.sendFailure(Component.literal("Undo since " + time + " stopped: " + e.getMessage()));
                return;
            }
            int all = r.getAsJsonArray("changes").size(), done = r.getAsJsonArray("reverted").size();
            StringBuilder line = new StringBuilder(all == 0 ? "Nothing to undo: no change of " + what
                    : "Undone " + done + " of " + all + " change(s) (" + what + ")");
            long conflicts = r.get("conflicts").getAsLong();
            if (conflicts > 0) line.append("; left as changed since: ").append(r.get("kept"));
            if (r.has("missed")) line.append("; not reached or not recorded: ").append(r.get("missed"));
            if (r.has("missing_mod")) line.append("; skipped blocks whose mod is gone: ").append(r.get("missing_mod"))
                    .append(force ? "" : " (force reverts those whose new block is gone)");
            if (r.has("failed")) line.append("; could not undo: ").append(AlmightyCommand.few(r.get("failed")));
            if (r.has("open")) line.append("; still being written, so left (undo them when they end): ").append(AlmightyCommand.few(r.get("open")));
            source.sendSuccess(() -> Component.literal(line.toString()), true);
        }));
        return 1;
    }

    /** {@code /almighty cancel <job|all>}: the owner ends a job (any agent's) or every job now; its change closes. */
    static int cancel(CommandSourceStack source, long job) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        if (job < 0) {
            int n = gm.cancelJobs(null, true);
            gm.audit().owner(source.getTextName(), "cancel", "all");
            source.sendSuccess(() -> Component.literal("Cancelled " + n + " job(s)"), true);
            return 1;
        }
        if (!gm.jobs().cancel(job)) {
            source.sendFailure(Component.literal("No job " + job + " is waiting or running"));
            return 0;
        }
        gm.audit().owner(source.getTextName(), "cancel", String.valueOf(job));
        source.sendSuccess(() -> Component.literal("Cancelled job " + job), true);
        return 1;
    }

    /** Undo a journal change: the player it was made for (typed by them), or the console / a level-4 operator. */
    static int undo(CommandSourceStack source, int id) {
        return undo(source, id, GmMessages.language(Mc.typedBy(source)));
    }

    /**
     * {@code /almighty undo <change>} (a receipt's [Undo]): reverts every change of the request {@code id} belongs to (a
     * house in three builds), newest first, each once the one before has ended, so a later build over an earlier one is
     * gone before the earlier one is compared with the world. What is undone already is skipped; the first piece that
     * fails ends it. Every reply is in the player's language, said once and only when known: "Undoing" only after the
     * undo started, a failure when it ends.
     */
    public static int undo(CommandSourceStack source, int id, String lang) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        boolean anyones = Mc.has(source, 4) || AlmightyCommand.isPolicyOwner(source);
        ServerPlayer typed = Mc.typedBy(source);
        List<Long> todo = new ArrayList<>();
        boolean found = false;
        for (long change : gm.receiptSender().requestChanges(id)) {
            JsonObject meta = gm.journal().describe(change);
            if (meta == null) continue;
            found = true;
            boolean mine = typed != null && meta.has("requester") && typed.getUUID().toString().equals(meta.get("requester").getAsString())
                    && !Journal.isUndo(meta);
            if (!mine && !anyones) {
                source.sendFailure(Prompts.line("almighty.undo.not_yours", lang));
                return 0;
            }
            if (meta.has("undone_by")) continue;
            // Still being made (a build that outlasted its call): it can be undone once it is done.
            if (meta.has("open")) {
                source.sendFailure(Prompts.line("almighty.undo.still_building", lang));
                return 0;
            }
            if (gm.undo().reverting(change)) {
                source.sendSuccess(() -> Prompts.line("almighty.undo.running", lang), false);
                return 0;
            }
            todo.add(change);
        }
        if (todo.isEmpty()) {
            if (found) source.sendSuccess(() -> Prompts.line("almighty.undo.already", lang), false);
            else source.sendFailure(Prompts.line("almighty.undo.none", lang));
            return 0;
        }
        CompletableFuture<Boolean> chain = CompletableFuture.completedFuture(true);
        for (long change : todo) chain = chain.thenCompose(ok -> ok ? revert(source, gm, change, lang, change == todo.getFirst()) : CompletableFuture.completedFuture(false));
        gm.audit().owner(source.getTextName(), "undo", (todo.size() == 1 ? "change " + todo.getFirst() : "changes " + todo));
        return 1;
    }

    /** One change's revert and what the player hears of it ({@code first}: "Undoing" is said once); whether all of it ran. */
    private static CompletableFuture<Boolean> revert(CommandSourceStack source, GmServer gm, long change, String lang, boolean first) {
        MinecraftServer server = source.getServer();
        // Read and grouped off the server thread (a large change would hold the tick), started on it.
        return CompletableFuture.supplyAsync(() -> {
            try {
                return gm.undo().revert(change, null, new JsonObject(), 0);
            } catch (RpcException e) {
                throw new CompletionException(e);
            }
        }).thenCompose(f -> f).handleAsync((started, e) -> {
            if (e != null) {
                failed(source, lang, Dispatch.cause(e));
                return CompletableFuture.completedFuture(false);
            }
            if (first) source.sendSuccess(() -> Prompts.line("almighty.undo.started", lang), false);
            // Its pieces run over later ticks: one that fails (a timeout) is told once all have ended.
            List<Job> jobs = tellLeft(source, lang, started.getAsJsonObject());
            return ended(jobs).thenApplyAsync(x -> {
                boolean all = true;
                for (Job job : jobs) {
                    if (job.state() == Job.State.DONE) continue;
                    all = false;
                    JsonObject d = job.describe();
                    source.sendFailure(undoFailure("almighty.undo.partial", lang, source,
                            "#" + job.id() + ", " + job.state().id() + (d.has("error") ? ": " + d.get("error").getAsString() : "")));
                }
                return all;
            }, server);
        }, server).thenCompose(f -> f);
    }

    private static void failed(CommandSourceStack source, String lang, Throwable cause) {
        String why = String.valueOf(cause.getMessage());
        // Two clicks at once: the other one is undoing it.
        if (cause instanceof RpcException r && r.status() == 409 && (why.contains("already undone") || why.contains("being undone already"))) {
            source.sendSuccess(() -> Prompts.line(why.contains("already undone") ? "almighty.undo.already" : "almighty.undo.running", lang), false);
            return;
        }
        source.sendFailure(undoFailure("almighty.undo.failed", lang, source, why));
    }

    private static CompletableFuture<Void> ended(List<Job> jobs) {
        return CompletableFuture.allOf(jobs.stream().map(Job::done).toArray(CompletableFuture[]::new));
    }

    /**
     * G123: once a revert's pieces end, the player who asked is told in one line what stayed as it was (changed since:
     * a block built over, drops someone took) and what it could not reach (unloaded, offline, not recorded), from the
     * revert's own report; nothing when everything came back. Returns the pieces.
     */
    public static List<Job> tellLeft(CommandSourceStack source, String lang, JsonObject result) {
        GmServer gm = GmServer.of(source.getServer());
        List<Job> jobs = new ArrayList<>();
        for (JsonElement j : result.getAsJsonArray("jobs")) {
            if (gm != null && gm.jobs().get(j.getAsLong()) instanceof Job job) jobs.add(job);
        }
        ended(jobs).thenRun(() -> source.getServer().execute(() -> {
            long[] left = RevertReport.left(Undo.finished(result, jobs));
            long kept = left[0], missed = left[1];
            if (kept + missed == 0) return;
            source.sendSuccess(() -> Prompts.line("almighty.undo.left", lang, String.valueOf(kept), String.valueOf(missed)), false);
        }));
        return jobs;
    }

    /**
     * A failed undo in plain words (lead's P7: never a raw exception in the line); operators (level 4) find the
     * server's reason on hover, in English, for the log they may read next.
     */
    private static Component undoFailure(String key, String lang, CommandSourceStack source, String reason) {
        Component line = Prompts.line(key, lang);
        if (!Mc.has(source, 4)) return line;
        Component hover = GmMessages.get("almighty.undo.reason", lang, reason);
        return line.copy().withStyle(s -> s.withHoverEvent(Mc.showText(hover)));
    }
}
