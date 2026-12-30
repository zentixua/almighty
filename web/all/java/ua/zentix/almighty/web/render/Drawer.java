/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.render.Base;
import ua.zentix.almighty.web.render.RenderNode;
import ua.zentix.almighty.web.style.Animation;
import ua.zentix.almighty.web.style.Filter;
import ua.zentix.almighty.web.style.DynamicRangeLimit;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.layout.Table;
import ua.zentix.almighty.web.style.MaskImage;
import ua.zentix.almighty.web.style.Transform;
import ua.zentix.almighty.web.style.Transition;

import java.util.*;

import ua.zentix.almighty.web.style.Style;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.parser.CSS;

public class Drawer {
    public static final int REPAINT = 1;
    public static final int REORDER = 2;
    public static final int RELAYOUT = 4;
    public static final int HITTEST = 8;
    public static final int COMMIT_LAYOUT = 16;

    private static final Comparator<Paintable> PAINTABLE_ORDER = Comparator
            .comparingInt(Paintable::zValue)
            .thenComparingDouble(Paintable::translateZ);

    public static void flushUpdates(Document document) {
        Set<Element> dirtyElements = document.getDirtyElements();
        if (dirtyElements.isEmpty()) return;

        List<Element> sortedDirty = consolidateDirtyElements(dirtyElements);
        Set<Element> reorderRoots = Collections.newSetFromMap(new IdentityHashMap<>());

        for (Element e : sortedDirty) {
            if (e.hasDirtyFlag(REORDER)) {
                Element contextRoot = findNearestStackingContext(e);
                if (contextRoot != null) {
                    reorderRoots.add(contextRoot);
                }
            }
        }

        if (!reorderRoots.isEmpty()) {
            updatePaintList(document, reorderRoots);
        }

        for (Element e : sortedDirty) {
            e.clearDirtyFlags();
        }
        dirtyElements.clear();
    }

    private static List<Element> consolidateDirtyElements(Set<Element> dirtyElements) {
        List<Element> list = new ArrayList<>(dirtyElements);
        list.sort(Comparator.comparingInt(Element::getDepth));
        return list;
    }

    public static ArrayList<RenderNode> createPaintList(Element body) {
        ArrayList<RenderNode> paintList = new ArrayList<>();

        Set<Element> hoisted = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Element> tableBackgrounds = Collections.newSetFromMap(new IdentityHashMap<>());
        processStackingContext(body, paintList, hoisted, tableBackgrounds);
        for (Element topLayer : collectTopLayerRoots(body)) {
            processStackingContext(topLayer, paintList, hoisted, tableBackgrounds);
        }
        return paintList;
    }

    private static List<Element> collectTopLayerRoots(Element root) {
        if (root == null) return List.of();
        ArrayList<Element> result = new ArrayList<>();
        collectTopLayerRoots(root, result);
        return result;
    }

    private static void collectTopLayerRoots(Element parent, List<Element> result) {
        for (Element child : parent.getRenderChildren()) {
            if (child.isTopLayer()) result.add(child);
            collectTopLayerRoots(child, result);
        }
    }

    private static void updatePaintList(Document document, Set<Element> reorderRoots) {
        List<RenderNode> globalList = document.getPaintList();
        Element paintRoot = getDocumentPaintRoot(document);
        if (paintRoot == null) {
            globalList.clear();
            return;
        }

        // Detached nodes have already lost the ancestry used to find an incremental subtree boundary.
        // Remove them before replacing a connected subtree so stale paint nodes cannot survive the splice.
        globalList.removeIf(node -> {
            Element target = RenderNode.getRenderNodeTarget(node);
            return target != null && !target.isConnected();
        });

        List<Element> roots = minimizeRoots(reorderRoots);
        boolean rebuildAll = globalList.isEmpty();

        for (Element root : roots) {
            if (root == null || !root.isConnected() || root == paintRoot) {
                rebuildAll = true;
                break;
            }

            ArrayList<RenderNode> rebuiltSubtree = createPaintList(root);
            if (!updateGlobalPaintList(globalList, root, rebuiltSubtree)) {
                rebuildAll = true;
                break;
            }
        }

        if (rebuildAll) {
            ArrayList<RenderNode> rebuilt = createPaintList(paintRoot);
            globalList.clear();
            globalList.addAll(rebuilt);
        }
    }

    private static Element getDocumentPaintRoot(Document document) {
        if (document == null) return null;
        if (document.documentElement != null) return document.documentElement;
        return document.body;
    }

    private static void processStackingContext(Element contextRoot, List<RenderNode> paintList,
                                               Set<Element> hoisted, Set<Element> tableBackgrounds) {
        Style rootStyle = contextRoot.getRawComputedStyle();
        if ("none".equals(rootStyle.display)) {
            // CSS display:none should suppress the entire subtree, not just the node itself.
            return;
        }

        boolean hasMaskImage = MaskImage.hasMask(contextRoot);
        if (hasMaskImage) {
            paintList.add(new RenderNode.MaskImagePushNode(contextRoot));
        }

        boolean hasClipPath = !"none".equals(rootStyle.clipPath);
        if (hasClipPath) {
            paintList.add(new RenderNode.ClipPathPushNode(contextRoot));
        }

        String backdropFilterStr = rootStyle.backdropFilter;
        if (backdropFilterStr != null && !backdropFilterStr.equals("none")) {
            Filter.FilterState bfState = Filter.getBackdropFilterOf(contextRoot);
            if (!bfState.isEmpty()) {
                paintList.add(new RenderNode.BackdropFilterNode(contextRoot));
            }
        }

        boolean hasFilter = hasCompositedFilter(contextRoot, rootStyle);
        boolean hasBlend = hasMixBlendMode(rootStyle);
        boolean hasIsolation = hasIsolation(rootStyle);
        if (hasIsolation) paintList.add(new RenderNode.IsolationPushNode(contextRoot));
        if (hasBlend) paintList.add(new RenderNode.BlendPushNode(contextRoot));
        if (hasFilter) {
            paintList.add(new RenderNode.FilterPushNode(contextRoot));
        }

        paintList.add(new RenderNode.ElementPhaseNode(contextRoot, Base.RenderPhase.SHADOW));

        List<Element> children = contextRoot.getRenderChildren();
        if (children.isEmpty()) {
            boolean needsMask = rootStyle.clipsOverflow();
            if (needsMask) {
                // CSS overflow clips an element's own content, but not its
                // shadow or border. The padding box is the overflow clip edge.
                paintList.add(new RenderNode.ElementPhaseNode(contextRoot, Base.RenderPhase.BORDER));
                paintList.add(new RenderNode.MaskPushNode(contextRoot));
                appendBodyRenderNodes(contextRoot, paintList, tableBackgrounds);
                appendForegroundRenderNodes(contextRoot, paintList);
                paintList.add(new RenderNode.MaskPopNode(contextRoot));
            } else {
                appendBodyRenderNodes(contextRoot, paintList, tableBackgrounds);
                paintList.add(new RenderNode.ElementPhaseNode(contextRoot, Base.RenderPhase.BORDER));
                appendForegroundRenderNodes(contextRoot, paintList);
            }

            paintList.add(new RenderNode.ElementPhaseNode(contextRoot, Base.RenderPhase.OUTLINE));
            if (contextRoot.mayRenderScrollbar()) {
                paintList.add(new RenderNode.ScrollbarNode(contextRoot));
            }
            if (hasFilter) paintList.add(new RenderNode.FilterPopNode(contextRoot));
            if (hasBlend) paintList.add(new RenderNode.BlendPopNode(contextRoot));
            if (hasIsolation) paintList.add(new RenderNode.IsolationPopNode(contextRoot));
            if (hasClipPath) paintList.add(new RenderNode.ClipPathPopNode(contextRoot));
            if (hasMaskImage) paintList.add(new RenderNode.MaskImagePopNode(contextRoot));
            return;
        }

        List<Paintable> negativeZ = new ArrayList<>();
        List<Element> normalFlow = new ArrayList<>();
        List<Paintable> autoOrZeroContext = new ArrayList<>();
        List<Paintable> positiveZ = new ArrayList<>();

        for (int i = 0; i < children.size(); i++) {
            Element child = children.get(i);
            // Top-layer boxes retain their DOM parent but paint in a separate
            // root after the normal document, outside ancestor overflow clips.
            if (child.isTopLayer()) continue;
            Style style = child.getRawComputedStyle();
            if ("none".equals(style.display)) {
                continue;
            }

            if (hoisted.contains(child)) continue;
            String zIndexStr = style.zIndex;
            int zValue = "auto".equals(zIndexStr) ? 0 : Size.parse(zIndexStr);
            double translateZ = Transform.getTranslateZ(style.transform);

            boolean createsContext = createsPaintStackingContext(child, style);

            if (createsContext) {
                Paintable p = new Paintable(child, zValue, translateZ, i);
                if (zValue < 0) {
                    negativeZ.add(p);
                } else if (zValue == 0) {
                    autoOrZeroContext.add(p);
                } else {
                    positiveZ.add(p);
                }
                continue;
            }

            boolean transparentScope = isTransparentGroupingScope(child, style);
            String position = style.position == null ? "static" : style.position;
            if (!"static".equals(position)) {
                autoOrZeroContext.add(new Paintable(child, 0, translateZ, i));
            } else {
                normalFlow.add(child);
            }

            if (transparentScope) {
                hoistPaintedDescendants(child, negativeZ, autoOrZeroContext, positiveZ, hoisted);
            }
        }

        if (negativeZ.size() > 1) negativeZ.sort(PAINTABLE_ORDER);

        if (autoOrZeroContext.size() > 1) autoOrZeroContext.sort(PAINTABLE_ORDER);
        if (positiveZ.size() > 1) positiveZ.sort(PAINTABLE_ORDER);

        boolean needsMask = rootStyle.clipsOverflow();
        boolean splitContentForNegativeZ = !negativeZ.isEmpty();

        if (needsMask) {
            if (splitContentForNegativeZ) {
                if (!tableBackgrounds.contains(contextRoot))
                    paintList.add(new RenderNode.ElementBackgroundNode(contextRoot));
            }
            paintList.add(new RenderNode.ElementPhaseNode(contextRoot, Base.RenderPhase.BORDER));
            paintList.add(new RenderNode.MaskPushNode(contextRoot));
            if (!splitContentForNegativeZ) appendBodyRenderNodes(contextRoot, paintList, tableBackgrounds);
        } else {
            if (splitContentForNegativeZ) {
                if (!tableBackgrounds.contains(contextRoot))
                    paintList.add(new RenderNode.ElementBackgroundNode(contextRoot));
            } else {
                appendBodyRenderNodes(contextRoot, paintList, tableBackgrounds);
            }
            paintList.add(new RenderNode.ElementPhaseNode(contextRoot, Base.RenderPhase.BORDER));
        }

        for (Paintable p : negativeZ) processStackingContext(p.element, paintList, hoisted, tableBackgrounds);
        if (splitContentForNegativeZ) {
            appendContentRenderNodes(contextRoot, paintList);
        }
        if (Table.isStructure(rootStyle.display) && !"table-row".equals(rootStyle.display)) {
            for (Element e : normalFlow) appendTableBackgrounds(e, paintList, tableBackgrounds);
        }
        for (Element e : normalFlow) processStackingContext(e, paintList, hoisted, tableBackgrounds);
        for (Paintable p : autoOrZeroContext) processStackingContext(p.element, paintList, hoisted, tableBackgrounds);
        for (Paintable p : positiveZ) processStackingContext(p.element, paintList, hoisted, tableBackgrounds);
        appendForegroundRenderNodes(contextRoot, paintList);

        if (needsMask) paintList.add(new RenderNode.MaskPopNode(contextRoot));

        paintList.add(new RenderNode.ElementPhaseNode(contextRoot, Base.RenderPhase.OUTLINE));
        if (contextRoot.mayRenderScrollbar()) {
            paintList.add(new RenderNode.ScrollbarNode(contextRoot));
        }
        if (hasFilter) paintList.add(new RenderNode.FilterPopNode(contextRoot));
        if (hasBlend) paintList.add(new RenderNode.BlendPopNode(contextRoot));
        if (hasIsolation) paintList.add(new RenderNode.IsolationPopNode(contextRoot));
        if (hasClipPath) paintList.add(new RenderNode.ClipPathPopNode(contextRoot));
        if (hasMaskImage) paintList.add(new RenderNode.MaskImagePopNode(contextRoot));
    }

    private static void hoistPaintedDescendants(Element parent, List<Paintable> negativeZ,
                                                List<Paintable> autoOrZeroContext, List<Paintable> positiveZ,
                                                Set<Element> hoisted) {
        List<Element> children = parent.getRenderChildren();
        for (int i = 0; i < children.size(); i++) {
            Element child = children.get(i);
            if (child.isTopLayer()) continue;
            Style style = child.getRawComputedStyle();
            if ("none".equals(style.display)) continue;
            if (hoisted.contains(child)) continue;
            if (createsPaintStackingContext(child, style)) {
                String zIndexStr = style.zIndex;
                int zValue = "auto".equals(zIndexStr) ? 0 : Size.parse(zIndexStr);
                double translateZ = Transform.getTranslateZ(style.transform);
                Paintable p = new Paintable(child, zValue, translateZ, i);
                if (zValue < 0) {
                    negativeZ.add(p);
                } else if (zValue == 0) {
                    autoOrZeroContext.add(p);
                } else {
                    positiveZ.add(p);
                }
                hoisted.add(child);
                continue;
            }
            if (!isTransparentGroupingScope(child, style)) continue;
            hoistPaintedDescendants(child, negativeZ, autoOrZeroContext, positiveZ, hoisted);
        }
    }

    private static boolean isTransparentGroupingScope(Element element, Style style) {
        if (createsPaintStackingContext(element, style)) return false;
        if (style.clipsOverflow()) return false;
        if (!"none".equals(style.clipPath)) return false;
        return !MaskImage.hasMask(element);
    }

    private static void appendTableBackgrounds(Element element, List<RenderNode> nodes, Set<Element> painted) {
        Style style = element.getRawComputedStyle();
        if (!Table.isStructure(style.display) || "table".equals(style.display)
                || !"static".equals(style.position) || !isTransparentGroupingScope(element, style)) return;
        // Later row backgrounds must stay behind cells spanning down from earlier rows.
        if (painted.add(element)) nodes.add(new RenderNode.ElementBackgroundNode(element));
        for (Element child : element.getRenderChildren()) appendTableBackgrounds(child, nodes, painted);
    }

    private static void appendBodyRenderNodes(Element contextRoot, List<RenderNode> paintList, Set<Element> tableBackgrounds) {
        if (tableBackgrounds.contains(contextRoot)) {
            appendContentRenderNodes(contextRoot, paintList);
            return;
        }
        if (contextRoot instanceof BodyRenderNodeProvider provider) {
            List<RenderNode> nodes = provider.createBodyRenderNodes();
            if (nodes != null && !nodes.isEmpty()) {
                paintList.addAll(nodes);
                return;
            }
        }
        paintList.add(new RenderNode.ElementPhaseNode(contextRoot, Base.RenderPhase.BODY));
    }

    /**
     * Paints only the content portion of BODY after negative z-index descendants.
     * The host background has already been emitted before those descendants, as
     * required by the CSS stacking order, so it must not be emitted a second time.
     */
    private static void appendContentRenderNodes(Element contextRoot, List<RenderNode> paintList) {
        if (contextRoot instanceof BodyRenderNodeProvider provider) {
            List<RenderNode> nodes = provider.createBodyRenderNodes();
            if (nodes != null && !nodes.isEmpty()) {
                for (RenderNode node : nodes) {
                    if (node instanceof RenderNode.ElementBackgroundNode background
                            && background.target() == contextRoot) {
                        continue;
                    }
                    paintList.add(node);
                }
                return;
            }
        }
        paintList.add(new RenderNode.ElementContentNode(contextRoot));
    }

    private static void appendForegroundRenderNodes(Element contextRoot, List<RenderNode> paintList) {
        if (!(contextRoot instanceof ForegroundRenderNodeProvider provider)) return;
        List<RenderNode> nodes = provider.createForegroundRenderNodes();
        if (nodes != null && !nodes.isEmpty()) paintList.addAll(nodes);
    }

    private static List<Element> minimizeRoots(Set<Element> roots) {
        ArrayList<Element> list = new ArrayList<>(roots);
        list.sort(Comparator.comparingInt(Element::getDepth));

        ArrayList<Element> result = new ArrayList<>();
        for (Element candidate : list) {
            boolean covered = false;
            for (Element selected : result) {
                if (RenderNode.isSameOrDescendant(candidate, selected)) {
                    covered = true;
                    break;
                }
            }
            if (!covered) {
                result.add(candidate);
            }
        }
        return result;
    }

    private static Element findNearestStackingContext(Element e) {
        Element paintRoot = getDocumentPaintRoot(e == null ? null : e.document);
        if (e == null) return paintRoot;
        Element current = e.parentElement;
        while (current != null) {
            Style style = current.getRawComputedStyle();

            if (current == paintRoot
                    || createsPaintStackingContext(current, style)
                    || style.clipsOverflow()) {
                return current;
            }
            current = current.parentElement;
        }
        return paintRoot;
    }

    private static boolean updateGlobalPaintList(List<RenderNode> globalList, Element root, List<RenderNode> newSubtree) {
        int startIndex = -1;
        for (int i = 0; i < globalList.size(); i++) {
            if (RenderNode.getRenderNodeTarget(globalList.get(i)) == root) {
                startIndex = i;
                break;
            }
        }

        if (startIndex == -1) {
            return false;
        }

        int endIndex = startIndex + 1;
        while (endIndex < globalList.size()) {
            RenderNode node = globalList.get(endIndex);
            if (isNodeRelatedTo(node, root)) {
                endIndex++;
            } else {
                break;
            }
        }

        globalList.subList(startIndex, endIndex).clear();
        globalList.addAll(startIndex, newSubtree);
        return true;
    }

    private static boolean isNodeRelatedTo(RenderNode node, Element potentialParent) {
        Element target = RenderNode.getRenderNodeTarget(node);
        if (target != null) {
            return RenderNode.isSameOrDescendant(target, potentialParent);
        }
        return false;
    }

    private static boolean hasCompositedFilter(Element element, Style style) {
        if (!Filter.isDisabled(style.filter, style.opacity)) return true;
        if (DynamicRangeLimit.isActive(style.dynamicRangeLimit)) return true;
        if (Transition.affectsFilter(element)) return true;
        return Animation.affectsFilter(element.document, style);
    }

    private static boolean hasMixBlendMode(Style style) {
        if (style == null) return false;
        return CssBlendMode.parse(style.mixBlendMode) != CssBlendMode.Mode.NORMAL;
    }

    private static boolean hasIsolation(Style style) {
        return style != null && "isolate".equalsIgnoreCase(style.isolation == null ? "auto" : style.isolation.trim());
    }

    private static boolean createsPaintStackingContext(Element element, Style style) {
        if (style == null) return false;
        String zIndex = style.zIndex == null ? "auto" : style.zIndex;
        String position = style.position == null ? "static" : style.position;
        boolean hasBackdrop = style.backdropFilter != null && !style.backdropFilter.equals("none");

        boolean zIndexedContext = !zIndex.equals("auto")
                && (!position.equals("static") || isFlexOrGridItem(element));
        return zIndexedContext
                || "sticky".equals(position)
                || hasCompositedFilter(element, style)
                || hasBackdrop
                || hasMixBlendMode(style)
                || hasIsolation(style)
                || Transform.createsStackingContext(style.transform);
    }

    private static boolean isFlexOrGridItem(Element element) {
        Element parent = element.parentElement;
        if (parent == null) return false;
        String display = parent.getRawComputedStyle().display;
        if (display == null) return false;
        return display.equals("flex") || display.equals("inline-flex")
                || display.equals("grid") || display.equals("inline-grid");
    }

    private record Paintable(Element element, int zValue, double translateZ, int domOrder) {
    }

}
