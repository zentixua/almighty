/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.event;

import ua.zentix.almighty.web.behavior.ScrollModel;
import ua.zentix.almighty.web.init.*;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.render.CommittedGeometry;
import ua.zentix.almighty.web.render.DocumentLayerOrder;
import ua.zentix.almighty.web.render.GeometryQueryScope;
import ua.zentix.almighty.web.style.*;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.render.Drawer;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.event.Event;
import ua.zentix.almighty.web.render.Operation;
import ua.zentix.almighty.web.style.Cursor;

public class MouseEvent extends Event implements Cloneable {
    public static final int DOM_DELTA_PIXEL = 0;
    public static final int PRIMARY_POINTER_ID = 1;
    private static final long DOUBLE_CLICK_WINDOW_NS = 500_000_000L;
    public double clientX = 0;
    public double clientY = 0;
    public double pageX = 0;
    public double pageY = 0;
    public double offsetX = 0;
    public double offsetY = 0;
    public double movementX = 0;
    public double movementY = 0;
    public boolean altKey;
    public boolean shiftKey;
    public boolean controlKey;
    public double deltaX = 0;
    public double deltaY = 0;
    public int deltaMode = DOM_DELTA_PIXEL;
    public double scrollDelta = 0;
    public int button = -1;
    public int buttons = 0;
    public int pointerId = PRIMARY_POINTER_ID;
    public String pointerType = "mouse";
    public boolean isPrimary = true;
    public int clickCount = 0;

    public boolean activeElementRedirect = false;
    private NativeDispatchState nativeDispatchState = new NativeDispatchState();
    public MouseEvent(String type, Position mousePosition) {
        this(type, mousePosition, -1);
    }

    public MouseEvent(String type, Position mousePosition, int button) {
        this(type, mousePosition, button, true);
    }

    public MouseEvent(String type, Position mousePosition, int button, boolean readEnvironmentState) {
        super(null, type, true);
        if (mousePosition == null) {
            mousePosition = Position.ZERO;
        }
        clientX = mousePosition.x;
        clientY = mousePosition.y;
        pageX = clientX;
        pageY = clientY;
        if (readEnvironmentState) {
            altKey = isModifierPressed("key.keyboard.left.alt") || isModifierPressed("key.keyboard.right.alt");
            shiftKey = isModifierPressed("key.keyboard.left.shift") || isModifierPressed("key.keyboard.right.shift");
            controlKey = isModifierPressed("key.keyboard.left.control") || isModifierPressed("key.keyboard.right.control");
            this.buttons = resolveButtons();
        } else {
            altKey = false;
            shiftKey = false;
            controlKey = false;
            this.buttons = 0;
        }
        this.button = button;
    }

    public static boolean tiggerEvent(MouseEvent event) {

        if (Operation.shouldBlockScreenMouseEvents()) return false;
        try (GeometryQueryScope geometryScope = GeometryQueryScope.open()) {
            Cursor.refreshFromDocuments(new Position(event.clientX, event.clientY));
            List<Document> docs = DocumentLayerOrder.frontToBack(Document.getAll());
            if (docs == null || docs.isEmpty()) return false;

            for (Document document : docs) {
                if (document == null || document.inWorld || document.isManuallyRendered()) continue;
                boolean passThroughWheel = "wheel".equals(event.type) && !document.interceptsMouseEvents();
                MouseEvent documentEvent = passThroughWheel ? event.clone() : event;
                boolean consumed = tiggerEvent(documentEvent, document);
                if (documentEvent.isNativeConsumed()) {
                    return true;
                }
                if (consumed && !passThroughWheel) {
                    return true;
                }
                if (document.interceptsMouseEventsAt(new Position(event.clientX, event.clientY))) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Hover-style events that may be resolved without forcing deferred geometry to build. */
    private static boolean isPassiveProbe(String type) {
        return "mousemove".equals(type) || "mouseover".equals(type) || "mouseout".equals(type);
    }

    public static boolean tiggerEvent(MouseEvent event, Document document) {
        boolean[] consumed = {false};
        ua.zentix.almighty.web.render.PageGuard.run(document, () -> consumed[0] = tell(event, document));
        return consumed[0];
    }

    private static boolean tell(MouseEvent event, Document document) {
        try (GeometryQueryScope geometryScope = GeometryQueryScope.open()) {
            try (Document.ContextScope ignored = Document.withContext(document)) {
                double originalClientX = event == null ? 0 : event.clientX;
                double originalClientY = event == null ? 0 : event.clientY;
                event = adaptToDocumentViewport(event, document);
                Element activeElement = document.getPressedElement();
                Position detectionPos = new Position(event.clientX, event.clientY);

                Element target = isPassiveProbe(event.type)
                        ? document.hitTestIfComplete(detectionPos)
                        : document.hitTest(detectionPos);
                boolean consumed = triggerResolvedEvent(event, document, target, activeElement, true);
                if (document.interceptsMouseEventsAt(new Position(originalClientX, originalClientY))) {
                    event.consumeNative();
                }
                return consumed;
            }
        }
    }

    private static MouseEvent adaptToDocumentViewport(MouseEvent event, Document document) {
        if (event == null || document == null) return event;
        if (Math.abs(document.getViewportScaleX() - 1.0d) < 0.000001d
                && Math.abs(document.getViewportScaleY() - 1.0d) < 0.000001d) {
            return event;
        }

        MouseEvent adapted = event.clone();
        Position documentPosition = document.screenToDocumentPosition(new Position(event.clientX, event.clientY));
        adapted.clientX = documentPosition.x;
        adapted.clientY = documentPosition.y;
        adapted.pageX = documentPosition.x;
        adapted.pageY = documentPosition.y;
        adapted.movementX = event.movementX / document.getViewportScaleX();
        adapted.movementY = event.movementY / document.getViewportScaleY();
        adapted.deltaX = event.deltaX / document.getViewportScaleX();
        adapted.deltaY = event.deltaY / document.getViewportScaleY();
        adapted.scrollDelta = event.scrollDelta / document.getViewportScaleY();
        return adapted;
    }

    public static boolean dispatchToTarget(MouseEvent event, Document document, Element target) {
        try (GeometryQueryScope geometryScope = GeometryQueryScope.open()) {
            try (Document.ContextScope ignored = Document.withContext(document)) {
                return triggerResolvedEvent(event, document, target, document == null ? null : document.getPressedElement(), false);
            }
        }
    }

    private static void clearGlobalFocusExcept(Document keepFocusDoc) {
        Document.getAll().forEach(doc -> {
            if (doc != keepFocusDoc) {
                doc.clearFocus();
            }
        });
    }

    private static void clearGlobalSelectionsOnMouseDown(Document activeDoc, Element clickedTarget) {

        for (Document doc : Document.getAll()) {
            if (doc == null || doc == activeDoc) continue;
            doc.clearAllTextSelections();
        }
        if (clickedTarget == null && activeDoc != null) {
            activeDoc.clearAllTextSelections();
        }
    }

    private static void handleHoverChange(MouseEvent originalEvent, Element newTarget, Document document) {
        Element previousCursorElement = document.getPreviousCursorElement();
        if (previousCursorElement == newTarget) return;
        List<Element> oldChain = previousCursorElement != null ? previousCursorElement.getRoute() : Collections.emptyList();
        List<Element> newChain = newTarget != null ? newTarget.getRoute() : Collections.emptyList();

        for (Element element : oldChain) {
            if (!newChain.contains(element)) {
                element.setHover(false);

                MouseEvent out = originalEvent.clone();
                out.type = "mouseout";
                out.target = element;
                Event.triggerSingle(out);
                dispatchPointerCompatEvent(out, element, true);

                MouseEvent leave = originalEvent.clone();
                leave.type = "mouseleave";
                leave.target = element;
                Event.triggerSingle(leave);
                dispatchPointerCompatEvent(leave, element, true);
            }
        }

        for (int i = newChain.size() - 1; i >= 0; i--) {
            Element element = newChain.get(i);
            element.setHover(true);

            if (!oldChain.contains(element)) {
                MouseEvent over = originalEvent.clone();
                over.type = "mouseover";
                over.target = element;
                Event.triggerSingle(over);
                dispatchPointerCompatEvent(over, element, true);

                MouseEvent enter = originalEvent.clone();
                enter.type = "mouseenter";
                enter.target = element;
                Event.triggerSingle(enter);
                dispatchPointerCompatEvent(enter, element, true);
            }
        }
        document.setPreviousCursorElement(newTarget);
    }

    private static boolean applyScrollDefault(MouseEvent event) {
        double remaining = event.scrollDelta;
        if (!(event.target instanceof Element target) || !Double.isFinite(remaining) || remaining == 0) return false;
        Element[] route = target.getRouteArray();
        boolean horizontal = event.shiftKey && hasHorizontalRange(route);
        boolean changed = false;
        for (Element element : route) {
            if (!(horizontal ? element.hasHorizontalScrollRange() : element.hasVerticalScrollRange())) continue;
            double limit = ScrollModel.scrollLimit(element, horizontal);
            double beforeLeft = element.getTargetScrollLeft();
            double beforeTop = element.getTargetScrollTop();

            double start = Math.max(0, Math.min(limit, horizontal ? beforeLeft : beforeTop));
            double requested = start + remaining;
            double next = Math.max(0, Math.min(limit, requested));
            if (next == start) continue;

            if (horizontal) element.setScrollLeft(next);
            else element.setScrollTop(next);
            if (element.document != null) element.document.markDirty(element, Drawer.REPAINT);
            element.dispatchScrollEventIfChanged(beforeLeft, beforeTop);
            changed = true;
            remaining = requested - next;
            if (remaining == 0) break;
        }
        return changed;
    }

    private static boolean hasHorizontalRange(Element[] route) {
        for (Element element : route) {
            if (element.hasHorizontalScrollRange()) return true;
        }
        return false;
    }

    private static boolean triggerResolvedEvent(MouseEvent event, Document document, Element target, Element activeElement, boolean resolveGeometry) {
        boolean consumed = false;

        if (resolveGeometry && target != null) {
            setTargetOffset(event, target);
        }

        event.target = target;

        if (event.type.equals("mousemove")) handleHoverChange(event, target, document);
        if (event.type.equals("mousedown") && target != null && target.handleScrollbarMouseDown(event)) {
            document.setPressedElement(target);
            return true;
        }
        if (event.type.equals("mousemove") && activeElement != null
                && activeElement.isScrollbarInteractionActive()
                && activeElement.handleScrollbarMouseMove(event)) {
            return true;
        }
        if (event.type.equals("mouseup") && activeElement != null
                && activeElement.isScrollbarInteractionActive()
                && activeElement.handleScrollbarMouseUp(event)) {
            document.setPressedElement(null);
            return true;
        }
        if (event.type.equals("mousedown")) {
            clearGlobalSelectionsOnMouseDown(document, target);
            event.clickCount = document.advanceClickSequence(target, event.button,
                    event.clientX, event.clientY, System.nanoTime(), DOUBLE_CLICK_WINDOW_NS);
            Event.runWithEventTrust(event, () -> {
                if (target != null) {
                    document.setPressedElement(target);
                    if (target.canFocus()) {
                        clearGlobalFocusExcept(document);
                        document.setFocusedElement(target);
                    } else {
                        document.setFocusedElement(null);
                    }
                }
            });
        }

        if (target != null) {
            consumed |= Event.tiggerEvent(event);
            consumed |= dispatchPointerCompatEvent(event, target, false);
        }

        if (target != null && event.type.equals("wheel") && !event.defaultPrevented) {
            AtomicBoolean scrollConsumed = new AtomicBoolean(false);
            Event.runWithEventTrust(event, () -> scrollConsumed.set(applyScrollDefault(event)));
            consumed |= scrollConsumed.get();
        }

        if ((event.type.equals("mousemove") || event.type.equals("mouseup")) && activeElement != null && activeElement != target) {
            MouseEvent activeEvent = event.clone();
            activeEvent.target = activeElement;
            activeEvent.activeElementRedirect = true;
            if (resolveGeometry) {
                setTargetOffset(activeEvent, activeElement);
            }
            consumed |= Event.triggerSingle(activeEvent);
        }

        if (event.type.equals("mouseup")) {
            AtomicBoolean followupConsumed = new AtomicBoolean(false);
            Event.runWithEventTrust(event, () -> {
                followupConsumed.set(dispatchMouseUpFollowupEvents(document, event, target, activeElement));
                document.setPressedElement(null);
            });
            consumed |= followupConsumed.get();
        }

        return consumed;
    }

    private static boolean dispatchMouseUpFollowupEvents(Document document, MouseEvent originalEvent, Element target, Element activeElement) {
        if (document == null || target == null || activeElement == null) return false;
        Element activationTarget = nearestCommonInclusiveAncestor(activeElement, target);
        if (activationTarget == null
                || activeElement.isDisabled()
                || target.isDisabled()
                || activationTarget.isDisabled()) return false;

        boolean consumed = false;
        if (originalEvent.button == 0) {
            MouseEvent click = originalEvent.clone();
            click.type = "click";
            click.clickCount = document.getClickCount();
            click.target = activationTarget;
            click.cancelable = true;
            consumed |= Event.tiggerEvent(click);
            if (!click.defaultPrevented) {
                Element defaultActionTarget = activationTarget.resolveClickActivationTarget();
                if (defaultActionTarget != null && !defaultActionTarget.isDisabled()) {
                    defaultActionTarget.handleClickDefault();
                    consumed = true;
                }
            }

            if (document.registerClickAndCheckDoubleClick(activationTarget, originalEvent.button, System.nanoTime(), DOUBLE_CLICK_WINDOW_NS)) {
                MouseEvent dblclick = originalEvent.clone();
                dblclick.type = "dblclick";
                dblclick.clickCount = 2;
                dblclick.target = activationTarget;
                dblclick.cancelable = true;
                consumed |= Event.tiggerEvent(dblclick);
            }
        } else if (originalEvent.button == 1) {
            MouseEvent contextmenu = originalEvent.clone();
            contextmenu.type = "contextmenu";
            contextmenu.target = activationTarget;
            contextmenu.cancelable = true;
            consumed |= Event.tiggerEvent(contextmenu);
        }
        return consumed;
    }

    /**
     * UI Events defines click activation against the nearest common inclusive
     * ancestor of the press and release targets. A layout/paint update may make
     * the exact hit node change from a control to one of its descendants (or
     * between sibling descendants) without the pointer ever leaving the control.
     */
    private static Element nearestCommonInclusiveAncestor(Element first, Element second) {
        if (first == null || second == null) return null;
        for (Element candidate = first; candidate != null; candidate = candidate.parentElement) {
            if (candidate.contains(second)) return candidate;
        }
        return null;
    }

    private static boolean dispatchPointerCompatEvent(MouseEvent source, Element target, boolean singleTargetOnly) {
        if (source == null || target == null) return false;
        String compatType = switch (source.type) {
            case "mousedown" -> "pointerdown";
            case "mouseup" -> "pointerup";
            case "mousemove" -> "pointermove";
            case "mouseover" -> "pointerover";
            case "mouseout" -> "pointerout";
            case "mouseenter" -> "pointerenter";
            case "mouseleave" -> "pointerleave";
            default -> null;
        };
        if (compatType == null) return false;

        MouseEvent pointerEvent = source.clone();
        pointerEvent.type = compatType;
        pointerEvent.target = target;
        if ("pointerenter".equals(compatType) || "pointerleave".equals(compatType)) {
            pointerEvent.bubbles = false;
            singleTargetOnly = true;
        }
        return singleTargetOnly ? Event.triggerSingle(pointerEvent) : Event.tiggerEvent(pointerEvent);
    }

    public static boolean checkCursor(Element element, Position mousePos) {
        if (mousePos == null) return false;
        var box = CommittedGeometry.hitBox(element);
        if (box == null) return false;
        double[] local = CommittedGeometry.toLocalPoint(element, mousePos.x, mousePos.y);
        return box.contains(local[0], local[1]);
    }

    private static void setTargetOffset(MouseEvent event, Element element) {
        var box = CommittedGeometry.hitBox(element);
        if (box == null) return;
        double[] local = CommittedGeometry.toLocalPoint(element, event.clientX, event.clientY);
        event.offsetX = local[0] - box.x();
        event.offsetY = local[1] - box.y();
    }

    private static boolean isModifierPressed(String key) {
        try {
            return Operation.isKeyPressed(key);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int resolveButtons() {
        try {
            return Operation.getMouseButtons();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    public boolean getCtrlKey() {
        return controlKey;
    }

    /**
     * Prevents the originating Minecraft input event after AUI dispatch completes.
     */
    public void consumeNative() {
        nativeDispatchState.consumed = true;
    }

    public boolean isNativeConsumed() {
        return nativeDispatchState.consumed;
    }

    @Override
    public MouseEvent clone() {
        MouseEvent copy = new MouseEvent(type, new Position(clientX, clientY), button, false);
        copyTo(copy);
        copy.clientX = clientX;
        copy.clientY = clientY;
        copy.pageX = pageX;
        copy.pageY = pageY;
        copy.offsetX = offsetX;
        copy.offsetY = offsetY;
        copy.movementX = movementX;
        copy.movementY = movementY;
        copy.altKey = altKey;
        copy.shiftKey = shiftKey;
        copy.controlKey = controlKey;
        copy.deltaX = deltaX;
        copy.deltaY = deltaY;
        copy.deltaMode = deltaMode;
        copy.scrollDelta = scrollDelta;
        copy.button = button;
        copy.buttons = buttons;
        copy.pointerId = pointerId;
        copy.pointerType = pointerType;
        copy.isPrimary = isPrimary;
        copy.clickCount = clickCount;
        copy.activeElementRedirect = activeElementRedirect;
        copy.nativeDispatchState = nativeDispatchState;
        return copy;
    }

    private static final class NativeDispatchState {
        private boolean consumed;
    }
}
