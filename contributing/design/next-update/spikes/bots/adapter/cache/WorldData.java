package baritone.cache;
/** No world cache on a server: always null. */
public final class WorldData {
    public WorldData getCachedWorld() { return this; }
    public java.util.List<net.minecraft.core.BlockPos> getLocationsOf(String block, int max, int x, int z, int r) { return java.util.List.of(); }
}
