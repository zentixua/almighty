/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.element.AbstractText;
import ua.zentix.almighty.web.element.EmbeddedFrame;
import ua.zentix.almighty.web.element.RichText;
import ua.zentix.almighty.web.layout.Box;
import ua.zentix.almighty.web.layout.Layout;
import ua.zentix.almighty.web.layout.TextFlowGeometry;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.parser.Color;
import ua.zentix.almighty.web.render.CommittedGeometry;
import ua.zentix.almighty.web.render.Drawer;
import ua.zentix.almighty.web.render.FontDrawer;
import ua.zentix.almighty.web.render.Graph;
import ua.zentix.almighty.web.render.PoseMatrices;
import ua.zentix.almighty.web.render.Rect;
import ua.zentix.almighty.web.style.Interaction;
import ua.zentix.almighty.web.style.Text;
import ua.zentix.almighty.web.util.TextMetrics;
import ua.zentix.almighty.web.event.Event;
import ua.zentix.almighty.web.event.MouseEvent;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;

import java.util.List;

public final class TextSelection {
    private static final int WORD_CLASS_SEPARATOR = 0;
    private static final int WORD_CLASS_WORD = 1;
    private static final int WORD_CLASS_PUNCTUATION = 2;
    private final Element owner;
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    private Position reusableLinePos;

    public TextSelection(Element owner) {
        this.owner = owner;
    }

    private static boolean isInsideSelection(DocumentSelection selection, SelectionUnits.UnitOffset hit) {
        int[] range = selection.localRangeForUnit(hit.unit());
        if (range == null) return false;
        return hit.offset() >= range[0] && hit.offset() <= range[1];
    }

    private static void extendWithGranularity(Document document, DocumentSelection selection,
                                              SelectionUnits.UnitOffset hit) {
        DocumentSelection.Granularity granularity = selection.getGranularity();
        Element anchorRangeUnit = selection.getGranularityUnit();
        if (granularity == DocumentSelection.Granularity.CHARACTER || anchorRangeUnit == null) {
            selection.extendTo(hit.unit(), hit.offset());
            return;
        }
        boolean draggingBackward = hit.unit() != anchorRangeUnit
                ? selection.unitOrderedBefore(document, hit.unit(), anchorRangeUnit)
                : hit.offset() < selection.getGranularityStart();
        int anchorBoundary = draggingBackward ? selection.getGranularityEnd() : selection.getGranularityStart();
        if (selection.getAnchorUnit() != anchorRangeUnit || selection.getAnchorOffset() != anchorBoundary) {
            selection.moveAnchorTo(anchorRangeUnit, anchorBoundary);
        }
        String text = SelectionUnits.flattenedSelectableText(hit.unit());
        int snapped = hit.offset();
        if (granularity == DocumentSelection.Granularity.WORD) {
            int[] word = wordRange(text, hit.offset());
            if (word != null) snapped = draggingBackward ? word[0] : word[1];
        } else {
            int[] paragraph = paragraphRange(text, hit.offset());
            if (paragraph != null) snapped = draggingBackward ? paragraph[0] : paragraph[1];
        }
        selection.extendTo(hit.unit(), snapped);
    }

    public static SelectionUnits.UnitOffset resolveUnitOffset(Element hit, double x, double y) {
        if (hit == null) return null;
        Element unit = SelectionUnits.resolveUnit(hit);
        if (unit == null) return null;
        double[] local = CommittedGeometry.toLocalPoint(unit, x, y);
        return new SelectionUnits.UnitOffset(unit, locateOffsetInUnit(unit, local[0], local[1]));
    }

    private static int locateOffsetInUnit(Element unit, double x, double y) {
        if (unit == null) return 0;
        String display = unit.getComputedStyle().display;
        if (Layout.isFlexDisplay(display) || Layout.isGridDisplay(display)) {
            return locateDirectLayoutText(unit, x, y);
        }
        if (SelectionUnits.paintsTextViaRuns(unit)) {
            return locateRuns(unit, x, y);
        }
        return locateLeaf(unit, x, y);
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private static int locateRuns(Element unit, double x, double y) {
        int objectHit = locateObjectHit(unit, x, y);
        if (objectHit >= 0) return objectHit;

        var lines = TextFlowGeometry.of(unit).lines();
        if (lines.isEmpty()) return 0;
        Position origin = Rect.of(unit).getContentPosition();
        double localX = x - origin.x + unit.scrollLeft;
        double localY = y - origin.y;
        TextFlowGeometry.Line chosen = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (var line : lines) {
            double distance = distanceFromInterval(localY, line.y(), line.y() + line.height());
            if (distance < bestDistance) {
                bestDistance = distance;
                chosen = line;
            }
        }
        if (chosen == null) return 0;
        int bestOffset = 0;
        double bestXDistance = Double.POSITIVE_INFINITY;
        for (var line : lines) {
            if (line.y() + line.height() <= chosen.y() || line.y() >= chosen.y() + chosen.height()) continue;
            double distance = distanceFromInterval(localX, line.x(), line.x() + line.width());
            if (distance >= bestXDistance) continue;
            bestXDistance = distance;
            int local = line.advances().offsetAt(localX - line.x());
            bestOffset = SelectionUnits.baseOffsetOfDescendant(unit, line.source()) + line.start() + local;
        }
        return Math.min(bestOffset, SelectionUnits.flattenedSelectableText(unit).length());
    }

    private static double distanceFromInterval(double value, double min, double max) {
        return Math.max(0, Math.max(min - value, value - max));
    }

    private static int locateObjectHit(Element unit, double x, double y) {
        if (unit == null) return -1;
        int[] hit = {-1};
        locateObjectHitRecursive(unit, unit, x, y, hit);
        return hit[0];
    }

    private static void locateObjectHitRecursive(Element unit, Element current, double x, double y, int[] hit) {
        if (hit[0] >= 0) return;
        for (Node child : current.getRenderChildNodes()) {
            if (hit[0] >= 0) return;
            if (!(child instanceof Element childElement)) continue;
            if (SelectionUnits.isAtomicObject(childElement)) {
                Element.DOMRect rect = childElement.getBoundingClientRect();
                if (rect != null && rect.width > 0 && rect.height > 0
                        && x >= rect.x && x <= rect.x + rect.width
                        && y >= rect.y && y <= rect.y + rect.height) {
                    hit[0] = SelectionUnits.baseOffsetOfDescendant(unit, childElement);
                    return;
                }
                continue;
            }
            if (childElement instanceof AbstractText) continue;
            locateObjectHitRecursive(unit, childElement, x, y, hit);
        }
    }

    private static int locateDirectLayoutText(Element unit, double x, double y) {
        TextFlowGeometry flow = TextFlowGeometry.of(unit);
        List<Layout.DirectTextLayout> layouts = flow.direct();
        if (layouts.isEmpty()) return 0;
        List<String> fragments = SelectionUnits.flexTextFragments(unit);
        String flattened = SelectionUnits.flattenedSelectableText(unit);

        Position origin = Position.forRender(unit);
        Box box = Box.of(unit);
        double originX = origin.x + box.getMarginLeft();
        double originY = origin.y + box.getMarginTop();
        int bestOffset = 0;
        double bestDistance = Double.MAX_VALUE;
        int fragmentIndex = 0;
        int accumulatedBase = 0;
        int directLineIndex = 0;
        for (Layout.DirectTextLayout layout : layouts) {
            if (layout == null || layout.text() == null) continue;
            int layoutLineBase = directLineIndex;
            if (layout.text().content != null) {
                directLineIndex += layout.lines().size();
            }
            Text text = layout.text();
            if (text == null || text.content == null || text.content.isEmpty()) continue;
            int base = accumulatedBase;
            if (fragmentIndex < fragments.size() && fragments.get(fragmentIndex).equals(text.content)) {
                accumulatedBase += text.content.length();
                fragmentIndex++;
            } else {
                fragmentIndex = fragments.size();
            }
            double px = originX + layout.position().x - unit.scrollLeft;
            double py = originY + layout.position().y - unit.scrollTop;
            List<String> lines = layout.lines();
            int[] starts = layout.lineStarts();
            for (int i = 0; i < lines.size(); i++) {
                TextFlowGeometry.DirectLine line = flow.directLines().get(layoutLineBase + i);
                double lineY = py + i * text.lineHeight;
                double distance = distanceFromInterval(y, lineY, lineY + text.lineHeight);
                if (distance > bestDistance) continue;
                bestDistance = distance;
                int local = line.advances().offsetAt(x - px);
                bestOffset = Math.min(base + line.start() + local, flattened.length());
            }
        }
        return bestOffset;
    }

    public static boolean isPositionOverSelectableText(Element unit, double x, double y) {
        if (unit == null) return false;
        String display = unit.getComputedStyle().display;
        if (Layout.isFlexDisplay(display) || Layout.isGridDisplay(display)) return overDirectLayoutText(unit, x, y);
        if (SelectionUnits.paintsTextViaRuns(unit)) return overRunsText(unit, x, y);
        return overLeafText(unit, x, y);
    }

    private static boolean overDirectLayoutText(Element unit, double x, double y) {
        Position origin = Position.forRender(unit);
        Box box = Box.of(unit);
        double ox = origin.x + box.getMarginLeft();
        double oy = origin.y + box.getMarginTop();
        TextFlowGeometry flow = TextFlowGeometry.of(unit);
        int directLineIndex = 0;
        for (Layout.DirectTextLayout layout : flow.direct()) {
            int layoutLineBase = directLineIndex;
            if (layout != null && layout.text() != null && layout.text().content != null) {
                directLineIndex += layout.lines().size();
            }
            if (layout == null || layout.text() == null || layout.position() == null) continue;
            Text text = layout.text();
            if (text.content == null || text.content.isEmpty()) continue;
            double px = ox + layout.position().x - unit.scrollLeft;
            double py = oy + layout.position().y - unit.scrollTop;

            for (int i = 0; i < layout.lines().size(); i++) {
                TextFlowGeometry.DirectLine line = flow.directLines().get(layoutLineBase + i);
                double lineY = py + i * text.lineHeight;
                if (y >= lineY && y < lineY + text.lineHeight
                        && x >= px && x <= px + line.width()) return true;
            }
        }
        return false;
    }

    private static boolean overRunsText(Element unit, double x, double y) {
        var lines = TextFlowGeometry.of(unit).lines();
        if (lines.isEmpty()) return false;
        Position origin = Rect.of(unit).getContentPosition();
        double localX = x - origin.x + unit.scrollLeft;
        double localY = y - origin.y;
        for (var line : lines) {
            if (localY >= line.y() && localY < line.y() + line.height()
                    && localX >= line.x() && localX <= line.x() + line.width()) return true;
        }
        return false;
    }

    private static boolean overLeafText(Element unit, double x, double y) {
        var lines = TextFlowGeometry.of(unit).leaf();
        if (lines.isEmpty()) return false;
        Position origin = Rect.of(unit).getContentPosition();
        double px = x - origin.x + unit.scrollLeft;
        double py = y - origin.y;
        for (var line : lines) {
            if (py >= line.y() && py < line.y() + line.height()
                    && px >= line.x() && px <= line.x() + line.width()) return true;
        }
        return false;
    }

    private static int locateLeaf(Element unit, double x, double y) {
        var lines = TextFlowGeometry.of(unit).leaf();
        if (lines.isEmpty()) return 0;
        Position origin = Rect.of(unit).getContentPosition();
        double py = y - origin.y;
        var chosen = lines.get(0);
        double nearest = Double.POSITIVE_INFINITY;
        for (var line : lines) {
            double distance = distanceFromInterval(py, line.y(), line.y() + line.height());
            if (distance >= nearest) continue;
            nearest = distance;
            chosen = line;
        }
        int offset = chosen.advances().offsetAt(x - origin.x + unit.scrollLeft - chosen.x());
        return chosen.start() + Math.min(offset, chosen.selectableLength());
    }

    public static int[] wordRange(String text, int offset) {
        if (text == null || text.isEmpty()) return null;
        int clamped = Math.max(0, Math.min(offset, text.length()));
        int anchor = -1;
        if (clamped > 0 && wordClassOf(text.charAt(clamped - 1)) != WORD_CLASS_SEPARATOR) {
            anchor = clamped - 1;
        } else if (clamped < text.length() && wordClassOf(text.charAt(clamped)) != WORD_CLASS_SEPARATOR) {
            anchor = clamped;
        }
        if (anchor < 0) return null;
        int wordClass = wordClassOf(text.charAt(anchor));
        int start = anchor;
        while (start > 0 && wordClassOf(text.charAt(start - 1)) == wordClass) start--;
        int end = anchor + 1;
        while (end < text.length() && wordClassOf(text.charAt(end)) == wordClass) end++;
        if (start >= end) return null;
        return new int[]{start, end};
    }

    public static int[] paragraphRange(String text, int offset) {
        if (text == null || text.isEmpty()) return null;
        int clamped = Math.max(0, Math.min(offset, text.length()));
        int start = clamped <= 0 ? 0 : text.lastIndexOf('\n', clamped - 1) + 1;
        int newline = text.indexOf('\n', clamped);
        int end = newline < 0 ? text.length() : newline;
        return new int[]{start, end};
    }

    private static int wordClassOf(char c) {
        if (Character.isWhitespace(c)) return WORD_CLASS_SEPARATOR;

        if (Character.isLetterOrDigit(c)) return WORD_CLASS_WORD;
        int type = Character.getType(c);

        if (type == Character.CONNECTOR_PUNCTUATION
                || type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK) {
            return WORD_CLASS_WORD;
        }
        return WORD_CLASS_PUNCTUATION;
    }

    private static boolean isInsideRichTextEditor(Element element) {
        for (Element e = element; e != null; e = e.parentElement) {
            if (e instanceof RichText) return true;
        }
        return false;
    }

    public void addEventListeners() {
        owner.addInternalEventListener("mousedown", event -> {
            if (!(event instanceof MouseEvent mouseEvent)) return;

            if (event.target != owner) return;
            handleMouseDown(mouseEvent);
        });

        owner.addInternalEventListener("mousemove", event -> {
            if (!(event instanceof MouseEvent mouseEvent)) return;
            if (event.target != owner) return;
            handleMouseMove(mouseEvent);
        });

        owner.addInternalEventListener("mouseup", event -> {
            if (owner.document == null) return;
            handleMouseUp(event);
        });
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private void handleMouseDown(MouseEvent event) {
        // The embedded document owns its selection. Resolving an iframe to an outer text
        // unit would move focus to BODY after MouseEvent had already focused the iframe,
        // leaving mouse forwarding intact but routing every key away from the web view.
        if (owner instanceof EmbeddedFrame) return;
        if (isInsideRichTextEditor(owner)) return;
        Document document = owner.document;
        if (document == null) return;

        if (event.button == 2) return;

        if (event.button == 1) {
            handleRightMouseDown(document, event);
            return;
        }

        if (event.button != 0) return;

        document.endTextDrag();
        SelectionUnits.UnitOffset hit = resolveUnitOffset(owner, event.clientX, event.clientY);
        DocumentSelection selection = document.getDocumentSelection();
        if (hit == null) {
            document.clearDocumentSelection();
            return;
        }

        if (Interaction.isUserSelectAll(owner)) {
            Element unit = hit.unit();
            selection.selectUnit(unit);
            selection.setSelecting(false);
            document.setFocusedElement(unit);
            return;
        }

        int clickCount = event.clickCount;
        if (clickCount >= 3) {

            Element unit = hit.unit();
            String text = SelectionUnits.flattenedSelectableText(unit);
            int[] paragraph = paragraphRange(text, hit.offset());
            if (paragraph != null && paragraph[0] < paragraph[1]) {
                selection.collapse(unit, paragraph[0]);
                selection.extendTo(unit, paragraph[1]);
                selection.setGranularity(DocumentSelection.Granularity.PARAGRAPH, unit, paragraph[0], paragraph[1]);
            } else {
                selection.collapse(unit, hit.offset());
            }
            selection.setSelecting(true);
            document.setFocusedElement(unit);
            return;
        }
        if (clickCount == 2) {
            Element unit = hit.unit();
            String text = SelectionUnits.flattenedSelectableText(unit);
            int[] word = wordRange(text, hit.offset());
            if (word != null) {
                selection.collapse(unit, word[0]);
                selection.extendTo(unit, word[1]);
                selection.setGranularity(DocumentSelection.Granularity.WORD, unit, word[0], word[1]);
            } else {
                selection.collapse(unit, hit.offset());
            }
            selection.setSelecting(true);
            document.setFocusedElement(unit);
            return;
        }

        if (event.shiftKey && selection.hasAnchor()) {
            selection.setGranularity(DocumentSelection.Granularity.CHARACTER, null, 0, 0);
            selection.extendTo(hit.unit(), hit.offset());
        } else if (clickCount == 1 && isInsideSelection(selection, hit)) {

            document.beginTextDrag(document.getDocumentSelectedText(), event.clientX, event.clientY);
            selection.markPendingCollapse(hit.unit(), hit.offset());
        } else {
            selection.collapse(hit.unit(), hit.offset());
        }
        selection.setSelecting(true);
        document.setFocusedElement(hit.unit());
    }

    private void handleRightMouseDown(Document document, MouseEvent event) {
        document.endTextDrag();
        DocumentSelection selection = document.getDocumentSelection();
        SelectionUnits.UnitOffset hit = resolveUnitOffset(owner, event.clientX, event.clientY);
        if (hit == null) {
            document.clearDocumentSelection();
            return;
        }
        if (isInsideSelection(selection, hit)) return;
        selection.collapse(hit.unit(), hit.offset());
    }

    private void handleMouseMove(MouseEvent event) {
        Document document = owner.document;
        if (isInsideRichTextEditor(owner)) return;
        if (document == null) return;

        if (event.activeElementRedirect) return;
        DocumentSelection selection = document.getDocumentSelection();
        if (!selection.isSelecting()) return;

        if (document.isTextDragPending()) {
            document.updateTextDrag(event.clientX, event.clientY);
            return;
        }

        SelectionUnits.UnitOffset hit = resolveUnitOffset(owner, event.clientX, event.clientY);
        if (hit == null) {
            return;
        }
        extendWithGranularity(document, selection, hit);
    }

    private void handleMouseUp(Event rawEvent) {
        Document document = owner.document;
        if (rawEvent instanceof MouseEvent mouseEvent) {
            if (mouseEvent.activeElementRedirect) return;
        }
        boolean dragging = document.isTextDragging();

        if (dragging && rawEvent.target == owner
                && rawEvent.target instanceof AbstractText input && input.canEditText()) {
            String draggedText = document.getDraggedText();
            if (draggedText != null && !draggedText.isEmpty()) {
                input.insertText(draggedText, "insertFromDrop");
            }
        }
        document.endTextDrag();
        DocumentSelection selection = document.getDocumentSelection();
        selection.setSelecting(false);

        SelectionUnits.UnitOffset pending = selection.consumePendingCollapse();
        if (pending != null && !dragging) {
            selection.collapse(pending.unit(), pending.offset());
        }
    }

    public boolean canSelectInnerText() {
        return SelectionUnits.resolveUnitContext(owner) != null;
    }

    public boolean hasInnerTextSelection() {
        SelectionUnits.UnitContext context = SelectionUnits.resolveUnitContext(owner);
        if (context == null) return false;
        return viewLocalRange(context) != null;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public String getSelectedInnerText() {
        SelectionUnits.UnitContext context = SelectionUnits.resolveUnitContext(owner);
        if (context == null) return "";
        int[] range = viewLocalRange(context);
        if (range == null) return "";

        return SelectionUnits.rawRangeForNormalizedRange(context.unit(),
                context.baseOffset() + range[0], context.baseOffset() + range[1]);
    }

    public void selectAllInnerText() {
        if (owner.document == null) return;
        SelectionUnits.UnitContext context = SelectionUnits.resolveUnitContext(owner);
        if (context == null) return;
        DocumentSelection selection = owner.document.getDocumentSelection();
        int start = context.baseOffset();
        selection.collapse(context.unit(), start);
        selection.extendTo(context.unit(), start + context.text().length());
        owner.addDirtyFlags(Drawer.REPAINT);
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public void clearTextSelection() {
        if (owner.document == null) return;
        SelectionUnits.UnitContext context = SelectionUnits.resolveUnitContext(owner);
        if (context == null) return;
        DocumentSelection selection = owner.document.getDocumentSelection();

        if (selection.getAnchorUnit() != context.unit() && selection.getEndUnit() != context.unit()) {
            return;
        }
        selection.clear();
        owner.addDirtyFlags(Drawer.REPAINT);
    }

    private int[] viewLocalRange(SelectionUnits.UnitContext context) {
        if (owner.document == null) return null;
        int[] unitRange = owner.document.resolveUnitSelectionRange(context.unit());
        if (unitRange == null) return null;
        int start = Math.max(unitRange[0] - context.baseOffset(), 0);
        int end = Math.min(unitRange[1] - context.baseOffset(), context.text().length());
        if (start >= end) return null;
        return new int[]{start, end};
    }

    public void drawInnerTextSelection(PoseStack poseStack, Rect rectRenderer) {
        if (owner == null || owner.document == null) return;

        if (!owner.document.hasAnyActiveSelection()) return;
        if (SelectionUnits.paintsTextViaRuns(owner)) return;
        SelectionUnits.UnitContext context = SelectionUnits.resolveUnitContext(owner);
        if (context == null) return;
        int[] range = viewLocalRange(context);
        if (range == null) return;
        Position origin = rectRenderer.getContentPosition();
        for (var line : TextFlowGeometry.of(owner).leaf()) {
            int lo = Math.max(range[0], line.start());
            int hi = Math.min(range[1], line.start() + line.selectableLength());
            if (lo >= hi) continue;
            double x = origin.x + line.x() - owner.scrollLeft;
            double y = origin.y + line.y();
            Graph.drawFillRect(PoseMatrices.of(poseStack),
                    (float) (x + line.advances().xAt(lo - line.start())), (float) y,
                    (float) (x + line.advances().xAt(hi - line.start())), (float) (y + line.height()),
                    Text.getSelectionColor(owner));
        }
    }

    public void drawInnerText(PoseStack poseStack, Rect rectRenderer) {
        if (owner == null || owner.document == null) return;
        var lines = TextFlowGeometry.of(owner).leaf();
        if (lines.isEmpty()) return;
        Position origin = rectRenderer.getContentPosition();
        Color color = new Color(Text.getFontColor(owner));
        if (reusableLinePos == null) reusableLinePos = new Position(0, 0);
        for (var line : lines) {
            Text text = TextMetrics.cloneTextForSegment(line.text(), line.content(), Color.BLACK);
            text.color = color;
            reusableLinePos.x = origin.x + line.x() - owner.scrollLeft;
            reusableLinePos.y = origin.y + line.y();
            FontDrawer.drawFont(poseStack, text, reusableLinePos);
        }
    }

}
