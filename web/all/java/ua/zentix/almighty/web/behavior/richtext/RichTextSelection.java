/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior.richtext;

import ua.zentix.almighty.web.behavior.SelectionUnits;
import ua.zentix.almighty.web.behavior.TextSelection;
import ua.zentix.almighty.web.element.RichText;
import ua.zentix.almighty.web.event.MouseEvent;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.render.Drawer;

import java.util.ArrayList;
import java.util.List;

public final class RichTextSelection {
    private final Document owner;
    private Element anchorUnit = null;
    private int anchorOffset = 0;
    private Element endUnit = null;
    private int endOffset = 0;
    private String direction = "none";
    private boolean selecting = false;
    private Element lastNotifiedAnchorUnit = null;
    private int lastNotifiedAnchorOffset = -1;
    private Element lastNotifiedEndUnit = null;
    private int lastNotifiedEndOffset = -1;

    public RichTextSelection(Document owner) {
        this.owner = owner;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private static boolean isObjectAt(Element unit, int offset) {
        String flattened = SelectionUnits.flattenedSelectableText(unit);
        return flattened != null && offset >= 0 && offset < flattened.length()
                && flattened.charAt(offset) == '\uFFFC';
    }

    private static void collectUnits(Element current, List<Element> out) {
        for (Node child : current.getChildNodes()) {
            if (!(child instanceof Element childElement)) continue;
            if (SelectionUnits.isSelectionUnit(childElement)) {
                out.add(childElement);
                continue;
            }
            collectUnits(childElement, out);
        }
    }

    private static Element richTextRoot(Element element) {
        for (Element current = element; current != null; current = current.parentElement) {
            if (current instanceof RichText) return current;
        }
        return null;
    }

    private static int flattenedLength(Element unit) {
        String flattened = SelectionUnits.flattenedSelectableText(unit);
        return flattened == null ? 0 : flattened.length();
    }

    private static int clamp(int value, int min, int max) {
        if (value < min) return min;
        return Math.min(value, max);
    }

    public boolean isActive() {
        if (anchorUnit == null || endUnit == null) return false;
        if (anchorUnit == endUnit) return anchorOffset != endOffset;
        return true;
    }

    public boolean collapsed() {
        return anchorUnit == endUnit && anchorOffset == endOffset;
    }

    public boolean hasAnchor() {
        return anchorUnit != null;
    }

    public boolean isSelecting() {
        return selecting;
    }

    public void setSelecting(boolean selecting) {
        this.selecting = selecting;
    }

    public Element getAnchorUnit() {
        return anchorUnit;
    }

    public int getAnchorOffset() {
        return anchorOffset;
    }

    public Element getEndUnit() {
        return endUnit;
    }

    public int getEndOffset() {
        return endOffset;
    }

    public String getDirection() {
        return direction;
    }

    public void setCollapsed(Element unit, int offset) {
        if (unit == null) return;
        if (owner != null) owner.clearDocumentSelection();
        int clamped = clamp(offset, 0, flattenedLength(unit));
        anchorUnit = unit;
        anchorOffset = clamped;
        endUnit = unit;
        endOffset = clamped;
        direction = "none";
        markDirty();
        notifyChange();
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public void extendTo(Element unit, int offset) {
        if (unit == null) return;
        if (!hasAnchor()) {
            setCollapsed(unit, offset);
            return;
        }
        if (owner != null) owner.clearDocumentSelection();
        endUnit = unit;
        endOffset = clamp(offset, 0, flattenedLength(unit));
        updateDirection();
        markDirty();
        notifyChange();
    }

    public void setRange(Element anchorUnit, int anchorOffset, Element endUnit, int endOffset) {
        if (anchorUnit == null || endUnit == null) return;
        if (owner != null) owner.clearDocumentSelection();
        this.anchorUnit = anchorUnit;
        this.anchorOffset = clamp(anchorOffset, 0, flattenedLength(anchorUnit));
        this.endUnit = endUnit;
        this.endOffset = clamp(endOffset, 0, flattenedLength(endUnit));
        updateDirection();
        markDirty();
        notifyChange();
    }

    public void clear() {
        if (anchorUnit == null && endUnit == null && !selecting) return;
        anchorUnit = null;
        anchorOffset = 0;
        endUnit = null;
        endOffset = 0;
        direction = "none";
        selecting = false;
        markDirty();
        notifyChange();
    }

    public void selectAll(Element unit) {
        if (unit == null) return;
        if (owner != null) owner.clearDocumentSelection();
        int length = flattenedLength(unit);
        anchorUnit = unit;
        anchorOffset = 0;
        endUnit = unit;
        endOffset = length;
        direction = "forward";
        markDirty();
        notifyChange();
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public void selectAllInRoot() {
        List<Element> units = unitsInRoot();
        if (units.isEmpty()) return;
        Element first = units.get(0);
        Element last = units.get(units.size() - 1);
        setRange(first, 0, last, flattenedLength(last));
    }

    public void setFromPoint(Element hit, MouseEvent event, boolean shiftExtend) {
        if (hit == null || event == null) {
            clear();
            return;
        }
        SelectionUnits.UnitOffset target = TextSelection.resolveUnitOffset(hit, event.clientX, event.clientY);
        if (target == null) {
            clear();
            return;
        }
        if (shiftExtend && hasAnchor()) {
            extendTo(target.unit(), target.offset());
        } else if (event.clickCount >= 3) {
            setRange(target.unit(), 0, target.unit(), flattenedLength(target.unit()));
        } else if (event.clickCount == 2) {
            String text = SelectionUnits.flattenedSelectableText(target.unit());
            int[] word = TextSelection.wordRange(text, target.offset());
            if (word == null) {
                setCollapsed(target.unit(), target.offset());
            } else {
                setRange(target.unit(), word[0], target.unit(), word[1]);
            }
        } else {
            setCollapsed(target.unit(), target.offset());
        }
        setSelecting(true);
    }

    public String getSelectedText() {
        if (!isActive()) return "";
        if (anchorUnit == endUnit) {
            int min = Math.min(anchorOffset, endOffset);
            int max = Math.max(anchorOffset, endOffset);
            return SelectionUnits.rawRangeForNormalizedRange(anchorUnit, min, max);
        }

        boolean reversed = compareOffsets(anchorUnit, anchorOffset, endUnit, endOffset) > 0;
        Element firstUnit = reversed ? endUnit : anchorUnit;
        int firstOffset = reversed ? endOffset : anchorOffset;
        Element lastUnit = reversed ? anchorUnit : endUnit;
        int lastOffset = reversed ? anchorOffset : endOffset;
        List<Element> units = unitsInRoot();
        int firstIndex = units.indexOf(firstUnit);
        int lastIndex = units.indexOf(lastUnit);
        if (firstIndex < 0 || lastIndex < firstIndex) return "";
        StringBuilder builder = new StringBuilder();
        for (int i = firstIndex; i <= lastIndex; i++) {
            Element unit = units.get(i);
            int length = flattenedLength(unit);
            int start = i == firstIndex ? Math.min(firstOffset, length) : 0;
            int end = i == lastIndex ? Math.min(lastOffset, length) : length;
            if (i > firstIndex) builder.append('\n');
            if (start < end) {
                builder.append(SelectionUnits.rawRangeForNormalizedRange(unit, start, end));
            }
        }
        return builder.toString();
    }

    public int[] localRangeForUnit(Element unit) {
        if (unit == null || !isActive()) return null;
        if (anchorUnit == endUnit) {
            if (unit != anchorUnit) return null;
            int min = Math.min(anchorOffset, endOffset);
            int max = Math.max(anchorOffset, endOffset);
            return min == max ? null : new int[]{min, max};
        }
        boolean reversed = compareOffsets(anchorUnit, anchorOffset, endUnit, endOffset) > 0;
        Element firstUnit = reversed ? endUnit : anchorUnit;
        int firstOffset = reversed ? endOffset : anchorOffset;
        Element lastUnit = reversed ? anchorUnit : endUnit;
        int lastOffset = reversed ? anchorOffset : endOffset;
        List<Element> units = unitsInRoot();
        int unitIndex = units.indexOf(unit);
        int firstIndex = units.indexOf(firstUnit);
        int lastIndex = units.indexOf(lastUnit);
        if (unitIndex < firstIndex || unitIndex > lastIndex || firstIndex < 0 || lastIndex < 0) return null;
        int length = flattenedLength(unit);
        int start = unitIndex == firstIndex ? Math.min(firstOffset, length) : 0;
        int end = unitIndex == lastIndex ? Math.min(lastOffset, length) : length;
        return start >= end ? null : new int[]{start, end};
    }

    public boolean coversUnit(Element unit) {
        if (unit == null) return false;
        if (unit == anchorUnit || unit == endUnit) return true;
        return localRangeForUnit(unit) != null;
    }

    public void moveLeft(boolean keepSelection) {
        if (!hasAnchor()) return;

        if (!keepSelection && !collapsed() && isSingleObjectSelection()) {
            moveFocus(endUnit, Math.min(anchorOffset, endOffset), false);
            return;
        }
        int offset = endOffset;
        Element unit = endUnit;

        if (collapsed() && offset - 1 >= 0 && isObjectAt(unit, offset - 1)) {
            setRange(unit, offset - 1, unit, offset);
            return;
        }
        if (offset <= 0) {
            Element previous = previousUnit(unit);
            if (previous != null) {
                moveFocus(previous, flattenedLength(previous), keepSelection);
                return;
            }
        }
        moveFocus(unit, offset - 1, keepSelection);
    }

    public void moveRight(boolean keepSelection) {
        if (!hasAnchor()) return;

        if (!keepSelection && !collapsed() && isSingleObjectSelection()) {
            moveFocus(endUnit, Math.max(anchorOffset, endOffset), false);
            return;
        }
        int offset = endOffset;
        Element unit = endUnit;

        if (collapsed() && isObjectAt(unit, offset)) {
            setRange(unit, offset, unit, offset + 1);
            return;
        }
        if (offset >= flattenedLength(unit)) {
            Element next = nextUnit(unit);
            if (next != null) {
                moveFocus(next, 0, keepSelection);
                return;
            }
        }
        moveFocus(unit, offset + 1, keepSelection);
    }

    private boolean isSingleObjectSelection() {
        if (anchorUnit == null || anchorUnit != endUnit) return false;
        int min = Math.min(anchorOffset, endOffset);
        int max = Math.max(anchorOffset, endOffset);
        return max - min == 1 && isObjectAt(anchorUnit, min);
    }

    public void moveUp(boolean keepSelection) {
        if (!hasAnchor()) return;
        moveFocus(endUnit, RichTextNavigation.lineMoveOffset(endUnit, endOffset, -1), keepSelection);
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public void moveDown(boolean keepSelection) {
        if (!hasAnchor()) return;
        moveFocus(endUnit, RichTextNavigation.lineMoveOffset(endUnit, endOffset, 1), keepSelection);
    }

    public void moveToHome(boolean keepSelection) {
        if (!hasAnchor()) return;
        moveFocus(endUnit, RichTextNavigation.lineStartOffset(endUnit, endOffset), keepSelection);
    }

    public void moveToEnd(boolean keepSelection) {
        if (!hasAnchor()) return;
        moveFocus(endUnit, RichTextNavigation.lineEndOffset(endUnit, endOffset), keepSelection);
    }

    private void moveFocus(Element unit, int newOffset, boolean keepSelection) {
        if (unit == null) return;
        int clamped = clamp(newOffset, 0, flattenedLength(unit));
        if (!keepSelection) {
            setCollapsed(unit, clamped);
            return;
        }
        if (!collapsed()) {
            endUnit = unit;
            endOffset = clamped;
        } else {
            anchorUnit = endUnit;
            anchorOffset = endOffset;
            endUnit = unit;
            endOffset = clamped;
        }
        updateDirection();
        markDirty();
        notifyChange();
    }

    public RichTextRange toRange() {
        if (anchorUnit == null || endUnit == null) return null;
        if (anchorUnit != endUnit) return null;
        int min = Math.min(anchorOffset, endOffset);
        int max = Math.max(anchorOffset, endOffset);
        return RichTextRange.fromUnitOffsets(anchorUnit, min, max);
    }

    private void updateDirection() {
        if (anchorUnit == null || endUnit == null) {
            direction = "none";
            return;
        }
        if (anchorUnit == endUnit && anchorOffset == endOffset) {
            direction = "none";
            return;
        }
        direction = compareOffsets(anchorUnit, anchorOffset, endUnit, endOffset) < 0 ? "forward" : "backward";
    }

    private int compareOffsets(Element unitA, int offsetA, Element unitB, int offsetB) {
        if (unitA == unitB) return Integer.compare(offsetA, offsetB);
        List<Element> units = unitsInRoot();
        int a = units.indexOf(unitA);
        int b = units.indexOf(unitB);
        if (a < 0 || b < 0) return Integer.compare(a < 0 ? -1 : a, b < 0 ? -1 : b);
        return Integer.compare(a, b);
    }

    public List<Element> unitsInRoot() {
        Element root = richTextRoot(anchorUnit);
        if (root == null) root = richTextRoot(endUnit);
        if (root == null && owner != null) root = richTextRoot(owner.getFocusedElement());
        if (root == null) return List.of();
        List<Element> result = new ArrayList<>();
        if (SelectionUnits.isSelectionUnit(root)) result.add(root);
        collectUnits(root, result);
        return result;
    }

    private Element previousUnit(Element unit) {
        List<Element> units = unitsInRoot();
        int index = units.indexOf(unit);
        return index > 0 ? units.get(index - 1) : null;
    }

    private Element nextUnit(Element unit) {
        List<Element> units = unitsInRoot();
        int index = units.indexOf(unit);
        return index >= 0 && index + 1 < units.size() ? units.get(index + 1) : null;
    }

    private void markDirty() {
        if (owner == null) return;
        owner.markDirty(Drawer.REPAINT);
    }

    private void notifyChange() {
        if (owner == null) return;
        if (anchorUnit == lastNotifiedAnchorUnit && anchorOffset == lastNotifiedAnchorOffset
                && endUnit == lastNotifiedEndUnit && endOffset == lastNotifiedEndOffset) {
            return;
        }
        lastNotifiedAnchorUnit = anchorUnit;
        lastNotifiedAnchorOffset = anchorOffset;
        lastNotifiedEndUnit = endUnit;
        lastNotifiedEndOffset = endOffset;
        owner.dispatchSelectionChange();
    }
}
