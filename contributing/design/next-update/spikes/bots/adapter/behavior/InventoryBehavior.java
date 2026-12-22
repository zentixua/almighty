package baritone.behavior;
/** Placing is off: nothing to select. */
public final class InventoryBehavior {
    public boolean hasGenericThrowaway() { return false; }
    public boolean selectThrowawayForLocation(boolean select, int x, int y, int z) { return false; }
}
