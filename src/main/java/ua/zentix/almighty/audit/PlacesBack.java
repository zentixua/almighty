package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Areas;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Players and creatures of an undone change who go back to where they were once that place is loaded and the change's blocks are back
 * there: a teleport onto an unloaded chunk would load it on the spot, one before the blocks would drop them where a floor
 * is still missing. The rest of their state (mode, effects) waits with it, or they would lose their flight in the air.
 * Whether each may still go back is asked again then ({@link PlayerState}).
 */
final class PlacesBack extends Job {
    private final GmServer gm;
    private final MinecraftServer server;
    private final Journal.Change into;
    private final List<Job> blocks;
    private final Map<UUID, List<PlayerState.Part<?>>> waiting;
    private final Consumer<UUID> settled;
    private final Predicate<UUID> creative;
    private final List<Areas.Lease> leases = new ArrayList<>();
    private final JsonArray players = new JsonArray();
    private ChunkWait wait;

    /** {@code into}: the undo's own change, which records where it takes them from; {@code settled}: told of each whose state is back. */
    PlacesBack(GmServer gm, Journal.Change into, List<Job> blocks, Map<UUID, List<PlayerState.Part<?>>> waiting, Predicate<UUID> creative,
               Consumer<UUID> settled) {
        super("revert");
        this.gm = gm;
        this.server = gm.server();
        this.into = into;
        this.blocks = List.copyOf(blocks);
        this.waiting = waiting;
        this.creative = creative;
        this.settled = settled;
    }

    @Override
    public boolean effects() {
        return true;
    }

    /** It only waits, until the step that takes everyone back. */
    @Override
    protected boolean working() {
        return false;
    }

    @Override
    protected void step(Budget budget) {
        for (Job b : blocks) if (!b.state().finished()) return;
        for (Job b : blocks) {
            if (b.state() != State.DONE) {
                fail("the blocks were not all put back, so nobody was sent there: undo the change again");
                return;
            }
        }
        if (wait == null) {
            wait = new ChunkWait();
            for (var parts : waiting.values()) hold((PlayerState.Place) parts.getFirst().before().orElseThrow());
        }
        for (Areas.Lease l : leases) if (!l.isReady() && l.refusal() == null && !l.released() && !wait.over()) return;
        int missed = 0;
        for (var en : waiting.entrySet()) {
            ServerPlayer p = server.getPlayerList().getPlayer(en.getKey());
            Entity body = p != null ? p : CreatureState.find(server, en.getKey());
            Map<PlayerState.Part<?>, PlayerState.Back> state = body == null || !body.isAlive() ? Map.of()
                    : p != null ? PlayerSnapshot.around(server, into, List.of(p), () -> PlayerState.restore(p, en.getValue(), true, creative))
                    : CreatureState.around(server, into, List.of(body), () -> PlayerState.restore(body, en.getValue(), true, creative));
            if (state.isEmpty()) {
                missed++;
                continue;
            }
            settled.accept(en.getKey());
            List<String> back = new ArrayList<>(), kept = new ArrayList<>();
            state.forEach((part, how) -> (how == PlayerState.Back.DONE ? back : kept).add(part.name()));
            players.add(new PlayerSnapshot.Restored(en.getKey(), p != null ? Mc.name(p.getGameProfile()) : body.getName().getString(), true, back.size(), kept.size(), 0, back, kept).json());
        }
        if (missed == 0) finish();
        else fail(missed + " could not go back to where they were (gone, dead, or the place did not load): undo the change again");
    }

    private void hold(PlayerState.Place at) {
        ServerLevel level = PlayerSnapshot.level(server, at.dimension());
        if (level == null) return;
        int x = (int) Math.floor(at.x()), z = (int) Math.floor(at.z());
        try {
            // Their body may reach over a chunk's edge.
            leases.add(gm.areas().acquire(level, "undo", x - 1, z - 1, x + 1, z + 1, ChunkWait.TICKS + 200));
        } catch (RpcException e) {
            // No room for one more area: they are missed, and it is said so.
        }
    }

    @Override
    protected void release() {
        leases.forEach(Areas.Lease::release);
    }

    @Override
    protected void details(JsonObject out) {
        out.add("players", players.deepCopy());
    }
}
