/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.style;

import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.parser.CssString;
import ua.zentix.almighty.web.style.Style;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class Interaction {
    private static final Set<String> COLOR_KEYWORDS = Set.of(
            "black", "silver", "gray", "grey", "white", "maroon", "red", "purple", "fuchsia",
            "green", "lime", "olive", "yellow", "navy", "blue", "teal", "aqua", "orange"
    );

    public static String getUserSelect(Element element) {
        String resolved = "unset";
        Element current = element;
        while (current != null) {
            String candidate = current.getComputedStyle().userSelect;
            if (candidate != null) {
                String value = candidate.trim().toLowerCase(Locale.ROOT);

                if (!value.isEmpty() && !value.equals("unset") && !value.equals("auto")) {
                    resolved = value;
                    break;
                }
            }
            current = current.parentElement;
        }
        if (resolved.equals("unset")) return "auto";
        return normalizeUserSelect(resolved);
    }

    public static String normalizeUserSelect(String raw) {
        if (raw == null || raw.isBlank()) return "auto";
        String value = raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "none", "text", "all", "auto" -> value;
            default -> "auto";
        };
    }

    public static boolean isUserSelectAll(Element element) {
        return getUserSelect(element).equals("all");
    }

    public static boolean isUserSelectable(Element element) {
        return !getUserSelect(element).equals("none");
    }

    public static String getVisibility(Element element) {
        Element current = element;
        while (current != null) {
            String value = current.getComputedStyle().visibility;
            if (!value.equals("unset")) return normalizeVisibility(value);
            current = current.parentElement;
        }
        return "visible";
    }

    public static boolean isVisible(Element element) {
        return getVisibility(element).equals("visible");
    }

    public static boolean isDisplayed(Element element) {
        if (element == null) return false;
        Element current = element;
        while (current != null) {
            if (current.getComputedStyle().isDisplayNone()) return false;
            current = current.parentElement;
        }
        return true;
    }

    public static String normalizeVisibility(String raw) {
        return Visibility.parse(raw).cssValue();
    }

    public static String normalizeOverflow(String raw) {
        return Overflow.parse(raw).cssValue();
    }

    public static boolean clipsOverflow(String raw) {
        return !normalizeOverflow(raw).equals("visible");
    }

    public static String normalizeScrollbarGutter(String raw) {
        if (raw == null || raw.isBlank()) return "auto";
        String value = raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "auto", "stable", "stable both-edges" -> value;
            default -> "auto";
        };
    }

    public static boolean hasStableScrollbarGutter(String raw) {
        String value = normalizeScrollbarGutter(raw);
        return "stable".equals(value) || "stable both-edges".equals(value);
    }

    private static final ThreadLocal<Map<String, String>> SCROLLBAR_WIDTHS = ThreadLocal.withInitial(
            () -> new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > 128;
                }
            });

    public static String normalizeScrollbarWidth(String raw) {
        if (raw == null || raw.isBlank()) return "auto";
        if (raw.length() > 128) return normalizeScrollbarWidthUncached(raw);
        return SCROLLBAR_WIDTHS.get().computeIfAbsent(raw, Interaction::normalizeScrollbarWidthUncached);
    }

    private static String normalizeScrollbarWidthUncached(String raw) {
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.equals("auto") || value.equals("thin") || value.equals("none")) return value;
        return isNonNegativeLength(value) ? value : "auto";
    }

    public static boolean isScrollbarHidden(String raw) {
        return "none".equals(normalizeScrollbarWidth(raw));
    }

    public static String normalizeScrollbarColor(String raw) {
        if (raw == null || raw.isBlank()) return "auto";
        String value = raw.trim().toLowerCase(Locale.ROOT);
        if (value.equals("auto")) return value;
        List<String> tokens = CssString.splitTopLevelTokensCached(value);
        if (tokens.size() != 2) return "auto";
        for (String token : tokens) {
            if (token == null || token.isBlank() || !isColorToken(token)) return "auto";
        }
        return tokens.get(0) + " " + tokens.get(1);
    }

    public static String scrollbarThumbColor(String raw) {
        return scrollbarColorToken(raw, 0);
    }

    public static String scrollbarTrackColor(String raw) {
        return scrollbarColorToken(raw, 1);
    }

    private static String scrollbarColorToken(String raw, int index) {
        String value = normalizeScrollbarColor(raw);
        if ("auto".equals(value)) return null;
        List<String> tokens = CssString.splitTopLevelTokensCached(value);
        return index < tokens.size() ? tokens.get(index) : null;
    }

    private static boolean isNonNegativeLength(String value) {
        for (String token : CssString.splitTopLevelTokensCached(value)) {
            if (!token.endsWith("px")) return false;
            String number = token.substring(0, token.length() - 2).trim();
            try {
                return Double.parseDouble(number) >= 0.0d;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return false;
    }

    private static boolean isColorToken(String token) {
        String value = token.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) return false;
        if (value.equals("transparent")) return true;
        if (value.startsWith("#") || value.startsWith("rgb") || value.startsWith("hsl")) return true;
        return COLOR_KEYWORDS.contains(value);
    }

    public static String resolveOverflowX(Style style) {
        if (style == null) return "visible";
        return style.overflowX().cssValue();
    }

    public static String resolveOverflowY(Style style) {
        if (style == null) return "visible";
        return style.overflowY().cssValue();
    }

    public static boolean clipsOverflow(Style style) {
        return style != null && style.clipsOverflow();
    }

    public static boolean allowsUserScrollX(Style style) {
        return allowsUserScroll(resolveOverflowX(style));
    }

    public static boolean allowsUserScrollY(Style style) {
        return allowsUserScroll(resolveOverflowY(style));
    }

    public static boolean allowsUserScroll(String raw) {
        String value = normalizeOverflow(raw);
        return value.equals("auto") || value.equals("scroll");
    }

    public enum Overflow {
        VISIBLE("visible"), HIDDEN("hidden"), SCROLL("scroll"), AUTO("auto"), CLIP("clip");

        private final String css;

        Overflow(String css) {
            this.css = css;
        }

        public static Overflow parse(String raw) {
            if (raw == null || raw.isBlank()) return VISIBLE;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "hidden" -> HIDDEN;
                case "scroll" -> SCROLL;
                case "auto" -> AUTO;
                case "clip" -> CLIP;
                default -> VISIBLE;
            };
        }

        public String cssValue() {
            return css;
        }
    }

    public enum Visibility {
        VISIBLE("visible"), HIDDEN("hidden"), COLLAPSE("collapse");

        private final String css;

        Visibility(String css) {
            this.css = css;
        }

        public static Visibility parse(String raw) {
            if (raw == null || raw.isBlank()) return VISIBLE;
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "hidden" -> HIDDEN;
                case "collapse" -> COLLAPSE;
                default -> VISIBLE;
            };
        }

        public String cssValue() {
            return css;
        }
    }
}
