package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.vehicle.ContainerEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.building.BuildJob;
import ua.zentix.almighty.building.RevertPlan;
import ua.zentix.almighty.documents.DocumentChanges;
import ua.zentix.almighty.documents.FileAccess;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.rules.RuleUndo;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Globals;
import ua.zentix.almighty.world.SharedSettings;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * One revert of one change, or of one player's part of it ({@code only}): {@link #read} takes the change's records and cuts its
 * blocks into pieces off the server thread, so a change of millions of blocks holds no tick; {@link #start} queues the pieces
 * there and puts back at once what needs no job (entities, players, global settings, documents, rules, edited block entities).
 * Who may revert what is {@link Undo}'s.
 */
final class Revert {
    private static final Logger LOG = LogUtils.getLogger();

    private final GmServer gm;
    private final MinecraftServer server;
    private final Journal journal;
    private final DocumentChanges documents;
    private final long id;
    /** Of a rollback of a logging mod's rows ({@link HistoryUndo}) that is undone whole: what the journal keeps of it, else null. */
    private final JsonObject history;
    private final Journal.Part only;
    /** Whom it may put back into creative or spectator mode. */
    private final Predicate<UUID> creative;
    private JournalFiles.Records rec;
    private CreatureState.Read creatures = new CreatureState.Read(List.of(), 0, Set.of());
    /** It was undone but for creatures nobody found: only they are looked for again. */
    private final boolean rest;
    private CreaturesBack herd;
    private final List<Piece> pieces = new ArrayList<>();
    /** Positions left for a block whose mod is gone: the change then stays revertible (the owner may force it, or the mod come back). */
    private int skipped;
    /** Block entities it edited whose block it did not write too: a write there holds the data from before the edit itself. */
    private List<JournalFiles.Edited> edits;
    private final List<Job> jobs = new ArrayList<>();
    /** Whether all of the change was put back, the pieces' blocks aside. */
    private boolean whole;

    /** One piece, ready to run: its dimension, its blocks and how many positions they are. */
    private record Piece(String dim, RevertPlan blocks, int positions) {}

    Revert(GmServer gm, DocumentChanges documents, long id, JsonObject meta, Journal.Part only, Predicate<UUID> creative) {
        this.creative = creative;
        this.gm = gm;
        this.server = gm.server();
        this.journal = gm.journal();
        this.documents = documents;
        rest = meta.has("undone_by");
        this.id = id;
        this.only = only;
        this.history = only == null ? meta.getAsJsonObject("history") : null;
    }

    /** Who undoes it, as the files' events name them. */
    private static FileAccess.Who by() {
        Caller c = Dispatch.current();
        return c == null || c.agent() == null ? FileAccess.Who.SERVER : new FileAccess.Who(false, c.mind(), c.agent().name(), null, false);
    }

    JsonObject history() {
        return history;
    }

    /** What it did to rules. */
    List<JsonObject> rules() {
        return rec.rules();
    }

    /**
     * Reads what the change recorded. Off the server thread. {@code force}: the owner's, for positions whose new block's mod is
     * gone (what stands there now is unknown to the world), never for one whose old block is gone (it cannot be written).
     */
    void read(boolean force) throws RpcException {
        try {
            rec = journal.read(id, Undo.states(server));
        } catch (IOException e) {
            throw RpcException.notFound("Change " + id + " cannot be read: " + e.getMessage());
        }
        var summoned = rec.entities();
        if (rest) rec = rec.ofCreatures();
        // Read here, not on the server thread: a herd's take their time. Whom the change itself summoned its undo takes away, or leaves to whoever
        // had them since: nothing of them goes back.
        if (only == null) {
            Set<String> own = summoned.stream().map(s -> s.id().toString()).collect(java.util.stream.Collectors.toSet());
            creatures = CreatureState.read(server, rec.creatures().stream().filter(t -> !own.contains(CreatureState.id(t))).toList());
        }
        // A change that wrote only documents has those to put back and no record.
        if (rec.empty() && (only != null || !documents.has(id) && history == null)) {
            throw RpcException.conflict("Change " + id + " changed nothing that can be undone");
        }
        edits = new ArrayList<>(rec.blockEntities());
        if (!edits.isEmpty()) {
            Map<String, LongOpenHashSet> alone = new HashMap<>();
            for (JournalFiles.Edited e : edits) alone.computeIfAbsent(e.dim(), k -> new LongOpenHashSet()).add(e.pos());
            for (int i = 0; i < rec.size(); i++) if (alone.get(dim(i)) instanceof LongOpenHashSet at) at.remove(rec.pos()[i]);
            edits.removeIf(e -> !alone.get(e.dim()).contains(e.pos()));
        }
        if (only != null && !only.own().isEmpty()) Undo.built(journal, server, rec, only);
        IntList kept = new IntArrayList();
        for (int i = 0; i < rec.size(); i++) {
            // Hole 8: a block whose mod is gone is skipped and named (missing_mod), the rest reverts.
            if (rec.before()[i] == null || rec.after()[i] == null && !force) skipped++;
            else if (only == null || only.block(dim(i), rec.pos()[i])) kept.add(i);
        }
        if (only == null && kept.isEmpty() && skipped > 0 && rec.players().isEmpty() && rec.creatures().isEmpty() && rec.entities().isEmpty() && rec.globals().isEmpty()
                && rec.rules().isEmpty()) {
            throw RpcException.conflict("Change " + id + " wrote only blocks whose mod is gone: " + rec.missing());
        }
        for (IntList piece : RevertPieces.of(kept, i -> rec.dim()[i], i -> rec.pos()[i])) pieces.add(piece(piece));
    }

    private String dim(int i) {
        return rec.dims().get(rec.dim()[i]);
    }

    private Piece piece(IntList at) {
        int n = at.size();
        long[] pos = new long[n];
        BlockState[] before = new BlockState[n], after = new BlockState[n];
        CompoundTag[] tags = new CompoundTag[n];
        for (int k = 0; k < n; k++) {
            int i = at.getInt(k);
            pos[k] = rec.pos()[i];
            before[k] = rec.before()[i];
            after[k] = rec.after()[i];
            tags[k] = rec.tag()[i];
        }
        String dim = dim(at.getInt(0));
        return new Piece(dim, new RevertPlan(pos, before, after, tags, n, rec.contents().get(dim)), n);
    }

    /** Queues the pieces and puts the rest back; the answer, without its report. Server thread. */
    JsonObject start() throws RpcException {
        if (history != null) {
            // Undoing it marks the logging mod's rows again, which waits while saving is off.
            gm.historyUndo().saving();
            HistoryUndo.ownCall(Journal.current());
            // Its own entry says what became of the rows, even where nothing was left to write.
            if (Journal.current() != null) Journal.current().keep();
        }
        try {
            queue();
        } catch (RpcException | RuntimeException e) {
            // All or nothing: a piece that cannot start (no chunk budget) cancels the pieces already queued.
            for (Job j : jobs) gm.jobs().cancel(j.id());
            throw e;
        }
        // Entities and players at once, once the block pieces are queued (newest record first).
        JsonObject others = only == null ? others() : part();
        boolean reached = !others.has("incomplete");
        if (only == null) {
            if (!rec.globals().isEmpty()) others.add("globals", globals());
            put(others, "files", () -> !rest && documents.has(id) ? gm.fileTree().revert(documents, id, by()) : null);
            put(others, "rules", () -> rec.rules().isEmpty() ? null : RuleUndo.revert(rec.rules(), gm.rules()));
            // One in an unloaded chunk leaves the change revertible (undo it again once that chunk is loaded).
            if (history == null && !edits.isEmpty()) reached &= edits(others);
        }
        whole = only == null && reached && skipped == 0;
        JsonObject out = new JsonObject();
        out.addProperty("change", id);
        JsonArray ids = new JsonArray();
        for (Job j : jobs) ids.add(j.id());
        out.add("jobs", ids);
        out.addProperty("positions", pieces.stream().mapToInt(Piece::positions).sum());
        if (only != null) out.addProperty("part_of", only.player().toString());
        if (skipped > 0) {
            JsonObject missing = new JsonObject();
            rec.missing().forEach(missing::addProperty);
            out.add("missing_mod", missing);
            out.addProperty("skipped", skipped);
        }
        for (String k : others.keySet()) out.add(k, others.get(k));
        out.addProperty("note", "what changed since is left: positions as conflicts in each job, what is a player's as conflicts per player (named in kept); "
                + "summoned entities in unloaded chunks (entities.missing) or holding what a player gave them (entities.kept) stay"
                + (whole ? "" : "; players offline (incomplete) are put back by undoing it again once they are online")
                + (herd == null ? "" : "; creatures not found (missed.creatures_not_found) are dead or in a chunk that is not loaded: the change counts as undone, and undoing it again looks for them alone"));
        return out;
    }

    /** Its jobs, in the order they run. */
    List<Job> jobs() {
        return jobs;
    }

    /** Whether all of the change is put back, once its jobs have ended. */
    boolean reached() {
        return whole && jobs.stream().allMatch(j -> j.state() == Job.State.DONE);
    }

    /** Creatures it did not find: dead, or in a chunk that is not loaded. */
    int lost() {
        return herd == null ? 0 : herd.lost();
    }

    boolean whole() {
        return whole;
    }

    private ServerLevel level(String dim) throws RpcException {
        ServerLevel level = PlayerSnapshot.level(server, dim);
        if (level == null) throw RpcException.notFound("Change " + id + " touched dimension " + dim + ", which is not loaded");
        return level;
    }

    private void queue() throws RpcException {
        List<BuildJob> blocks = new ArrayList<>();
        for (Piece piece : pieces) {
            BuildJob job = BuildJob.revert(level(piece.dim()), gm.areas(), id, piece.blocks());
            if (history != null) job.strict();
            if (!blocks.isEmpty()) job.after(blocks.getLast());
            blocks.add(gm.jobs().submit(job));
            jobs.add(job);
        }
        if (history == null || edits.isEmpty()) return;
        // A rollback is of one dimension.
        String dim = edits.getFirst().dim();
        jobs.add(gm.jobs().submit(new HistoryEdits(gm, level(dim), Journal.current(), blocks, edits, rec.contents().get(dim))));
    }

    /** What puts one kind of thing back; null: there was none. */
    private interface Back {
        JsonObject put() throws IOException;
    }

    private static void put(JsonObject out, String key, Back back) {
        JsonObject done;
        try {
            done = back.put();
        } catch (IOException | RuntimeException e) {
            done = new JsonObject();
            done.addProperty("error", e.getMessage());
        }
        if (done != null) out.add(key, done);
    }

    /**
     * Put back the global settings the change set, newest first: each through vanilla's own commands, only while the
     * setting still holds what the change left; the rest are conflicts.
     */
    private JsonObject globals() {
        JsonArray restored = new JsonArray(), conflicts = new JsonArray(), missing = new JsonArray();
        // A setting has a record for each stretch of steps: it counts once, and once it is found changed its older steps are left.
        Map<String, Globals.Found> found = new LinkedHashMap<>();
        Map<String, String> left = new LinkedHashMap<>(), first = new LinkedHashMap<>();
        // Last first, as they were made: a score before the objective it is in goes, a team's member after the team is back.
        for (JournalFiles.Global g : rec.globals().reversed()) {
            left.putIfAbsent(g.kind(), g.after());
            first.put(g.kind(), String.join("\n", g.restore()));
            boolean score = g.kind().startsWith("score ");
            Globals.Found last = found.get(g.kind());
            // Gone though its objective is there: somebody took it away since, so what it was before the change stays away too.
            if (score && last == Globals.Found.NOTHING && Globals.hasObjective(server, g.kind())) last = Globals.Found.KEPT;
            // What it was in is somebody else's by now.
            String in = SharedSettings.in(new Globals.Recorded(g.kind(), g.after(), g.restore()));
            if (in != null && found.get(in) == Globals.Found.KEPT) last = Globals.Found.KEPT;
            Globals.Found now = last == Globals.Found.KEPT || last == Globals.Found.MISSED ? last : global(g);
            if (score || now != Globals.Found.NOTHING || last == null) found.put(g.kind(), now);
        }
        found.forEach((kind, how) -> {
            // One the change made and took away again was not there before and is not there now.
            if (SharedSettings.passed(kind, first.get(kind), left.get(kind))) return;
            switch (how) {
                case RESTORED -> restored.add(kind);
                case KEPT -> conflicts.add(kind);
                case MISSED -> missing.add(kind);
                case NOTHING -> { }
            }
        });
        JsonObject out = new JsonObject();
        out.add("restored", restored);
        if (!conflicts.isEmpty()) out.add("conflicts", conflicts);
        if (!missing.isEmpty()) out.add("missing", missing);
        return out;
    }

    private Globals.Found global(JournalFiles.Global g) {
        // The undo's own change holds what it sets back, so that it can be undone as well.
        Journal.Change own = Journal.current();
        Globals.Recorded was = own == null ? null : Globals.now(server, g.kind());
        Globals.Found found = Globals.revert(server, new Globals.Recorded(g.kind(), g.after(), g.restore()));
        if (found == Globals.Found.RESTORED && was != null) own.setting(was, Globals.fingerprint(server, g.kind()));
        else if (found == Globals.Found.RESTORED && own != null) own.unrecorded();
        return found;
    }

    /**
     * Put the edited block entities back, each by replacing it with its data before, only while it still holds exactly
     * what the change left there (its after-record): items taken out or put in since are neither duplicated nor lost, as a
     * block write's revert never empties a container filled since. False: the chunk of one is not loaded.
     */
    private boolean edits(JsonObject out) {
        int restored = 0, conflicts = 0, unloaded = 0;
        for (JournalFiles.Edited e : edits) {
            ServerLevel level = PlayerSnapshot.level(server, e.dim());
            BlockPos pos = BlockPos.of(e.pos());
            if (level == null || level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
                unloaded++;
                continue;
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (be != null && e.after() != null && be.saveWithFullMetadata(level.registryAccess()).equals(e.after())
                    && Journal.replaceBlockEntity(level, pos, e.before())) restored++;
            else conflicts++;
        }
        JsonObject be = new JsonObject();
        be.addProperty("restored", restored);
        if (conflicts > 0) be.addProperty("conflicts", conflicts);
        if (unloaded > 0) be.addProperty("unloaded", unloaded);
        out.add("block_entities", be);
        return unloaded == 0;
    }

    /** What became of the entities a change summoned. */
    private static final class Summons {
        /** {@code missing}: killed since, or in a chunk that is not loaded now; {@code kept}: changed by people since. */
        int removed, missing, kept;
    }

    /**
     * Discards the entities the change summoned at {@code player} (null: all of them) that are loaded, still carry its tag and
     * were not changed by people since (a horse a player tamed or named, an armour stand they dressed stays: {@link
     * Fingerprints#changed}).
     */
    private Summons takeSummoned(UUID player) {
        List<JournalFiles.Summoned> which = new ArrayList<>(rec.entities().reversed());
        if (player != null) which.removeIf(s -> !player.equals(s.at()));
        return take(which, new Summons());
    }

    /** Takes those of {@code which} that are there; the rest stays in it. */
    private Summons take(List<JournalFiles.Summoned> which, Summons out) {
        String tag = Journal.summonTag(id);
        out.missing = 0;
        for (var it = which.iterator(); it.hasNext(); ) {
            JournalFiles.Summoned s = it.next();
            ServerLevel level = PlayerSnapshot.level(server, s.dim());
            Entity e = level == null ? null : level.getEntity(s.id());
            if (e == null || e.isRemoved() || !Mc.tags(e).contains(tag)) {
                out.missing++;
                continue;
            }
            it.remove();
            if (Fingerprints.changed(e, s.held())) {
                out.kept++;
            } else {
                // What it was summoned with goes with it: vanilla lets a chest minecart or boat spill it however it is removed.
                if (e instanceof ContainerEntity box) box.clearContent();
                e.discard();
                out.removed++;
            }
        }
        return out;
    }

    private JsonObject said(Summons s, JsonObject en) {
        en.addProperty("removed", s.removed);
        for (var e : Map.of("missing", s.missing, "kept", s.kept).entrySet()) {
            if (e.getValue() > 0) en.addProperty(e.getKey(), e.getValue());
            else en.remove(e.getKey());
        }
        // Each that stays keeps its tag.
        if (s.missing + s.kept > 0) en.addProperty("tag", Journal.summonTag(id));
        else en.remove("tag");
        return en;
    }

    /** The change's player deltas that {@code which} players' parts are still to put back. */
    private List<PlayerSnapshot.Delta> deltas(Predicate<UUID> which) {
        List<PlayerSnapshot.Delta> out = new ArrayList<>();
        for (CompoundTag t : rec.players()) {
            try {
                var d = PlayerSnapshot.read(server, t);
                if (which.test(d.player())) out.add(d);
            } catch (RuntimeException e) {
                LOG.warn("Almighty journal: change {} has a player record that cannot be read: {}", id, e.toString());
            }
        }
        return out;
    }

    /**
     * Undoes what the change did to entities and players: what it summoned goes, the creatures it changed are as they were ({@link
     * CreatureState}), and the player deltas are restored as one plan ({@link
     * PlayerSnapshot#restore}), each player once. The {@code entities} and {@code players} fields of the answer, and
     * {@code incomplete} when a player was offline (the change then stays revertible for them).
     */
    private JsonObject others() {
        JsonObject out = new JsonObject();
        if (!rec.entities().isEmpty() && !journal.restored(id, null)) {
            List<JournalFiles.Summoned> left = new ArrayList<>(rec.entities().reversed());
            Summons s = take(left, new Summons());
            JsonObject en = said(s, new JsonObject());
            out.add("entities", en);
            // A build lays far from anyone: the pieces load its chunks, and take what is there before they write. Until each of
            // them has, an undo run again (one was cancelled) looks for the rest once more.
            List<BuildJob> pending = new ArrayList<>();
            if (!left.isEmpty()) for (Job j : jobs) if (j instanceof BuildJob piece) pending.add(piece);
            if (pending.isEmpty()) journal.markRestored(id, null);
            for (BuildJob piece : List.copyOf(pending)) piece.takesFirst(() -> {
                said(take(left, s), en);
                pending.remove(piece);
                if (left.isEmpty() || pending.isEmpty()) journal.markRestored(id, null);
            });
        }
        Set<String> taken = journal.takenSlots(id);
        List<PlayerSnapshot.Delta> deltas = new ArrayList<>();
        for (var d : deltas(p -> true)) {
            if (!journal.restored(id, d.player())) deltas.add(d);
            // Their things are back (their own restore, or a place that was not reached): only their state is left.
            else if (!PlayerSnapshot.left(d, taken).isEmpty()) deltas.add(new PlayerSnapshot.Delta(d.player(), d.name(), List.of(), d.state()));
        }
        // Of players at once, and before any creature: whoever waits for the blocks waits for them alone.
        List<Job> blocks = List.copyOf(jobs);
        if (!creatures.deltas().isEmpty() || creatures.unread() > 0) {
            herd = new CreaturesBack(gm, Journal.current(), blocks, creatures, settled -> journal.settled(id, settled));
            jobs.add(gm.jobs().submit(herd));
        }
        if (deltas.isEmpty()) return out;
        JsonArray players = new JsonArray(), offline = new JsonArray();
        // The undo's own slot changes go into its change (a redo gives them back), recorded here at the operation.
        Map<UUID, ServerPlayer> online = new LinkedHashMap<>();
        for (var d : deltas) if (server.getPlayerList().getPlayer(d.player()) instanceof ServerPlayer p) online.put(p.getUUID(), p);
        var outcome = PlayerSnapshot.around(server, Journal.current(), online.values(),
                () -> PlayerSnapshot.restore(server, deltas, null, taken, blocks.isEmpty(), creative));
        Journal.Change own = Journal.current();
        if (own != null) for (var d : outcome.fallen()) own.player(server, d);
        journal.markTaken(id, outcome.taken());
        for (var r : outcome.players()) {
            players.add(r.json());
            if (!r.online()) {
                offline.add(r.name());
                continue;
            }
            if (!outcome.waits().contains(r.player())) journal.markRestored(id, r.player());
            if (!outcome.later().containsKey(r.player())) journal.markTaken(id, List.of(PlayerSnapshot.stateOf(r.player())));
        }
        if (!outcome.later().isEmpty()) {
            jobs.add(gm.jobs().submit(new PlacesBack(gm, Journal.current(), blocks, outcome.later(), creative, p -> journal.markTaken(id, List.of(PlayerSnapshot.stateOf(p))))));
            out.addProperty("places_pending", outcome.later().size());
        }
        out.add("players", players);
        if (!offline.isEmpty()) out.add("incomplete", offline);
        return out;
    }

    /**
     * A victim's part: the entities summoned at them, their own player delta, and (when the change took items from them) the items
     * it gave others, taken back as one plan. Their part is marked put back at once, so a second restore is refused while the
     * block pieces still run.
     */
    private JsonObject part() {
        UUID player = only.player();
        JsonObject out = new JsonObject();
        if (!rec.entities().isEmpty()) {
            JsonObject en = new JsonObject();
            en.addProperty("removed", takeSummoned(player).removed);
            out.add("entities", en);
        }
        // Another player's part already put back whole stays as it is.
        List<PlayerSnapshot.Delta> deltas = deltas(p -> p.equals(player) || !journal.restored(id, p));
        if (!deltas.isEmpty()) {
            var outcome = PlayerSnapshot.restore(server, deltas, player, journal.takenSlots(id), true, creative);
            journal.markTaken(id, outcome.taken());
            for (var r : outcome.players()) {
                if (!r.player().equals(player)) continue;
                out.add("player", r.json());
                // Offline, or items held back because what the change gave cannot be taken back: their part waits.
                if (r.online() && r.held() == 0) continue;
                out.addProperty("incomplete", true);
                return out;
            }
        }
        journal.markRestored(id, player);
        return out;
    }

    /** The containers a rollback left something in, or moved something out of. */
    Set<Long> boxes() {
        Set<Long> boxes = new HashSet<>();
        for (var byPos : rec.contents().values()) boxes.addAll(byPos.keySet());
        for (JournalFiles.Edited e : edits) boxes.add(e.pos());
        return boxes;
    }
}
