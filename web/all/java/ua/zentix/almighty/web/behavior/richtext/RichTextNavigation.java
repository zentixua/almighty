/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior.richtext;

import ua.zentix.almighty.web.behavior.SelectionUnits;
import ua.zentix.almighty.web.element.AbstractText;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.layout.TextFlowGeometry;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.render.Rect;
import ua.zentix.almighty.web.style.Text;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class RichTextNavigation {
    public static List<VisualLine> linesOf(Element unit) {
        List<VisualLine> result = new ArrayList<>();
        if (unit == null) return result;
        var flow = TextFlowGeometry.of(unit);
        var lines = flow.lines();
        List<RunSegment> objectRows = new ArrayList<>();
        collectObjectSegments(unit, unit, objectRows);
        if (lines.isEmpty() && flow.leaf().isEmpty() && objectRows.isEmpty()) return result;

        Position origin = Rect.of(unit).getContentPosition();
        List<RunSegment> rows = new ArrayList<>();
        for (var line : lines) {
            int start = SelectionUnits.baseOffsetOfDescendant(unit, line.source()) + line.start();
            rows.add(new RunSegment(line.run().text(), line.content(), start,
                    origin.x + line.x() - unit.scrollLeft, origin.y + line.y(), line.width(), line.advances()));
        }
        for (var line : flow.leaf()) {
            rows.add(new RunSegment(line.text(), line.content(), line.start(),
                    origin.x + line.x() - unit.scrollLeft, origin.y + line.y(), line.width(), line.advances()));
        }
        rows.sort(Comparator.comparingDouble(RunSegment::y0).thenComparingDouble(RunSegment::x0));
        for (int i = 0; i < rows.size(); i++) {
            RunSegment first = rows.get(i);
            List<RunSegment> group = new ArrayList<>();
            group.add(first);
            int startNorm = first.startNorm();
            int endNorm = first.startNorm() + first.content().length();
            double y0 = first.y0();
            double lineHeight = first.text().lineHeight;
            int j = i + 1;
            while (j < rows.size()) {
                RunSegment next = rows.get(j);
                if (Math.abs(y0 - next.y0()) > lineHeight * 0.5) break;
                group.add(next);
                startNorm = Math.min(startNorm, next.startNorm());
                endNorm = Math.max(endNorm, next.startNorm() + next.content().length());
                j++;
            }
            group.sort(Comparator.comparingDouble(RunSegment::x0));
            result.add(new VisualLine(startNorm, endNorm, y0, lineHeight, group));
            i = j - 1;
        }

        for (RunSegment object : objectRows) {
            int targetIndex = -1;
            for (int i = 0; i < result.size(); i++) {
                VisualLine line = result.get(i);
                if (object.startNorm() >= line.startNorm() && object.startNorm() <= line.endNorm()) {
                    targetIndex = i;
                    break;
                }
            }
            if (targetIndex < 0) {
                result.add(new VisualLine(object.startNorm(), object.startNorm() + 1,
                        object.y0(), object.text().lineHeight, List.of(object)));
                continue;
            }
            VisualLine line = result.get(targetIndex);
            List<RunSegment> merged = new ArrayList<>(line.segments());
            merged.add(object);
            merged.sort(Comparator.comparingDouble(RunSegment::x0));
            int startNorm = Math.min(line.startNorm(), object.startNorm());
            int endNorm = Math.max(line.endNorm(), object.startNorm() + 1);
            result.set(targetIndex, new VisualLine(startNorm, endNorm, line.y0(), line.lineHeight(), merged));
        }
        return result;
    }

    public static VisualLine locateLine(Element unit, int normOffset) {
        List<VisualLine> lines = linesOf(unit);
        if (lines.isEmpty()) return null;
        for (VisualLine line : lines) {
            if (normOffset >= line.startNorm() && normOffset <= line.endNorm()) {
                return line;
            }
        }
        VisualLine best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (VisualLine line : lines) {
            int distance;
            if (normOffset < line.startNorm()) {
                distance = line.startNorm() - normOffset;
            } else {
                distance = normOffset - line.endNorm();
            }
            if (distance < bestDistance) {
                bestDistance = distance;
                best = line;
            }
        }
        return best;
    }

    public static int lineStartOffset(Element unit, int normOffset) {
        VisualLine line = locateLine(unit, normOffset);
        return line == null ? 0 : line.startNorm();
    }

    public static int lineEndOffset(Element unit, int normOffset) {
        VisualLine line = locateLine(unit, normOffset);
        return line == null ? normOffset : line.endNorm();
    }

    public static int lineMoveOffset(Element unit, int normOffset, int delta) {
        if (delta == 0) return normOffset;
        List<VisualLine> lines = linesOf(unit);
        if (lines.isEmpty()) return normOffset;
        int current = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (normOffset >= lines.get(i).startNorm() && normOffset <= lines.get(i).endNorm()) {
                current = i;
                break;
            }
        }
        if (current < 0) {
            VisualLine nearest = locateLine(unit, normOffset);
            current = nearest == null ? 0 : lines.indexOf(nearest);
        }
        int target = Math.max(0, Math.min(current + delta, lines.size() - 1));
        if (target == current) return normOffset;
        return lines.get(target).offsetForX(lines.get(current).xForOffset(normOffset));
    }

    public static Caret caretPosition(Element unit, int normOffset) {
        VisualLine line = locateLine(unit, normOffset);
        if (line == null) {
            return new Caret(0, 0, Size.DEFAULT_LINE_HEIGHT);
        }
        return new Caret(line.xForOffset(normOffset), line.y0(), line.lineHeight());
    }

    private static void collectObjectSegments(Element unit, Element current, List<RunSegment> out) {
        for (Node child : current.getRenderChildNodes()) {
            if (!(child instanceof Element childElement)) continue;
            if (SelectionUnits.isAtomicObject(childElement)) {
                Element.DOMRect rect = childElement.getBoundingClientRect();
                double x0 = rect != null ? rect.x : 0;
                double y0 = rect != null ? rect.y : 0;
                double width = rect != null && rect.width > 0 ? rect.width : 0;
                int startNorm = SelectionUnits.baseOffsetOfDescendant(unit, childElement);
                out.add(new RunSegment(Text.of(unit), "", startNorm, x0, y0, width));
                continue;
            }
            if (childElement instanceof AbstractText) continue;
            if (SelectionUnits.isLineBreak(childElement)) continue;
            collectObjectSegments(unit, childElement, out);
        }
    }

    public record RunSegment(Text text, String content, int startNorm, double x0, double y0, double width,
                             TextFlowGeometry.Advances advances) {
        public RunSegment(Text text, String content, int startNorm, double x0, double y0, double width) {
            this(text, content, startNorm, x0, y0, width, null);
        }
    }

    public record VisualLine(int startNorm, int endNorm, double y0, double lineHeight,
                             List<RunSegment> segments) {

        public double xForOffset(int normOffset) {
            double x = 0;
            for (RunSegment segment : segments) {
                int segmentEnd = segment.startNorm() + segment.content().length();
                if (segment.content().isEmpty()) {
                    segmentEnd = segment.startNorm() + 1;
                }
                if (normOffset <= segment.startNorm()) {
                    break;
                }
                if (normOffset >= segmentEnd) {
                    x += segment.width();
                    continue;
                }
                if (segment.content().isEmpty()) {
                    break;
                }
                x += segment.advances().xAt(normOffset - segment.startNorm());
                break;
            }
            return segments.isEmpty() ? 0 : segments.get(0).x0() + x;
        }

        public int offsetForX(double x) {
            if (segments.isEmpty()) return startNorm;
            double x0 = segments.get(0).x0();
            double relative = x - x0;
            double acc = 0;
            for (RunSegment segment : segments) {
                if (segment.content().isEmpty()) {
                    if (relative <= acc + segment.width()) {
                        return segment.startNorm();
                    }
                    acc += segment.width();
                    continue;
                }
                double segmentWidth = segment.width();
                if (relative <= acc + segmentWidth) {
                    return segment.startNorm() + segment.advances().offsetAt(relative - acc);
                }
                acc += segmentWidth;
            }
            return endNorm;
        }
    }

    public record Caret(double x, double y, double lineHeight) {
    }
}
