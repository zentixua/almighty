/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.layout;

import ua.zentix.almighty.web.element.AbstractText;
import ua.zentix.almighty.web.render.*;

import ua.zentix.almighty.web.ApricityUI;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.style.Interaction;
import ua.zentix.almighty.web.spi.AuiServices;
import org.joml.Matrix4f;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;


public final class LayoutCommit {

    private static final ArrayDeque<Set<Element>> VISITED_POOL = new ArrayDeque<>();

    private static final String SLICE_INITIAL_COMMIT_PROPERTY = "almighty.layout.sliceInitialCommit";

    private static final String INITIAL_COMMIT_SLICE_MS_PROPERTY = "almighty.layout.initialCommitSliceMs";
    private static final double DEFAULT_INITIAL_COMMIT_SLICE_MS = 16.0d;
    private static final double[] SHIFT_SCRATCH = new double[2];
    private static final Matrix4f IDENTITY = new Matrix4f();
    private static Set<Element> obtainVisited() {
        Set<Element> set = VISITED_POOL.poll();
        return set != null ? set : Collections.newSetFromMap(new IdentityHashMap<>());
    }

    private static void releaseVisited(Set<Element> set) {
        set.clear();
        if (VISITED_POOL.size() < 4) VISITED_POOL.push(set);
    }

    public static void commit(Document document) {
        commit(document, RenderBatchStats.FullCommitReason.EXPLICIT);
    }

    public static void commit(Document document, RenderBatchStats.FullCommitReason reason) {
        if (document == null || !document.isActive()) return;
        List<RenderNode> paintList = document.getPaintList();
        if (paintList == null || paintList.isEmpty()) return;

        if (document.getLayout().isInitialCommitSlicing() && document.getLayout().needsInitialFullCommit()) {
            if (isInitialCommitSlicingEnabled()) {
                LayoutLifecycle.InitialCommitSlice slice = document.getLayout().getInitialCommitSlice();
                if (!slice.advancedThisFrame) {
                    commitInitialSlice(document, initialCommitSliceBudgetNs());
                }
                return;
            }

            document.getLayout().endInitialCommitSlice();
        }
        commitFull(document, paintList, reason);
    }

    /**
     * Completes the current generation's geometry synchronously, discarding any running slice.
     * Used by paths that must answer from complete geometry immediately (hit testing).
     */
    public static void commitNow(Document document, RenderBatchStats.FullCommitReason reason) {
        if (document == null || !document.isActive()) return;
        List<RenderNode> paintList = document.getPaintList();
        if (paintList == null || paintList.isEmpty()) return;
        if (document.getLayout().isInitialCommitSlicing()) document.getLayout().endInitialCommitSlice();
        commitFull(document, paintList, reason);
        document.markHitTestDirtyAll();
    }

    public static boolean isInitialCommitSlicingEnabled() {
        String raw = System.getProperty(SLICE_INITIAL_COMMIT_PROPERTY);
        if (raw != null) return !"false".equalsIgnoreCase(raw.trim());
        try {
            return AuiServices.config().initialCommitSliceEnabled();
        } catch (RuntimeException | LinkageError unavailableConfig) {
            return true;
        }
    }

    public static long initialCommitSliceBudgetNs() {
        String raw = System.getProperty(INITIAL_COMMIT_SLICE_MS_PROPERTY);
        double ms = Double.NaN;
        if (raw != null && !raw.isBlank()) {
            try {
                ms = Double.parseDouble(raw.trim());
            } catch (NumberFormatException ignored) {
            }
        } else {
            ms = configuredInitialCommitSliceMs();
        }
        if (!Double.isFinite(ms) || ms <= 0.0d) ms = DEFAULT_INITIAL_COMMIT_SLICE_MS;
        return (long) (ms * 1_000_000.0d);
    }

    private static double configuredInitialCommitSliceMs() {
        try {
            return AuiServices.config().initialCommitSliceMs();
        } catch (RuntimeException | LinkageError unavailableConfig) {
            return DEFAULT_INITIAL_COMMIT_SLICE_MS;
        }
    }

    public static void beginInitialCommitFrame(Document document) {
        if (document == null) return;
        LayoutLifecycle.InitialCommitSlice slice = document.getLayout().getInitialCommitSlice();
        if (slice != null) slice.advancedThisFrame = false;
    }

    public static boolean advanceInitialCommitForRender(Document document) {
        if (document == null || !document.isActive()) return false;
        if (!document.getLayout().needsInitialFullCommit()) return false;
        if (!isInitialCommitSlicingEnabled()) return false;
        LayoutLifecycle.InitialCommitSlice slice = document.getLayout().getInitialCommitSlice();
        if (slice == null || !slice.advancedThisFrame) {
            commitInitialSlice(document, initialCommitSliceBudgetNs());
        }
        return document.getLayout().needsInitialFullCommit();
    }

    public static boolean commitInitialSlice(Document document, long budgetNs) {
        if (document == null || !document.isActive()) return true;
        // Include target construction, dependency validation and scrollbar tail work.
        long sliceStartNs = System.nanoTime();
        var opening = document.activePageOpenTiming();
        LayoutLifecycle lifecycle = document.getLayout();
        if (!lifecycle.needsInitialFullCommit()) {
            lifecycle.endInitialCommitSlice();
            return true;
        }
        LayoutLifecycle.InitialCommitSlice slice = lifecycle.getInitialCommitSlice();
        if (slice != null && (slice.generation != document.getRefreshGeneration()
                || slice.paintListRevision != lifecycle.getPaintListRevision())) {
            lifecycle.endInitialCommitSlice();
            slice = null;
        }
        if (slice == null) {
            slice = lifecycle.beginInitialCommitSlice();
            RenderBatchStats.recordFullLayoutCommit(RenderBatchStats.FullCommitReason.INITIAL);
        }
        slice.advancedThisFrame = true;
        if (slice.gutterChanged) {
            slice.gutterChanged = false;
            slice.cursor = 0;
            slice.scrollCursor = 0;
            slice.textCursor = 0;
        }
        RectFrameCache.begin();
        TransformFrameCache.begin();
        RectFrameCache.disableCommittedFallback();
        TransformFrameCache.disableCommittedFallback();
        LayoutMeasureCache.begin();
        try (var ignored = slice.scrollPass.enter()) {
            while (slice.cursor < slice.targets.size()) {
                int index = slice.cursor++;
                Element target = slice.targets.get(index);
                commitElement(target);
                slice.displayed[index] = Interaction.isDisplayed(target);
                slice.rectDependencies[index] = target.getLayout().rectDependency(document);
                slice.transformDependencies[index] = target.getLayout().transformDependency(document);
                if (System.nanoTime() - sliceStartNs >= Math.max(0L, budgetNs)) return false;
            }
            // Do not inspect overflow until each element has completed its first geometry pass.
            for (int i = 0; i < slice.targets.size(); i++) {
                Element target = slice.targets.get(i);
                boolean displayed = Interaction.isDisplayed(target);
                if (target.document != document || displayed != slice.displayed[i]
                        || slice.rectDependencies[i] != target.getLayout().rectDependency(document)
                        || slice.transformDependencies[i] != target.getLayout().transformDependency(document)
                        || (displayed && !target.getLayout().hasCommittedRect(slice.rectDependencies[i]))) {
                    slice.cursor = 0;
                    slice.scrollCursor = 0;
                    slice.textCursor = 0;
                    return false;
                }
            }
            if (slice.paintListRevision != lifecycle.getPaintListRevision()) return false;
            if (slice.scrollers == null) slice.scrollers = ScrollLayout.candidates(slice.targets, element -> true);
            while (slice.scrollPrepareCursor < slice.scrollers.size()) {
                slice.gutterChanged |= ScrollLayout.begin(slice.scrollers.get(slice.scrollPrepareCursor++));
            }
            while (slice.scrollCursor < slice.scrollers.size()) {
                Element target = slice.scrollers.get(slice.scrollCursor++);
                slice.gutterChanged |= ScrollLayout.measure(target);
                if (slice.gutterChanged) return false; // resume with a new geometry pass
                if (System.nanoTime() - sliceStartNs >= Math.max(0L, budgetNs)) return false;
            }

            // Scrollbar visibility can change the gutter, invalidating the scroller and
            // descendants after their first geometry pass. Do not release the paint gate
            // until that geometry has been rebuilt against the committed metrics.
            for (int i = 0; i < slice.targets.size(); i++) {
                Element target = slice.targets.get(i);
                boolean displayed = Interaction.isDisplayed(target);
                if (displayed && !target.getLayout().hasCommittedRect(target.getLayout().rectDependency(document))) {
                    slice.cursor = 0;
                    slice.scrollCursor = 0;
                    slice.textCursor = 0;
                    return false;
                }
            }
            while (slice.textCursor < slice.targets.size()) {
                prepareTextGeometry(slice.targets.get(slice.textCursor++));
                if (System.nanoTime() - sliceStartNs >= Math.max(0L, budgetNs)) return false;
            }
            slice.scrollPass.publish();
            boolean firstLayout = lifecycle.markFirstLayoutCommitForTiming();
            if (firstLayout) {
                ApricityUI.LOGGER.debug("[AUI Layout] first commit path={} generation={} elements={} total={}ms",
                        document.getPath(), document.getRefreshGeneration(), slice.targets.size(),
                        (System.nanoTime() - slice.startNs) / 1_000_000L);
            }
            document.markHitTestDirtyAll();
            lifecycle.endInitialCommitSlice();
            return true;
        } finally {
            LayoutMeasureCache.end();
            TransformFrameCache.enableCommittedFallback();
            RectFrameCache.enableCommittedFallback();
            TransformFrameCache.end();
            RectFrameCache.end();
            if (opening != null) {
                opening.initialLayoutCursor(slice.cursor);
                opening.layoutWork(System.nanoTime() - sliceStartNs, true);
            }
        }
    }

    private static void commitFull(Document document, List<RenderNode> paintList, RenderBatchStats.FullCommitReason reason) {
        boolean firstLayout = document.getLayout().markFirstLayoutCommitForTiming();
        RenderBatchStats.FullCommitReason actualReason = firstLayout ? RenderBatchStats.FullCommitReason.INITIAL : reason;
        RenderBatchStats.recordFullLayoutCommit(actualReason);
        // Opt-in diagnostics; normal frames neither log nor measure this path.
        boolean trace = Boolean.getBoolean("almighty.layout.traceCommits");
        var opening = document.activePageOpenTiming();
        long startedNs = firstLayout || trace || opening != null ? System.nanoTime() : 0L;
        List<Element> targets = document.getLayout().getCommitTargets();
        RectFrameCache.begin();
        TransformFrameCache.begin();
        RectFrameCache.disableCommittedFallback();
        TransformFrameCache.disableCommittedFallback();
        LayoutMeasureCache.begin();
        var scrollPass = new ScrollLayout.Pass();
        try (var ignored = scrollPass.enter()) {
            if (settleScrollbars(ScrollLayout.candidates(targets, element -> true))) document.markHitTestDirtyAll();
            for (Element target : targets) commitElement(target);
            prepareTextGeometries(targets);
            scrollPass.publish();
        } finally {
            LayoutMeasureCache.end();
            TransformFrameCache.enableCommittedFallback();
            RectFrameCache.enableCommittedFallback();
            TransformFrameCache.end();
            RectFrameCache.end();
            long elapsedNs = startedNs == 0L ? 0L : System.nanoTime() - startedNs;
            if (opening != null) opening.layoutWork(elapsedNs, false);
            if (firstLayout) {
                ApricityUI.LOGGER.debug(
                        "[AUI Layout] first commit path={} generation={} elements={} total={}ms",
                        document.getPath(),
                        document.getRefreshGeneration(),
                        targets.size(),
                        (System.nanoTime() - startedNs) / 1_000_000L
                );
            }
            if (trace) {
                ApricityUI.LOGGER.debug("[AUI Layout] commit path={} reason={} elements={} elapsed={}ms",
                        document.getPath(), actualReason, targets.size(), (System.nanoTime() - startedNs) / 1_000_000.0d);
            }
        }
    }

    public static void commitSubtrees(Document document, Set<Element> roots) {
        if (document == null || !document.isActive() || roots == null || roots.isEmpty()) return;
        List<RenderNode> paintList = document.getPaintList();
        if (paintList == null || paintList.isEmpty()) return;

        RenderBatchStats.recordSubtreeCommit();
        RectFrameCache.begin();
        TransformFrameCache.begin();
        LayoutMeasureCache.begin();
        var scrollPass = new ScrollLayout.Pass();
        try (var ignored = scrollPass.enter()) {
            List<Element> targets = document.getLayout().getCommitTargets();
            boolean gutterChanged = settleScrollbars(ScrollLayout.candidates(targets, element -> {
                if (isInSubtreeOf(element, roots)) return true;
                for (Element root : roots) {
                    if (RenderNode.isSameOrDescendant(root, element)) return true;
                }
                return false;
            }));
            if (gutterChanged) document.markHitTestDirtyAll();
            for (Element target : targets) {
                if (isInSubtreeOf(target, roots) || gutterChanged && target.getLayout().getCommittedRectIfValid() == null) {
                    commitElement(target);
                }
            }
            prepareTextGeometries(targets);
            scrollPass.publish();
        } finally {
            LayoutMeasureCache.end();
            TransformFrameCache.end();
            RectFrameCache.end();
        }
    }

    static boolean settleScrollbars(List<Element> scrollers) {
        boolean changed = false;
        for (Element scroller : scrollers) changed |= ScrollLayout.begin(scroller);
        boolean repeat;
        do {
            repeat = false;
            for (Element scroller : scrollers) repeat |= ScrollLayout.measure(scroller);
            changed |= repeat;
        } while (repeat);
        return changed;
    }

    public static void commitTransforms(Document document, Set<Element> roots) {
        if (document == null || !document.isActive() || roots == null || roots.isEmpty()) return;
        List<RenderNode> paintList = document.getPaintList();
        if (paintList == null || paintList.isEmpty()) return;

        RenderBatchStats.recordTransformCommit();
        Set<Element> visited = obtainVisited();
        RectFrameCache.begin();
        TransformFrameCache.begin();
        try {
            for (int i = 0; i < paintList.size(); i++) {
                Element target = RenderNode.getRenderNodeTarget(paintList.get(i));
                if (target == null || target.document != document || !visited.add(target)) continue;
                if (!isInSubtreeOf(target, roots)) continue;
                commitTransformElement(target);
            }
        } finally {
            TransformFrameCache.end();
            RectFrameCache.end();
            releaseVisited(visited);
        }
    }

    private static void commitElement(Element target) {
        if (!Interaction.isDisplayed(target)) return;

        long rectDependency = target.getLayout().rectDependency(target.document);
        if (!target.getLayout().hasCommittedRect(rectDependency)) {
            Rect rect = Rect.createAndCache(target);
            rect.getVisualBounds();
            target.getLayout().commitRect(rect, rectDependency);
        }

        long transformDependency = target.getLayout().transformDependency(target.document);
        if (!target.getLayout().hasCommittedWorldTransform(transformDependency)) {
            try {
                Matrix4f matrix = Base.createAndCacheWorldTransform(target);
                target.getLayout().commitWorldTransform(matrix, transformDependency);
            } catch (NoClassDefFoundError unavailableRenderRuntime) {
                if (!isOptionalRenderDependency(unavailableRenderRuntime)) throw unavailableRenderRuntime;
            }
        }
    }

    private static void prepareTextGeometries(List<Element> targets) {
        for (Element target : targets) prepareTextGeometry(target);
    }

    private static void prepareTextGeometry(Element target) {
        if (target == null || !Interaction.isDisplayed(target)) return;
        if (target instanceof AbstractText control) {
            control.measureControlScrollContent();
        } else if (target.getLayout().getCommittedRectIfValid() != null) {
            target.getLayout().prepareTextFlow();
        }
    }

    public static void commitScrollTranslation(Document document, List<Document.ScrollShift> shifts) {
        if (document == null || !document.isActive() || shifts == null || shifts.isEmpty()) return;
        List<RenderNode> paintList = document.getPaintList();
        if (paintList == null || paintList.isEmpty()) return;

        IdentityHashMap<Element, double[]> deltas = new IdentityHashMap<>();
        for (Document.ScrollShift shift : shifts) {
            if (shift.element() == null) continue;
            double[] existing = deltas.get(shift.element());
            if (existing == null) {
                deltas.put(shift.element(), new double[]{shift.dx(), shift.dy()});
            } else {
                existing[0] += shift.dx();
                existing[1] += shift.dy();
            }
        }
        if (deltas.isEmpty()) return;

        Set<Element> visited = obtainVisited();
        RectFrameCache.begin();
        TransformFrameCache.begin();
        try {

            for (Element container : deltas.keySet()) {
                if (container.document != document || !visited.add(container)) continue;
                double[] shift = accumulateShift(container, deltas);
                if (StickyPosition.affectsGeometry(container)) commitElement(container);
                else commitScrollTranslatedElement(container, shift[0], shift[1]);
            }
            for (int i = 0; i < paintList.size(); i++) {
                Element target = RenderNode.getRenderNodeTarget(paintList.get(i));
                if (target == null || target.document != document || !visited.add(target)) continue;
                double[] shift = accumulateShift(target, deltas);
                if (StickyPosition.affectsGeometry(target)) {
                    commitElement(target);
                } else if (shift[0] != 0 || shift[1] != 0) {
                    commitScrollTranslatedElement(target, shift[0], shift[1]);
                }
            }
        } finally {
            TransformFrameCache.end();
            RectFrameCache.end();
            releaseVisited(visited);
        }
    }

    private static double[] accumulateShift(Element target, IdentityHashMap<Element, double[]> deltas) {
        double shiftX = 0;
        double shiftY = 0;
        for (Element routeElement : target.getRouteArray()) {
            if (routeElement != target) {
                double[] delta = deltas.get(routeElement);
                if (delta != null) {
                    shiftX -= delta[0];
                    shiftY -= delta[1];
                }
            }
            if ("fixed".equals(routeElement.getComputedStyle().position)) break;
        }
        SHIFT_SCRATCH[0] = shiftX;
        SHIFT_SCRATCH[1] = shiftY;
        return SHIFT_SCRATCH;
    }

    private static void commitScrollTranslatedElement(Element target, double dx, double dy) {
        if (!Interaction.isDisplayed(target)) return;

        Rect rect = target.getLayout().getCommittedRect();
        if (rect == null || !target.getLayout().hasScrollStableCommittedRect()) {
            commitElement(target);
            return;
        }

        rect.translate(dx, dy);
        target.getLayout().commitRect(rect, target.getLayout().rectDependency(target.document));
        RectFrameCache.put(target, rect);

        Matrix4f committed = target.getLayout().getCommittedWorldTransform();
        if (committed == null) return;
        long transformDependency = target.getLayout().transformDependency(target.document);
        if (target.getLayout().hasCommittedWorldTransform(transformDependency)) return;
        if (target.getLayout().hasScrollStableCommittedWorldTransform() && committed.equals(IDENTITY)) {
            target.getLayout().commitWorldTransform(committed, transformDependency);
            TransformFrameCache.put(target, committed);
            return;
        }
        try {
            Matrix4f matrix = Base.createAndCacheWorldTransform(target);
            target.getLayout().commitWorldTransform(matrix, transformDependency);
        } catch (NoClassDefFoundError unavailableRenderRuntime) {
            if (!isOptionalRenderDependency(unavailableRenderRuntime)) throw unavailableRenderRuntime;
        }
    }

    private static void commitTransformElement(Element target) {
        if (!Interaction.isDisplayed(target)) return;

        // rectDependency does not mix in transformVersion, so a transform-only change
        // leaves the committed rect valid. If the stamp is stale anyway, some style or
        // layout input changed with it: rebuild the rect here as well instead of
        // letting hit-testing and culling read the old committed rect.
        long rectDependency = target.getLayout().rectDependency(target.document);
        if (!target.getLayout().hasCommittedRect(rectDependency)) {
            commitElement(target);
            return;
        }

        long transformDependency = target.getLayout().transformDependency(target.document);
        if (target.getLayout().hasCommittedWorldTransform(transformDependency)) return;
        try {
            Matrix4f matrix = Base.createAndCacheWorldTransform(target);
            target.getLayout().commitWorldTransform(matrix, transformDependency);
        } catch (NoClassDefFoundError unavailableRenderRuntime) {
            if (!isOptionalRenderDependency(unavailableRenderRuntime)) throw unavailableRenderRuntime;
        }
    }

    private static boolean isInSubtreeOf(Element target, Set<Element> roots) {
        Element current = target;
        while (current != null) {
            if (roots.contains(current)) return true;
            current = current.parentElement;
        }
        return false;
    }

    private static boolean isOptionalRenderDependency(NoClassDefFoundError error) {
        String missing = error.getMessage();
        return missing != null && (missing.startsWith("org/joml/") || missing.startsWith("com/mojang/blaze3d/"));
    }

}
