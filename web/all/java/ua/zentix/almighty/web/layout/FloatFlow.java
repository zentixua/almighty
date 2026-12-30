/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.layout;

import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.style.ScrollbarStyle;
import ua.zentix.almighty.web.style.Style;

import java.util.List;

/** Margin-box exclusions in the coordinates of one normal-flow content box. */
final class FloatFlow {
    static boolean floats(Element element) {
        Style style = element.getComputedStyle();
        if (!style.isInFlow() || "none".equals(style.cssFloat)) return false;
        Element parent = element.parentElement;
        if (parent == null) return false;
        Style container = parent.getComputedStyle();
        return !container.isFlexDisplay() && !container.isGridDisplay();
    }

    static boolean isolates(Element element) {
        Style style = element.getComputedStyle();
        String display = style.display;
        Element parent = element.parentElement;
        return parent == null || floats(element) || !style.isInFlow()
                || "flow-root".equals(display) || "inline-block".equals(display)
                || style.isFlexDisplay() || style.isGridDisplay()
                || Table.isStructure(display) || "table-cell".equals(display)
                || Layout.isReplacedElement(element) || ScrollbarStyle.isLocalScrollContainer(element)
                || parent.getComputedStyle().isFlexDisplay() || parent.getComputedStyle().isGridDisplay();
    }

    static Span span(List<Exclusion> floats, double y, double height, double width) {
        double left = 0;
        double right = width;
        double nextY = Double.POSITIVE_INFINITY;
        for (Exclusion box : floats) {
            if (box.bottom <= y || box.bottom <= box.top || box.top >= y + height) continue;
            if (box.leftSide) left = Math.max(left, box.right);
            else right = Math.min(right, box.left);
            nextY = Math.min(nextY, box.bottom);
        }
        return new Span(left, right, nextY);
    }

    record Span(double left, double right, double nextY) {}

    record Exclusion(boolean leftSide, double left, double right, double top, double bottom) {
        Exclusion translate(double x, double y) {
            return new Exclusion(leftSide, left + x, right + x, top + y, bottom + y);
        }
    }
}
