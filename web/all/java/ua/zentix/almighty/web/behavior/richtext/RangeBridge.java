/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior.richtext;

import ua.zentix.almighty.web.behavior.SelectionUnits;
import ua.zentix.almighty.web.dom.TextNode;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;

import java.util.ArrayList;
import java.util.List;

public class RangeBridge {
    private Element unit;
    private int startNorm;
    private int endNorm;

    public RangeBridge() {
        this(null, 0, 0);
    }

    private RangeBridge(Element unit, int startNorm, int endNorm) {
        this.unit = unit;
        this.startNorm = Math.min(startNorm, endNorm);
        this.endNorm = Math.max(startNorm, endNorm);
    }

    public static RangeBridge fromUnitOffsets(Element unit, int startNorm, int endNorm) {
        if (unit == null) return null;
        return new RangeBridge(unit, startNorm, endNorm);
    }

    public static RangeBridge fromNodeOffsets(Node startNode, int startOffset, Node endNode, int endOffset) {
        Element startUnit = resolveUnitOf(startNode);
        Element endUnit = resolveUnitOf(endNode);
        if (startUnit == null || endUnit == null) return null;
        if (startUnit != endUnit) {
            return fromUnitOffsets(startUnit,
                    toUnitOffset(startUnit, startNode, startOffset),
                    toUnitOffset(startUnit, endNode, endOffset));
        }
        return fromUnitOffsets(startUnit,
                toUnitOffset(startUnit, startNode, startOffset),
                toUnitOffset(startUnit, endNode, endOffset));
    }

    public static int toUnitOffset(Element unit, Node node, int offset) {
        if (unit == null || node == null) return 0;
        return RichTextRange.toUnitOffset(unit, new RichTextRange.RichTextEndpoint(node, offset));
    }

    public static RangeAnchor resolveAnchor(Node node, int offset) {
        Element unit = resolveUnitOf(node);
        if (unit == null) return null;
        return new RangeAnchor(unit, toUnitOffset(unit, node, offset));
    }

    public static Element resolveUnitOf(Node node) {
        if (node == null) return null;
        Element element = node instanceof Element e ? e
                : node.getParentNode() instanceof Element parent ? parent : null;
        if (element == null) return null;
        return SelectionUnits.resolveUnit(element);
    }

    static List<TextNode> collectTextNodes(Element root, int whatToShow) {
        List<TextNode> result = new ArrayList<>();
        if (root == null) return result;
        collectTextNodesRecursive(root, whatToShow, result);
        return result;
    }

    private static void collectTextNodesRecursive(Node current, int whatToShow, List<TextNode> out) {
        for (Node child : current.getChildNodes()) {
            if (child instanceof TextNode textNode) {
                out.add(textNode);
            } else if (child instanceof Element childElement) {
                collectTextNodesRecursive(childElement, whatToShow, out);
            }
        }
    }

    public Element getUnit() {
        return unit;
    }

    public Node getStartContainer() {
        if (unit == null) return null;
        return RichTextRange.fromUnitOffset(unit, startNorm).container();
    }

    public int getStartOffset() {
        if (unit == null) return 0;
        return RichTextRange.fromUnitOffset(unit, startNorm).offset();
    }

    public Node getEndContainer() {
        if (unit == null) return null;
        return RichTextRange.fromUnitOffset(unit, endNorm).container();
    }

    public int getEndOffset() {
        if (unit == null) return 0;
        return RichTextRange.fromUnitOffset(unit, endNorm).offset();
    }

    public boolean getCollapsed() {
        return startNorm == endNorm;
    }

    public void setStart(Node node, int offset) {
        Element targetUnit = resolveUnitOf(node);
        if (targetUnit == null) return;
        if (unit == null) unit = targetUnit;
        startNorm = toUnitOffset(unit, node, offset);
        if (startNorm > endNorm) endNorm = startNorm;
    }

    public void setEnd(Node node, int offset) {
        Element targetUnit = resolveUnitOf(node);
        if (targetUnit == null) return;
        if (unit == null) unit = targetUnit;
        endNorm = toUnitOffset(unit, node, offset);
        if (endNorm < startNorm) startNorm = endNorm;
    }

    public void collapse(boolean toStart) {
        if (toStart) endNorm = startNorm;
        else startNorm = endNorm;
    }

    @Override
    public String toString() {
        if (unit == null || startNorm == endNorm) return "";
        RichTextRange range = RichTextRange.fromUnitOffsets(unit, startNorm, endNorm);
        return range == null ? "" : range.toString();
    }

    public void selectNodeContents(Element element) {
        Element targetUnit = resolveUnitOf(element);
        if (targetUnit == null) return;
        String flat = SelectionUnits.flattenedSelectableText(targetUnit);
        int length = flat == null ? 0 : flat.length();
        unit = targetUnit;
        startNorm = 0;
        endNorm = length;
    }

    public int[] toUnitOffsets() {
        return new int[]{startNorm, endNorm};
    }

    public record RangeAnchor(Element unit, int offset) {
    }
}
