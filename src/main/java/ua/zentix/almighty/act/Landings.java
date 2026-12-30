package ua.zentix.almighty.act;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.bridge.Waits;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.UnsafeRegions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Where a call's teleports land, loaded before they run. NeoForge loads the chunk an entity is moved into there and then
 * ({@code Entity.setPosRaw}), and where nobody has been that is a chunk to generate: 1 to 3.5 s of the server thread
 * measured, for everyone on the server. So a call that was allowed to teleport somewhere not loaded waits for the place
 * while the server ticks on, and starts over then ({@link Waits}), all its lines after it.
 *
 * <p>The place is the one the effect was read with: the first fork's of an {@code execute}, held with the ring around it
 * as a counted lease ({@link Areas}). Waited for once: a call whose place moved on meanwhile ({@code ~3000} of someone
 * who flies), or that the areas have no room for, runs as vanilla runs it. Not waited for: a rule's or a script's
 * teleport, which is in the middle of its work, and {@code spreadplayers}, which picks its places as it runs.
 */
public final class Landings {
    /** How long a call waits for its places: with the wait for its names, less than the bridge waits for an answer. */
    private static final int WAIT_SECONDS = 20;
    /** How long a loaded place is held for the call to land there. */
    private static final int HELD_SECONDS = 10;

    private Landings() {}

    private record Place(ServerLevel level, int x, int z) {
        /** Whether it is loaded with the ring around it. Asked for off the server thread, where vanilla would wait for it. */
        CompletableFuture<?> load() {
            List<CompletableFuture<?>> chunks = new ArrayList<>();
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                int cx = x + dx, cz = z + dz;
                chunks.add(CompletableFuture.supplyAsync(() -> level.getChunkSource().getChunkFuture(cx, cz, ChunkStatus.FULL, true), Mc.ioPool())
                        .thenCompose(chunk -> chunk));
            }
            return CompletableFuture.allOf(chunks.toArray(CompletableFuture[]::new));
        }
    }

    /** Starts the call over once the places its teleports land in are loaded, if one is not ({@link Waits}). Server thread. */
    public static void loaded(GmServer gm, Begun begun, List<Effect> effects) throws RpcException {
        if (begun.landed()) return;
        Set<Place> places = new HashSet<>();
        for (Effect e : effects) {
            if (e.path().isEmpty() || !e.path().get(0).equals("teleport") || !e.args().containsKey("location")) continue;
            int[] at = Arrays.stream(e.args().get("location").text().split(" ")).mapToInt(Integer::parseInt).toArray();
            // Vanilla refuses the first, the deny list the second.
            if (!Level.isInSpawnableBounds(new BlockPos(at[0], at[1], at[2])) || UnsafeRegions.at(at[0]) != null || UnsafeRegions.at(at[2]) != null) continue;
            ServerLevel level = Dims.level(gm.server(), e.dim());
            if (level.getChunkSource().getChunkNow(at[0] >> 4, at[2] >> 4) == null) places.add(new Place(level, at[0] >> 4, at[2] >> 4));
        }
        if (places.isEmpty()) return;
        List<Areas.Lease> held = new ArrayList<>();
        try {
            for (Place p : places) held.add(gm.areas().acquire(p.level(), "teleport", p.x() << 4, p.z() << 4, p.x() << 4, p.z() << 4, 0));
        } catch (RpcException full) {
            held.forEach(Areas.Lease::release);
            return;
        }
        CompletableFuture<?> all = CompletableFuture.allOf(places.stream().map(Place::load).toArray(CompletableFuture[]::new))
                .orTimeout(WAIT_SECONDS, TimeUnit.SECONDS);
        all.whenCompleteAsync((v, e) -> held.forEach(Areas.Lease::release),
                CompletableFuture.delayedExecutor(HELD_SECONDS, TimeUnit.SECONDS, gm.server()));
        throw new Waits(all.exceptionallyCompose(e -> CompletableFuture.failedFuture(RpcException.unavailable(
                "The place to teleport to did not load within " + WAIT_SECONDS + " s: nothing ran. Try again"))), begun.landing());
    }
}
