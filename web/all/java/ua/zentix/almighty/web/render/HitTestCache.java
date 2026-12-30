/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.ScrollLayout;
import ua.zentix.almighty.web.layout.Size;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;

public final class HitTestCache {
    private final Document owner;
    private final ArrayList<Entry> entries = new ArrayList<>();
    private boolean dirty = true;

    public HitTestCache(Document owner) {
        this.owner = owner;
    }

    /**
     * Whether the entry list still holds the front-to-back order its indices describe.
     */
    private static boolean isFrontToBack(List<Entry> ordered) {
        int previous = Integer.MAX_VALUE;
        for (int i = 0; i < ordered.size(); i++) {
            int current = ordered.get(i).paintIndex();
            if (current > previous) return false;
            previous = current;
        }
        return true;
    }

    private static AABB resolveVisualBounds(Element element, Bounds bounds) {
        return CommittedGeometry.transformedBounds(element, bounds.x(), bounds.y(), bounds.width(), bounds.height());
    }

    private static Bounds resolveCommittedBounds(Element element, Map<Element, Bounds> boundsCache) {
        if (element == null) return Bounds.EMPTY;
        Bounds cached = boundsCache.get(element);
        if (cached != null) return cached;
        var box = CommittedGeometry.hitBox(element);
        if (box == null) return Bounds.EMPTY;
        Bounds bounds = new Bounds(box.x(), box.y(), box.width(), box.height());
        boundsCache.put(element, bounds);
        return bounds;
    }

    private static Bounds resolveCommittedClipBounds(ClipContext clipContext, Map<Element, Bounds> boundsCache) {
        if (clipContext.isEmpty()) return null;
        if (clipContext.computedVersion == clipContext.version) return clipContext.result;
        Bounds effective = null;
        for (Element clipElement : clipContext.stack) {
            var clip = CommittedGeometry.overflowClip(clipElement);
            if (clip == null) return memoClip(clipContext, Bounds.EMPTY);
            Bounds clipBounds = new Bounds(clip.x(), clip.y(), clip.width(), clip.height());
            if (clipBounds.isEmpty()) return memoClip(clipContext, Bounds.EMPTY);
            effective = effective == null ? clipBounds : effective.intersection(clipBounds);
            if (effective.isEmpty()) return memoClip(clipContext, Bounds.EMPTY);
        }
        return memoClip(clipContext, effective);
    }

    private static Bounds memoClip(ClipContext clipContext, Bounds result) {
        clipContext.computedVersion = clipContext.version;
        clipContext.result = result;
        return result;
    }

    private static void appendScrollbarEntries(Element element,
                                               ClipContext clipContext,
                                               Map<Element, Bounds> boundsCache,
                                               List<Entry> output,
                                               int paintIndex) {
        if (element == null || output == null || !element.isPointerEnabled || !element.isVisible) return;
        Rect rect = CommittedGeometry.committedRect(element);
        if (rect == null) return;
        Position position = rect.getBodyRectPosition();
        Size size = rect.getBodyRectSize();
        var metrics = ScrollLayout.metrics(element);
        double vertical = metrics.verticalGutter();
        double horizontal = metrics.horizontalGutter();
        Bounds clip = resolveCommittedClipBounds(clipContext, boundsCache);
        if (clip != null && clip.isEmpty()) return;
        if (metrics.vertical() && vertical > 0) {
            Bounds bounds = new Bounds(
                    position.x + size.width() - vertical,
                    position.y,
                    vertical,
                    Math.max(0, size.height() - horizontal)
            );
            if (bounds.isValid())
                output.add(new Entry(element, bounds, clip, resolveVisualBounds(element, bounds), paintIndex));
        }
        if (metrics.horizontal() && horizontal > 0) {
            Bounds bounds = new Bounds(
                    position.x,
                    position.y + size.height() - horizontal,
                    Math.max(0, size.width() - vertical),
                    horizontal
            );
            if (bounds.isValid())
                output.add(new Entry(element, bounds, clip, resolveVisualBounds(element, bounds), paintIndex));
        }
    }

    private static List<Element> minimizeRoots(Set<Element> roots) {
        ArrayList<Element> sorted = new ArrayList<>(roots);
        sorted.sort(Comparator.comparingInt(Element::getDepth));

        ArrayList<Element> result = new ArrayList<>();
        for (Element root : sorted) {
            if (root == null || !root.isConnected()) continue;
            boolean covered = false;
            for (int i = 0; i < result.size(); i++) {
                if (RenderNode.isSameOrDescendant(root, result.get(i))) {
                    covered = true;
                    break;
                }
            }
            if (!covered) result.add(root);
        }
        return result;
    }

    private static boolean isInAnyRoot(Element element, List<Element> roots) {
        if (element == null || roots == null || roots.isEmpty()) return false;
        for (int i = 0; i < roots.size(); i++) {
            if (RenderNode.isSameOrDescendant(element, roots.get(i))) return true;
        }
        return false;
    }

    public void markDirty() {
        dirty = true;
    }

    public void clear() {
        entries.clear();
        dirty = true;
    }

    public void rebuild(List<RenderNode> paintOrder) {
        entries.clear();
        dirty = false;
        if (owner == null || owner.body == null || paintOrder == null || paintOrder.isEmpty()) return;

        ClipContext clipContext = new ClipContext();
        Map<Element, Bounds> boundsCache = new IdentityHashMap<>();
        Set<Element> seenElements = Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = paintOrder.size() - 1; i >= 0; i--) {
            RenderNode node = paintOrder.get(i);
            if (node instanceof RenderNode.ScrollbarNode scrollbarNode) {
                appendScrollbarEntries(scrollbarNode.target(), clipContext, boundsCache, entries, i);
                continue;
            }
            if (node instanceof RenderNode.MaskPopNode popNode) {
                Element target = popNode.target();
                if (target != null) {
                    clipContext.push(target);
                }
                continue;
            }
            if (node instanceof RenderNode.MaskPushNode pushNode) {
                if (!clipContext.isEmpty() && clipContext.peek() == pushNode.target()) {
                    clipContext.pop();
                }
                continue;
            }
            if (!(node instanceof RenderNode.ElementPhaseNode phaseNode)) continue;

            if (phaseNode.phase() == Base.RenderPhase.OUTLINE) continue;
            Element element = phaseNode.target();
            if (element == null || element.document != owner) continue;
            if (!seenElements.add(element)) continue;
            if (!element.isVisible || !element.isPointerEnabled) continue;

            Bounds bounds = resolveCommittedBounds(element, boundsCache);
            if (!bounds.isValid()) continue;
            Bounds clip = resolveCommittedClipBounds(clipContext, boundsCache);
            if (clip != null && clip.isEmpty()) continue;
            entries.add(new Entry(element, bounds, clip, resolveVisualBounds(element, bounds), i));
        }
    }

    public void updateSubtrees(List<RenderNode> paintOrder, Set<Element> dirtyRoots) {
        if (dirty || dirtyRoots == null || dirtyRoots.isEmpty()) {
            if (dirty) rebuild(paintOrder);
            return;
        }
        if (paintOrder == null || paintOrder.isEmpty()) {
            clear();
            return;
        }

        List<Element> roots = minimizeRoots(dirtyRoots);
        if (roots.isEmpty()) return;
        removeEntriesForRoots(roots);

        ClipContext clipContext = new ClipContext();
        Map<Element, Bounds> boundsCache = new IdentityHashMap<>();
        Set<Element> seenElements = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayList<Entry> rebuilt = new ArrayList<>();
        for (int i = paintOrder.size() - 1; i >= 0; i--) {
            RenderNode node = paintOrder.get(i);
            if (node instanceof RenderNode.ScrollbarNode scrollbarNode) {
                Element target = scrollbarNode.target();
                if (isInAnyRoot(target, roots)) {
                    appendScrollbarEntries(target, clipContext, boundsCache, rebuilt, i);
                }
                continue;
            }
            if (node instanceof RenderNode.MaskPopNode popNode) {
                Element target = popNode.target();
                if (target != null) {
                    clipContext.push(target);
                }
                continue;
            }
            if (node instanceof RenderNode.MaskPushNode pushNode) {
                if (!clipContext.isEmpty() && clipContext.peek() == pushNode.target()) {
                    clipContext.pop();
                }
                continue;
            }
            if (!(node instanceof RenderNode.ElementPhaseNode phaseNode)) continue;

            if (phaseNode.phase() == Base.RenderPhase.OUTLINE) continue;
            Element element = phaseNode.target();
            if (element == null || element.document != owner) continue;
            if (!isInAnyRoot(element, roots)) continue;
            if (!seenElements.add(element)) continue;
            if (!element.isVisible || !element.isPointerEnabled) continue;

            Bounds bounds = resolveCommittedBounds(element, boundsCache);
            if (!bounds.isValid()) continue;
            Bounds clip = resolveCommittedClipBounds(clipContext, boundsCache);
            if (clip != null && clip.isEmpty()) continue;
            rebuilt.add(new Entry(element, bounds, clip, resolveVisualBounds(element, bounds), i));
        }
        if (rebuilt.isEmpty()) return;
        if (!isFrontToBack(entries)) {

            rebuild(paintOrder);
            return;
        }
        mergeByPaintIndex(rebuilt);
    }

    private void mergeByPaintIndex(List<Entry> rebuilt) {
        ArrayList<Entry> merged = new ArrayList<>(entries.size() + rebuilt.size());
        int existing = 0;
        int pending = 0;
        while (existing < entries.size() || pending < rebuilt.size()) {
            if (pending >= rebuilt.size()) {
                merged.add(entries.get(existing++));
            } else if (existing >= entries.size()) {
                merged.add(rebuilt.get(pending++));
            } else if (entries.get(existing).paintIndex() >= rebuilt.get(pending).paintIndex()) {
                merged.add(entries.get(existing++));
            } else {
                merged.add(rebuilt.get(pending++));
            }
        }
        entries.clear();
        entries.addAll(merged);
    }

    public Element hitTest(Position cursorPosition, List<RenderNode> paintOrder) {
        if (cursorPosition == null) return null;
        if (dirty) {
            rebuild(paintOrder);
        }
        double x = cursorPosition.x;
        double y = cursorPosition.y;
        for (Entry entry : entries) {

            if (entry.visual != null) {
                if (x < entry.visual.x() || x > entry.visual.maxX()
                        || y < entry.visual.y() || y > entry.visual.maxY()) {
                    continue;
                }
                double[] local = CommittedGeometry.toLocalPoint(entry.element, x, y);
                if (!entry.bounds.contains(local[0], local[1])) continue;
            } else if (!entry.bounds.contains(x, y)) {
                continue;
            }

            if (entry.clip != null && !entry.clip.contains(x, y)) continue;
            return entry.element;
        }
        return null;
    }

    private void removeEntriesForRoots(List<Element> roots) {
        for (Iterator<Entry> iterator = entries.iterator(); iterator.hasNext(); ) {
            Entry entry = iterator.next();
            if (isInAnyRoot(entry.element, roots)) {
                iterator.remove();
            }
        }
    }

    private static final class ClipContext {
        final ArrayDeque<Element> stack = new ArrayDeque<>();
        long version = 0;
        long computedVersion = -1;
        Bounds result = null;

        void push(Element element) {
            stack.push(element);
            version++;
        }

        void pop() {
            stack.pop();
            version++;
        }

        boolean isEmpty() {
            return stack.isEmpty();
        }

        Element peek() {
            return stack.peek();
        }
    }

    private record Entry(Element element, Bounds bounds, Bounds clip, AABB visual, int paintIndex) {
    }

    private record Bounds(double x, double y, double width, double height) {
        private static final Bounds EMPTY = new Bounds(0, 0, -1, -1);

        private boolean isValid() {
            return width >= 0 && height >= 0;
        }

        private boolean isEmpty() {
            return width <= 0 || height <= 0;
        }

        private Bounds intersection(Bounds other) {
            if (other == null) return this;
            double left = Math.max(x, other.x);
            double top = Math.max(y, other.y);
            double right = Math.min(x + width, other.x + other.width);
            double bottom = Math.min(y + height, other.y + other.height);
            return new Bounds(left, top, Math.max(0, right - left), Math.max(0, bottom - top));
        }

        private boolean contains(Position position) {
            return contains(position.x, position.y);
        }

        private boolean contains(double pointX, double pointY) {
            return pointX >= x && pointX <= x + width
                    && pointY >= y && pointY <= y + height;
        }
    }
}
