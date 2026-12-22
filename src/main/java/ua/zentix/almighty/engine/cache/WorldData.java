package ua.zentix.almighty.engine.cache;

import net.minecraft.core.BlockPos;

import java.util.List;

/** Written for Almighty: the type of upstream's cache of explored terrain; a server has none ({@code IPlayerContext.worldData} is null). */
public final class WorldData {
    private WorldData() {}

    public WorldData getCachedWorld() {
        return this;
    }

    public List<BlockPos> getLocationsOf(String block, int maximum, int centerX, int centerZ, int maxRegionDistanceSq) {
        return List.of();
    }
}
