/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.init.Element;
import org.joml.Matrix4f;

import java.util.IdentityHashMap;
import java.util.Map;

public final class TransformFrameCache {
    private static final ThreadLocal<State> STATE = ThreadLocal.withInitial(State::new);

    public static void begin() {
        State state = STATE.get();
        if (state.depth == 0) {
            state.map.clear();
        }
        state.depth++;
    }

    public static void end() {
        State state = STATE.get();
        state.depth = Math.max(0, state.depth - 1);
    }

    public static void disableCommittedFallback() {
        STATE.get().committedFallbackDisabled++;
    }

    public static void enableCommittedFallback() {
        State state = STATE.get();
        state.committedFallbackDisabled = Math.max(0, state.committedFallbackDisabled - 1);
    }

    public static Matrix4f get(Element element) {
        Matrix4f cached = getFrame(element);
        if (cached != null) return cached;
        if (STATE.get().committedFallbackDisabled > 0) return null;
        return element == null ? null : element.getLayout().getCommittedWorldTransformIfValid();
    }

    static Matrix4f getFrame(Element element) {
        State state = STATE.get();
        return state.depth > 0 ? state.map.get(element) : null;
    }

    public static void put(Element element, Matrix4f matrix) {
        State state = STATE.get();
        if (state.depth > 0) {
            state.map.put(element, matrix);
        }
    }

    private static final class State {
        final Map<Element, Matrix4f> map = new IdentityHashMap<>();
        int depth = 0;
        int committedFallbackDisabled = 0;
    }
}
