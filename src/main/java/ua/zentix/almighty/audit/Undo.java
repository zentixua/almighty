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
    /** A revert splits into at most this many pieces of consecutive writes (pieces in reverse order, each bottom up); more: by region. */
    static final int REVERT_PIECES = 64;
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
        gm.closeRuleChanges();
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
        gm.closeRuleChanges(in);
        java.util.function.Predicate<JsonObject> concerned = e -> e.get("scope") instanceof com.google.gson.JsonPrimitive sp
                && in.test(sp.getAsString()) && !e.has("undone_by") && !REDOES.contains(e.get("method").getAsString()) && select.test(e);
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

    /** Changes a scope undo leaves: undoing an undo is a redo, which needs the owner ({@link #revert}). */
    static final java.util.Set<String> REDOES = java.util.Set.of("undo", "scope.undo");

    /**
     * Revert {@code ids} newest first, each after the one before has finished; a change that cannot be reverted is
     * reported in {@code failed} and the rest go on. Completes on the server thread with {@code summary} plus
     * {@code reverted}, {@code conflicts} (kept: changed since), {@code missing_mod} and {@code failed}.
     */
    private CompletableFuture<JsonObject> chain(List<Long> ids, ua.zentix.almighty.bridge.Caller caller, JsonObject params, JsonObject summary) {
        JsonArray reverted = new JsonArray(), failed = new JsonArray();
        JsonObject missing = new JsonObject();
        long[] conflicts = {0};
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
                        for (Job job : pieces) {
                            JsonObject d = job.describe();
                            if (d.has("conflicts")) conflicts[0] += d.get("conflicts").getAsLong();
                            if (job.state() != Job.State.DONE) ok = false;
                        }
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
            summary.addProperty("conflicts", conflicts[0]);
            if (!missing.isEmpty()) summary.add("missing_mod", missing);
            if (!failed.isEmpty()) summary.add("failed", failed);
            return summary;
        });
    }

    /**
     * Put back the global settings a change set (E3.2), newest first: each through vanilla's own commands, only while the
     * setting still holds what the change left; the rest are conflicts. Server thread.
     */
    private JsonObject revertGlobals(List<JournalFiles.Global> globals) {
        JsonArray restored = new JsonArray(), conflicts = new JsonArray();
        for (int i = globals.size() - 1; i >= 0; i--) {
            JournalFiles.Global g = globals.get(i);
            var recorded = new ua.zentix.almighty.world.Globals.Recorded(g.kind(), g.after(), g.restore());
            if (ua.zentix.almighty.world.Globals.holds(server, g.kind(), g.after()) && ua.zentix.almighty.world.Globals.restore(server, recorded)) {
                restored.add(g.kind());
            } else {
                conflicts.add(g.kind());
            }
        }
        JsonObject out = new JsonObject();
        out.add("restored", restored);
        if (!conflicts.isEmpty()) out.add("conflicts", conflicts);
        return out;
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
            String requester = meta.has("requester") ? meta.get("requester").getAsString() : null;
            String mine = caller.requester() == null ? null : caller.requester().toString();
            // A mind's own change is its own whoever it was made for (B1: a call bound to its person by default).
            boolean mindsOwn = agent.equals(caller.name()) && meta.has("scope")
                    && ua.zentix.almighty.scope.ScopePaths.ofMind(meta.get("scope").getAsString(), caller.mind());
            if (!mindsOwn && (!agent.equals(caller.name()) || !java.util.Objects.equals(requester, mine))) {
                try {
                    gate.require(caller, params, ua.zentix.almighty.policy.Node.UNDO_ANY, "change " + id + " was made for someone else");
                } catch (RpcException refused) {
                    // The ticket's player was touched by it: their own part, as /gm restore would put back.
                    victim = caller.requester() == null ? null : victimPart(caller.requester(), id);
                    if (victim == null) throw refused;
                }
            }
            if (victim == null && meta.get("method").getAsString().equals("undo")) {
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
            // World files (WP5) come back only for a caller who may change each now: an undo never widens a file's
            // readers, nor reverts a private file, for someone outside its writers (a mind included).
            java.util.Set<String> tree;
            try {
                tree = documents.treeFiles(id);
            } catch (java.io.IOException e) {
                throw RpcException.notFound("Change " + id + "'s documents cannot be read: " + e.getMessage());
            }
            if (!tree.isEmpty()) gm.fileTree().mayRevert(id, tree, gm.who(new ua.zentix.almighty.bridge.Args(params == null ? new JsonObject() : params, caller)));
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
        final List<Object[]> pieces;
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
            if (r.empty() && (only != null || !documents.has(id) && !ruleUndo.has(id))) throw RpcException.conflict("Change " + id + " changed nothing that can be undone");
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

            // Pieces of consecutive writes, each within one dimension and 128×128 blocks: a change spread over the map is
            // reverted piece by piece, each leasing only its own chunks; the pieces run one after another from the
            // last writes back (a block beside a piece edge, such as redstone wire, may rewrite itself when its
            // neighbour changes), each bottom up (BuildJob.Snapshot.bottomUp, #587).
            List<List<Integer>> groups = new ArrayList<>();
            List<Integer> piece = null;
            int minX = 0, maxX = 0, minZ = 0, maxZ = 0, pieceDim = -1;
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
            for (int i : kept) {
                long pp = rec.pos()[i];
                int x = net.minecraft.core.BlockPos.getX(pp), z = net.minecraft.core.BlockPos.getZ(pp);
                boolean fits = piece != null && rec.dim()[i] == pieceDim && Math.max(maxX, x) - Math.min(minX, x) < 128
                        && Math.max(maxZ, z) - Math.min(minZ, z) < 128;
                if (!fits) {
                    piece = new ArrayList<>();
                    groups.add(piece);
                    pieceDim = rec.dim()[i];
                    minX = maxX = x;
                    minZ = maxZ = z;
                }
                piece.add(i);
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minZ = Math.min(minZ, z);
                maxZ = Math.max(maxZ, z);
            }
            if (groups.size() > REVERT_PIECES) {
                // Writes alternating between far places (thousands of runs): bound the pieces by area instead, one per
                // dimension and 128×128-block region, newest last write first. Exact order then holds within a region.
                Map<String, List<Integer>> byRegion = new LinkedHashMap<>();
                for (int i : kept) {
                    long pp = rec.pos()[i];
                    String k = rec.dim()[i] + "/" + (net.minecraft.core.BlockPos.getX(pp) >> 7) + "/" + (net.minecraft.core.BlockPos.getZ(pp) >> 7);
                    byRegion.computeIfAbsent(k, x -> new ArrayList<>()).add(i);
                }
                groups = new ArrayList<>(byRegion.values());
                groups.sort(java.util.Comparator.comparingInt(g -> g.get(g.size() - 1)));
            }
            java.util.Collections.reverse(groups);
            // The pieces' arrays too, here (a bridge thread, or a background one for /almighty undo), not on the server
            // thread: a 2-million-position change is grouped without holding a tick (stability audit M2).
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
                pieces.add(new Object[] {rec.dims().get(rec.dim()[idx.get(0)]), pos, before, after, tags, n});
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
        CompletableFuture<JsonObject> result = gm.onMain(() -> {
            List<Job> started = new ArrayList<>();
            try {
                for (Object[] part : pieces) {
                    String dim = (String) part[0];
                    var key = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                            net.minecraft.resources.ResourceLocation.parse(dim));
                    net.minecraft.server.level.ServerLevel level = server.getLevel(key);
                    if (level == null) throw RpcException.notFound("Change " + id + " touched dimension " + dim + ", which is not loaded");
                    ua.zentix.almighty.building.BuildJob job = ua.zentix.almighty.building.BuildJob.revert(level, areas, id, (long[]) part[1],
                            (net.minecraft.world.level.block.state.BlockState[]) part[2], (net.minecraft.world.level.block.state.BlockState[]) part[3],
                            (net.minecraft.nbt.CompoundTag[]) part[4], (int) part[5], rec.contents().get(dim), 2400);
                    if (!started.isEmpty()) job.after(started.get(started.size() - 1));
                    started.add(jobs.submit(job));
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
                    JsonObject files = documents.revert(id);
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
            if (only == null) {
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
                if (whole && started.stream().allMatch(j -> j.state() == Job.State.DONE)) journal.undone(id, by);
                reverting.remove(id);
            }));
            JsonArray jobs = new JsonArray();
            for (Job j : started) jobs.add(j.id());
            JsonObject out = new JsonObject();
            out.addProperty("change", id);
            out.add("jobs", jobs);
            out.addProperty("positions", pieces.stream().mapToInt(p -> (int) p[5]).sum());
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
        String partial = partialReason(id);
        return result.thenCompose(o -> {
            JsonArray jobs = o.getAsJsonArray("jobs");
            if (jobs.isEmpty() || waitSeconds == 0) {
                if (jobs.isEmpty()) {
                    o.add("report", ua.zentix.almighty.audit.RevertReport.of(o, List.of(), partial));
                    return CompletableFuture.completedFuture((JsonElement) o);
                }
                return gm.onMain(() -> jobDescriptions(jobs)).thenApply(ds -> {
                    o.add("report", ua.zentix.almighty.audit.RevertReport.of(o, ds, partial));
                    return (JsonElement) o;
                });
            }
            // Every piece is awaited by this call: a piece failing reaches the mind in this reply, not also as a note.
            CompletableFuture<Void> replied = new CompletableFuture<>();
            return gm.onMain(() -> {
                for (JsonElement piece : jobs) {
                    var j = this.jobs.get(piece.getAsLong());
                    if (j != null) j.awaited(replied);
                }
                return this.jobs.get(jobs.get(jobs.size() - 1).getAsLong());
            }).thenCompose(j -> gm.await(j, waitSeconds))
                    .thenCompose(last -> gm.onMain(() -> jobDescriptions(jobs))).thenApply(ds -> {
                        if (!ds.isEmpty()) o.add("job", ds.get(0));
                        o.add("report", ua.zentix.almighty.audit.RevertReport.of(o, ds, partial));
                        return (JsonElement) o;
                    }).whenComplete((v, e) -> replied.complete(null));
        });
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
     * still carry its tag and hold what they held when summoned are discarded (an armour stand a player dressed since
     * stays: {@code entities.kept}); the player deltas are restored as one plan ({@link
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
                } else if (Fingerprints.held(e) != s.held()) {
                    kept++;
                } else {
                    e.discard();
                    removed++;
                }
            }
            JsonObject en = new JsonObject();
            en.addProperty("removed", removed);
            // Killed since, or in a chunk that is not loaded now; or holding what a player gave it. Each keeps its tag.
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
                if (part.player().equals(s.at()) && e != null && !e.isRemoved() && Mc.tags(e).contains(tag) && Fingerprints.held(e) == s.held()) {
                    e.discard();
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
