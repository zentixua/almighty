/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior.richtext;

import ua.zentix.almighty.web.behavior.SelectionUnits;
import ua.zentix.almighty.web.dom.TextNode;
import ua.zentix.almighty.web.element.AbstractText;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.util.HtmlSerializer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class RichTextRange {
    private final Element unit;
    private final int startNorm;
    private final int endNorm;
    private final RichTextEndpoint start;
    private final RichTextEndpoint end;
    private RichTextRange(Element unit, int startNorm, int endNorm,
                          RichTextEndpoint start, RichTextEndpoint end) {
        this.unit = unit;
        this.startNorm = startNorm;
        this.endNorm = endNorm;
        this.start = start;
        this.end = end;
    }

    public static RichTextRange fromUnitOffsets(Element unit, int startNormOffset, int endNormOffset) {
        if (unit == null) return null;
        int min = Math.min(startNormOffset, endNormOffset);
        int max = Math.max(startNormOffset, endNormOffset);
        return new RichTextRange(unit, min, max, fromUnitOffset(unit, min), fromUnitOffset(unit, max));
    }

    public static RichTextRange collapse(Element unit, Node container, int offset) {
        if (unit == null || container == null) return null;
        RichTextEndpoint endpoint = new RichTextEndpoint(container, offset);
        int norm = toUnitOffset(unit, endpoint);
        return new RichTextRange(unit, norm, norm, endpoint, endpoint);
    }

    public static RichTextRange selectNodeContents(Element unit) {
        if (unit == null) return null;
        String flattened = SelectionUnits.flattenedSelectableText(unit);
        int length = flattened == null ? 0 : flattened.length();
        return fromUnitOffsets(unit, 0, length);
    }

    private static void clipChildrenToHtml(Element current, int startRaw, int endRaw,
                                           StringBuilder out, int[] cursor) {
        for (Node child : current.getChildNodes()) {
            if (child instanceof TextNode textNode) {
                int start = cursor[0];
                int end = start + textNode.getTextContent().length();
                cursor[0] = end;
                int clipStart = Math.max(start, startRaw);
                int clipEnd = Math.min(end, endRaw);
                if (clipStart < clipEnd) {
                    out.append(HtmlSerializer.escapeHtml(
                            textNode.getTextContent().substring(clipStart - start, clipEnd - start)));
                }
                continue;
            }
            if (!(child instanceof Element childElement)) continue;
            if (SelectionUnits.isLineBreak(childElement)) {
                int start = cursor[0];
                cursor[0] = start + 1;
                if (start >= startRaw && start < endRaw) {
                    out.append("<br>");
                }
                continue;
            }
            if (SelectionUnits.isAtomicObject(childElement)) {
                int start = cursor[0];
                cursor[0] = start + 1;
                if (start >= startRaw && start < endRaw) {
                    out.append(openTagForClip(childElement));
                }
                continue;
            }
            int elementStart = cursor[0];
            StringBuilder inner = new StringBuilder();
            clipChildrenToHtml(childElement, startRaw, endRaw, inner, cursor);
            int elementEnd = cursor[0];
            if (elementStart < endRaw && elementEnd > startRaw && inner.length() > 0) {
                out.append(openTagForClip(childElement)).append(inner)
                        .append("</").append(childElement.tagName.toLowerCase(Locale.ROOT)).append(">");
            }
        }
    }

    private static String openTagForClip(Element element) {
        StringBuilder sb = new StringBuilder("<").append(element.tagName.toLowerCase(Locale.ROOT));
        Map<String, String> attributes = element.getAttributes();
        String style = attributes.get("style");
        if (style != null && !style.isEmpty()) {
            sb.append(" style=\"").append(HtmlSerializer.escapeHtml(style)).append("\"");
        }
        if ("A".equals(element.tagName)) {
            String href = attributes.get("href");
            if (href != null && !href.isEmpty()) {
                sb.append(" href=\"").append(HtmlSerializer.escapeHtml(href)).append("\"");
            }
        }
        if ("IMG".equals(element.tagName)) {
            String src = attributes.get("src");
            if (src != null && !src.isEmpty()) {
                sb.append(" src=\"").append(HtmlSerializer.escapeHtml(src)).append("\"");
            }
            String alt = attributes.get("alt");
            if (alt != null && !alt.isEmpty()) {
                sb.append(" alt=\"").append(HtmlSerializer.escapeHtml(alt)).append("\"");
            }
        }
        return sb.append(">").toString();
    }

    private static boolean deleteRangeFromChildren(Element current, int startRaw, int endRaw,
                                                   int[] cursor, boolean removeElements) {
        boolean changed = false;
        for (Node child : new ArrayList<>(current.getChildNodes())) {
            if (child instanceof TextNode textNode) {
                int start = cursor[0];
                int end = start + textNode.getTextContent().length();
                cursor[0] = end;
                int clipStart = Math.max(start, startRaw);
                int clipEnd = Math.min(end, endRaw);
                if (clipStart < clipEnd) {
                    textNode.replaceData(clipStart - start, clipEnd - clipStart, "");
                    changed = true;
                }
                continue;
            }
            if (!(child instanceof Element childElement)) continue;
            if (childElement instanceof AbstractText) continue;
            if (SelectionUnits.isLineBreak(childElement)) {
                int start = cursor[0];
                cursor[0] = start + 1;
                if (start >= startRaw && start < endRaw) {
                    current.removeChild(childElement);
                    changed = true;
                }
                continue;
            }
            if (SelectionUnits.isAtomicObject(childElement)) {
                int start = cursor[0];
                cursor[0] = start + 1;
                if (start >= startRaw && start < endRaw) {
                    current.removeChild(childElement);
                    changed = true;
                }
                continue;
            }
            if (SelectionUnits.isSelectionUnit(childElement)) continue;
            int elementStart = cursor[0];
            changed |= deleteRangeFromChildren(childElement, startRaw, endRaw, cursor, removeElements);
            int elementEnd = cursor[0];

            if (removeElements && elementStart < elementEnd && elementStart >= startRaw && elementEnd <= endRaw) {
                current.removeChild(childElement);
                changed = true;
            }
        }
        return changed;
    }

    public static RichTextEndpoint fromUnitOffset(Element unit, int normOffset) {
        if (unit == null) return null;
        String flattened = SelectionUnits.flattenedSelectableText(unit);
        int length = flattened == null ? 0 : flattened.length();
        int n = Math.max(0, Math.min(normOffset, length));
        if (length == 0) return new RichTextEndpoint(unit, 0);

        SelectionUnits.RawText rawText = SelectionUnits.rawTextOf(unit);
        if (rawText == null || rawText.raw() == null || rawText.raw().isEmpty()
                || rawText.rawStart() == null || rawText.rawStart().length == 0) {
            return new RichTextEndpoint(unit, n);
        }
        int[] starts = rawText.rawStart();
        int[] ends = rawText.rawEnd();
        int rawOffset = n >= starts.length ? ends[ends.length - 1] : starts[n];

        List<Element> objects = new ArrayList<>();
        List<Integer> objectPositions = new ArrayList<>();
        collectObjects(unit, unit, objects, objectPositions, new int[]{0});
        for (int i = 0; i < objects.size(); i++) {
            int pos = objectPositions.get(i);
            if (rawOffset == pos) {
                Node parent = objects.get(i).getParentNode();
                int index = parent instanceof Element parentElement
                        ? parentElement.getChildNodes().indexOf(objects.get(i)) : 0;
                return new RichTextEndpoint(parent, Math.max(0, index));
            }
            if (rawOffset == pos + 1) {
                Node parent = objects.get(i).getParentNode();
                int index = parent instanceof Element parentElement
                        ? parentElement.getChildNodes().indexOf(objects.get(i)) + 1 : 1;
                return new RichTextEndpoint(parent, index);
            }
        }

        List<TextNode> textNodes = new ArrayList<>();
        List<int[]> rawSpans = new ArrayList<>();
        collectRawSegments(unit, unit, textNodes, rawSpans, new int[]{0});
        for (int i = 0; i < textNodes.size(); i++) {
            TextNode textNode = textNodes.get(i);
            int[] span = rawSpans.get(i);

            if (rawOffset >= span[0] && rawOffset < span[1]) {
                return new RichTextEndpoint(textNode, rawOffset - span[0]);
            }
        }

        if (!textNodes.isEmpty() && rawOffset > 0) {
            for (int i = 0; i < textNodes.size(); i++) {
                if (rawSpans.get(i)[1] == rawOffset) {
                    TextNode textNode = textNodes.get(i);
                    return new RichTextEndpoint(textNode, textNode.getTextContent().length());
                }
            }
        }

        return new RichTextEndpoint(unit, n);
    }

    private static void collectObjects(Element unit, Element current, List<Element> outObjects,
                                       List<Integer> outPositions, int[] rawCursor) {
        for (Node child : current.getRenderChildNodes()) {
            if (child instanceof TextNode textNode) {
                rawCursor[0] += textNode.getTextContent().length();
                continue;
            }
            if (!(child instanceof Element childElement)) continue;
            if (childElement instanceof AbstractText) continue;
            if (SelectionUnits.isLineBreak(childElement)) {
                rawCursor[0] += 1;
                continue;
            }
            if (SelectionUnits.isAtomicObject(childElement)) {
                outObjects.add(childElement);
                outPositions.add(rawCursor[0]);
                rawCursor[0] += 1;
                continue;
            }
            if (SelectionUnits.isSelectionUnit(childElement)) continue;
            collectObjects(unit, childElement, outObjects, outPositions, rawCursor);
        }
    }

    public static int toUnitOffset(Element unit, RichTextEndpoint endpoint) {
        if (unit == null || endpoint == null) return 0;
        Node container = endpoint.container();
        if (container instanceof TextNode textNode) {
            List<TextNode> textNodes = new ArrayList<>();
            List<int[]> rawSpans = new ArrayList<>();
            collectRawSegments(unit, unit, textNodes, rawSpans, new int[]{0});
            for (int i = 0; i < textNodes.size(); i++) {
                if (textNodes.get(i) != textNode) continue;
                int[] span = rawSpans.get(i);
                int rawOffset = span[0] + Math.max(0, Math.min(endpoint.offset(), textNode.getTextContent().length()));
                return normalizedOffsetForRaw(unit, rawOffset);
            }
            return 0;
        }
        if (container == unit) {
            int length = unit.getChildNodes().size();
            int index = Math.max(0, Math.min(endpoint.offset(), length));
            if (index >= length) {
                String flattened = SelectionUnits.flattenedSelectableText(unit);
                return flattened == null ? 0 : flattened.length();
            }
            Node child = unit.getChildNodes().get(index);
            return SelectionUnits.baseOffsetOfDescendant(unit, child);
        }
        if (container instanceof Element element) {
            return SelectionUnits.baseOffsetOfDescendant(unit, element);
        }
        return 0;
    }

    private static int rawOffsetForNorm(Element unit, int normOffset) {
        SelectionUnits.RawText rawText = SelectionUnits.rawTextOf(unit);
        if (rawText == null || rawText.rawStart() == null || rawText.rawStart().length == 0) return 0;
        int[] starts = rawText.rawStart();
        int[] ends = rawText.rawEnd();
        int length = rawText.normalized() == null ? 0 : rawText.normalized().length();
        int n = Math.max(0, Math.min(normOffset, length));
        if (n >= starts.length) return ends[ends.length - 1];
        return starts[n];
    }

    private static int normalizedOffsetForRaw(Element unit, int rawOffset) {
        SelectionUnits.RawText rawText = SelectionUnits.rawTextOf(unit);
        if (rawText == null || rawText.rawStart() == null || rawText.rawStart().length == 0) return 0;
        int[] starts = rawText.rawStart();
        int[] ends = rawText.rawEnd();
        if (rawOffset <= starts[0]) return 0;
        if (rawOffset >= ends[ends.length - 1]) return ends.length;
        int low = 0;
        int high = starts.length - 1;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (starts[mid] <= rawOffset) low = mid;
            else high = mid - 1;
        }
        if (ends[low] <= rawOffset) return Math.min(low + 1, starts.length);
        return low;
    }

    static void collectRawSegments(Element unit, Element current, List<TextNode> outNodes,
                                   List<int[]> outSpans, int[] rawCursor) {
        for (Node child : current.getRenderChildNodes()) {
            if (child instanceof TextNode textNode) {
                int start = rawCursor[0];
                int end = start + textNode.getTextContent().length();
                outNodes.add(textNode);
                outSpans.add(new int[]{start, end});
                rawCursor[0] = end;
                continue;
            }
            if (!(child instanceof Element childElement)) continue;
            if (childElement instanceof AbstractText) continue;
            if (SelectionUnits.isLineBreak(childElement)) {
                rawCursor[0] += 1;
                continue;
            }
            if (SelectionUnits.isAtomicObject(childElement)) {
                rawCursor[0] += 1;
                continue;
            }
            if (SelectionUnits.isSelectionUnit(childElement)) continue;
            collectRawSegments(unit, childElement, outNodes, outSpans, rawCursor);
        }
    }

    public static void normalize(Element root) {
        List<Element> elements = new ArrayList<>();
        collectElements(root, elements);
        for (Element element : elements) {
            for (Node child : new ArrayList<>(element.getChildNodes())) {
                if (child instanceof TextNode textNode && textNode.getTextContent().isEmpty()) {
                    element.removeChild(textNode);
                }
            }

            Node previous = null;
            for (Node child : new ArrayList<>(element.getChildNodes())) {
                if (!(child instanceof TextNode textNode)) {
                    previous = null;
                    continue;
                }
                if (previous instanceof TextNode previousText && !previousText.getTextContent().isEmpty()) {
                    previousText.setTextContent(previousText.getTextContent() + textNode.getTextContent());
                    element.removeChild(textNode);
                    continue;
                }
                previous = child;
            }
        }
    }

    private static void collectElements(Element current, List<Element> out) {
        out.add(current);
        for (Node child : current.getChildNodes()) {
            if (child instanceof Element childElement) {
                collectElements(childElement, out);
            }
        }
    }

    public Element getUnit() {
        return unit;
    }

    public boolean collapsed() {
        return startNorm == endNorm;
    }

    public RichTextEndpoint start() {
        return start;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public RichTextEndpoint end() {
        return end;
    }

    public int[] toUnitOffsets() {
        return new int[]{startNorm, endNorm};
    }

    @Override
    public String toString() {
        if (unit == null || collapsed()) return "";
        return SelectionUnits.rawRangeForNormalizedRange(unit, startNorm, endNorm);
    }

    public String toHtml() {
        if (unit == null || collapsed()) return "";
        int startRaw = rawOffsetForNorm(unit, startNorm);
        int endRaw = rawOffsetForNorm(unit, endNorm);
        StringBuilder out = new StringBuilder();
        clipChildrenToHtml(unit, startRaw, endRaw, out, new int[]{0});
        return out.toString();
    }

    public void deleteContents() {
        deleteContents(true);
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public void deleteContents(boolean removeElements) {
        if (unit == null || collapsed()) return;
        int startRaw = rawOffsetForNorm(unit, startNorm);
        int endRaw = rawOffsetForNorm(unit, endNorm);
        boolean changed = deleteRangeFromChildren(unit, startRaw, endRaw, new int[]{0}, removeElements);
        if (changed) {
            normalize(unit);
        }
    }

    public Node insertNode(Node node) {
        if (unit == null || node == null) return null;
        RichTextEndpoint point = start;
        if (point.container() instanceof TextNode textNode) {
            int offset = Math.max(0, Math.min(point.offset(), textNode.getTextContent().length()));
            if (offset == 0) {
                textNode.getParentNode().insertBefore(node, textNode);
            } else if (offset >= textNode.getTextContent().length()) {
                textNode.getParentNode().insertBefore(node, textNode.getNextSibling());
            } else {
                TextNode tail = textNode.splitText(offset);
                textNode.getParentNode().insertBefore(node, tail);
            }
            return node;
        }
        if (point.container() instanceof Element container) {
            int index = Math.max(0, Math.min(point.offset(), container.getChildNodes().size()));
            if (index >= container.getChildNodes().size()) {
                container.appendChild(node);
            } else {
                container.insertBefore(node, container.getChildNodes().get(index));
            }
            return node;
        }
        return null;
    }

    public record RichTextEndpoint(Node container, int offset) {
    }
}
