/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.world;

import ua.zentix.almighty.web.init.Document;
import java.util.Locale;

/**
 * Rendering detail level for a {@link WorldWindow}.
 *
 * <p>The precision only changes painting cost. Document layout, animation state,
 * hit testing and DOM events continue to use the complete document.</p>
 */
public enum WorldWindowDisplayPrecision {
    /**
     * Follow the global LOD switch and distance thresholds.
     */
    AUTO,
    /**
     * Paint the complete document, including expensive visual effects.
     */
    FULL,
    /**
     * Keep text and primary content, but omit expensive visual effects.
     */
    REDUCED,
    /**
     * Keep the window's basic background and border only.
     */
    MINIMAL;

    public static WorldWindowDisplayPrecision parse(String value) {
        if (value == null || value.isBlank()) return AUTO;
        String normalized = value.trim().toUpperCase(Locale.ROOT);
        try {
            return valueOf(normalized);
        } catch (IllegalArgumentException ignored) {
            return AUTO;
        }
    }

    @Override
    public String toString() {
        return name().toLowerCase(Locale.ROOT);
    }
}
