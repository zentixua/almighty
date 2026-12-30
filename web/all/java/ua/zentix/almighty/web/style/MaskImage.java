/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.style;

import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.parser.Color;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class MaskImage {
    public static boolean hasMask(Element element) {
        if (element == null) return false;
        String image = element.getComputedStyle().maskImage;
        if (image == null) return false;
        String value = image.trim();
        return !value.isEmpty() && !"none".equalsIgnoreCase(value) && !"unset".equalsIgnoreCase(value);
    }

    public static List<ResolvedLayer> layersOf(Element element) {
        List<ResolvedLayer> cached = element.getRenderer().maskLayers.get();
        if (cached != null) {
            return cached;
        }

        Style style = element.getComputedStyle();
        List<Background.Layer> layers = Background.parseLayers(
                element.document == null ? null : element.document.getPath(),
                style.maskImage, style.maskRepeat, style.maskSize, style.maskPosition,
                "repeat", "auto", "0% 0%",
                Color.resolveCurrentColor(style.color, Color.DEFAULT_CURRENT_COLOR));

        List<String> modes = Background.splitTopLevelComma(nullSafe(style.maskMode));
        List<String> clips = Background.splitTopLevelComma(nullSafe(style.maskClip));
        List<String> origins = Background.splitTopLevelComma(nullSafe(style.maskOrigin));
        List<String> composites = Background.splitTopLevelComma(nullSafe(style.maskComposite));

        List<ResolvedLayer> resolved = new ArrayList<>(layers.size());
        for (int i = 0; i < layers.size(); i++) {
            String mode = resolveMode(cyclic(modes, i, "match-source"));
            String clip = resolveBox(cyclic(clips, i, "border-box"), true);
            String origin = resolveBox(cyclic(origins, i, "border-box"), false);
            String composite = resolveComposite(cyclic(composites, i, "add"));
            resolved.add(new ResolvedLayer(layers.get(i), mode, clip, origin, composite));
        }

        element.getRenderer().maskLayers.set(resolved);
        return resolved;
    }

    public static boolean effectiveLuminance(List<ResolvedLayer> layers) {
        boolean any = false;
        for (ResolvedLayer layer : layers) {
            if (!layer.layer().hasDrawableContent()) continue;
            if (!"luminance".equals(layer.mode())) return false;
            any = true;
        }
        return any;
    }

    private static String resolveMode(String mode) {
        return "luminance".equals(mode) ? "luminance" : "alpha";
    }

    private static String resolveBox(String box, boolean allowNoClip) {
        return switch (box) {
            case "padding-box", "content-box" -> box;
            case "no-clip" -> allowNoClip ? "no-clip" : "border-box";
            default -> "border-box";
        };
    }

    private static String resolveComposite(String composite) {
        return switch (composite) {
            case "subtract", "intersect", "exclude" -> composite;
            default -> "add";
        };
    }

    private static String cyclic(List<String> list, int index, String fallback) {
        if (list.isEmpty()) return fallback;
        String value = list.get(index % list.size());
        if (value == null) return fallback;
        value = value.trim().toLowerCase(Locale.ROOT);
        return value.isEmpty() || "unset".equals(value) ? fallback : value;
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    public record ResolvedLayer(Background.Layer layer, String mode, String clip, String origin, String composite) {
    }
}
