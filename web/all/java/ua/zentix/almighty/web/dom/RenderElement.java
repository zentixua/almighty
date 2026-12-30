/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.dom;

import ua.zentix.almighty.web.element.Svg;

import ua.zentix.almighty.web.layout.LayoutInvalidation;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.resource.Font;
import ua.zentix.almighty.web.style.DynamicRangeLimit;
import ua.zentix.almighty.web.style.MaskImage;
import ua.zentix.almighty.web.util.Cache;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

import ua.zentix.almighty.web.style.Style;
import ua.zentix.almighty.web.render.Drawer;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.style.Animation;
import ua.zentix.almighty.web.style.Background;
import ua.zentix.almighty.web.style.Filter;
import ua.zentix.almighty.web.style.Text;
import ua.zentix.almighty.web.style.Transform;
import ua.zentix.almighty.web.render.CssBlendMode;

public class RenderElement {
    private static final Set<String> VISUAL_BOX_PROPS = Set.of(
            "color", "visibility", "opacity", "dynamicRangeLimit", "mixBlendMode", "isolation",
            "borderRadius",
            "boxShadow",
            "backgroundColor", "backgroundImage", "backgroundRepeat", "backgroundSize", "backgroundPosition",
            "borderImage", "borderImageSource", "borderImageSlice", "borderImageWidth", "borderImageOutset", "borderImageRepeat",
            "outline", "outlineWidth", "outlineStyle", "outlineColor", "outlineOffset",
            "scrollbarColor"
    );
    private static final Set<String> BORDER_PAINT_PROPS = Set.of("border", "borderTop", "borderRight", "borderBottom", "borderLeft");
    private static final Set<String> BACKGROUND_PROPS = Set.of(
            "backgroundColor", "backgroundImage", "backgroundRepeat", "backgroundSize", "backgroundPosition"
    );
    private static final Set<String> CURSOR_PROPS = Set.of("cursor");
    private static final Set<String> HIT_TEST_PROPS = Set.of("visibility", "pointerEvents");
    private static final Set<String> STRUCTURAL_PROPS = Set.of(
            "clipPath", "filter", "backdropFilter", "mixBlendMode", "isolation", "overflow", "overflowX", "overflowY", "maskImage"
    );
    private static final Set<String> MASK_PROPS = Set.of(
            "maskImage", "maskMode", "maskRepeat", "maskPosition", "maskSize",
            "maskClip", "maskOrigin", "maskComposite"
    );
    private final Element element;
    public Cache<Element[]> route = new Cache<>() {
        @Override
        public void expandClear() {
            element.getLayout().clearCommittedLayout();
            element.children.forEach(e -> e.getRenderer().route.clear());
        }
    };
    public Cache<List<Transform>> transform = new Cache<>() {
        @Override
        public void expandClear() {
            element.getLayout().clearCommittedWorldTransform();
            element.children.forEach(e -> e.getRenderer().transform.clear());
        }
    };
    public Cache<Float> opacity = new Cache<>() {
        @Override
        public void expandClear() {
            element.children.forEach(e -> e.getRenderer().opacity.clear());
        }
    };
    public Cache<Style> computedStyle = new Cache<>();
    public Cache<Text> naturalText = new Cache<>() {
        private long layoutDependency;
        private long textDependency;
        private long fontRevision;
        private double rootFontSize;

        @Override
        public Text get() {
            if (value != null && (layoutDependency != element.getLayout().layoutDependency()
                    || textDependency != element.getLayout().textDependency()
                    || fontRevision != Font.getMetricsRevision()
                    || rootFontSize != Size.getRootFontSize(element.document))) {
                value = null;
            }
            return value;
        }

        @Override
        public void set(Text value) {
            this.value = value;
            layoutDependency = element.getLayout().layoutDependency();
            textDependency = element.getLayout().textDependency();
            fontRevision = Font.getMetricsRevision();
            rootFontSize = Size.getRootFontSize(element.document);
        }
    };
    public Cache<Text> text = new Cache<>() {
        @Override
        public void expandClear() {
            naturalText.clear();
            element.children.forEach(e -> e.getRenderer().text.clear());
        }
    };
    public Cache<Text.WrappedTextCache> wrappedText = new Cache<>() {
        @Override
        public void expandClear() {
            element.children.forEach(e -> e.getRenderer().wrappedText.clear());
        }
    };
    public Cache<Background> background = new Cache<>();
    public Cache<String> cursor = new Cache<>() {
        @Override
        public void expandClear() {
            element.children.forEach(e -> e.getRenderer().cursor.clear());
        }
    };
    public Cache<Filter.FilterState> filter = new Cache<>();
    public Cache<Filter.FilterState> backdropFilter = new Cache<>();
    public Cache<List<MaskImage.ResolvedLayer>> maskLayers = new Cache<>();

    public RenderElement(Element element) {
        this.element = element;
    }

    /** Updates cached paint data for one sampled style. Layout scheduling stays with the document. */
    public static boolean updateSampledStyle(Element element, Style before, Style after, boolean rebuildLayout) {
        var renderer = element.getRenderer();
        var layout = element.getLayout();
        if (!rebuildLayout && (LayoutInvalidation.differsAny(before, after, BORDER_PAINT_PROPS)
                || !Objects.equals(before.color, after.color)
                || !Objects.equals(before.boxShadow, after.boxShadow)
                || !Objects.equals(before.borderRadius, after.borderRadius))) {
            layout.clearVisualBoxCache();
            layout.invalidateStyleVersion();
        }
        if (LayoutInvalidation.differsAny(before, after, Style.getTextPropWithoutColor())) {
            renderer.text.clear();
            renderer.wrappedText.clear();
            element.forEachRoute(node -> node.getLayout().invalidateTextVersion());
        }
        if (!Objects.equals(before.opacity, after.opacity)) renderer.opacity.clear();
        if (!Objects.equals(before.opacity, after.opacity) || !Objects.equals(before.filter, after.filter)) {
            renderer.filter.clear();
        }
        if (!Objects.equals(before.backdropFilter, after.backdropFilter)) renderer.backdropFilter.clear();
        if (LayoutInvalidation.differsAny(before, after, BACKGROUND_PROPS)) {
            renderer.background.clear();
            layout.invalidateStyleVersion();
        }
        if (!Objects.equals(before.color, after.color)) {
            renderer.text.clear();
            renderer.background.clear();
            renderer.maskLayers.clear();
        }
        if (Objects.equals(before.transform, after.transform)
                && Objects.equals(before.transformOrigin, after.transformOrigin)) return false;
        renderer.transform.clear();
        layout.invalidateTransformVersion();
        return true;
    }

    public static void observeStyle(Element element, Style origin, Style current) {
        observeStyleMask(element, origin, current);
    }

    public static int observeStyleMask(Element element, Style origin, Style current) {
        return observeStyleMask(element, origin, current, false);
    }

    public static int observeStyleMask(Element element, Style origin, Style current,
                                       boolean deferOutOfFlowPseudoLayout) {
        int dirtyMask = 0;

        Predicate<Set<String>> check = set -> {
            for (String s : set) {
                String oVal = origin.get(s);
                String cVal = current.get(s);
                if (oVal == null && cVal == null) continue;
                if (oVal == null || !oVal.equals(cVal)) {
                    return true;
                }
            }
            return false;
        };

        RenderElement renderer = element.getRenderer();
        Svg.invalidatePaintIfChanged(element, origin, current);

        for (String prop : STRUCTURAL_PROPS) {
            String oVal = origin.get(prop);
            String cVal = current.get(prop);
            boolean had = oVal != null && !oVal.equals("none") && !oVal.isEmpty();
            boolean has = cVal != null && !cVal.equals("none") && !cVal.isEmpty();

            if (prop.equals("overflow") || prop.equals("overflowX") || prop.equals("overflowY")) {
                had = origin.clipsOverflow();
                has = current.clipsOverflow();
            }

            if (had != has) {
                dirtyMask |= Drawer.REORDER;
                break;
            }
        }

        boolean originFilterEnabled = !Filter.isDisabled(origin.filter, origin.opacity);
        boolean currentFilterEnabled = !Filter.isDisabled(current.filter, current.opacity);
        if (originFilterEnabled != currentFilterEnabled) {
            dirtyMask |= Drawer.REORDER;
        }

        boolean originBlend = CssBlendMode.parse(origin.mixBlendMode) != CssBlendMode.Mode.NORMAL;
        boolean currentBlend = CssBlendMode.parse(current.mixBlendMode) != CssBlendMode.Mode.NORMAL;
        if (originBlend != currentBlend) dirtyMask |= Drawer.REORDER;
        boolean originIsolation = origin.isolation != null && origin.isolation.equalsIgnoreCase("isolate");
        boolean currentIsolation = current.isolation != null && current.isolation.equalsIgnoreCase("isolate");
        if (originIsolation != currentIsolation) dirtyMask |= Drawer.REORDER;
        boolean originRange = DynamicRangeLimit.isActive(origin.dynamicRangeLimit);
        boolean currentRange = DynamicRangeLimit.isActive(current.dynamicRangeLimit);
        if (originRange != currentRange) dirtyMask |= Drawer.REORDER;
        if (!Objects.equals(origin.dynamicRangeLimit, current.dynamicRangeLimit)) dirtyMask |= Drawer.REPAINT;

        if (!current.transform.equals(origin.transform) || !current.transformOrigin.equals(origin.transformOrigin)) {
            renderer.transform.clear();
            element.getLayout().invalidateTransformVersion();
            dirtyMask |= Drawer.REPAINT | Drawer.COMMIT_LAYOUT;
            if (Transform.createsStackingContext(origin.transform) != Transform.createsStackingContext(current.transform)
                    || Math.abs(Transform.getTranslateZ(origin.transform) - Transform.getTranslateZ(current.transform)) > 0.0001) {
                dirtyMask |= Drawer.REORDER;
            }
        }

        if (!origin.opacity.equals(current.opacity)) {
            renderer.opacity.clear();
            renderer.filter.clear();
            dirtyMask |= Drawer.REPAINT;
        }

        if (!origin.filter.equals(current.filter)) {
            renderer.filter.clear();
            dirtyMask |= Drawer.REPAINT;
        }

        if (!origin.backdropFilter.equals(current.backdropFilter)) {
            renderer.backdropFilter.clear();
            dirtyMask |= Drawer.REPAINT;
        }

        if (check.test(MASK_PROPS)) {
            renderer.maskLayers.clear();
            dirtyMask |= Drawer.REPAINT;
        }

        dirtyMask |= LayoutInvalidation.styleChanged(element, origin, current, check);

        if (!origin.display.equals(current.display)) {
            dirtyMask |= Drawer.REORDER;
        }

        if (!origin.zIndex.equals(current.zIndex)) {
            dirtyMask |= Drawer.REORDER;
        }

        if (check.test(BACKGROUND_PROPS)) {
            renderer.background.clear();
            element.getLayout().invalidateStyleVersion();
            dirtyMask |= Drawer.REPAINT;
        }

        if (!Objects.equals(origin.color, current.color)) {

            renderer.background.clear();
            renderer.maskLayers.clear();
            dirtyMask |= Drawer.REPAINT;
        }

        if (check.test(VISUAL_BOX_PROPS)) {
            element.getLayout().clearVisualBoxCache();
            element.getLayout().invalidateStyleVersion();
            dirtyMask |= Drawer.REPAINT;
        }

        if (check.test(CURSOR_PROPS)) {
            renderer.cursor.clear();
        }

        if (check.test(HIT_TEST_PROPS)) {
            dirtyMask |= Drawer.HITTEST;
        }

        if (!origin.animation.equals(current.animation)) {
            Animation.stop(element);
            renderer.transform.clear();
            element.getLayout().invalidateTransformVersion();
            renderer.filter.clear();
            dirtyMask |= Drawer.REPAINT;
        }

        if (!origin.zIndex.equals(current.zIndex)) {
            dirtyMask |= Drawer.REORDER;
        }

        int committedDirtyMask = deferOutOfFlowPseudoLayout
                ? dirtyMask & ~Drawer.RELAYOUT
                : dirtyMask;
        if (committedDirtyMask != 0 && element.document != null) {
            element.document.markDirty(element, committedDirtyMask);
        }
        return dirtyMask;
    }

}
