package ua.zentix.almighty.act;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.status.ChunkStatus;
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
 * <p>The place is the one the effect was read with: the first fork's of an {@code execute}. Not waited for: a rule's or a
 * script's teleport, which is in the middle of its work, and {@code spreadplayers}, which picks its places as it runs.
 */
public final class Landings {
    /** How long a call waits for its places, as the other tools' default wait. */
    private static final int WAIT_SECONDS = 30;
    /** How long a loaded place is held for the call to land there. */
    private static final int HELD_SECONDS = 10;

    private Landings() {}

    private record Place(ServerLevel level, int x, int z) {
        /** Loads and holds it. */
        CompletableFuture<?> load() {
            MinecraftServer server = level.getServer();
            Areas.hold(level, x, z, ChunkStatus.FULL);
            // Asked for off the server thread, where vanilla would wait for it.
            CompletableFuture<?> loaded = CompletableFuture.supplyAsync(() -> level.getChunkSource().getChunkFuture(x, z, ChunkStatus.FULL, true), Mc.ioPool())
                    .thenCompose(chunk -> chunk);
            loaded.whenCompleteAsync((chunk, e) -> Areas.letGo(level, x, z, ChunkStatus.FULL),
                    CompletableFuture.delayedExecutor(HELD_SECONDS, TimeUnit.SECONDS, server));
            return loaded;
        }
    }

    /** Starts the call over once the places its teleports land in are loaded, if one is not ({@link Waits}). Server thread. */
    public static void loaded(MinecraftServer server, Begun begun, List<Effect> effects) throws RpcException {
        Set<Place> places = new HashSet<>();
        for (Effect e : effects) {
            if (e.path().isEmpty() || !e.path().get(0).equals("teleport") || !e.args().containsKey("location")) continue;
            int[] at = Arrays.stream(e.args().get("location").text().split(" ")).mapToInt(Integer::parseInt).toArray();
            // Vanilla refuses the first, the deny list the second.
            if (!Level.isInSpawnableBounds(new BlockPos(at[0], at[1], at[2])) || UnsafeRegions.at(at[0]) != null || UnsafeRegions.at(at[2]) != null) continue;
            ServerLevel level = Dims.level(server, e.dim());
            if (level.getChunkSource().getChunkNow(at[0] >> 4, at[2] >> 4) == null) places.add(new Place(level, at[0] >> 4, at[2] >> 4));
        }
        if (places.isEmpty()) return;
        List<CompletableFuture<?>> loading = new ArrayList<>();
        for (Place p : places) loading.add(p.load());
        throw new Waits(CompletableFuture.allOf(loading.toArray(CompletableFuture[]::new)).orTimeout(WAIT_SECONDS, TimeUnit.SECONDS)
                .exceptionallyCompose(e -> CompletableFuture.failedFuture(RpcException.unavailable("The place to teleport to did not load within "
                        + WAIT_SECONDS + " s: nothing ran. Try again"))), begun);
    }
}
