/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior;

import ua.zentix.almighty.web.dom.TextNode;
import ua.zentix.almighty.web.element.AbstractText;
import ua.zentix.almighty.web.element.RichText;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.layout.Layout;
import ua.zentix.almighty.web.layout.NormalFlow;
import ua.zentix.almighty.web.layout.TextFlowGeometry;
import ua.zentix.almighty.web.style.Interaction;
import ua.zentix.almighty.web.style.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class SelectionUnits {
    public static final char BR_SENTINEL = '\u0001';

    public static final char OBJECT_SENTINEL = '\u0002';

    private static final Set<String> INLINE_MARKUP_TAGS = Set.of(
            "U", "STRONG", "EM", "S", "B", "I", "SPAN", "A", "CODE", "MARK", "SMALL",
            "SUB", "SUP", "INS", "DEL", "Q", "ABBR", "CITE", "DFN", "KBD", "SAMP",
            "TIME", "VAR", "FONT");

    public static boolean isAtomicObject(Element element) {
        if (element == null) return false;
        boolean supportedTag = switch (element.tagName) {
            case "IMG", "HR", "SVG", "CANVAS", "TEXTURE", "SPRITE", "MODEL" -> true;
            default -> false;
        };
        if (!supportedTag) return false;
        for (Element current = element.parentElement; current != null; current = current.parentElement) {
            if (current instanceof RichText) return true;
        }
        return false;
    }

    public static boolean isSelectionUnit(Element element) {
        if (element == null || element instanceof AbstractText) return false;
        if (INLINE_MARKUP_TAGS.contains(element.tagName.toUpperCase(Locale.ROOT))) return false;
        if (NormalFlow.isInlineTextPaintedByAncestor(element)) return false;
        if (!Interaction.isUserSelectable(element)) return false;
        return !flattenedSelectableText(element).isEmpty();
    }

    public static Element resolveUnit(Element element) {

        if (element == null || !Interaction.isUserSelectable(element)) return null;
        for (Element current = element; current != null; current = current.parentElement) {
            if (current instanceof AbstractText) return null;
            if (isSelectionUnit(current)) return current;
        }
        return null;
    }

    public static UnitContext resolveUnitContext(Element element) {
        if (element == null) return null;
        Element unit = resolveUnit(element);
        if (unit == null) return null;
        if (element == unit) {
            String text = flattenedSelectableText(unit);
            return text.isEmpty() ? null : new UnitContext(unit, 0, text);
        }
        String own = Text.directNormalizedText(element);
        if (own.isEmpty()) return null;
        return new UnitContext(unit, baseOffsetOfDescendant(unit, element), own);
    }

    public static String flattenedSelectableText(Element element) {
        if (element == null || element instanceof AbstractText) return "";
        Document document = element.document;
        if (document == null) return computeFlattenedSelectableText(element);
        return document.getCachedFlattened(element);
    }

    public static String computeFlattenedSelectableText(Element element) {
        if (element == null || element instanceof AbstractText) return "";
        if ("MODEL".equals(element.tagName)) return "";
        String display = element.getComputedStyle().display;
        if (Layout.isFlexDisplay(display) || Layout.isGridDisplay(display)) {
            StringBuilder flexText = new StringBuilder();
            for (String fragment : flexTextFragments(element)) {
                flexText.append(fragment);
            }
            return flexText.toString();
        }
        StringBuilder raw = new StringBuilder();
        flattenRaw(element, element, raw);
        if (raw.length() == 0) return "";
        String normalized = Text.normalizeWhiteSpaceContent(raw.toString(), Text.getWhiteSpace(element));
        if (normalized == null || normalized.isEmpty()) return "";
        if (normalized.indexOf(BR_SENTINEL) >= 0) {
            normalized = normalized.replace(BR_SENTINEL, '\n');
        }
        if (normalized.indexOf(OBJECT_SENTINEL) >= 0) {
            normalized = normalized.replace(OBJECT_SENTINEL, '\uFFFC');
        }
        return normalized;
    }

    public static int baseOffsetOfDescendant(Element unit, Node descendant) {
        if (unit == null || descendant == null) return 0;
        if (descendant == unit) return 0;
        String display = unit.getComputedStyle().display;
        if (Layout.isFlexDisplay(display) || Layout.isGridDisplay(display)) {
            return baseOffsetInFlexDirectText(unit, descendant);
        }
        StringBuilder raw = new StringBuilder();
        if (findRawPrefix(unit, unit, descendant, raw)) {
            return normalizedPrefixLength(raw.toString(), Text.getWhiteSpace(unit));
        }
        return 0;
    }

    private static int normalizedPrefixLength(String raw, String whiteSpace) {
        if (raw == null || raw.isEmpty()) return 0;
        String normalized = Text.normalizeWhiteSpaceContent(raw + '\u0000', whiteSpace);
        if (normalized == null) return 0;
        return Math.max(0, normalized.length() - 1);
    }

    public static List<Element> enumerateUnits(Document document) {
        if (document == null) return new ArrayList<>();
        return document.getCachedUnits();
    }

    public static List<Element> computeUnits(Document document) {
        List<Element> result = new ArrayList<>();
        if (document == null) return result;
        for (Element element : document.getElements()) {
            if (isSelectionUnit(element)) {
                result.add(element);
            }
        }
        return result;
    }

    public static boolean paintsTextViaRuns(Element element) {
        if (element == null || element instanceof AbstractText) return false;
        Document document = element.document;
        if (document == null) return computePaintsTextViaRuns(element);
        return document.getCachedPaintsRuns(element);
    }

    public static boolean computePaintsTextViaRuns(Element element) {
        if (element == null || element instanceof AbstractText) return false;
        if (element.getRenderChildNodes().isEmpty()) return false;
        String display = element.getComputedStyle().display;
        if (Layout.isFlexDisplay(display) || Layout.isGridDisplay(display)) {
            return !TextFlowGeometry.of(element).direct().isEmpty();
        }
        if (element.getRenderChildren().isEmpty()) {
            for (Node child : element.getRenderChildNodes()) {
                if (child instanceof TextNode textNode && !textNode.getTextContent().isEmpty()) {
                    return false;
                }
            }
        }
        return !TextFlowGeometry.of(element).lines().isEmpty();
    }

    public static List<String> flexTextFragments(Element element) {
        List<String> fragments = new ArrayList<>();
        if (element == null) return fragments;
        for (Node child : element.getRenderChildNodes()) {
            if (!(child instanceof TextNode textNode)) continue;
            String normalized = Text.normalizeWhiteSpaceContent(textNode.getTextContent(), Text.getWhiteSpace(element));
            if (normalized == null || normalized.isBlank()) continue;
            fragments.add(normalized);
        }
        if (fragments.isEmpty()) {

            if (hasUserSelectNoneDescendant(element)) {
                StringBuilder raw = new StringBuilder();
                flattenRaw(element, element, raw, false);
                if (raw.length() > 0) {
                    String normalized = Text.normalizeWhiteSpaceContent(raw.toString(), Text.getWhiteSpace(element));
                    if (normalized != null && !normalized.isBlank()) {
                        if (normalized.indexOf(BR_SENTINEL) >= 0) normalized = normalized.replace(BR_SENTINEL, '\n');
                        if (normalized.indexOf(OBJECT_SENTINEL) >= 0)
                            normalized = normalized.replace(OBJECT_SENTINEL, '\uFFFC');
                        fragments.add(normalized);
                    }
                }
                return fragments;
            }
            if (element.innerText != null && !element.innerText.isBlank()) {
                String normalized = Text.normalizeWhiteSpaceContent(element.innerText, Text.getWhiteSpace(element));
                if (normalized != null && !normalized.isBlank()) {
                    fragments.add(normalized);
                }
            }
        }
        return fragments;
    }

    public static RawText rawTextOf(Element unit) {
        if (unit == null || unit instanceof AbstractText) return null;
        Document document = unit.document;
        if (document == null) return computeRawTextOf(unit);
        return document.getCachedRaw(unit);
    }

    public static RawText computeRawTextOf(Element unit) {
        if (unit == null || unit instanceof AbstractText) return null;
        String display = unit.getComputedStyle().display;
        if (Layout.isFlexDisplay(display) || Layout.isGridDisplay(display)) {
            return buildFlexRawText(unit);
        }
        StringBuilder raw = new StringBuilder();
        flattenRaw(unit, unit, raw);
        if (raw.length() == 0) return null;
        return normalizeWithSpans(unit, raw.toString());
    }

    public static String rawRangeForNormalizedRange(Element unit, int nStart, int nEnd) {
        RawText rawText = rawTextOf(unit);
        if (rawText == null) return "";
        return rawText.rawRangeForNormalizedRange(nStart, nEnd);
    }

    public static boolean isLineBreak(Element element) {
        return element != null && "BR".equals(element.tagName);
    }

    private static boolean hasUserSelectNoneDescendant(Element element) {
        for (Element child : element.getChildren()) {
            if (Interaction.getUserSelect(child).equals("none")) return true;
            if (hasUserSelectNoneDescendant(child)) return true;
        }
        return false;
    }

    private static boolean collectsIntoAncestorText(Element childElement) {
        return Interaction.isUserSelectable(childElement) && !isSelectionUnit(childElement);
    }

    private static void flattenRaw(Element unit, Element current, StringBuilder raw) {
        flattenRaw(unit, current, raw, true);
    }

    private static void flattenRaw(Element unit, Element current, StringBuilder raw, boolean skipSubUnits) {
        if ("MODEL".equals(current.tagName)) return;
        boolean contributed = false;

        List<Node> childNodes = current.getRenderChildNodes();
        for (int i = 0; i < childNodes.size(); i++) {
            Node child = childNodes.get(i);
            if (child instanceof TextNode textNode) {
                String content = textNode.getTextContent();
                if (content != null && !content.isEmpty()) contributed = true;
                raw.append(content);
                continue;
            }
            if (!(child instanceof Element childElement)) continue;
            if (childElement instanceof AbstractText) continue;
            if (isLineBreak(childElement)) {
                raw.append(BR_SENTINEL);
                contributed = true;
                continue;
            }
            if (isAtomicObject(childElement)) {
                raw.append(OBJECT_SENTINEL);
                contributed = true;
                continue;
            }
            boolean collect = skipSubUnits
                    ? collectsIntoAncestorText(childElement)
                    : Interaction.isUserSelectable(childElement);
            if (!collect) continue;
            int before = raw.length();
            flattenRaw(unit, childElement, raw, skipSubUnits);
            if (raw.length() != before) contributed = true;
        }

        if (!contributed && current.innerText != null && !current.innerText.isEmpty()) {
            raw.append(current.innerText);
        }
    }

    private static boolean findRawPrefix(Element unit, Element current, Node target, StringBuilder raw) {
        for (Node child : current.getRenderChildNodes()) {
            if (child == target) return true;
            if (child instanceof TextNode textNode) {
                raw.append(textNode.getTextContent());
                continue;
            }
            if (!(child instanceof Element childElement)) continue;
            if (childElement instanceof AbstractText) continue;
            if (isLineBreak(childElement)) {
                if (child == target) return true;
                raw.append(BR_SENTINEL);
                continue;
            }
            if (isAtomicObject(childElement)) {
                if (child == target) return true;
                raw.append(OBJECT_SENTINEL);
                continue;
            }
            if (!collectsIntoAncestorText(childElement)) continue;
            if (findRawPrefix(unit, childElement, target, raw)) return true;
        }
        return false;
    }

    private static int baseOffsetInFlexDirectText(Element unit, Node target) {
        int base = 0;
        boolean anyNonBlankTextNode = false;
        for (Node child : unit.getRenderChildNodes()) {
            if (!(child instanceof TextNode textNode)) continue;
            if (child == target) return base;
            String normalized = Text.normalizeWhiteSpaceContent(textNode.getTextContent(), Text.getWhiteSpace(unit));
            if (normalized == null || normalized.isBlank()) continue;
            anyNonBlankTextNode = true;
            base += normalized.length();
        }

        if (!anyNonBlankTextNode && unit.innerText != null && !unit.innerText.isBlank()) {
            String normalized = Text.normalizeWhiteSpaceContent(unit.innerText, Text.getWhiteSpace(unit));
            if (normalized != null && !normalized.isBlank()) {
                base += normalized.length();
            }
        }
        return base;
    }

    private static RawText normalizeWithSpans(Element unit, String raw) {
        String whiteSpace = Text.getWhiteSpace(unit);
        StringBuilder normalized = new StringBuilder(raw.length());
        ArrayList<int[]> spans = new ArrayList<>();
        ArrayList<int[]> skipped = new ArrayList<>();
        String value = whiteSpace == null ? "normal" : whiteSpace;
        switch (value) {
            case "pre", "pre-wrap", "break-spaces" -> normalizePre(raw, normalized, spans);
            case "pre-line" -> normalizePreLine(raw, normalized, spans, skipped);
            default -> normalizeSingleLine(raw, normalized, spans, skipped);
        }
        return new RawText(raw, normalized.toString(), startsOf(spans), endsOf(spans), skipped.toArray(new int[0][]));
    }

    private static RawText buildFlexRawText(Element unit) {
        String whiteSpace = Text.getWhiteSpace(unit);
        StringBuilder raw = new StringBuilder();
        StringBuilder normalized = new StringBuilder();
        ArrayList<int[]> spans = new ArrayList<>();
        ArrayList<int[]> skipped = new ArrayList<>();
        boolean anyNonBlank = false;
        for (Node child : unit.getRenderChildNodes()) {
            if (!(child instanceof TextNode textNode)) continue;
            String content = textNode.getTextContent();
            if (content == null || content.isEmpty()) continue;
            String fragment = Text.normalizeWhiteSpaceContent(content, whiteSpace);
            if (fragment == null || fragment.isBlank()) {
                int base = raw.length();
                raw.append(content);
                skipped.add(new int[]{base, base + content.length()});
                continue;
            }
            anyNonBlank = true;
            appendFragment(raw, normalized, spans, content, whiteSpace);
        }
        if (!anyNonBlank && unit.innerText != null && !unit.innerText.isBlank()) {
            String content = unit.innerText;
            String fragment = Text.normalizeWhiteSpaceContent(content, whiteSpace);
            if (fragment != null && !fragment.isBlank()) {
                appendFragment(raw, normalized, spans, content, whiteSpace);
            }
        }
        if (normalized.length() == 0) return null;
        return new RawText(raw.toString(), normalized.toString(), startsOf(spans), endsOf(spans), skipped.toArray(new int[0][]));
    }

    private static void appendFragment(StringBuilder raw, StringBuilder normalized, ArrayList<int[]> spans,
                                       String content, String whiteSpace) {
        int base = raw.length();
        raw.append(content);
        StringBuilder fragmentNormalized = new StringBuilder();
        ArrayList<int[]> fragmentSpans = new ArrayList<>();
        String value = whiteSpace == null ? "normal" : whiteSpace;
        switch (value) {
            case "pre", "pre-wrap", "break-spaces" -> normalizePre(content, fragmentNormalized, fragmentSpans);
            case "pre-line" -> {
                ArrayList<int[]> fragmentSkipped = new ArrayList<>();
                normalizePreLine(content, fragmentNormalized, fragmentSpans, fragmentSkipped);
            }
            default -> {
                ArrayList<int[]> fragmentSkipped = new ArrayList<>();
                normalizeSingleLine(content, fragmentNormalized, fragmentSpans, fragmentSkipped);
            }
        }
        for (int i = 0; i < fragmentSpans.size(); i++) {
            int[] span = fragmentSpans.get(i);
            normalized.append(fragmentNormalized.charAt(i));
            spans.add(new int[]{base + span[0], base + span[1]});
        }
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private static void normalizePre(String raw, StringBuilder normalized, ArrayList<int[]> spans) {
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r') {
                int spanEnd = i + 1;
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '\n') spanEnd = i + 2;
                emit(normalized, spans, '\n', i, spanEnd);
                if (spanEnd == i + 2) i++;
            } else {
                emit(normalized, spans, c, i, i + 1);
            }
        }
    }

    private static void normalizeSingleLine(String raw, StringBuilder normalized, ArrayList<int[]> spans, ArrayList<int[]> skipped) {
        boolean pendingSpace = false;
        boolean emitted = false;
        int pendingStart = -1;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\r') {
                if (!pendingSpace) pendingStart = i;
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '\n') i++;
                pendingSpace = true;
                continue;
            }
            if (c == '\n' || isCollapsibleSpace(c)) {
                if (!pendingSpace) pendingStart = i;
                pendingSpace = true;
                continue;
            }
            if (pendingSpace && emitted) {
                emit(normalized, spans, ' ', pendingStart, i);
            } else if (pendingSpace) {
                skipped.add(new int[]{pendingStart, i});
            }
            emit(normalized, spans, c, i, i + 1);
            pendingSpace = false;
            emitted = true;
        }
        if (pendingSpace) {
            skipped.add(new int[]{pendingStart, raw.length()});
        }
    }

    private static void normalizePreLine(String raw, StringBuilder normalized, ArrayList<int[]> spans, ArrayList<int[]> skipped) {
        int lineStart = 0;
        for (int i = 0; i <= raw.length(); i++) {
            boolean end = i >= raw.length();
            char c = end ? '\n' : raw.charAt(i);
            if (c == '\r') {
                int spanEnd = i + 1;
                if (i + 1 < raw.length() && raw.charAt(i + 1) == '\n') spanEnd = i + 2;
                appendCollapsedLine(raw, lineStart, i, normalized, spans, skipped);
                if (!end) emit(normalized, spans, '\n', i, spanEnd);
                lineStart = spanEnd;
                i = spanEnd - 1;
                continue;
            }
            if (c == '\n') {
                appendCollapsedLine(raw, lineStart, i, normalized, spans, skipped);
                if (!end) emit(normalized, spans, '\n', i, i + 1);
                lineStart = i + 1;
                continue;
            }
        }
    }

    private static void appendCollapsedLine(String raw, int lineStart, int lineEnd, StringBuilder normalized,
                                            ArrayList<int[]> spans, ArrayList<int[]> skipped) {
        boolean pendingSpace = false;
        boolean emitted = false;
        int pendingStart = -1;
        for (int i = lineStart; i < lineEnd; i++) {
            char c = raw.charAt(i);
            if (isCollapsibleSpace(c)) {
                if (!pendingSpace) pendingStart = i;
                pendingSpace = true;
                continue;
            }
            if (pendingSpace && emitted) {
                emit(normalized, spans, ' ', pendingStart, i);
            } else if (pendingSpace) {
                skipped.add(new int[]{pendingStart, i});
            }
            emit(normalized, spans, c, i, i + 1);
            pendingSpace = false;
            emitted = true;
        }
        if (pendingSpace) {
            skipped.add(new int[]{pendingStart, lineEnd});
        }
    }

    private static void emit(StringBuilder normalized, ArrayList<int[]> spans, char c, int rawStart, int rawEnd) {
        normalized.append(c);
        spans.add(new int[]{rawStart, rawEnd});
    }

    private static int[] startsOf(ArrayList<int[]> spans) {
        int[] result = new int[spans.size()];
        for (int i = 0; i < spans.size(); i++) result[i] = spans.get(i)[0];
        return result;
    }

    private static int[] endsOf(ArrayList<int[]> spans) {
        int[] result = new int[spans.size()];
        for (int i = 0; i < spans.size(); i++) result[i] = spans.get(i)[1];
        return result;
    }

    private static boolean isCollapsibleSpace(char c) {
        return c == ' ' || c == '\t' || c == '\u000B' || c == '\f';
    }

    public record UnitOffset(Element unit, int offset) {
    }

    public record UnitContext(Element unit, int baseOffset, String text) {
    }

    public record RawText(String raw, String normalized, int[] rawStart, int[] rawEnd, int[][] skippedRuns) {
        public String rawRangeForNormalizedRange(int nStart, int nEnd) {
            if (raw == null || normalized == null || rawStart == null || rawEnd == null) return "";
            if (normalized.isEmpty() || raw.isEmpty()) return "";
            int length = normalized.length();
            int start = Math.max(0, Math.min(nStart, length));
            int end = Math.max(start, Math.min(nEnd, length));
            if (start >= end) return "";
            int rawStartIndex = rawStart[start];
            int rawEndIndex = rawEnd[end - 1];
            if (start == 0) rawStartIndex = extendLeft(rawStartIndex);
            if (end == length) rawEndIndex = extendRight(rawEndIndex);
            String substring = raw.substring(rawStartIndex, rawEndIndex);
            if (substring.indexOf(BR_SENTINEL) >= 0) {
                substring = substring.replace(BR_SENTINEL, '\n');
            }
            if (substring.indexOf(OBJECT_SENTINEL) >= 0) {
                substring = substring.replace(OBJECT_SENTINEL, '\uFFFC');
            }
            return substring;
        }

        private int extendLeft(int index) {
            if (skippedRuns == null) return index;
            boolean changed;
            do {
                changed = false;
                for (int[] run : skippedRuns) {
                    if (run[1] == index && run[0] != run[1]) {
                        index = run[0];
                        changed = true;
                    }
                }
            } while (changed);
            return index;
        }

        private int extendRight(int index) {
            if (skippedRuns == null) return index;
            boolean changed;
            do {
                changed = false;
                for (int[] run : skippedRuns) {
                    if (run[0] == index && run[0] != run[1]) {
                        index = run[1];
                        changed = true;
                    }
                }
            } while (changed);
            return index;
        }
    }
}
