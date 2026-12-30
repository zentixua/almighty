/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.style;

import java.lang.reflect.Field;

import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.parser.CssString;
import ua.zentix.almighty.web.parser.CSS;

import java.util.HashMap;
import java.util.Map;

public final class VarResolver {
    private static final int MAX_DEPTH = 8;

    public static String normalizeCustomPropertyName(String name) {
        if (name.startsWith("--")) return name;
        return "--" + name;
    }

    public static void resolveReferences(Style style, Element context) {
        for (Field field : Style.STYLE_FIELDS) {
            try {
                String value = (String) field.get(style);
                if (value == null || !value.contains("var(")) continue;
                String resolved = resolveVarInValue(style, value, context, 0);
                if (resolved.startsWith(ShorthandParser.PENDING_BACKGROUND)) {
                    String background = resolved.substring(ShorthandParser.PENDING_BACKGROUND.length(), resolved.length() - 1);
                    Style probe = new Style();
                    ShorthandParser.applyBackground(probe, background.contains("var(") ? "" : background);
                    resolved = (String) field.get(probe);
                } else if (resolved.startsWith(ShorthandParser.PENDING_TRANSITION)) {
                    String transition = resolved.substring(ShorthandParser.PENDING_TRANSITION.length(), resolved.length() - 1);
                    Style probe = new Style();
                    ShorthandParser.applyTransition(probe, transition.contains("var(") ? "initial" : transition);
                    resolved = (String) field.get(probe);
                }
                if (!resolved.equals(value)) {
                    field.set(style, resolved);
                }
            } catch (IllegalAccessException ignored) {
            }
        }
        Map<String, CSS.Declaration> pending = style.pendingShorthands;
        style.pendingShorthands = null;
        if (pending == null) return;
        Map<CSS.Declaration, Map<String, String>> expansions = new HashMap<>();
        pending.forEach((property, declaration) -> {
            Map<String, String> longhands = expansions.computeIfAbsent(declaration, entry -> {
                String value = resolveVarInValue(style, entry.value(), context, 0);
                return "flex".equals(entry.pendingShorthand()) ? ShorthandParser.expandFlex(value)
                        : ShorthandParser.expandGrid(entry.pendingShorthand(), value);
            });
            // Invalid at computed-value time uses unset; an earlier cascade candidate cannot revive.
            style.update(property, longhands.getOrDefault(property, "unset"));
        });
    }

    private static String resolveVarInValue(Style style, String value, Element context, int depth) {
        if (value == null || !value.contains("var(") || depth >= MAX_DEPTH) return value;

        StringBuilder result = new StringBuilder();
        int i = 0;
        int len = value.length();

        while (i < len) {
            int varStart = value.indexOf("var(", i);
            if (varStart < 0) {
                result.append(value, i, len);
                break;
            }

            result.append(value, i, varStart);

            int parenDepth = 0;
            int contentStart = varStart + 4;
            int closeIndex = -1;
            for (int j = varStart; j < len; j++) {
                char c = value.charAt(j);
                if (c == '(') parenDepth++;
                else if (c == ')') {
                    parenDepth--;
                    if (parenDepth == 0) {
                        closeIndex = j;
                        break;
                    }
                }
            }

            if (closeIndex < 0) {
                result.append(value, varStart, len);
                break;
            }

            String inner = value.substring(contentStart, closeIndex).trim();

            String varName;
            String fallback = null;
            int commaIndex = CssString.findTopLevelDelimiter(inner, ',');
            if (commaIndex >= 0) {
                varName = inner.substring(0, commaIndex).trim();
                fallback = inner.substring(commaIndex + 1).trim();
            } else {
                varName = inner.trim();
            }

            String resolved = lookupVar(style, varName, context);
            if (resolved != null && !resolved.isBlank()) {
                result.append(resolveVarInValue(style, resolved, context, depth + 1));
            } else if (fallback != null) {
                result.append(resolveVarInValue(style, fallback, context, depth + 1));
            } else {
                result.append(value, varStart, closeIndex + 1);
            }

            i = closeIndex + 1;
        }

        return result.toString();
    }

    private static String lookupVar(Style style, String varName, Element context) {
        if (varName == null || varName.isBlank()) return null;
        String normalized = normalizeCustomPropertyName(varName);

        String local = style.getCustomProperty(normalized);
        if (local != null && !local.isBlank()) return local;

        Element current = context;
        while (current != null) {
            String inherited = current.getRawCustomProperty(normalized);
            if (inherited != null && !inherited.isBlank()) return inherited;
            current = current.parentElement;
        }
        return null;
    }
}
