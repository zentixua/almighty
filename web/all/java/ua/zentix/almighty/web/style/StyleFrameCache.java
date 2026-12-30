/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.style;

import java.util.IdentityHashMap;
import java.util.Map;

import ua.zentix.almighty.web.init.Element;

public final class StyleFrameCache {
    private static final ThreadLocal<Map<Element, Style>> CACHE = new ThreadLocal<>();
    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    public static void begin() {
        int depth = DEPTH.get();
        if (depth == 0) {

            Map<Element, Style> map = CACHE.get();
            if (map == null) {
                map = new IdentityHashMap<>();
                CACHE.set(map);
            } else {
                map.clear();
            }
        }
        DEPTH.set(depth + 1);
    }

    public static void end() {
        int depth = DEPTH.get();
        DEPTH.set(Math.max(0, depth - 1));
    }

    public static boolean isActive() {
        return DEPTH.get() > 0;
    }

    public static Style get(Element element) {
        if (DEPTH.get() <= 0) return null;
        Map<Element, Style> map = CACHE.get();
        return map == null ? null : map.get(element);
    }

    public static void put(Element element, Style style) {
        if (DEPTH.get() <= 0) return;
        Map<Element, Style> map = CACHE.get();
        if (map != null) {
            map.put(element, style);
        }
    }

    public static void invalidate(Element element) {
        Map<Element, Style> map = CACHE.get();
        if (map != null) {
            map.remove(element);
        }
    }

    public static void clear() {
        Map<Element, Style> map = CACHE.get();
        if (map != null) {
            map.clear();
        }
    }
}
