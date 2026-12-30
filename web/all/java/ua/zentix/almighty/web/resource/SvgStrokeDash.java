/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.resource;

import java.util.function.ToDoubleFunction;

/** Builds a dash pattern using the actual float lengths accepted by Java2D. */
public final class SvgStrokeDash {
    public static float[] parse(String raw, ToDoubleFunction<String> parseLength) {
        if (raw == null || raw.isBlank() || "none".equalsIgnoreCase(raw.trim())) return null;
        String[] tokens = raw.trim().split("[,\\s]+");
        if (tokens.length == 0 || tokens.length > 128) return null;
        float[] dash = new float[tokens.length % 2 == 0 ? tokens.length : tokens.length * 2];
        boolean hasPositiveLength = false;
        for (int i = 0; i < tokens.length; i++) {
            double value = parseLength.applyAsDouble(tokens[i]);
            if (!Double.isFinite(value) || value < 0 || value > Float.MAX_VALUE) return null;
            dash[i] = (float) value;
            hasPositiveLength |= dash[i] > 0;
        }
        if (!hasPositiveLength) return null;
        if (dash.length != tokens.length) System.arraycopy(dash, 0, dash, tokens.length, tokens.length);
        return dash;
    }

    public static float phase(double offset, float[] dash) {
        if (dash == null || !Double.isFinite(offset)) return 0;
        double sum = 0;
        for (float value : dash) sum += value;
        double phase = offset % sum;
        return (float) (phase < 0 ? phase + sum : phase);
    }
}
