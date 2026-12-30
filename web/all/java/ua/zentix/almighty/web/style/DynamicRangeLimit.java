/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.style;

import java.util.Locale;

/**
 * CSS dynamic-range-limit value normalization and shader mapping.
 */
public final class DynamicRangeLimit {
    /**
     * Effective linear-light peak relative to SDR white.
     */
    public static float resolve(String value) {
        if (value == null || value.isBlank()) return 1.0f;
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.equals("no-limit") || normalized.equals("unlimited")) return 16.0f;
        if (normalized.equals("standard") || normalized.equals("constrained")) return 1.0f;
        try {
            boolean percentage = normalized.endsWith("%");
            String numberText = percentage
                    ? normalized.substring(0, normalized.length() - 1).trim()
                    : normalized;
            float number = Float.parseFloat(numberText);
            if (percentage) number /= 100.0f;
            if (!Float.isFinite(number)) return 1.0f;
            return Math.max(0.0f, Math.min(16.0f, number));
        } catch (NumberFormatException ignored) {
            return 1.0f;
        }
    }

    public static boolean isActive(String value) {
        return Math.abs(resolve(value) - 1.0f) > 0.0001f;
    }
}
