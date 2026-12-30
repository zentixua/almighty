/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.render.Drawer;

import java.util.List;

public final class DocumentSelection {
    private final Document owner;
    private Element anchorUnit = null;
    private int anchorOffset = 0;
    private Element endUnit = null;
    private int endOffset = 0;
    private boolean selecting = false;

    private Granularity granularity = Granularity.CHARACTER;
    private Element granularityUnit = null;
    private int granularityStart = 0;
    private int granularityEnd = 0;

    private Element pendingCollapseUnit = null;
    private int pendingCollapseOffset = 0;
    public DocumentSelection(Document owner) {
        this.owner = owner;
    }

    public void collapse(Element unit, int offset) {
        if (owner != null) owner.bumpSelectionCache();
        if (owner != null) owner.clearRichTextSelection();
        anchorUnit = unit;
        anchorOffset = offset;
        endUnit = unit;
        endOffset = offset;
        resetGranularity();
        clearPendingCollapse();
        markDirty();
    }

    public void extendTo(Element unit, int offset) {
        if (anchorUnit == null) {
            collapse(unit, offset);
            return;
        }
        if (owner != null) owner.bumpSelectionCache();
        if (owner != null) owner.clearRichTextSelection();
        endUnit = unit;
        endOffset = offset;
        clearPendingCollapse();
        markDirty();
    }

    public void moveAnchorTo(Element unit, int offset) {
        if (anchorUnit == unit && anchorOffset == offset) return;
        if (owner != null) owner.bumpSelectionCache();
        if (owner != null) owner.clearRichTextSelection();
        anchorUnit = unit;
        anchorOffset = offset;
        markDirty();
    }

    public void clear() {
        if (anchorUnit == null && endUnit == null && !selecting) return;
        if (owner != null) owner.bumpSelectionCache();
        anchorUnit = null;
        anchorOffset = 0;
        endUnit = null;
        endOffset = 0;
        selecting = false;
        resetGranularity();
        clearPendingCollapse();
        markDirty();
    }

    public boolean isActive() {
        if (anchorUnit == null || endUnit == null) return false;
        if (anchorUnit == endUnit) return anchorOffset != endOffset;
        return true;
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

    public void setGranularity(Granularity newGranularity, Element unit, int start, int end) {
        granularity = newGranularity == null ? Granularity.CHARACTER : newGranularity;
        if (granularity == Granularity.CHARACTER) {
            granularityUnit = null;
            granularityStart = 0;
            granularityEnd = 0;
        } else {
            granularityUnit = unit;
            granularityStart = start;
            granularityEnd = end;
        }
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public Granularity getGranularity() {
        return granularity;
    }

    public Element getGranularityUnit() {
        return granularityUnit;
    }

    public int getGranularityStart() {
        return granularityStart;
    }

    public int getGranularityEnd() {
        return granularityEnd;
    }

    private void resetGranularity() {
        setGranularity(Granularity.CHARACTER, null, 0, 0);
    }

    public void markPendingCollapse(Element unit, int offset) {
        pendingCollapseUnit = unit;
        pendingCollapseOffset = offset;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public SelectionUnits.UnitOffset consumePendingCollapse() {
        if (pendingCollapseUnit == null) return null;
        SelectionUnits.UnitOffset pending = new SelectionUnits.UnitOffset(pendingCollapseUnit, pendingCollapseOffset);
        clearPendingCollapse();
        return pending;
    }

    private void clearPendingCollapse() {
        pendingCollapseUnit = null;
        pendingCollapseOffset = 0;
    }

    public Element getAnchorUnit() {
        return anchorUnit;
    }

    public Element getEndUnit() {
        return endUnit;
    }

    public int getAnchorOffset() {
        return anchorOffset;
    }

    public int getEndOffset() {
        return endOffset;
    }

    public boolean selectAll(Document document) {
        if (owner != null) owner.bumpSelectionCache();
        if (owner != null) owner.clearRichTextSelection();
        List<Element> units = SelectionUnits.enumerateUnits(document);
        if (units.isEmpty()) return false;
        Element first = units.get(0);
        Element last = units.get(units.size() - 1);
        anchorUnit = first;
        anchorOffset = 0;
        endUnit = last;
        endOffset = SelectionUnits.flattenedSelectableText(last).length();
        markDirty();
        return true;
    }

    public void selectUnit(Element unit) {
        if (unit == null) return;
        if (owner != null) owner.bumpSelectionCache();
        if (owner != null) owner.clearRichTextSelection();
        int length = SelectionUnits.flattenedSelectableText(unit).length();
        collapse(unit, 0);
        extendTo(unit, length);
    }

    public String getSelectedText(Document document) {
        if (anchorUnit == null || endUnit == null) return "";
        List<Element> units = SelectionUnits.enumerateUnits(document);
        int anchorIndex = units.indexOf(anchorUnit);
        int endIndex = units.indexOf(endUnit);
        if (anchorIndex < 0 || endIndex < 0) return "";
        int minIndex = Math.min(anchorIndex, endIndex);
        int maxIndex = Math.max(anchorIndex, endIndex);
        boolean reversed = anchorIndex > endIndex
                || (anchorIndex == endIndex && anchorOffset > endOffset);
        int startOffset = reversed ? endOffset : anchorOffset;
        int finalEndOffset = reversed ? anchorOffset : endOffset;

        if (minIndex == maxIndex) {
            String text = SelectionUnits.flattenedSelectableText(anchorUnit);
            int min = Math.max(0, Math.min(startOffset, finalEndOffset));
            int max = Math.min(text.length(), Math.max(startOffset, finalEndOffset));
            return min >= max ? "" : SelectionUnits.rawRangeForNormalizedRange(anchorUnit, min, max);
        }

        StringBuilder builder = new StringBuilder();
        String firstText = SelectionUnits.flattenedSelectableText(units.get(minIndex));
        if (startOffset < firstText.length()) {
            builder.append(SelectionUnits.rawRangeForNormalizedRange(units.get(minIndex), startOffset, firstText.length()));
        }
        for (int i = minIndex + 1; i <= maxIndex; i++) {
            String text = SelectionUnits.flattenedSelectableText(units.get(i));
            int take = i == maxIndex ? Math.min(finalEndOffset, text.length()) : text.length();
            if (take <= 0) continue;
            String piece = SelectionUnits.rawRangeForNormalizedRange(units.get(i), 0, take);
            if (piece.isEmpty()) continue;
            if (builder.length() > 0) builder.append('\n');
            builder.append(piece);
        }
        return builder.toString();
    }

    public int[] localRangeForUnit(Element unit) {
        if (unit == null || anchorUnit == null || endUnit == null) return null;
        List<Element> units = SelectionUnits.enumerateUnits(owner);
        int anchorIndex = units.indexOf(anchorUnit);
        int endIndex = units.indexOf(endUnit);
        if (anchorIndex < 0 || endIndex < 0) return null;
        int unitIndex = units.indexOf(unit);
        if (unitIndex < 0) return null;
        int minIndex = Math.min(anchorIndex, endIndex);
        int maxIndex = Math.max(anchorIndex, endIndex);
        if (unitIndex < minIndex || unitIndex > maxIndex) return null;

        int unitLength = SelectionUnits.flattenedSelectableText(unit).length();
        int start;
        int end;
        if (minIndex == maxIndex) {
            start = Math.min(anchorOffset, endOffset);
            end = Math.max(anchorOffset, endOffset);
        } else if (unitIndex == minIndex) {
            int boundary = anchorIndex < endIndex ? anchorOffset : endOffset;
            start = Math.min(boundary, unitLength);
            end = unitLength;
        } else if (unitIndex == maxIndex) {
            int boundary = anchorIndex > endIndex ? anchorOffset : endOffset;
            start = 0;
            end = Math.max(0, Math.min(boundary, unitLength));
        } else {
            start = 0;
            end = unitLength;
        }
        if (start >= end) return null;
        return new int[]{start, end};
    }

    public int unitIndex(Document document, Element unit) {
        if (document == null || unit == null) return -1;
        return SelectionUnits.enumerateUnits(document).indexOf(unit);
    }

    public boolean unitOrderedBefore(Document document, Element first, Element second) {
        if (first == null || second == null || first == second) return false;
        int a = unitIndex(document, first);
        int b = unitIndex(document, second);
        return a >= 0 && b >= 0 && a < b;
    }

    private void markDirty() {
        if (owner == null) return;
        owner.markDirty(Drawer.REPAINT);
    }

    public enum Granularity {CHARACTER, WORD, PARAGRAPH}
}
