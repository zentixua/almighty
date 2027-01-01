package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.DocumentChanges;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Uuids;
import ua.zentix.almighty.policy.ConfigFiles;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.rules.RuleUndo;
import ua.zentix.almighty.scope.ScopeMethods;
import ua.zentix.almighty.scope.ScopePaths;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.work.Jobs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Undo: reverting what a journal change recorded (conflict-aware), a victim's restore of their part, and
 * {@code /almighty undo since}: which changes, and who may. The journal records, {@link Revert} puts back.
 */
public final class Undo {
    private final GmServer gm;
    private final MinecraftServer server;
    private final Journal journal;
    private final Jobs jobs;
    private final Gate gate;
    private final DocumentChanges documents;

    public Undo(GmServer gm, MinecraftServer server, Journal journal, Jobs jobs, Gate gate, DocumentChanges documents) {
        this.gm = gm;
        this.server = server;
        this.journal = journal;
        this.jobs = jobs;
        this.gate = gate;
        this.documents = documents;
        this.queuing = gm::onMain;
    }

    /** {@code /almighty undo since} reaches every change the journal keeps (never only the newest part of them). */
    public static final int UNDO_SINCE_MAX = Journal.MAX_CHANGES;

    /**
     * {@code /almighty undo since <time> [agent]}: every change by {@code agent}
     * (null: by any agent, not the owner's own {@code internal} ones) made at or after {@code since} (epoch ms), not yet
     * undone and not itself an undo, reverted newest first, each after the one before has finished (the same chained
     * revert as a request's [Undo]). A change that cannot be reverted is reported and the rest go on. Completes on the
     * server thread with one summary: {@code changes}, {@code reverted}, {@code conflicts}, {@code missing_mod},
     * {@code failed}, and {@code open}: changes still being written (a running job or call), left for a later undo.
     * {@code force}: the owner's force for blocks whose mod is gone (see {@link #revert}). Server thread.
     */
    public CompletableFuture<JsonObject> undoSince(long since, String agent, boolean force) {
        // Every open minute-change of rules and GM datapacks closes now, any agent's (harmless: the next fire
        // opens a new one), so their writes so far are reverted, not skipped; what is still open after that (a running
        // job or call) is named.
        gm.ruleChanges().close();
        // An undo whose target was made in the window cancels out with it (the target is undone, so it is
        // skipped): reverting the undo alone would redo the target. An undo of older work, or of work outside the
        // agents concerned, is the GM's work like any other and is reverted.
        Predicate<JsonObject> whose = e -> agent != null ? e.get("agent").getAsString().equals(agent)
                // every agent: not the owner's own in-process changes, but the GM's datapacks' functions
                : !e.get("agent").getAsString().equals(Caller.INTERNAL.name())
                        || e.get("method").getAsString().startsWith("pack ");
        // Only a target this undo since would itself revert cancels its undo (tenth audit): an agent's undo of another
        // agent's or the owner's recent work is that agent's work and is walked back.
        Set<Long> cancelling = new HashSet<>();
        for (JsonElement e : journal.list(UNDO_SINCE_MAX, x -> x.get("time").getAsLong() >= since && x.has("undone_by") && whose.test(x))) {
            cancelling.add(e.getAsJsonObject().get("undone_by").getAsLong());
            if (e.getAsJsonObject().get("undone_rest_by") instanceof JsonArray more) for (JsonElement by : more) cancelling.add(by.getAsLong());
        }
        Predicate<JsonObject> concerned = e -> e.get("time").getAsLong() >= since && !e.has("undone_by")
                && !cancelling.contains(e.get("id").getAsLong()) && whose.test(e);
        JsonObject summary = new JsonObject();
        List<Long> ids = concerned(journal.entries(concerned), summary);
        JsonObject params = new JsonObject();
        if (force) params.addProperty("force", true);
        return chain(ids, null, params, summary);
    }

    /**
     * {@code scope undo}: every change acting in {@code scope} or below it that {@code select} accepts,
     * not yet undone and not itself an undo (a redo is the owner's), newest first through the same chain as
     * {@link #undoSince}, each with {@code caller}'s own right to revert it (another requester's change still needs
     * {@code undo.any}: a scope never widens rights; such a change is listed in {@code failed}). Changes still being written are named
     * in {@code open}, those nobody can say of whether they are meant in {@code undecided}. Server thread.
     */
    public CompletableFuture<JsonObject> undoScope(String scope, Caller caller, ChangeChoice select) {
        return ofScope(scope, select).thenCompose(chosen -> {
            JsonObject summary = new JsonObject();
            if (scope != null) summary.addProperty("scope", scope);
            List<Long> ids = concerned(chosen.changes(), summary);
            unjudged(chosen, summary);
            return chain(ids, caller, new JsonObject(), summary);
        });
    }

    /** Names in {@code out} what of {@code chosen} no undo takes: changes still being written, and those nobody can judge; and what kinds there are when none is of the asked one. */
    public static void unjudged(ChangeChoice.Chosen chosen, JsonObject out) {
        if (!chosen.kinds().isEmpty()) {
            JsonArray kinds = new JsonArray();
            chosen.kinds().forEach(kinds::add);
            out.add("kinds", kinds);
        }
        for (var e : java.util.Map.of("open", chosen.open(), "undecided", chosen.undecided()).entrySet()) {
            if (e.getValue().isEmpty()) continue;
            JsonArray ids = new JsonArray();
            e.getValue().stream().limit(ScopeMethods.MAX_CHOSEN).forEach(ids::add);
            out.add(e.getKey(), ids);
            if (e.getValue().size() > ids.size()) out.addProperty(e.getKey() + "_count", e.getValue().size());
        }
    }

    /**
     * What {@link #undoScope} takes ({@code scope} null: of every tree): looked for on another thread, answered on the server's. The open minute
     * changes of its rules close first, asked for a list too: what a rule does after the list then stands in a change of its own (the next fire
     * opens it), which the list's {@code between} leaves out, where one still open would take it along. Server thread.
     */
    public CompletableFuture<ChangeChoice.Chosen> ofScope(String scope, ChangeChoice select) {
        Predicate<String> in = p -> scope == null || ScopePaths.within(p, scope);
        gm.ruleChanges().close(in);
        return CompletableFuture.supplyAsync(() -> select.in(journal, e -> e.get("scope") instanceof JsonPrimitive sp && in.test(sp.getAsString())
                && !e.has("undone_by") && !Journal.isUndo(e), states(server))).thenApplyAsync(chosen -> chosen, server);
    }

    /** The changes of {@code entries} that can be undone; {@code summary} hears them ({@code changes}) and those still written ({@code open}). */
    private static List<Long> concerned(List<JsonObject> entries, JsonObject summary) {
        List<Long> ids = new ArrayList<>();
        JsonArray open = new JsonArray(), changes = new JsonArray();
        for (JsonObject e : entries) {
            if (e.has("open")) {
                open.add(e.get("id"));
            } else {
                ids.add(e.get("id").getAsLong());
                changes.add(e.get("id"));
            }
        }
        if (!open.isEmpty()) summary.add("open", open);
        summary.add("changes", changes);
        return ids;
    }

    /**
     * Revert {@code ids} newest first, each after the one before has finished; a change that cannot be reverted is
     * reported in {@code failed} and the rest go on. Completes on the server thread with {@code summary} plus
     * {@code reverted}, the sums of the changes' reports ({@link RevertReport}): {@code kept} (changed since) and
     * {@code missed}, each by part ({@code missed.unrecorded}: the changes the journal held only in part), {@code conflicts}
     * (all of {@code kept}), {@code moved} (the players it put back where they were), {@code creatures_left_in} (changes whose creatures were not all found), {@code missing_mod} and {@code failed}.
     */
    private CompletableFuture<JsonObject> chain(List<Long> ids, Caller caller, JsonObject params, JsonObject summary) {
        JsonArray reverted = new JsonArray(), failed = new JsonArray();
        JsonObject missing = new JsonObject(), kept = new JsonObject(), missed = new JsonObject();
        JsonArray unrecorded = new JsonArray(), moved = new JsonArray(), lost = new JsonArray();
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (long id : ids) {
            chain = chain.thenCompose(v -> CompletableFuture.supplyAsync(() -> {
                try {
                    return revert(id, caller, params, 0);
                } catch (RpcException e) {
                    throw new CompletionException(e);
                }
            }).thenCompose(f -> f).handle((started, e) -> {
                CompletableFuture<Void> ended = new CompletableFuture<>();
                server.execute(() -> {
                    Throwable cause = e instanceof CompletionException c && c.getCause() != null ? c.getCause() : e;
                    if (cause != null) {
                        JsonObject f = new JsonObject();
                        f.addProperty("change", id);
                        f.addProperty("error", String.valueOf(cause.getMessage()));
                        failed.add(f);
                        ended.complete(null);
                        return;
                    }
                    JsonObject r = started.getAsJsonObject();
                    if (r.has("missing_mod")) {
                        for (var m : r.getAsJsonObject("missing_mod").entrySet()) {
                            missing.addProperty(m.getKey(), (missing.has(m.getKey()) ? missing.get(m.getKey()).getAsInt() : 0) + m.getValue().getAsInt());
                        }
                    }
                    List<Job> pieces = new ArrayList<>();
                    for (JsonElement j : r.getAsJsonArray("jobs")) {
                        Job job = jobs.get(j.getAsLong());
                        if (job != null) pieces.add(job);
                    }
                    CompletableFuture.allOf(pieces.stream().map(Job::done).toArray(CompletableFuture[]::new)).thenRun(() -> server.execute(() -> {
                        boolean ok = true;
                        for (Job job : pieces) if (job.state() != Job.State.DONE) ok = false;
                        JsonObject report = finished(r, pieces);
                        RevertReport.sum(kept, report.getAsJsonObject("kept"));
                        RevertReport.sum(missed, report.getAsJsonObject("missed"));
                        if (report.getAsJsonObject("missed").has("unrecorded")) unrecorded.add(id);
                        if (report.getAsJsonObject("missed").has("creatures_not_found")) lost.add(id);
                        if (report.has("moved")) for (JsonElement who : report.getAsJsonArray("moved")) if (!moved.contains(who)) moved.add(who);
                        if (ok) reverted.add(id);
                        else {
                            JsonObject f = new JsonObject();
                            f.addProperty("change", id);
                            f.addProperty("error", "a piece of its revert did not finish");
                            failed.add(f);
                        }
                        ended.complete(null);
                    }));
                });
                return ended;
            }).thenCompose(f -> f));
        }
        return chain.thenApply(v -> {
            summary.add("reverted", reverted);
            summary.addProperty("conflicts", kept.entrySet().stream().mapToLong(e -> e.getValue().getAsLong()).sum());
            if (!unrecorded.isEmpty()) missed.add("unrecorded", unrecorded);
            if (!kept.isEmpty()) summary.add("kept", kept);
            if (!missed.isEmpty()) summary.add("missed", missed);
            if (!moved.isEmpty()) summary.add("moved", moved);
            if (!missing.isEmpty()) summary.add("missing_mod", missing);
            if (!failed.isEmpty()) summary.add("failed", failed);
            if (!lost.isEmpty()) {
                summary.add("creatures_left_in", lost);
                summary.addProperty("note", "creatures_left_in: changes with creatures that were not found, dead or in a chunk that is not loaded; build {undo_change: <id>} looks for them again");
            }
            return summary;
        });
    }

    /**
     * The report of a revert answered before its jobs ended ({@code wait: 0}), once they have: what it did, blocks included.
     * Server thread.
     */
    public static JsonObject finished(JsonObject result, List<Job> jobs) {
        JsonElement partial = result.getAsJsonObject("report").getAsJsonObject("missed").get("unrecorded");
        report(result, describe(jobs), partial == null ? null : partial.getAsString());
        return result.getAsJsonObject("report");
    }

    /** Says in a revert's result what it did, by its jobs' descriptions (a rollback's block entities and a player's way back are a job's work). */
    private static void report(JsonObject result, List<JsonObject> jobs, String partial) {
        for (JsonObject d : jobs) {
            if (d.has("block_entities")) result.add("block_entities", d.get("block_entities"));
            // Whoever went back to their place by a job (PlacesBack).
            if (d.has("players")) result.add("places", d.get("players"));
            if (d.get("creatures") instanceof JsonObject of) {
                JsonObject creatures = of.deepCopy();
                creatures.add("state", d.get("state"));
                result.add("creatures", creatures);
            }
        }
        result.add("report", RevertReport.of(result, jobs, partial));
    }

    /** Runs the step that queues a revert's pieces, on the server thread. */
    public interface Queuing {
        <T> CompletableFuture<T> run(GmServer.MainCall<T> step);
    }

    private Queuing queuing;

    /** GameTest: the world goes on between that step and the calling thread's next one, which no test can time (null: back). */
    public void queuingForTests(Queuing q) {
        queuing = q == null ? gm::onMain : q;
    }

    /** Changes whose revert is running: a second revert of one is refused until the first ends. */
    private final Set<Long> reverting = ConcurrentHashMap.newKeySet();

    /**
     * Revert journal change {@code id} (conflict-aware, {@link Revert}). {@code caller} null is the owner (console); otherwise
     * another agent's or requester's change needs {@code undo.any}, and reverting a revert (a redo) needs the owner. Called on
     * the bridge thread (reads the change file), jobs submitted on the server thread.
     */
    public CompletableFuture<JsonElement> revert(long id, Caller caller, JsonObject params, int waitSeconds) throws RpcException {
        return revert(id, caller, params, waitSeconds, null);
    }

    /**
     * Revert change {@code id}, or with {@code part} only that player's part of it (a victim's restore: their
     * player delta, block writes in their chunks, entities summoned near them), never marking the change undone and
     * telling nobody else. A part is given by the caller after {@link Affected} found it, so no rights are checked for it
     * here. An agent's undo with a victim's ticket of a change made for someone else falls back to that player's part when
     * they lack {@code undo.any} (design §4.6, {@code undo.self_affected}).
     */
    public CompletableFuture<JsonElement> revert(long id, Caller caller, JsonObject params, int waitSeconds, Journal.Part given)
            throws RpcException {
        return revert(id, caller, params, waitSeconds, given, caller == null || caller.agent() == null || gate.rights(caller, params).owner());
    }

    /**
     * What a person undoes by their own typing or click ({@code /gm undo}, a receipt's [Undo]); that it is theirs to undo was
     * seen to before. {@code owners}: an owner, an operator of level 4 or the console.
     */
    public CompletableFuture<JsonElement> typed(long id, boolean owners) throws RpcException {
        return revert(id, null, new JsonObject(), 0, null, owners);
    }

    /** {@code owners}: below them nobody comes back to creative or spectator mode without the right to it (any more). */
    private CompletableFuture<JsonElement> revert(long id, Caller caller, JsonObject params, int waitSeconds, Journal.Part given, boolean owners)
            throws RpcException {
        JsonObject meta = journal.describe(id);
        if (meta == null) throw RpcException.notFound("No change " + id + " (old changes are dropped beyond the journal's days and size)");
        // Undone by an owner's /almighty undo, outside any call, the change id is 0: no "by change 0".
        if (Journal.done(meta)) {
            long by = meta.get("undone_by").getAsLong();
            throw RpcException.conflict("Change " + id + " was already undone" + (by > 0 ? " by change " + by : ""));
        }
        if (meta.has("open")) {
            throw RpcException.conflict(ua.zentix.almighty.rules.RuleChanges.collects(meta.get("method").getAsString())
                    ? "Change " + id + " still collects writes of its rule or program (up to a minute after it opened); retry then"
                    : "Change " + id + " is still running (a job of it has not finished): cancel it first");
        }
        boolean checked = given == null && caller != null && caller.agent() != null;
        Journal.Part part = checked ? mayRevert(id, meta, caller, params) : given;
        checked &= part == null;
        if (caller != null && caller.standing()) standing(id);
        if (checked) mayPutBackDocuments(id, caller, params);
        if (part != null && journal.restored(id, part.player())) {
            throw RpcException.conflict("Change " + id + ": that player's part was already put back");
        }
        // Claimed before the file is read (final audit: parallel undos of one large change each read it whole).
        if (!reverting.add(id)) throw RpcException.conflict("Change " + id + " is being undone already");
        Revert revert = new Revert(gm, documents, id, meta, part,
                p -> owners || gate.allows(meta.get("agent").getAsString(), p, "self.creative"));
        try {
            revert.read(caller == null && params != null && params.has("force") && params.get("force").getAsBoolean());
            if (checked) mayPutBackRules(id, revert.rules(), caller, params);
            // Checked again now that this revert holds the id: another may have finished while the file was read.
            JsonObject again = journal.describe(id);
            if (again == null || Journal.done(again)) throw RpcException.conflict("Change " + id + " was already undone");
        } catch (RpcException | RuntimeException | Error e) {
            reverting.remove(id);
            throw e;
        }
        return run(revert, id, waitSeconds);
    }

    /** Runs a revert that is ready, and answers with its report: with what its pieces did when they are waited for. */
    private CompletableFuture<JsonElement> run(Revert revert, long id, int waitSeconds) {
        String partial = partialReason(id);
        // What became of a rollback's rows in the logging mod (nothing to wait for in any other change).
        CompletableFuture<String> marks = new CompletableFuture<>();
        // With a wait, every piece is awaited by this call from the moment it is queued: its end is in this reply, not also
        // a note. Without one the reply is made in the step that queues them, so no end falls between the two.
        CompletableFuture<Void> replied = new CompletableFuture<>();
        CompletableFuture<JsonObject> result = queuing.run(() -> {
            JsonObject out = revert.start();
            Journal.Change now = Journal.current();
            long by = now == null ? 0 : now.id;
            // Marked undone only when every piece has finished; a failed piece leaves the change revertible again.
            CompletableFuture.allOf(revert.jobs().stream().map(Job::done).toArray(CompletableFuture[]::new)).thenRun(() -> server.execute(() -> {
                if (revert.history() == null) {
                    if (revert.reached()) journal.undone(id, by, revert.lost());
                    reverting.remove(id);
                    return;
                }
                gm.historyUndo().finish(id, revert.history(), by, revert.boxes(), revert.jobs(), revert.whole(), partial != null && LOST.contains(partial))
                        .whenCompleteAsync((v, e) -> {
                            // On the server thread again: whoever gets the answer finds this undo's own change closed.
                            reverting.remove(id);
                            if (e == null) marks.complete(v);
                            else marks.completeExceptionally(e);
                        }, server);
            }));
            if (waitSeconds > 0) revert.jobs().forEach(j -> j.awaited(replied));
            if (revert.jobs().isEmpty() || waitSeconds <= 0) report(out, describe(revert.jobs()), partial);
            return out;
        });
        // A revert that never started its pieces (refused) is no longer running.
        result.whenComplete((o, e) -> {
            if (e != null) reverting.remove(id);
        });
        // Every revert result says what it restored, kept and missed; blocks once their pieces finished
        // (the pieces run one after another, so waiting for the last waits for all), else pending.
        CompletableFuture<JsonElement> said = result.thenCompose(o -> {
            if (o.has("report")) return CompletableFuture.completedFuture((JsonElement) o);
            return gm.await(revert.jobs().getLast(), waitSeconds).thenCompose(last -> gm.onMain(() -> describe(revert.jobs()))).thenApply(ds -> {
                o.add("job", ds.getFirst());
                report(o, ds, partial);
                return (JsonElement) o;
            });
        }).whenComplete((v, e) -> replied.complete(null));
        if (revert.history() == null || waitSeconds == 0) return said;
        // The log's side of it, which ends a moment after the last block.
        return said.thenCompose(o -> marks.copy().orTimeout(waitSeconds, TimeUnit.SECONDS).handle((v, e) -> {
            o.getAsJsonObject().addProperty("log", e == null ? v : "its rows are not yet back in the server's log"
                    + (e instanceof TimeoutException ? "" : ": undo it again (" + e.getMessage() + ")"));
            return o;
        }));
    }

    /**
     * Whether an agent's call may revert change {@code id}: refused, or null for all of it, or the part of the player it asks for
     * when the change is not theirs but touched them, as {@code /gm restore} would put back.
     */
    private Journal.Part mayRevert(long id, JsonObject meta, Caller caller, JsonObject params) throws RpcException {
        UUID requester = meta.has("requester") ? Uuids.parse(meta.get("requester").getAsString()) : null;
        try {
            gate.requireOwn(caller, params, meta.get("agent").getAsString(), requester, JsonFields.string(meta, "scope"), "change " + id);
        } catch (RpcException refused) {
            Journal.Part part = caller.requester() == null ? null : victimPart(caller.requester(), id);
            if (part == null) throw refused;
            return part;
        }
        if (!Journal.isUndo(meta)) return null;
        // A redo replays what the undo took away, block-entity data and any block included: its content kinds
        // decide, which no row grants by default, so below the owner it is refused as before.
        Gate.Rights rights = gate.rights(caller, params);
        if (rights.kept()) throw new RpcException(403, "policy", "Reverting an undo (a redo) does unread what this mind may be kept from. " + Gate.DROPPED);
        if (rights.owner()) return null;
        var lifted = gate.contentLifted(rights);
        for (String kind : List.of(ContentLimits.BLOCKS_DATA, ContentLimits.NEVER_BUILT)) {
            if (!lifted.test(kind)) throw ContentLimits.refusal(kind, "Reverting an undo (a redo) replays block data: needs the owner");
        }
        return null;
    }

    /** A rule's undo puts back neither the owner's tables nor anybody's consent, as it writes neither: also the owner's rule, for nobody is there. */
    private void standing(long id) throws RpcException {
        try {
            if (documents.restricted(id).isEmpty() && documents.treeFiles(id).keySet().stream().noneMatch(ua.zentix.almighty.rules.Declarative::grants)) return;
        } catch (IOException e) {
            throw RpcException.notFound("Change " + id + "'s documents cannot be read: " + e.getMessage());
        }
        throw new RpcException(403, "policy", "Change " + id + " wrote the owner's tables or somebody's consent: no rule puts those back; undo it yourself");
    }

    /**
     * Refuses an undo that would put back documents its caller may not. Those others may not restore (policy, profile, norms,
     * roles, notes, scripts, grants) come back only as {@code file {action: undo}} would put them back: the
     * owner's alone where a step back may grant, else for a request holding the area's almighty.file.&lt;area&gt; row (#590,
     * {@link ConfigFiles#walksBack}; owner by default). An undo is no way around the write's own rule.
     */
    private void mayPutBackDocuments(long id, Caller caller, JsonObject params) throws RpcException {
        List<DocumentChanges.Doc> docs;
        Map<String, DocumentChanges.Back> tree;
        try {
            docs = documents.restricted(id);
            tree = documents.treeFiles(id);
        } catch (IOException e) {
            throw RpcException.notFound("Change " + id + "'s documents cannot be read: " + e.getMessage());
        }
        Gate.Rights rights = docs.isEmpty() ? null : gate.rights(caller, params);
        // Every document the change wrote, each by its own rule: one the owner's alone refuses all.
        for (var doc : docs) {
            if (rights.owner()) break;
            Node row = doc.world() && !doc.path().equals("norms.md") ? null : ConfigFiles.walksBack(doc.path());
            if (row != null && rights.ticket() != null && gate.holds(rights, row, null)) continue;
            RpcException e = new RpcException(403, "policy", "Change " + id + " wrote " + doc.path() + ": putting it back needs "
                    + (row == null ? "the owner" : row.key() + " at a player's request"));
            if (row != null) {
                e.detail("node", row.key());
                gate.asks().notYours(e, rights, row);
            } else {
                gate.asks().notYours(e, rights, "putting back an earlier " + doc.path() + " (a step back may grant)", Role.OWNER);
            }
            throw e;
        }
        // The game masters' files come back only for a caller who may change each now: an undo never widens a file's
        // readers, nor reverts a private file, for someone outside its writers (a mind included).
        if (!tree.isEmpty()) gm.fileTree().mayRevert(id, tree, gm.asker().of(new Args(params == null ? new JsonObject() : params, caller)));
    }

    /**
     * A rule of the owner's would come back with the owner's rights: the owner's to restore. Not a row: what it
     * would hand back is the owner's identity, which no right gives.
     */
    private void mayPutBackRules(long id, List<JsonObject> rules, Caller caller, JsonObject params) throws RpcException {
        String owners = RuleUndo.ownerOnly(rules, c -> c.agent() == null || gate.role(new ua.zentix.almighty.policy.Doer(c.agent(), c.player(), null, c.via())) == Role.OWNER);
        if (owners != null && !gate.rights(caller, params).owner()) {
            throw new RpcException(403, "policy", "Change " + id + " removed the owner's rule " + owners + ": putting it back needs the owner");
        }
    }

    private static List<JsonObject> describe(List<Job> jobs) {
        return jobs.stream().map(Job::describe).toList();
    }

    /** Reasons that leave part of what a change wrote unknown. */
    private static final List<String> LOST = List.of("failed", "truncated", "unrecorded");

    /** Why change {@code id} is only partly recorded (truncated, unrecorded, failed), from its index entry; null if whole. */
    private String partialReason(long id) {
        JsonObject d = journal.describe(id);
        if (d == null) return null;
        for (String why : LOST) if (d.has(why)) return why;
        return d.has("script") ? "script" : d.has("unrestorable") ? "effects" : null;
    }

    /**
     * Whether change {@code id} overwrote any position exactly as the victim's own earlier changes left it (their
     * {@code part.own}); fills {@code part.built}. Off the server thread: reads change files.
     */
    public boolean overwroteOwn(long id, Journal.Part part) {
        try {
            built(journal, server, journal.read(id, states(server)), part);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return !part.built().isEmpty();
    }

    /** Own changes' positions read at most for one victim's restore (off the server thread). */
    static final long BUILT_READ_MAX = 2_000_000;

    /**
     * The positions of change {@code rec} that are a victim's own builds ({@code part.built}): where its first write
     * found exactly what the victim's own earlier changes ({@code part.own}, oldest first) left there. Off the server
     * thread (reads change files); at most {@link #BUILT_READ_MAX} positions of own changes are read.
     */
    static void built(Journal journal, MinecraftServer server, JournalFiles.Records rec, Journal.Part part) {
        Map<String, Long2ObjectOpenHashMap<BlockState>> first = new HashMap<>(), left = new HashMap<>();
        for (int i = 0; i < rec.size(); i++) {
            if (rec.before()[i] != null) first.computeIfAbsent(rec.dims().get(rec.dim()[i]), d -> new Long2ObjectOpenHashMap<>()).putIfAbsent(rec.pos()[i], rec.before()[i]);
        }
        long read = 0;
        for (long own : part.own()) {
            JournalFiles.Records o;
            try {
                o = journal.read(own, states(server));
            } catch (IOException e) {
                continue;
            }
            if ((read += o.size()) > BUILT_READ_MAX) break;
            for (int j = 0; j < o.size(); j++) {
                String d = o.dims().get(o.dim()[j]);
                var f = first.get(d);
                if (f != null && f.containsKey(o.pos()[j]) && o.after()[j] != null) left.computeIfAbsent(d, x -> new Long2ObjectOpenHashMap<>()).put(o.pos()[j], o.after()[j]);
            }
        }
        left.forEach((dim, states) -> {
            var f = first.get(dim);
            for (var e : states.long2ObjectEntrySet()) {
                if (f.get(e.getLongKey()) == e.getValue()) part.built().computeIfAbsent(dim, x -> new HashSet<>()).add(e.getLongKey());
            }
        });
    }

    /** How the journal reads this server's block states. */
    static Function<CompoundTag, BlockState> states(MinecraftServer server) {
        var blocks = server.registryAccess().lookupOrThrow(Registries.BLOCK);
        return tag -> NbtUtils.readBlockState(blocks, tag);
    }

    /**
     * The part of change {@code id} that touched {@code player} (online), from the server thread; null if it did not
     * touch them or they are offline.
     */
    private Journal.Part victimPart(UUID player, long id) {
        try {
            return gm.onMain(() -> {
                ServerPlayer p = server.getPlayerList().getPlayer(player);
                if (p == null) return null;
                Affected.Entry e = Affected.one(gm, p, id);
                return e == null ? null : e.part();
            }).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    /** Whether an undo of this change is running now (its pieces are queued or working). */
    public boolean reverting(long id) {
        return reverting.contains(id);
    }
}
