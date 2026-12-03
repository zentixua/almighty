package ua.zentix.almighty.compat.sable;

import ua.zentix.almighty.world.UnsafeRegions;

/**
 * Sable's ship plots as an unsafe region (E2.9): plots start at x 20 480 000 and anything from 20 000 000 is treated as
 * a plot (crash_guard's rule). Loading or building there crashes the server (.claude/rules/chunks-and-building.md). No Sable class is
 * touched here, so declaring it loads nothing of the mod's.
 */
public final class SablePlots {
    public static final UnsafeRegions.Region REGION = new UnsafeRegions.Region("Sable ship plots", 20_000_000,
            "building and loading areas on Sable plots (x or z from 20,000,000) crashes the server",
            "a bot on a Sable plot loads chunks there: reach a ship at its position in the world",
            "do not load Sable ship plots (x or z from 20,000,000): reach a ship at its position in the world");

    private SablePlots() {}
}
