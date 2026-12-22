package ua.zentix.almighty.engine.behavior;

/** Written for Almighty: a bot places nothing to get through, so there is never a block to take in hand. */
public final class InventoryBehavior {
    public boolean hasGenericThrowaway() {
        return false;
    }

    public boolean selectThrowawayForLocation(boolean select, int x, int y, int z) {
        return false;
    }
}
