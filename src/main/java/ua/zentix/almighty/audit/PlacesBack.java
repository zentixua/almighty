package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Areas;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Players of an undone change who go back to where they were once that place is loaded and the change's blocks are back
 * there: a teleport onto an unloaded chunk would load it on the spot, one before the blocks would drop them where a floor
 * is still missing. Whether they may still go back is asked again then ({@link PlayerState}).
 */
final class PlacesBack extends Job {
    private final GmServer gm;
    private final MinecraftServer server;
    private final Journal.Change into;
    private final List<Job> blocks;
    private final Map<UUID, PlayerState.Part<?>> places;
    private final List<Areas.Lease> leases = new ArrayList<>();
    private final JsonArray players = new JsonArray();
    private ChunkWait wait;

    /** {@code into}: the undo's own change, which records where it takes them from; null: a restore, which records nothing. */
    PlacesBack(GmServer gm, Journal.Change into, List<Job> blocks, Map<UUID, PlayerState.Part<?>> places) {
        super("revert");
        this.gm = gm;
        this.server = gm.server();
        this.into = into;
        this.blocks = List.copyOf(blocks);
        this.places = places;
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
        if (wait == null) {
            wait = new ChunkWait();
            for (var part : places.values()) hold((PlayerState.Place) part.before().orElseThrow());
        }
        for (Areas.Lease l : leases) if (!l.isReady() && l.refusal() == null && !l.released() && !wait.over()) return;
        places.forEach((id, part) -> {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            JsonObject o = new JsonObject();
            if (p != null) o.addProperty("player", ua.zentix.almighty.platform.Mc.name(p.getGameProfile()));
            else o.addProperty("uuid", id.toString());
            PlayerState.Back back = p == null || p.isDeadOrDying() ? PlayerState.Back.LATER
                    : PlayerSnapshot.around(server, into, List.of(p), () -> part.restore(p, true));
            o.addProperty(back == PlayerState.Back.DONE ? "restored" : back == PlayerState.Back.KEPT ? "conflicts" : "missed", 1);
            o.add(back == PlayerState.Back.DONE ? "back" : back == PlayerState.Back.KEPT ? "kept" : "missing", PlayerSnapshot.names(List.of(part.name())));
            players.add(o);
        });
        finish();
    }

    private void hold(PlayerState.Place at) {
        ServerLevel level = PlayerSnapshot.level(server, at.dimension());
        if (level == null) return;
        int x = (int) Math.floor(at.x()), z = (int) Math.floor(at.z());
        try {
            leases.add(gm.areas().acquire(level, "undo", x, z, x, z, ChunkWait.TICKS + 200));
        } catch (RpcException e) {
            // No room for one more area: their place is missed, and said so.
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
