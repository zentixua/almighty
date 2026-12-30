package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.work.Jobs;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.world.Globals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Undo: reverting what a journal change recorded (conflict-aware), a victim's restore of their part, and
 * {@code /almighty undo since}. Split out of {@link GmServer}; the journal records, this class puts back.
 */
public final class Undo {
    private static final org.slf4j.Logger LOG = com.mojang.logging.LogUtils.getLogger();
    private final GmServer gm;
    private final MinecraftServer server;
    private final Journal journal;
    private final Jobs jobs;
    private final Areas areas;
    private final Gate gate;
    private final ua.zentix.almighty.documents.DocumentChanges documents;
    private final ua.zentix.almighty.rules.RuleUndo ruleUndo;
    private final ua.zentix.almighty.rules.Rules rules;

    public Undo(GmServer gm, MinecraftServer server, Journal journal, Jobs jobs, Areas areas, Gate gate,
                ua.zentix.almighty.documents.DocumentChanges documents, ua.zentix.almighty.rules.RuleUndo ruleUndo,
                ua.zentix.almighty.rules.Rules rules) {
        this.gm = gm;
        this.server = server;
        this.journal = journal;
        this.jobs = jobs;
        this.areas = areas;
        this.gate = gate;
        this.documents = documents;
        this.ruleUndo = ruleUndo;
        this.rules = rules;
        this.queuing = gm::onMain;
    }

    /** {@code /almighty undo since} reaches every change the journal keeps (G79: never only the newest part of them). */
    public static final int UNDO_SINCE_MAX = ua.zentix.almighty.audit.Journal.MAX_CHANGES;

    /**
     * {@code /almighty undo since <time> [agent]} (hard rule 2 at incident scale, E0.10): every change by {@code agent}
     * (null: by any agent, not the owner's own {@code internal} ones) made at or after {@code since} (epoch ms), not yet
     * undone and not itself an undo, reverted newest first, each after the one before has finished (the same chained
     * revert as a request's [Undo]). A change that cannot be reverted is reported and the rest go on. Completes on the
     * server thread with one summary: {@code changes}, {@code reverted}, {@code conflicts}, {@code missing_mod},
     * {@code failed}, and {@code open}: changes still being written (a running job or call), left for a later undo.
     * {@code force}: the owner's force for blocks whose mod is gone (see {@link #revert}). Server thread.
     */
    public CompletableFuture<JsonObject> undoSince(long since, String agent, boolean force) {
        // G4: every open minute-change of rules and GM datapacks closes now, any agent's (harmless: the next fire
        // opens a new one), so their writes so far are reverted, not skipped; what is still open after that (a running
        // job or call) is named.
        gm.ruleChanges().close();
        // G82 review: an undo whose target was made in the window cancels out with it (the target is undone, so it is
        // skipped): reverting the undo alone would redo the target. An undo of older work, or of work outside the
        // agents concerned, is the GM's work like any other and is reverted.
        java.util.function.Predicate<JsonObject> whose = e -> agent != null ? e.get("agent").getAsString().equals(agent)
                // every agent: not the owner's own in-process changes, but the GM's datapacks' functions (E6.3)
                : !e.get("agent").getAsString().equals(ua.zentix.almighty.bridge.Caller.INTERNAL.name())
                        || e.get("method").getAsString().startsWith("pack ");
        // Only a target this undo since would itself revert cancels its undo (tenth audit): an agent's undo of another
        // agent's or the owner's recent work is that agent's work and is walked back.
        java.util.Set<Long> cancelling = new java.util.HashSet<>();
        for (JsonElement e : journal.list(UNDO_SINCE_MAX, x -> x.get("time").getAsLong() >= since && x.has("undone_by") && whose.test(x))) {
            cancelling.add(e.getAsJsonObject().get("undone_by").getAsLong());
        }
        java.util.function.Predicate<JsonObject> concerned = e -> e.get("time").getAsLong() >= since && !e.has("undone_by")
                && !cancelling.contains(e.get("id").getAsLong()) && whose.test(e);
        JsonArray found = journal.list(UNDO_SINCE_MAX, e -> concerned.test(e) && !e.has("open"));
        JsonArray stillOpen = new JsonArray();
        for (JsonElement e : journal.list(UNDO_SINCE_MAX, e -> concerned.test(e) && e.has("open"))) stillOpen.add(e.getAsJsonObject().get("id"));
        List<Long> ids = new ArrayList<>();
        for (JsonElement e : found) ids.add(e.getAsJsonObject().get("id").getAsLong());
        JsonObject summary = new JsonObject();
        if (!stillOpen.isEmpty()) summary.add("open", stillOpen);
        JsonArray listed = new JsonArray();
        ids.forEach(listed::add);
        summary.add("changes", listed);
        JsonObject params = new JsonObject();
        if (force) params.addProperty("force", true);
        return chain(ids, null, params, summary);
    }

    /**
     * {@code scope undo} (gm-sessions C2): every change acting in {@code scope} or below it that {@code select} accepts,
     * not yet undone and not itself an undo (a redo is the owner's), newest first through the same chain as
     * {@link #undoSince}, each with {@code caller}'s own right to revert it (another requester's change still needs
     * {@code undo.any}: a scope never widens rights; such a change is listed in {@code failed}). Open rule changes of
     * the scope close first; changes still being written are named in {@code open}. Server thread.
     */
    public CompletableFuture<JsonObject> undoScope(String scope, ua.zentix.almighty.bridge.Caller caller,
                                                   java.util.function.Predicate<JsonObject> select) {
        java.util.function.Predicate<String> in = p -> ua.zentix.almighty.scope.ScopePaths.within(p, scope);
        gm.ruleChanges().close(in);
        java.util.function.Predicate<JsonObject> concerned = e -> e.get("scope") instanceof com.google.gson.JsonPrimitive sp
                && in.test(sp.getAsString()) && !e.has("undone_by") && !Journal.isUndo(e) && select.test(e);
        List<Long> ids = new ArrayList<>();
        for (JsonElement e : journal.list(UNDO_SINCE_MAX, e -> concerned.test(e) && !e.has("open"))) ids.add(e.getAsJsonObject().get("id").getAsLong());
        JsonArray stillOpen = new JsonArray();
        for (JsonElement e : journal.list(UNDO_SINCE_MAX, e -> concerned.test(e) && e.has("open"))) stillOpen.add(e.getAsJsonObject().get("id"));
        JsonObject summary = new JsonObject();
        summary.addProperty("scope", scope);
        if (!stillOpen.isEmpty()) summary.add("open", stillOpen);
        JsonArray listed = new JsonArray();
        ids.forEach(listed::add);
        summary.add("changes", listed);
        return chain(ids, caller, new JsonObject(), summary);
    }

    /**
     * Revert {@code ids} newest first, each after the one before has finished; a change that cannot be reverted is
     * reported in {@code failed} and the rest go on. Completes on the server thread with {@code summary} plus
     * {@code reverted}, the sums of the changes' reports ({@link RevertReport}): {@code kept} (changed since) and
     * {@code missed}, each by part ({@code missed.unrecorded}: the changes the journal held only in part), {@code conflicts}
     * (all of {@code kept}), and {@code missing_mod} and {@code failed}.
     */
    private CompletableFuture<JsonObject> chain(List<Long> ids, ua.zentix.almighty.bridge.Caller caller, JsonObject params, JsonObject summary) {
        JsonArray reverted = new JsonArray(), failed = new JsonArray();
        JsonObject missing = new JsonObject(), kept = new JsonObject(), missed = new JsonObject();
        JsonArray unrecorded = new JsonArray();
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (long id : ids) {
            chain = chain.thenCompose(v -> CompletableFuture.supplyAsync(() -> {
                try {
                    return revert(id, caller, params, 0);
                } catch (RpcException e) {
                    throw new java.util.concurrent.CompletionException(e);
                }
            }).thenCompose(f -> f).handle((started, e) -> {
                CompletableFuture<Void> ended = new CompletableFuture<>();
                server.execute(() -> {
                    Throwable cause = e instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e;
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
            if (!missing.isEmpty()) summary.add("missing_mod", missing);
            if (!failed.isEmpty()) summary.add("failed", failed);
            return summary;
        });
    }

    /**
     * The report of a revert answered before its jobs ended ({@code wait: 0}), once they have: what it did, blocks included.
     * Server thread.
     */
    public static JsonObject finished(JsonObject result, List<Job> jobs) {
        JsonElement partial = result.getAsJsonObject("report").getAsJsonObject("missed").get("unrecorded");
        report(result, jobs.stream().map(Job::describe).toList(), partial == null ? null : partial.getAsString());
        return result.getAsJsonObject("report");
    }

    /** Says in a revert's result what it did, by its jobs' descriptions (a rollback's block entities are a job's work). */
    private static void report(JsonObject result, List<JsonObject> jobs, String partial) {
        for (JsonObject d : jobs) if (d.has("block_entities")) result.add("block_entities", d.get("block_entities"));
        result.add("report", RevertReport.of(result, jobs, partial));
    }

    /**
     * Put back the global settings a change set (E3.2), newest first: each through vanilla's own commands, only while the
     * setting still holds what the change left; the rest are conflicts. Server thread.
     */
    private JsonObject revertGlobals(List<JournalFiles.Global> globals) {
        JsonArray restored = new JsonArray(), conflicts = new JsonArray(), missing = new JsonArray();
        // A score has a record for each stretch of steps: it counts once, and once it is found changed its older steps are left.
        Map<String, Globals.Found> scores = new LinkedHashMap<>();
        List<JournalFiles.Global> others = new ArrayList<>();
        java.util.function.BiConsumer<String, Globals.Found> say = (kind, found) -> {
            switch (found) {
                case RESTORED -> restored.add(kind);
                case KEPT -> conflicts.add(kind);
                case MISSED -> missing.add(kind);
                case NOTHING -> { }
            }
        };
        // Scores before the objectives they are in, which an undo may take away.
        for (int i = globals.size() - 1; i >= 0; i--) {
            JournalFiles.Global g = globals.get(i);
            if (!g.kind().startsWith("score ")) {
                others.add(g);
                continue;
            }
            Globals.Found last = scores.get(g.kind());
            // Gone though its objective is there: somebody took it away since, so what it was before the change stays away too.
            if (last == Globals.Found.NOTHING && Globals.hasObjective(server, g.kind())) scores.put(g.kind(), last = Globals.Found.KEPT);
            if (last != Globals.Found.KEPT && last != Globals.Found.MISSED) scores.put(g.kind(), revertGlobal(g));
        }
        scores.forEach(say);
        for (JournalFiles.Global g : others) say.accept(g.kind(), revertGlobal(g));
        JsonObject out = new JsonObject();
        out.add("restored", restored);
        if (!conflicts.isEmpty()) out.add("conflicts", conflicts);
        if (!missing.isEmpty()) out.add("missing", missing);
        return out;
    }

    private Globals.Found revertGlobal(JournalFiles.Global g) {
        return Globals.revert(server, new Globals.Recorded(g.kind(), g.after(), g.restore()));
    }

    /**
     * Put one edited block entity back (E3.3) by replacing it with its data before, only while it still holds exactly
     * what the change left there (its after-record): items taken out or put in since are neither duplicated nor lost,
     * as a block write's revert never empties a container filled since. 1 restored, 0 a conflict, -1 its chunk is not
     * loaded. Server thread.
     */
    private int restoreEdit(JournalFiles.Edited e) {
        net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, e.dim());
        net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.of(e.pos());
        if (level == null || level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) return -1;
        net.minecraft.world.level.block.entity.BlockEntity be = level.getBlockEntity(pos);
        if (be == null || e.after() == null || !be.saveWithFullMetadata(level.registryAccess()).equals(e.after())) return 0;
        return Mc.replaceBlockEntity(level, pos, e.before()) ? 1 : 0;
    }

    /** One piece of a revert, ready to run: its dimension, its blocks and how many positions they are. */
    private record Piece(String dim, ua.zentix.almighty.building.BuildJob.Snapshot blocks, int positions) {}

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
    private final java.util.Set<Long> reverting = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Revert journal change {@code id} (conflict-aware): one job per dimension it touched. {@code caller} null is the
     * owner (console); otherwise another agent's or requester's change needs {@code undo.any}, and reverting a revert
     * (a redo) needs the owner. Called on the bridge thread (reads the change file), jobs submitted on the server thread.
     */
    public CompletableFuture<JsonElement> revert(long id, ua.zentix.almighty.bridge.Caller caller, JsonObject params, int waitSeconds)
            throws RpcException {
        return revert(id, caller, params, waitSeconds, null);
    }

    /**
     * Revert change {@code id}, or with {@code part} only that player's part of it (a victim's restore, F7: their
     * player delta, block writes in their chunks, entities summoned near them), never marking the change undone and
     * telling nobody else. A part is given by the caller after {@link ua.zentix.almighty.audit.Affected} found it, so
     * no rights are checked for it here. An agent's undo with a victim's ticket of a change made for someone else
     * falls back to that player's part when they lack {@code undo.any} (design §4.6, {@code undo.self_affected}).
     */
    public CompletableFuture<JsonElement> revert(long id, ua.zentix.almighty.bridge.Caller caller, JsonObject params, int waitSeconds,
            Journal.Part given) throws RpcException {
        Journal.Part victim = given;
        JsonObject meta = journal.describe(id);
        if (meta == null) throw RpcException.notFound("No change " + id + " (old changes are dropped beyond 4 million positions)");
        // Undone by an owner's /almighty undo, outside any call, the change id is 0 (lead's N8): no "by change 0".
        if (meta.has("undone_by")) {
            long by = meta.get("undone_by").getAsLong();
            throw RpcException.conflict("Change " + id + " was already undone" + (by > 0 ? " by change " + by : ""));
        }
        if (meta.has("open")) {
            throw RpcException.conflict(meta.get("method").getAsString().startsWith("rule ")
                    ? "Change " + id + " still collects its rule's writes (up to a minute after it opened); retry then"
                    : "Change " + id + " is still running (a job of it has not finished): cancel it first");
        }
        if (victim == null && caller != null && caller.agent() != null) {
            String agent = meta.get("agent").getAsString();
            java.util.UUID requester = meta.has("requester") ? ua.zentix.almighty.platform.Uuids.parse(meta.get("requester").getAsString()) : null;
            try {
                gate.requireOwn(caller, params, agent, requester, meta.has("scope") ? meta.get("scope").getAsString() : null, "change " + id);
            } catch (RpcException refused) {
                // The ticket's player was touched by it: their own part, as /gm restore would put back.
                victim = caller.requester() == null ? null : victimPart(caller.requester(), id);
                if (victim == null) throw refused;
            }
            if (victim == null && Journal.isUndo(meta)) {
                // A redo replays what the undo took away, block-entity data and any block included: its content kinds
                // decide (E2.6), which no row grants by default, so below the owner it is refused as before.
                Gate.Rights rr = gate.rights(caller, params);
                if (!rr.owner()) {
                    var lifted = gate.contentLifted(rr);
                    for (String kind : java.util.List.of(ua.zentix.almighty.policy.ContentLimits.BLOCKS_DATA, ua.zentix.almighty.policy.ContentLimits.NEVER_BUILT)) {
                        if (!lifted.test(kind)) {
                            throw ua.zentix.almighty.policy.ContentLimits.refusal(kind, "Reverting an undo (a redo) replays block data: needs the owner");
                        }
                    }
                }
            }
        }
        // Documents others may not restore (policy, profile, norms, roles, notes, scripts, grants; E4.3 review) come back
        // only as `file {action: undo}` would put them back: the owner's alone where a step back may grant, else for a
        // request holding the area's almighty.file.<area> row (#590, ConfigFiles.walksBack; owner by default). An undo
        // is no way around the write's own rule.
        if (victim == null && caller != null && caller.agent() != null) {
            java.util.List<ua.zentix.almighty.documents.DocumentChanges.Doc> docs;
            try {
                docs = documents.restricted(id);
            } catch (java.io.IOException e) {
                throw RpcException.notFound("Change " + id + "'s documents cannot be read: " + e.getMessage());
            }
            Gate.Rights rr = docs.isEmpty() ? null : gate.rights(caller, params);
            // Every document the change wrote, each by its own rule (review of #602): one the owner's alone refuses all.
            for (var doc : docs) {
                if (rr.owner()) break;
                ua.zentix.almighty.policy.Node row = doc.world() && !doc.path().equals("norms.md") ? null
                        : ua.zentix.almighty.policy.ConfigFiles.walksBack(doc.path());
                if (row != null && rr.ticket() != null && gate.holds(rr, row, null)) continue;
                RpcException e = new RpcException(403, "policy", "Change " + id + " wrote " + doc.path() + ": putting it back needs "
                        + (row == null ? "the owner" : row.key() + " at a player's request"));
                if (row != null) {
                    e.detail("node", row.key());
                    gate.asks().notYours(e, rr, row);
                } else {
                    gate.asks().notYours(e, rr, "putting back an earlier " + doc.path() + " (a step back may grant)", ua.zentix.almighty.policy.Role.OWNER);
                }
                throw e;
            }
            // The game masters' files (WP5) come back only for a caller who may change each now: an undo never widens a file's
            // readers, nor reverts a private file, for someone outside its writers (a mind included).
            java.util.Map<String, ua.zentix.almighty.documents.DocumentChanges.Back> tree;
            try {
                tree = documents.treeFiles(id);
            } catch (java.io.IOException e) {
                throw RpcException.notFound("Change " + id + "'s documents cannot be read: " + e.getMessage());
            }
            if (!tree.isEmpty()) gm.fileTree().mayRevert(id, tree, gm.asker().of(new ua.zentix.almighty.bridge.Args(params == null ? new JsonObject() : params, caller)));
            // A rule of the owner's would come back with the owner's rights (E5.2 review): the owner's to restore. Not a
            // row: what it would hand back is the owner's identity, which no right gives.
            String ownerRule;
            try {
                ownerRule = ruleUndo.ownerOnly(id, c -> c.agent() == null || gate.role(c.agent(), c.player()) == ua.zentix.almighty.policy.Role.OWNER);
            } catch (java.io.IOException | RuntimeException e) {
                throw RpcException.notFound("Change " + id + "'s rules cannot be read: " + e.getMessage());
            }
            if (ownerRule != null && !gate.rights(caller, params).owner()) {
                throw new RpcException(403, "policy", "Change " + id + " removed the owner's rule " + ownerRule + ": putting it back needs the owner");
            }
        }
        if (victim != null && journal.restored(id, victim.player())) {
            throw RpcException.conflict("Change " + id + ": that player's part was already put back");
        }
        final Journal.Part only = victim;
        // Claimed before the file is read (final audit: parallel undos of one large change each read it whole).
        if (!reverting.add(id)) throw RpcException.conflict("Change " + id + " is being undone already");
        final JournalFiles.Records rec;
        final List<Piece> pieces;
        // Positions skipped for a block whose mod is gone: the change is then not wholly undone and stays revertible
        // (the owner may force it later, or revert again once the mod is back).
        int missingSkipped;
        List<JournalFiles.Edited> editsToRestore;
        try {
            JournalFiles.Records r;
            try {
                var blocks = server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
                r = journal.read(id, tag -> net.minecraft.nbt.NbtUtils.readBlockState(blocks, tag));
            } catch (java.io.IOException e) {
                throw RpcException.notFound("Change " + id + " cannot be read: " + e.getMessage());
            }
            // A change that wrote only documents (E4.3) or rules (E5.2) has those to put back and no block record.
            if (r.empty() && (only != null || !documents.has(id) && !ruleUndo.has(id) && !meta.has("history"))) throw RpcException.conflict("Change " + id + " changed nothing that can be undone");
            rec = r;
            // Block entities it edited whose block it did not write too (E3.3): a write there holds the data before the
            // edit itself. Found here, off the server thread, by long keys (a change can hold millions of writes).
            editsToRestore = new ArrayList<>(rec.blockEntities());
            if (!editsToRestore.isEmpty() && rec.size() > 0) {
                Map<String, it.unimi.dsi.fastutil.longs.LongOpenHashSet> editAt = new java.util.HashMap<>();
                for (JournalFiles.Edited e : editsToRestore) editAt.computeIfAbsent(e.dim(), k -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(e.pos());
                it.unimi.dsi.fastutil.longs.LongOpenHashSet[] byDim = new it.unimi.dsi.fastutil.longs.LongOpenHashSet[rec.dims().size()];
                for (int d = 0; d < byDim.length; d++) byDim[d] = editAt.get(rec.dims().get(d));
                Map<String, it.unimi.dsi.fastutil.longs.LongOpenHashSet> writtenEdit = new java.util.HashMap<>();
                for (int i = 0; i < rec.size(); i++) {
                    var set = byDim[rec.dim()[i]];
                    if (set != null && set.contains(rec.pos()[i])) writtenEdit.computeIfAbsent(rec.dims().get(rec.dim()[i]), k -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(rec.pos()[i]);
                }
                editsToRestore.removeIf(e -> writtenEdit.containsKey(e.dim()) && writtenEdit.get(e.dim()).contains(e.pos()));
            }

            if (only != null && !only.own().isEmpty()) built(rec, only);
            List<Integer> kept = new ArrayList<>();
            // Hole 8 (E0.10): a block whose mod is gone is skipped and named (missing_mod), the rest reverts. The owner's
            // force (console or an owner command, never an agent) also reverts positions whose new block is gone (what
            // stands there now is unknown to the world), never one whose old block is gone (it cannot be written).
            boolean force = caller == null && params != null && params.has("force") && params.get("force").getAsBoolean();
            int skipped = 0;
            for (int i = 0; i < rec.size(); i++) {
                if (rec.before()[i] == null || (rec.after()[i] == null && !force)) {
                    skipped++;
                    continue;
                }
                if (only == null || only.block(rec.dims().get(rec.dim()[i]), rec.pos()[i])) kept.add(i);
            }
            missingSkipped = skipped;
            if (only == null && kept.isEmpty() && skipped > 0 && rec.players().isEmpty() && rec.entities().isEmpty() && rec.globals().isEmpty()) {
                throw RpcException.conflict("Change " + id + " wrote only blocks whose mod is gone: " + rec.missing());
            }
            List<List<Integer>> groups = RevertPieces.of(kept, i -> rec.dim()[i], i -> rec.pos()[i]);
            // The pieces too, here (a bridge thread, or a background one for /almighty undo), not on the server
            // thread: a 2-million-position change is made ready without holding a tick (stability audit M2).
            pieces = new ArrayList<>();
            for (List<Integer> idx : groups) {
                int n = idx.size();
                long[] pos = new long[n];
                net.minecraft.world.level.block.state.BlockState[] before = new net.minecraft.world.level.block.state.BlockState[n], after =
                        new net.minecraft.world.level.block.state.BlockState[n];
                net.minecraft.nbt.CompoundTag[] tags = new net.minecraft.nbt.CompoundTag[n];
                for (int k = 0; k < n; k++) {
                    int i = idx.get(k);
                    pos[k] = rec.pos()[i];
                    before[k] = rec.before()[i];
                    after[k] = rec.after()[i];
                    tags[k] = rec.tag()[i];
                }
                String dim = rec.dims().get(rec.dim()[idx.get(0)]);
                pieces.add(new Piece(dim, ua.zentix.almighty.building.BuildJob.Snapshot.of(pos, before, after, tags, n, rec.contents().get(dim)), n));
            }
        } catch (RpcException | RuntimeException | Error e) {
            reverting.remove(id);
            throw e;
        }
        // Checked again now that this revert holds the id: another may have finished while the file was read.
        JsonObject again = journal.describe(id);
        if (again == null || again.has("undone_by")) {
            reverting.remove(id);
            throw RpcException.conflict("Change " + id + " was already undone");
        }
        final int skippedFinal = missingSkipped;
        final List<JournalFiles.Edited> edits = editsToRestore;
        final List<List<Integer>> editPieces = !meta.has("history") ? List.of()
                : RevertPieces.of(java.util.stream.IntStream.range(0, edits.size()).boxed().toList(), i -> 0, i -> edits.get(i).pos());
        String partial = partialReason(id);
        // What became of a rollback's rows in the logging mod (nothing to wait for in any other change).
        CompletableFuture<String> marks = new CompletableFuture<>();
        // With a wait, every piece is awaited by this call from the moment it is queued: its end is in this reply, not also
        // a note. Without one the reply is made in the step that queues them, so no end falls between the two.
        CompletableFuture<Void> replied = new CompletableFuture<>();
        CompletableFuture<JsonObject> result = queuing.run(() -> {
            // A rollback of the logging mod's rows: undoing it marks them again, which waits while saving is off.
            JsonObject history = only == null ? meta.getAsJsonObject("history") : null;
            if (history != null) {
                gm.historyUndo().saving();
                HistoryUndo.ownCall(Journal.current());
                // Its own entry says what became of the rows, even where nothing was left to write.
                if (Journal.current() != null) Journal.current().keep();
            }
            List<Job> started = new ArrayList<>();
            ua.zentix.almighty.building.BuildJob last = null;
            try {
                for (Piece part : pieces) {
                    String dim = part.dim();
                    var key = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                            net.minecraft.resources.ResourceLocation.parse(dim));
                    net.minecraft.server.level.ServerLevel level = server.getLevel(key);
                    if (level == null) throw RpcException.notFound("Change " + id + " touched dimension " + dim + ", which is not loaded");
                    ua.zentix.almighty.building.BuildJob job = ua.zentix.almighty.building.BuildJob.revert(level, areas, id, part.blocks());
                    if (history != null) job.strict();
                    if (last != null) job.after(last);
                    started.add(last = jobs.submit(job));
                }
                if (history != null && !edits.isEmpty()) {
                    // A rollback is of one dimension.
                    String dim = edits.getFirst().dim();
                    net.minecraft.server.level.ServerLevel level = PlayerSnapshot.level(server, dim);
                    if (level == null) throw RpcException.notFound("Change " + id + " touched dimension " + dim + ", which is not loaded");
                    started.add(jobs.submit(new HistoryEdits(gm, level, Journal.current(), started.stream().map(j -> (ua.zentix.almighty.building.BuildJob) j).toList(),
                            edits, editPieces, rec.contents().get(dim))));
                }
            } catch (RpcException | RuntimeException e) {
                // All or nothing: a piece that cannot start (no chunk budget) cancels the pieces already queued.
                for (Job j : started) jobs.cancel(j.id());
                throw e;
            }
            // Entities and players at once, once the block pieces are queued (newest record first).
            JsonObject others = only == null ? revertOthers(rec, id) : restoreFor(rec, id, only);
            // Global settings it set (E3.2), newest first, each only while it still holds what the change left.
            if (only == null && !rec.globals().isEmpty()) others.add("globals", revertGlobals(rec.globals()));
            // Documents it wrote, newest first, each only while it still holds what the change left (E4.3).
            if (only == null) {
                try {
                    JsonObject files = documents.has(id) ? gm.fileTree().whole(() -> documents.revert(id)) : null;
                    if (files != null) others.add("files", files);
                } catch (java.io.IOException | RuntimeException e) {
                    JsonObject files = new JsonObject();
                    files.addProperty("error", e.getMessage());
                    others.add("files", files);
                }
                // Rules it added or removed: the inverse of each, newest first (E5.2).
                try {
                    JsonObject ruled = ruleUndo.revert(id, rules);
                    if (ruled != null) others.add("rules", ruled);
                } catch (java.io.IOException | RuntimeException e) {
                    JsonObject ruled = new JsonObject();
                    ruled.addProperty("error", e.getMessage());
                    others.add("rules", ruled);
                }
            }
            // Block entities it edited without writing their block (E3.3): each back while it holds what the change left;
            // one in an unloaded chunk leaves the change revertible (undo it again once that chunk is loaded).
            int editsPut = 0, editsConflict = 0, editsUnloaded = 0;
            if (only == null && history == null) {
                for (JournalFiles.Edited e : edits) {
                    switch (restoreEdit(e)) {
                        case 1 -> editsPut++;
                        case 0 -> editsConflict++;
                        default -> editsUnloaded++;
                    }
                }
                if (!edits.isEmpty()) {
                    JsonObject be = new JsonObject();
                    be.addProperty("restored", editsPut);
                    if (editsConflict > 0) be.addProperty("conflicts", editsConflict);
                    if (editsUnloaded > 0) be.addProperty("unloaded", editsUnloaded);
                    others.add("block_entities", be);
                }
            }
            boolean whole = only == null && !others.has("incomplete") && skippedFinal == 0 && editsUnloaded == 0;
            Journal.Change now = Journal.current();
            long by = now == null ? 0 : now.id;
            // Marked undone only when every piece has finished; a failed piece leaves the change revertible again.
            CompletableFuture.allOf(started.stream().map(Job::done).toArray(CompletableFuture[]::new)).thenRun(() -> server.execute(() -> {
                boolean reached = whole && started.stream().allMatch(j -> j.state() == Job.State.DONE);
                if (history == null) {
                    if (reached) journal.undone(id, by);
                    reverting.remove(id);
                    return;
                }
                gm.historyUndo().finish(id, history, by, boxes(rec, edits), started, whole,
                        partial != null && List.of("failed", "truncated", "unrecorded").contains(partial)).whenCompleteAsync((v, e) -> {
                    // On the server thread again: whoever gets the answer finds this undo's own change closed.
                    reverting.remove(id);
                    if (e == null) marks.complete(v);
                    else marks.completeExceptionally(e);
                }, server);
            }));
            JsonArray jobs = new JsonArray();
            for (Job j : started) {
                if (waitSeconds > 0) j.awaited(replied);
                jobs.add(j.id());
            }
            JsonObject out = new JsonObject();
            out.addProperty("change", id);
            out.add("jobs", jobs);
            out.addProperty("positions", pieces.stream().mapToInt(Piece::positions).sum());
            if (only != null) out.addProperty("part_of", only.player().toString());
            if (skippedFinal > 0) {
                // Positions skipped because their block's mod is gone, by block name (hole 8, E0.10); the change stays
                // revertible.
                JsonObject missing = new JsonObject();
                rec.missing().forEach(missing::addProperty);
                out.add("missing_mod", missing);
                out.addProperty("skipped", skippedFinal);
            }
            for (String k : others.keySet()) out.add(k, others.get(k));
            out.addProperty("note", "what changed since is left: positions as conflicts in each job, player slots and effects as conflicts per player; "
                    + "summoned entities in unloaded chunks (entities.missing) or holding what a player gave them (entities.kept) stay"
                    + (whole ? "" : "; players offline (incomplete) are put back by undoing it again once they are online"));
            if (started.isEmpty() || waitSeconds <= 0) report(out, jobDescriptions(jobs), partial);
            return out;
        });
        // A revert that never started its pieces (refused) is no longer running.
        result.whenComplete((o, e) -> {
            if (e != null) {
                reverting.remove(id);
            }
        });
        // E3.8 (ADR-2): every revert result says what it restored, kept and missed; blocks once their pieces finished
        // (the pieces run one after another, so waiting for the last waits for all), else pending.
        CompletableFuture<JsonElement> said = result.thenCompose(o -> {
            JsonArray jobs = o.getAsJsonArray("jobs");
            if (o.has("report")) return CompletableFuture.completedFuture((JsonElement) o);
            return gm.onMain(() -> this.jobs.get(jobs.get(jobs.size() - 1).getAsLong())).thenCompose(j -> gm.await(j, waitSeconds))
                    .thenCompose(last -> gm.onMain(() -> jobDescriptions(jobs))).thenApply(ds -> {
                        if (!ds.isEmpty()) o.add("job", ds.get(0));
                        report(o, ds, partial);
                        return (JsonElement) o;
                    });
        }).whenComplete((v, e) -> replied.complete(null));
        if (only != null || !meta.has("history") || waitSeconds == 0) return said;
        // The log's side of it, which ends a moment after the last block.
        return said.thenCompose(o -> marks.copy().orTimeout(waitSeconds, java.util.concurrent.TimeUnit.SECONDS).handle((v, e) -> {
            o.getAsJsonObject().addProperty("log", e == null ? v : "its rows are not yet back in the server's log"
                    + (e instanceof java.util.concurrent.TimeoutException ? "" : ": undo it again (" + e.getMessage() + ")"));
            return o;
        }));
    }

    /** The containers a rollback left something in, or moved something out of. */
    private static java.util.Set<Long> boxes(JournalFiles.Records rec, List<JournalFiles.Edited> edits) {
        java.util.Set<Long> boxes = new java.util.HashSet<>();
        for (var byPos : rec.contents().values()) {
            for (var e : byPos.long2IntEntrySet()) if (e.getIntValue() != 0) boxes.add(e.getLongKey());
        }
        for (JournalFiles.Edited e : edits) boxes.add(e.pos());
        return boxes;
    }

    /** The descriptions of a revert's block jobs still in the history (server thread). */
    private List<JsonObject> jobDescriptions(JsonArray ids) {
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement i : ids) {
            Job j = jobs.get(i.getAsLong());
            if (j != null) out.add(j.describe());
        }
        return out;
    }

    /** Why change {@code id} is only partly recorded (truncated, unrecorded, failed), from its index entry; null if whole. */
    private String partialReason(long id) {
        JsonObject d = journal.describe(id);
        if (d == null) return null;
        for (String why : List.of("failed", "truncated", "unrecorded")) if (d.has(why) && d.get(why).getAsBoolean()) return why;
        if (d.has("script") && d.get("script").getAsBoolean()) return "script";
        if (d.has("unrestorable") && d.get("unrestorable").getAsBoolean()) return "effects";
        return null;
    }

    /**
     * Undo what change {@code id} did to entities and players (server thread): its summoned entities that are loaded,
     * still carry its tag and were not changed by people since are discarded (a horse a player tamed or named, an armour
     * stand they dressed stays: {@code entities.kept}, {@link Fingerprints#changed}); the player deltas are restored as one plan ({@link
     * ua.zentix.almighty.audit.PlayerSnapshot#restore}), each player once. Returns the {@code entities} and
     * {@code players} result fields, and {@code incomplete} when a player was offline (the change then stays revertible
     * for them).
     */
    JsonObject revertOthers(JournalFiles.Records rec, long id) {
        JsonObject out = new JsonObject();
        if (!rec.entities().isEmpty() && !journal.restored(id, null)) {
            int removed = 0, missing = 0, kept = 0;
            String tag = Journal.summonTag(id);
            for (int i = rec.entities().size() - 1; i >= 0; i--) {
                JournalFiles.Summoned s = rec.entities().get(i);
                net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, s.dim());
                net.minecraft.world.entity.Entity e = level == null ? null : level.getEntity(s.id());
                if (e == null || e.isRemoved() || !Mc.tags(e).contains(tag)) {
                    missing++;
                } else if (Fingerprints.changed(e, s.held())) {
                    kept++;
                } else {
                    takeAway(e);
                    removed++;
                }
            }
            JsonObject en = new JsonObject();
            en.addProperty("removed", removed);
            // Killed since, or in a chunk that is not loaded now; or changed by people since. Each keeps its tag.
            if (missing > 0) en.addProperty("missing", missing);
            if (kept > 0) en.addProperty("kept", kept);
            if (missing + kept > 0) en.addProperty("tag", tag);
            out.add("entities", en);
            journal.markRestored(id, null);
        }
        List<ua.zentix.almighty.audit.PlayerSnapshot.Delta> deltas = new ArrayList<>();
        for (net.minecraft.nbt.CompoundTag t : rec.players()) {
            try {
                var d = ua.zentix.almighty.audit.PlayerSnapshot.read(server, t);
                if (!journal.restored(id, d.player())) deltas.add(d);
            } catch (RuntimeException e) {
                LOG.warn("Almighty journal: change {} has a player record that cannot be read: {}", id, e.toString());
            }
        }
        if (!deltas.isEmpty()) {
            JsonArray players = new JsonArray();
            JsonArray offline = new JsonArray();
            // The undo's own slot changes go into its change (a redo gives them back), recorded here at the operation.
            java.util.Map<java.util.UUID, net.minecraft.server.level.ServerPlayer> online = new java.util.LinkedHashMap<>();
            for (var d : deltas) {
                var p = server.getPlayerList().getPlayer(d.player());
                if (p != null) online.put(p.getUUID(), p);
            }
            var outcome = ua.zentix.almighty.audit.PlayerSnapshot.around(server, Journal.current(), online.values(),
                    () -> ua.zentix.almighty.audit.PlayerSnapshot.restore(server, deltas, null, journal.takenSlots(id)));
            for (var r : outcome.players()) {
                players.add(r.json());
                if (r.online()) journal.markRestored(id, r.player());
                else offline.add(r.name());
            }
            out.add("players", players);
            if (!offline.isEmpty()) out.add("incomplete", offline);
        }
        return out;
    }

    /**
     * Whether change {@code id} overwrote any position exactly as the victim's own earlier changes left it (their
     * {@code part.own}); fills {@code part.built}. Off the server thread: reads change files.
     */
    public boolean overwroteOwn(long id, Journal.Part part) {
        try {
            var blocks = server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
            built(journal.read(id, tag -> net.minecraft.nbt.NbtUtils.readBlockState(blocks, tag)), part);
        } catch (java.io.IOException | RuntimeException e) {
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
    private void built(JournalFiles.Records rec, Journal.Part part) {
        Map<String, Map<Long, net.minecraft.world.level.block.state.BlockState>> first = new java.util.HashMap<>();
        for (int i = 0; i < rec.size(); i++) {
            if (rec.before()[i] == null) continue;
            first.computeIfAbsent(rec.dims().get(rec.dim()[i]), d -> new java.util.HashMap<>()).putIfAbsent(rec.pos()[i], rec.before()[i]);
        }
        Map<String, Map<Long, net.minecraft.world.level.block.state.BlockState>> left = new java.util.HashMap<>();
        var blocks = server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
        long read = 0;
        for (long own : part.own()) {
            JournalFiles.Records o;
            try {
                o = journal.read(own, tag -> net.minecraft.nbt.NbtUtils.readBlockState(blocks, tag));
            } catch (java.io.IOException e) {
                continue;
            }
            if ((read += o.size()) > BUILT_READ_MAX) break;
            for (int j = 0; j < o.size(); j++) {
                String d = o.dims().get(o.dim()[j]);
                Map<Long, net.minecraft.world.level.block.state.BlockState> f = first.get(d);
                if (f != null && f.containsKey(o.pos()[j]) && o.after()[j] != null) left.computeIfAbsent(d, x -> new java.util.HashMap<>()).put(o.pos()[j], o.after()[j]);
            }
        }
        for (var byDim : left.entrySet()) {
            Map<Long, net.minecraft.world.level.block.state.BlockState> f = first.get(byDim.getKey());
            for (var e : byDim.getValue().entrySet()) {
                if (f.get(e.getKey()) == e.getValue()) part.built().computeIfAbsent(byDim.getKey(), x -> new java.util.HashSet<>()).add(e.getKey());
            }
        }
    }

    /**
     * Remove a summoned entity that still holds what it was summoned with: that goes with it. Vanilla lets a chest minecart or
     * boat spill what is in it however it is removed.
     */
    private static void takeAway(net.minecraft.world.entity.Entity e) {
        if (e instanceof net.minecraft.world.entity.vehicle.ContainerEntity box) box.clearContent();
        e.discard();
    }

    /**
     * A victim's part of change {@code id} (server thread): the summoned entities near them or in their chunks, their
     * own player delta, and (when the change took items from them) the items it gave others, taken back as one plan.
     * Their part is marked put back at once, so a second restore is refused while the block pieces still run.
     */
    JsonObject restoreFor(JournalFiles.Records rec, long id, Journal.Part part) {
        JsonObject out = new JsonObject();
        if (!rec.entities().isEmpty()) {
            int removed = 0;
            String tag = Journal.summonTag(id);
            for (int i = rec.entities().size() - 1; i >= 0; i--) {
                JournalFiles.Summoned s = rec.entities().get(i);
                net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, s.dim());
                net.minecraft.world.entity.Entity e = level == null ? null : level.getEntity(s.id());
                if (part.player().equals(s.at()) && e != null && !e.isRemoved() && Mc.tags(e).contains(tag) && !Fingerprints.changed(e, s.held())) {
                    takeAway(e);
                    removed++;
                }
            }
            JsonObject en = new JsonObject();
            en.addProperty("removed", removed);
            out.add("entities", en);
        }
        List<ua.zentix.almighty.audit.PlayerSnapshot.Delta> deltas = new ArrayList<>();
        for (net.minecraft.nbt.CompoundTag t : rec.players()) {
            try {
                var d = ua.zentix.almighty.audit.PlayerSnapshot.read(server, t);
                // Another player's part already put back whole stays as it is.
                if (d.player().equals(part.player()) || !journal.restored(id, d.player())) deltas.add(d);
            } catch (RuntimeException e) {
                LOG.warn("Almighty journal: change {} has a player record that cannot be read: {}", id, e.toString());
            }
        }
        if (!deltas.isEmpty()) {
            var outcome = ua.zentix.almighty.audit.PlayerSnapshot.restore(server, deltas, part.player(), journal.takenSlots(id));
            boolean whole = true;
            for (var r : outcome.players()) {
                if (!r.player().equals(part.player())) continue;
                out.add("player", r.json());
                // Offline, or items held back because what the change gave cannot be taken back: their part waits.
                whole = r.online() && r.held() == 0;
            }
            journal.markTaken(id, outcome.taken());
            if (!whole) {
                out.addProperty("incomplete", true);
                return out;
            }
        }
        journal.markRestored(id, part.player());
        return out;
    }

    /**
     * The part of change {@code id} that touched {@code player} (online), from the server thread; null if it did not
     * touch them or they are offline.
     */
    private Journal.Part victimPart(java.util.UUID player, long id) {
        try {
            return gm.onMain(() -> {
                net.minecraft.server.level.ServerPlayer p = server.getPlayerList().getPlayer(player);
                if (p == null) return null;
                ua.zentix.almighty.audit.Affected.Entry e = ua.zentix.almighty.audit.Affected.one(gm, p, id);
                return e == null ? null : e.part();
            }).get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    /** Whether an undo of this change is running now (its pieces are queued or working). */
    public boolean reverting(long id) {
        return reverting.contains(id);
    }
}
