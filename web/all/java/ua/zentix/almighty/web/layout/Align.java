/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.layout;

import java.util.Locale;


enum Align {
    START, CENTER, END, STRETCH;

    static Align normalize(String raw, Align fallback) {
        if (raw == null) return fallback;
        raw = raw.trim().toLowerCase(Locale.ROOT);
        if (raw.isBlank() || "unset".equals(raw) || "auto".equals(raw)) return fallback;
        return switch (raw) {
            case "start", "flex-start", "left", "top" -> START;
            case "center" -> CENTER;
            case "end", "flex-end", "right", "bottom" -> END;
            case "stretch" -> STRETCH;
            default -> fallback;
        };
    }
}
