/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.parser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import ua.zentix.almighty.web.layout.Layout;

public final class CssString {
    public static Set<String> parseClassNames(String value) {
        if (value == null) return Collections.emptySet();
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return Collections.emptySet();

        LinkedHashSet<String> classNames = new LinkedHashSet<>(Layout.splitTopLevelWhitespace(trimmed));
        if (classNames.isEmpty()) return Collections.emptySet();
        return Collections.unmodifiableSet(classNames);
    }

    public static boolean isGeneratedPseudoContent(String raw) {
        String content = raw == null ? "" : raw.trim();
        return !content.isEmpty()
                && !"normal".equalsIgnoreCase(content)
                && !"none".equalsIgnoreCase(content)
                && !"unset".equalsIgnoreCase(content);
    }

    public static String parsePseudoContentText(String raw) {
        if (raw == null) return "";
        String value = raw.trim();
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return unescapeCssString(value.substring(1, value.length() - 1));
            }
        }
        return "";
    }

    public static String unescapeCssString(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder result = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); ) {
            char current = value.charAt(index++);
            if (current != '\\') {
                result.append(current);
                continue;
            }
            if (index >= value.length()) {
                result.append('\\');
                break;
            }

            char escaped = value.charAt(index);
            if (isCssHexDigit(escaped)) {
                int codePoint = 0;
                int digits = 0;
                while (index < value.length() && digits < 6 && isCssHexDigit(value.charAt(index))) {
                    codePoint = (codePoint << 4) + Character.digit(value.charAt(index++), 16);
                    digits++;
                }
                if (index < value.length() && isCssWhitespace(value.charAt(index))) {
                    if (value.charAt(index) == '\r'
                            && index + 1 < value.length() && value.charAt(index + 1) == '\n') {
                        index += 2;
                    } else {
                        index++;
                    }
                }
                if (codePoint == 0 || codePoint > Character.MAX_CODE_POINT
                        || (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE)) {
                    codePoint = 0xFFFD;
                }
                result.appendCodePoint(codePoint);
                continue;
            }
            if (isCssNewline(escaped)) {
                index++;
                if (escaped == '\r' && index < value.length() && value.charAt(index) == '\n') index++;
                continue;
            }
            result.append(escaped);
            index++;
        }
        return result.toString();
    }

    public static int findTopLevelDelimiter(String value, char delimiter) {
        if (value == null) return -1;
        int bracketDepth = 0, parenDepth = 0;
        char quote = 0;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (quote != 0) {
                if (ch == quote && (i == 0 || value.charAt(i - 1) != '\\')) quote = 0;
                continue;
            }
            if (ch == '\'' || ch == '"') {
                quote = ch;
                continue;
            }
            if (ch == '[') bracketDepth++;
            else if (ch == ']') bracketDepth = Math.max(0, bracketDepth - 1);
            else if (ch == '(') parenDepth++;
            else if (ch == ')') parenDepth = Math.max(0, parenDepth - 1);
            else if (ch == delimiter && bracketDepth == 0 && parenDepth == 0) return i;
        }
        return -1;
    }

    public static List<String> splitTopLevel(String value, char delimiter) {
        ArrayList<String> result = new ArrayList<>();
        if (value == null || value.isEmpty()) return result;
        int start = 0, bracketDepth = 0, parenDepth = 0;
        char quote = 0;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (quote != 0) {
                if (ch == quote && (i == 0 || value.charAt(i - 1) != '\\')) quote = 0;
                continue;
            }
            if (ch == '\'' || ch == '"') {
                quote = ch;
                continue;
            }
            if (ch == '[') bracketDepth++;
            else if (ch == ']') bracketDepth--;
            else if (ch == '(') parenDepth++;
            else if (ch == ')') parenDepth--;
            else if (ch == delimiter && bracketDepth == 0 && parenDepth == 0) {
                result.add(value.substring(start, i));
                start = i + 1;
            }
        }
        result.add(value.substring(start));
        return result;
    }

    private static final ThreadLocal<Map<String, List<String>>> TOKEN_CACHE = ThreadLocal.withInitial(
            () -> new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<String>> eldest) {
                    return size() > 512;
                }
            });

    /** Immutable tokens for read-only style parsing; the legacy splitter still returns a fresh mutable list. */
    public static List<String> splitTopLevelTokensCached(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        if (raw.length() > 4096) return List.copyOf(splitTopLevelTokens(raw));
        var cache = TOKEN_CACHE.get();
        List<String> tokens = cache.get(raw);
        if (tokens == null) {
            tokens = List.copyOf(splitTopLevelTokens(raw));
            cache.put(raw, tokens);
        }
        return tokens;
    }

    public static List<String> splitTopLevelTokens(String raw) {
        ArrayList<String> tokens = new ArrayList<>();
        if (raw == null || raw.isBlank()) return tokens;
        StringBuilder current = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (Character.isWhitespace(ch) && depth == 0) {
                if (!current.isEmpty()) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
                continue;
            }
            if (ch == '(') depth++;
            else if (ch == ')' && depth > 0) depth--;
            if (ch == '/' && depth == 0) {
                if (!current.isEmpty()) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }
                tokens.add("/");
                continue;
            }
            current.append(ch);
        }
        if (!current.isEmpty()) tokens.add(current.toString());
        return tokens;
    }

    public static String normalizeDirection(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return "rtl".equals(value) ? "rtl" : "ltr";
    }

    public static String normalizeTextAlign(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "left", "right", "center", "justify", "start", "end" -> value;
            default -> "start";
        };
    }

    public static String normalizeVerticalAlign(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "baseline", "sub", "super", "top", "middle", "center", "bottom", "text-top", "text-bottom" -> value;
            default -> "baseline";
        };
    }

    public static String normalizeWhiteSpace(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "normal", "nowrap", "pre", "pre-wrap", "pre-line", "break-spaces" -> value;
            default -> "normal";
        };
    }

    public static String normalizeWordBreak(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (value) {
            case "normal", "break-all", "keep-all" -> value;
            default -> "normal";
        };
    }

    public static String normalizeTextDecoration(String raw) {
        if (raw == null || raw.isBlank()) return "none";
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (normalized.equals("unset") || normalized.equals("initial")) return "none";
        return normalized;
    }

    public static boolean isColorToken(String token) {
        if (token == null || token.isBlank()) return false;
        String value = token.trim().toLowerCase(Locale.ROOT);
        if (Color.isColorKeyword(value)) return true;
        if (value.startsWith("#")) return true;
        if ("currentcolor".equals(value)) return true;
        return value.startsWith("rgb(") || value.startsWith("rgba(")
                || value.startsWith("hsl(") || value.startsWith("hsla(")
                || isSrgbLinearColorFunction(value);
    }

    private static boolean isSrgbLinearColorFunction(String value) {
        if (!value.startsWith("color(")) return false;
        int end = value.indexOf(')');
        if (end < 0) return false;
        String body = value.substring("color(".length(), end).trim();
        int separator = 0;
        while (separator < body.length() && !isCssWhitespace(body.charAt(separator))) separator++;
        return separator > 0 && "srgb-linear".equals(body.substring(0, separator));
    }

    private static boolean isCssHexDigit(char value) {
        return Character.digit(value, 16) >= 0;
    }

    private static boolean isCssWhitespace(char value) {
        return value == ' ' || value == '\t' || value == '\r' || value == '\n' || value == '\f';
    }

    private static boolean isCssNewline(char value) {
        return value == '\r' || value == '\n' || value == '\f';
    }
}
