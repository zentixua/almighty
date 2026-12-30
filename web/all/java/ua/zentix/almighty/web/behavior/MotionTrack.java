/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior;

import ua.zentix.almighty.web.element.Svg;

import ua.zentix.almighty.web.style.Animation;
import ua.zentix.almighty.web.layout.LayoutInvalidation;
import ua.zentix.almighty.web.style.Transition;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import ua.zentix.almighty.web.style.Style;
import ua.zentix.almighty.web.style.StyleFrameCache;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.dom.RenderElement;

public final class MotionTrack {
    private static final int FLAG_TRANSITION = 1;
    private static final int FLAG_ANIMATION_SPEC = 1 << 1;
    private final Document owner;
    private final ConcurrentHashMap<Element, Integer> flags = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Element, MotionStyles> lastMotionStyles = new ConcurrentHashMap<>();
    private final Set<Element> hitTestRoots = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Element> layoutRoots = Collections.newSetFromMap(new IdentityHashMap<>());

    private final Set<Element> subtreeLayoutRoots = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Element> geometryRoots = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean visualChanges = false;

    public MotionTrack(Document owner) {
        this.owner = owner;
    }

    private static Set<Element> drainRoots(Set<Element> roots) {
        if (roots.isEmpty()) return Set.of();
        Set<Element> result = Collections.newSetFromMap(new IdentityHashMap<>());
        result.addAll(roots);
        roots.clear();
        return result;
    }

    public void clear() {
        flags.clear();
        lastMotionStyles.clear();
        hitTestRoots.clear();
        layoutRoots.clear();
        subtreeLayoutRoots.clear();
        geometryRoots.clear();
        visualChanges = false;
    }

    public void removeElement(Element element) {
        if (element == null) return;
        flags.keySet().removeIf(e -> element.uuid.equals(e.uuid));
        lastMotionStyles.keySet().removeIf(e -> element.uuid.equals(e.uuid));
        hitTestRoots.remove(element);
        layoutRoots.remove(element);
        subtreeLayoutRoots.remove(element);
        geometryRoots.remove(element);
    }

    public void setTransitionActive(Element element, boolean active) {
        setFlag(element, FLAG_TRANSITION, active);
    }

    public void setHasAnimationSpec(Element element, boolean hasSpec) {
        setFlag(element, FLAG_ANIMATION_SPEC, hasSpec);
    }

    public boolean stepRender() {
        hitTestRoots.clear();
        layoutRoots.clear();
        subtreeLayoutRoots.clear();
        geometryRoots.clear();
        visualChanges = false;
        if (!StyleFrameCache.isActive()) return false;
        if (flags.isEmpty()) return false;

        boolean requiresGeometryCommit = false;
        // Inherited motion values must be published before descendants sample
        // their base style. ConcurrentHashMap iteration order is undefined.
        List<Map.Entry<Element, Integer>> entries = new ArrayList<>(flags.entrySet());
        entries.sort(Comparator.comparingInt(entry -> entry.getKey() == null ? Integer.MAX_VALUE : entry.getKey().getDepth()));
        for (Map.Entry<Element, Integer> entry : entries) {
            Element element = entry.getKey();
            if (element == null || element.document != owner) {
                flags.remove(element);
                continue;
            }

            int value = entry.getValue() == null ? 0 : entry.getValue();
            boolean hasTransition = (value & FLAG_TRANSITION) != 0;
            boolean hasAnimationSpec = (value & FLAG_ANIMATION_SPEC) != 0;
            if (!hasTransition && !hasAnimationSpec) {
                flags.remove(element);
                lastMotionStyles.remove(element);
                continue;
            }

            Style base = element.getRawComputedStyle();

            if (hasAnimationSpec && !Animation.hasAnimationSpec(base)) {
                setHasAnimationSpec(element, false);
                hasAnimationSpec = false;
            }

            if (!hasTransition && !hasAnimationSpec) continue;

            visualChanges = true;

            MotionStyles motionStyles = lastMotionStyles.computeIfAbsent(element, ignored -> new MotionStyles());
            Style previousMotionStyle = motionStyles.initialized ? motionStyles.last : null;
            Style animated = motionStyles.work;
            Style previousBuffer = motionStyles.last;
            animated.copyFrom(base);
            boolean completedLayoutTransition = false;
            boolean completedTransformTransition = false;
            boolean completedRectTransition = false;
            if (hasTransition) {
                completedLayoutTransition = Transition.affectsLayout(element);
                completedTransformTransition = Transition.affectsTransform(element);
                completedRectTransition = Transition.affectsRect(element);
                boolean stillActive = Transition.updateStyle(element, animated);
                if (!stillActive) {
                    // The final sampled transition value can be identical to the raw target style.
                    // It still must invalidate the half-way committed geometry from the prior frame.
                    requiresGeometryCommit |= invalidateCompletedTransitionCaches(
                            element,
                            completedLayoutTransition,
                            completedTransformTransition,
                            completedRectTransition
                    );
                    setTransitionActive(element, false);
                }
            }
            if (hasAnimationSpec) {
                Animation.updateStyle(element, animated);
            }

            requiresGeometryCommit |= invalidateMotionCaches(
                    element,
                    previousMotionStyle == null ? base : previousMotionStyle,
                    animated
            );
            StyleFrameCache.put(element, animated);
            element.isVisible = "visible".equals(animated.visibility);
            motionStyles.last = animated;
            motionStyles.work = previousBuffer;
            motionStyles.initialized = true;

            Style inheritedBefore = previousMotionStyle == null ? base : previousMotionStyle;
            boolean visibilityChanged = !Objects.equals(inheritedBefore.visibility, animated.visibility);
            if (visibilityChanged) hitTestRoots.add(element);
            if (visibilityChanged || !Objects.equals(inheritedBefore.color, animated.color)) {
                refreshInheritedMotionSubtree(element);
            }

            if (!flags.containsKey(element)) {
                lastMotionStyles.remove(element);
            }
        }
        return requiresGeometryCommit;
    }

    public boolean hasVisualChanges() {
        return visualChanges;
    }

    private void refreshInheritedMotionSubtree(Element root) {
        if (root == null) return;
        ArrayDeque<Element> pending = new ArrayDeque<>(root.getRenderChildren());
        while (!pending.isEmpty()) {
            Element element = pending.removeFirst();
            if (element.document != owner) continue;
            element.refreshInheritedStyleForMotion();
            pending.addAll(element.getRenderChildren());
        }
    }

    public Set<Element> drainHitTestRoots() {
        return drainRoots(hitTestRoots);
    }

    public Set<Element> drainLayoutRoots() {
        return drainRoots(layoutRoots);
    }

    public Set<Element> drainSubtreeLayoutRoots() {
        return drainRoots(subtreeLayoutRoots);
    }

    public Set<Element> drainGeometryRoots() {
        return drainRoots(geometryRoots);
    }

    private boolean invalidateMotionCaches(Element element, Style base, Style animated) {
        Svg.invalidatePaintIfChanged(element, base, animated);
        boolean layout = LayoutInvalidation.motionAffectsLayout(base, animated);
        if (layout) invalidateLayoutMotion(element, base, animated);
        boolean transform = RenderElement.updateSampledStyle(element, base, animated, layout);
        if (transform) {
            geometryRoots.add(element);
            hitTestRoots.add(element);
        }
        return layout || transform;
    }

    private void invalidateLayoutMotion(Element element, Style base, Style animated) {

        if (LayoutInvalidation.motionAffectsFlow(base, animated)) layoutRoots.add(element);
        else subtreeLayoutRoots.add(element);
        hitTestRoots.add(LayoutInvalidation.motionChanged(element, base, animated));
    }

    private boolean invalidateCompletedTransitionCaches(Element element, boolean affectsLayout,
                                                        boolean affectsTransform, boolean affectsRect) {
        RenderElement renderer = element.getRenderer();
        boolean requiresGeometryCommit = false;
        if (affectsLayout) {
            Style style = element.getRawComputedStyle();
            invalidateLayoutMotion(element, style, style);
            requiresGeometryCommit = true;
        } else if (affectsRect) {
            element.getLayout().clearVisualBoxCache();
            renderer.background.clear();
            element.getLayout().invalidateStyleVersion();
        }
        if (affectsTransform) {
            element.getLayout().invalidateTransformVersion();
            geometryRoots.add(element);
            hitTestRoots.add(element);
            requiresGeometryCommit = true;
        }
        renderer.transform.clear();
        renderer.filter.clear();
        renderer.backdropFilter.clear();
        renderer.background.clear();
        renderer.text.clear();
        renderer.wrappedText.clear();
        return requiresGeometryCommit;
    }

    private void setFlag(Element element, int flag, boolean enabled) {
        if (element == null || element.document != owner) return;
        flags.compute(element, (e, old) -> {
            int value = old == null ? 0 : old;
            if (enabled) value |= flag;
            else value &= ~flag;
            return value == 0 ? null : value;
        });
        if (!flags.containsKey(element)) {
            lastMotionStyles.remove(element);
        }
    }

    private static final class MotionStyles {
        Style last = new Style();
        Style work = new Style();
        boolean initialized;
    }
}
