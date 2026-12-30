/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.world;

public final class WorldWindowVisibility {
    public static int resolveDisplayDistance(int configuredDefault, Integer override) {
        return override != null ? Math.max(0, override) : Math.max(0, configuredDefault);
    }

    public static boolean isWithinDisplayDistance(double distanceSquared, int maxDisplayDistance) {
        if (maxDisplayDistance == Integer.MAX_VALUE) return true;
        if (!Double.isFinite(distanceSquared) || distanceSquared < 0.0d) return false;
        double limit = maxDisplayDistance;
        return distanceSquared <= limit * limit;
    }

    public static boolean resolveDisplayVisibility(double distanceSquared, int maxDisplayDistance,
                                                   boolean previousVisible, double hysteresisMargin) {
        if (maxDisplayDistance == Integer.MAX_VALUE) return true;
        if (!Double.isFinite(distanceSquared) || distanceSquared < 0.0d) return false;

        double limit = maxDisplayDistance;
        if (distanceSquared <= limit * limit) return true;

        double margin = Math.max(0.0d, hysteresisMargin);
        double bandLimit = limit + margin;
        if (distanceSquared <= bandLimit * bandLimit) return previousVisible;

        return false;
    }

    public static WorldWindowDisplayPrecision resolveBandDisplayPrecision(
            double distanceSquared, int maxDisplayDistance, WorldWindowDisplayPrecision resolved) {
        WorldWindowDisplayPrecision precision = resolved == null
                ? WorldWindowDisplayPrecision.MINIMAL : resolved;
        if (maxDisplayDistance == Integer.MAX_VALUE) return precision;
        if (!Double.isFinite(distanceSquared) || distanceSquared < 0.0d) return precision;

        double limit = maxDisplayDistance;
        if (distanceSquared <= limit * limit) return precision;
        return WorldWindowDisplayPrecision.MINIMAL;
    }

    public static WorldWindowDisplayPrecision resolveDisplayPrecision(
            double distanceSquared,
            WorldWindowDisplayPrecision configured,
            int fullDetailDistance,
            int reducedDetailDistance
    ) {
        return resolveDisplayPrecision(
                distanceSquared,
                configured,
                true,
                fullDetailDistance,
                reducedDetailDistance
        );
    }

    public static WorldWindowDisplayPrecision resolveDisplayPrecision(
            double distanceSquared,
            WorldWindowDisplayPrecision configured,
            boolean automaticEnabled,
            int fullDetailDistance,
            int reducedDetailDistance
    ) {
        WorldWindowDisplayPrecision mode = configured == null
                ? WorldWindowDisplayPrecision.AUTO : configured;
        if (mode != WorldWindowDisplayPrecision.AUTO) return mode;
        if (!automaticEnabled) return WorldWindowDisplayPrecision.FULL;
        if (!Double.isFinite(distanceSquared) || distanceSquared < 0.0d) {
            return WorldWindowDisplayPrecision.MINIMAL;
        }

        int fullDistance = Math.max(0, fullDetailDistance);
        int reducedDistance = Math.max(fullDistance, reducedDetailDistance);
        double distance = Math.sqrt(distanceSquared);
        if (distance <= fullDistance) return WorldWindowDisplayPrecision.FULL;
        if (distance <= reducedDistance) return WorldWindowDisplayPrecision.REDUCED;
        return WorldWindowDisplayPrecision.MINIMAL;
    }
}
