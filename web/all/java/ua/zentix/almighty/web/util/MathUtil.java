/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.util;

/**
 * Shared math helpers used across rendering and styling.
 */
public final class MathUtil {
    /**
     * Normalizes an angle in degrees into {@code [0, 360)}.
     */
    public static float normalizeAngle(float angle) {
        float normalized = angle % 360f;
        return normalized < 0 ? normalized + 360f : normalized;
    }

    /**
     * Clamps a value into {@code [0, 1]}.
     */
    public static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }
}
