package ua.zentix.almighty.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agent;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Bridge;
import ua.zentix.almighty.platform.Mc;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The undo commands of /almighty: undo a change or a request's changes, undo since, cancel a job, change lists.
 */
public final class UndoCommands {
    private UndoCommands() {}

    static int change(CommandContext<CommandSourceStack> c, String what) {
        CommandSourceStack source = c.getSource();
        Bridge bridge = AlmightyCommand.need(source);
        if (bridge == null) return 0;
        String name = StringArgumentType.getString(c, "name");
        Agents agents = bridge.agents();
        try {
            String done = switch (what) {
                case "add" -> {
                    Path file = agents.add(name);
                    yield "Agent " + name + " added; its token is in " + file.toAbsolutePath();
                }
                case "remove" -> {
                    agents.remove(name);
                    yield "Agent " + name + " removed; its token no longer works";
                }
                default -> {
                    Path file = agents.revoke(name);
                    yield "Token of agent " + name + " rotated: the old one no longer works; the new one is in " + file.toAbsolutePath();
                }
            };
            source.sendSuccess(() -> Component.literal(done), true);
            return 1;
        } catch (IllegalArgumentException | IllegalStateException | IOException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
    }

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
            if (conflicts > 0) line.append("; ").append(conflicts).append(" position(s) changed since were left (conflicts)");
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
    /**
     * Undo every change of one request ({@code group}, newest first), one after another: each revert starts once the
     * one before has finished, so a later build over an earlier one is reverted before the earlier one (no false
     * conflicts). The same rules per change as a single undo; changes already undone are skipped. One "Undoing" line,
     * a line for a piece that did not finish, and the rest stops there.
     */
    static int undoAll(CommandSourceStack source, GmServer gm, int shown, List<Long> group, String lang) {
        List<Long> todo = new java.util.ArrayList<>();
        boolean level4 = Mc.has(source, 4) || AlmightyCommand.isPolicyOwner(source);
        net.minecraft.server.level.ServerPlayer typed = Mc.typedBy(source);
        for (long id : group) {
            var meta = gm.journal().describe(id);
            if (meta == null || meta.has("undone_by")) continue;
            boolean mine = typed != null && meta.has("requester") && typed.getUUID().toString().equals(meta.get("requester").getAsString())
                    && !meta.get("method").getAsString().equals("undo");
            if (!mine && !level4) {
                source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.not_yours", lang, String.valueOf(shown)));
                return 0;
            }
            if (gm.undo().reverting(id)) {
                source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.running", lang, String.valueOf(shown)), false);
                return 0;
            }
            todo.add(id);
        }
        if (todo.isEmpty()) {
            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.already", lang, String.valueOf(shown)), false);
            return 0;
        }
        var server = source.getServer();
        java.util.concurrent.CompletableFuture<Boolean> chain = java.util.concurrent.CompletableFuture.completedFuture(true);
        boolean[] first = {true};
        for (long id : todo) {
            chain = chain.thenCompose(ok -> {
                if (!ok) return java.util.concurrent.CompletableFuture.completedFuture(false);
                return java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        return gm.undo().revert(id, null, new com.google.gson.JsonObject(), 0);
                    } catch (ua.zentix.almighty.bridge.RpcException e) {
                        throw new java.util.concurrent.CompletionException(e);
                    }
                }).thenCompose(f -> f).handle((started, e) -> {
                    java.util.concurrent.CompletableFuture<Boolean> ended = new java.util.concurrent.CompletableFuture<>();
                    server.execute(() -> {
                        Throwable cause = e instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e;
                        if (cause != null) {
                            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.failed", lang, String.valueOf(shown),
                                    String.valueOf(cause.getMessage())));
                            ended.complete(false);
                            return;
                        }
                        if (first[0]) {
                            first[0] = false;
                            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.started", lang, String.valueOf(shown)), false);
                        }
                        List<ua.zentix.almighty.work.Job> jobs = new java.util.ArrayList<>();
                        for (com.google.gson.JsonElement j : started.getAsJsonObject().getAsJsonArray("jobs")) {
                            ua.zentix.almighty.work.Job job = gm.jobs().get(j.getAsLong());
                            if (job != null) jobs.add(job);
                        }
                        tellLeft(source, lang, List.of(started.getAsJsonObject()), jobs);
                        java.util.concurrent.CompletableFuture.allOf(jobs.stream().map(ua.zentix.almighty.work.Job::done)
                                .toArray(java.util.concurrent.CompletableFuture[]::new)).thenRun(() -> server.execute(() -> {
                            for (ua.zentix.almighty.work.Job job : jobs) {
                                if (job.state() != ua.zentix.almighty.work.Job.State.DONE) {
                                    source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.partial", lang, String.valueOf(shown),
                                            "#" + job.id() + ", " + job.state().id()));
                                    ended.complete(false);
                                    return;
                                }
                            }
                            ended.complete(true);
                        }));
                    });
                    return ended;
                }).thenCompose(f -> f);
            });
        }
        gm.audit().owner(source.getTextName(), "undo", "changes " + todo);
        return 1;
    }

    /**
     * G123: once a revert's pieces end, the player who asked is told in one line what stayed as it was (changed since:
     * a block built over, drops someone took) and what it could not reach (unloaded, offline, not recorded), from the
     * revert's own report; nothing when everything came back.
     */
    static void tellLeft(CommandSourceStack source, String lang, List<com.google.gson.JsonObject> results, List<ua.zentix.almighty.work.Job> jobs) {
        java.util.concurrent.CompletableFuture.allOf(jobs.stream().map(ua.zentix.almighty.work.Job::done)
                .toArray(java.util.concurrent.CompletableFuture[]::new)).thenRun(() -> source.getServer().execute(() -> {
            List<com.google.gson.JsonObject> ds = new java.util.ArrayList<>();
            for (ua.zentix.almighty.work.Job j : jobs) ds.add(j.describe());
            long kept = 0, missed = 0;
            for (com.google.gson.JsonObject r : results) {
                long[] l = ua.zentix.almighty.audit.RevertReport.left(ua.zentix.almighty.audit.RevertReport.of(r, ds, null));
                kept += l[0];
                missed += l[1];
            }
            if (kept + missed == 0) return;
            long k = kept, m = missed;
            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.left", lang, String.valueOf(k), String.valueOf(m)), false);
        }));
    }

    static int undo(CommandSourceStack source, int id) {
        net.minecraft.server.level.ServerPlayer typed = Mc.typedBy(source);
        return undo(source, id, ua.zentix.almighty.feed.GmMessages.language(typed));
    }

    /**
     * {@code /almighty undo <change>} (a receipt's [Undo]): every reply in the player's language (lead's N7), said once
     * and only when known (N8: "Undoing" only after the undo started; a second click says plainly it is already undone).
     */
    public static int undo(CommandSourceStack source, int id, String lang) {
        GmServer gm = GmServer.of(source.getServer());
        if (gm == null) return 0;
        // A receipt's request made several changes (a house in three builds): its [Undo] reverts them all.
        List<Long> group = gm.requestChanges(id);
        if (group.size() > 1) return undoAll(source, gm, id, group, lang);
        var meta = gm.journal().describe(id);
        if (meta == null) {
            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.none", lang));
            return 0;
        }
        boolean mine = Mc.typedBy(source) instanceof net.minecraft.server.level.ServerPlayer p && meta.has("requester")
                && p.getUUID().toString().equals(meta.get("requester").getAsString()) && !meta.get("method").getAsString().equals("undo");
        if (!mine && !Mc.has(source, 4) && !AlmightyCommand.isPolicyOwner(source)) {
            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.not_yours", lang));
            return 0;
        }
        if (meta.has("undone_by")) {
            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.already", lang), false);
            return 0;
        }
        // Still being made (a build that outlasted its call): it can be undone once it is done, said plainly.
        if (meta.has("open")) {
            source.sendFailure(ua.zentix.almighty.policy.Prompts.line("almighty.undo.still_building", lang));
            return 0;
        }
        // Still running (it may yet fail): said as such, not as done.
        if (gm.undo().reverting(id)) {
            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.running", lang), false);
            return 0;
        }
        // Told when the revert ends (stability audit M3): it can fail after it started (chunk budget, a missing
        // dimension, a timeout), and "Undoing" alone would then be untrue.
        // Read and grouped off the server thread (a large change would hold the tick), started on it.
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                return gm.undo().revert(id, null, new com.google.gson.JsonObject(), 0);
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                throw new java.util.concurrent.CompletionException(e);
            }
        }).thenCompose(f -> f).whenComplete((started, e) -> source.getServer().execute(() -> {
            Throwable cause = e instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e;
            if (cause != null) {
                // Two clicks at once: the other one is undoing it.
                String m = cause.getMessage() == null ? "" : cause.getMessage();
                if (cause instanceof ua.zentix.almighty.bridge.RpcException r && r.status() == 409 && (m.contains("already undone") || m.contains("being undone already"))) {
                    String key = m.contains("already undone") ? "almighty.undo.already" : "almighty.undo.running";
                    source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line(key, lang), false);
                    return;
                }
                source.sendFailure(undoFailure("almighty.undo.failed", lang, source, String.valueOf(cause.getMessage())));
                return;
            }
            source.sendSuccess(() -> ua.zentix.almighty.policy.Prompts.line("almighty.undo.started", lang), false);
            // Its pieces run over later ticks: a piece that fails (a timeout) is told when it ends.
            List<ua.zentix.almighty.work.Job> jobs = new java.util.ArrayList<>();
            for (com.google.gson.JsonElement j : started.getAsJsonObject().getAsJsonArray("jobs")) {
                ua.zentix.almighty.work.Job job = gm.jobs().get(j.getAsLong());
                if (job == null) continue;
                jobs.add(job);
                job.done().thenAccept(d -> source.getServer().execute(() -> {
                    if (job.state() != ua.zentix.almighty.work.Job.State.DONE) {
                        source.sendFailure(undoFailure("almighty.undo.partial", lang, source,
                                "#" + job.id() + ", " + job.state().id() + (d.has("error") ? ": " + d.get("error").getAsString() : "")));
                    }
                }));
            }
            tellLeft(source, lang, List.of(started.getAsJsonObject()), jobs);
        }));
        gm.audit().owner(source.getTextName(), "undo", "change " + id);
        return 1;
    }

    /**
     * A failed undo in plain words (lead's P7: never a raw exception in the line); operators (level 4) find the
     * server's reason on hover, in English, for the log they may read next.
     */
    static Component undoFailure(String key, String lang, CommandSourceStack source, String reason) {
        Component line = ua.zentix.almighty.policy.Prompts.line(key, lang);
        if (!Mc.has(source, 4)) return line;
        Component hover = ua.zentix.almighty.feed.GmMessages.get("almighty.undo.reason", lang, reason);
        return line.copy().withStyle(s -> s.withHoverEvent(Mc.showText(hover)));
    }
}
