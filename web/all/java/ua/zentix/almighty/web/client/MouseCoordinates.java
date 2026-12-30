/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.client;

import ua.zentix.almighty.web.layout.Position;

/**
 * Converts GLFW window coordinates to Minecraft GUI coordinates.
 */
public final class MouseCoordinates {
    public static Position toGui(double cursorX, double cursorY,
                                 int windowWidth, int windowHeight,
                                 int guiWidth, int guiHeight) {
        return new Position(
                scaleAxis(cursorX, windowWidth, guiWidth),
                scaleAxis(cursorY, windowHeight, guiHeight)
        );
    }

    private static double scaleAxis(double cursor, int windowSize, int guiSize) {
        if (!Double.isFinite(cursor)) return 0.0d;
        if (windowSize <= 0 || guiSize <= 0) return cursor;
        return cursor * (double) guiSize / (double) windowSize;
    }
}
