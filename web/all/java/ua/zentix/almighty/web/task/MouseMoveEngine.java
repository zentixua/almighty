/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.task;

import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.render.Operation;

import java.util.function.Supplier;

public final class MouseMoveEngine {
    private static final long STEP_NS = 1_000_000_000L / 60L;

    private static long nextDueNs = Long.MIN_VALUE;

    public static void poll(Supplier<Position> mousePosition) {
        long now = System.nanoTime();
        if (nextDueNs == Long.MIN_VALUE) {
            nextDueNs = now;
        }

        if (now - nextDueNs < 0) return;
        if (now - nextDueNs >= STEP_NS * 2) {
            nextDueNs = now + STEP_NS;
        } else {
            nextDueNs += STEP_NS;
        }
        Operation.onMouseMoveFrame(mousePosition.get());
    }
}
