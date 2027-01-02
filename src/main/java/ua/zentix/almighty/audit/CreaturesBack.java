package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Areas;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Gives the creatures of an undone change back what it changed of them ({@link CreatureState}), as many a tick as the budget has room for: a
 * command reaches a whole herd. Whoever goes somewhere waits, with the rest of their state, until the change's blocks are back; a chunk that
 * is not loaded, where one was left or where one goes back to, is loaded for it in the background ({@link Areas}), never on the spot. When
 * one does not come in time, nobody waits for another: whoever is still to be looked for is left, and a later undo finds them. One found nowhere
 * though its chunk is there is dead, or has gone on into a chunk that is not loaded: it ends this undo no less, and another one looks for it again.
 */
final class CreaturesBack extends Job {
    private final GmServer gm;
    private final MinecraftServer server;
    private final Journal.Change into;
    private final List<Job> blocks;
    private final Consumer<Collection<UUID>> settled;
    /** Those of this step, told at its end: the index is written once for all of them. */
    private final List<UUID> ended = new ArrayList<>();
    private final int all;
    /** Whose record is not read whole: theirs stays for another undo. */
    private final java.util.Set<UUID> partly;
    /** Those to look at now, and those that wait for the blocks or a chunk. */
    private final ArrayDeque<CreatureState.Delta> now;
    private ArrayDeque<CreatureState.Delta> later = new ArrayDeque<>();
    /** Those that wait are in the order of their chunks: one is held for all who need it, and no longer. */
    private boolean sorted;
    private final CreatureState.Outcome done = new CreatureState.Outcome();
    private final Map<String, Areas.Lease> leases = new HashMap<>();
    /** Whoever waits for the chunk being loaded ({@code toPlace}: where it goes, else where it was left). */
    private CreatureState.Delta waiting;
    private Areas.Lease lease;
    private boolean toPlace;
    private ChunkWait wait;
    /** A chunk did not come: no more are waited for. */
    private boolean over;
    /** Those whose chunk did not load: another undo may find them. */
    private int unreached;

    /** {@code into}: the undo's own change, which records what it takes back; {@code unread}: records it has nothing of; {@code settled}: told of each that needs no other undo. */
    CreaturesBack(GmServer gm, Journal.Change into, List<Job> blocks, CreatureState.Read what, Consumer<Collection<UUID>> settled) {
        super("revert");
        this.gm = gm;
        this.server = gm.server();
        this.into = into;
        this.blocks = List.copyOf(blocks);
        this.now = new ArrayDeque<>(what.deltas());
        this.partly = what.partly();
        this.done.lost = what.unread();
        this.all = now.size();
        this.settled = settled;
    }

    @Override
    public boolean effects() {
        return true;
    }

    @Override
    protected boolean working() {
        return !now.isEmpty() || waiting == null && !later.isEmpty() && blocks.stream().allMatch(b -> b.state().finished());
    }

    @Override
    public double progress() {
        return all == 0 ? 1 : (double) (all - left()) / all;
    }

    private int left() {
        return now.size() + later.size();
    }

    @Override
    protected void step(Budget budget) {
        running();
        try {
            work(budget);
        } finally {
            if (!ended.isEmpty()) settled.accept(List.copyOf(ended));
            ended.clear();
        }
    }

    private void work(Budget budget) {
        do {
            if (!now.isEmpty()) {
                CreatureState.Delta d = now.poll();
                if (!back(d)) later.add(d);
            } else if (!later.isEmpty() && !next()) return;
        } while (left() > 0 && budget.left());
        if (left() > 0) return;
        if (unreached == 0) finish();
        else fail(unreached + " creatures were not reached (their chunk did not load): undo the change again");
    }

    /** One of those that wait, whose turn it is; false: not yet, or the job is over. */
    private boolean next() {
        for (Job b : blocks) if (!b.state().finished()) return false;
        if (blocks.stream().anyMatch(b -> b.state() != State.DONE)) {
            fail("the blocks were not all put back, so " + later.size() + " creatures were not sent there: undo the change again");
            return false;
        }
        if (!sorted) {
            sorted = true;
            later = new ArrayDeque<>(later.stream().sorted(Comparator.comparing((CreatureState.Delta d) -> chunk(d.from())).thenComparing(d -> chunk(d.at()))).toList());
        }
        CreatureState.Delta d = later.peek();
        if (waiting == null) {
            if (back(d)) {
                later.poll();
                return true;
            }
            if (over) {
                later.poll();
                unreached++;
                return true;
            }
            waiting = d;
            var needed = List.of(chunk(d.from()), chunk(d.at()));
            leases.entrySet().removeIf(l -> {
                if (needed.contains(l.getKey())) return false;
                l.getValue().release();
                return true;
            });
            hold(d);
        }
        over |= wait.over();
        if (lease != null && lease.refusal() == null && !lease.released() && !(lease.isReady() && lease.hasEntities()) && !over) return false;
        if (back(d)) later.poll();
        // Found now, it still has to go to a place that is not loaded either.
        else if (!over && !toPlace && CreatureState.find(server, d.id()) != null) {
            hold(d);
            return false;
        } else {
            later.poll();
            unreached++;
        }
        waiting = null;
        return true;
    }

    /** What is {@code d}'s goes back; false: it, its place or the blocks there are not ready. */
    private boolean back(CreatureState.Delta d) {
        Entity e = CreatureState.find(server, d.id());
        if (e == null) {
            if (!looked(d)) return false;
            done.lost++;
            return true;
        }
        boolean ready = blocks.stream().allMatch(b -> b.state() == State.DONE);
        if (!e.isAlive()) done.dead++;
        else if (!CreatureState.around(server, into, List.of(e), () -> CreatureState.restore(e, d, ready, done))) return false;
        if (!partly.contains(d.id())) ended.add(d.id());
        return true;
    }

    /** How many it did not find or could not read: another undo may. */
    int lost() {
        return done.lost;
    }

    private static String chunk(JournalFiles.At at) {
        return at.dim() + " " + (BlockPos.getX(at.pos()) >> 4) + " " + (BlockPos.getZ(at.pos()) >> 4);
    }

    /** Whether all who are where the change left it are there to be found. */
    private boolean looked(CreatureState.Delta d) {
        ServerLevel level = PlayerSnapshot.level(server, d.at().dim());
        return level == null || level.areEntitiesLoaded(Mc.chunkKey(BlockPos.getX(d.at().pos()) >> 4, BlockPos.getZ(d.at().pos()) >> 4));
    }

    /** Has the chunk loaded that {@code d} waits for: where it was left, or, once it is there, where it goes. */
    private void hold(CreatureState.Delta d) {
        toPlace = CreatureState.find(server, d.id()) != null;
        lease = null;
        wait = new ChunkWait();
        JournalFiles.At at = toPlace ? d.from() : d.at();
        ServerLevel level = PlayerSnapshot.level(server, at.dim());
        if (level == null) return;
        int x = BlockPos.getX(at.pos()), z = BlockPos.getZ(at.pos());
        try {
            // Their body may reach over a chunk's edge.
            lease = gm.areas().acquire(level, "undo", x - 1, z - 1, x + 1, z + 1, 0);
            Areas.Lease held = leases.put(chunk(at), lease);
            if (held != null) held.release();
        } catch (RpcException e) {
            // No room for one more area: it is not reached, and said so.
        }
    }

    @Override
    protected void release() {
        leases.values().forEach(Areas.Lease::release);
    }

    @Override
    protected void details(JsonObject out) {
        JsonObject o = done.json();
        if (unreached > 0) o.addProperty("not_reached", unreached);
        if (left() > 0) o.addProperty("left", left());
        out.add("creatures", o);
    }
}
