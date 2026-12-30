/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

public final class DirtyFlags {
    private int flags = 0;

    public void add(int mask) {
        flags |= mask;
    }

    public boolean has(int mask) {
        return (flags & mask) != 0;
    }

    public void clear() {
        flags = 0;
    }
}
