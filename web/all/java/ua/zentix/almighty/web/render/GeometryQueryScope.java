/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.layout.LayoutMeasureCache;
import ua.zentix.almighty.web.style.StyleFrameCache;

/**
 * Enables caches required by synchronous geometry queries outside a paint
 * frame. The caches are depth-aware, so event and DOM API scopes may nest.
 */
public final class GeometryQueryScope implements AutoCloseable {
    private boolean closed;

    private GeometryQueryScope() {
        RectFrameCache.begin();
        LayoutMeasureCache.begin();
        StyleFrameCache.begin();
    }

    public static GeometryQueryScope open() {
        return new GeometryQueryScope();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        StyleFrameCache.end();
        LayoutMeasureCache.end();
        RectFrameCache.end();
    }
}
