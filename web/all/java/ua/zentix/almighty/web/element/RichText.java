/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.element;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.behavior.SelectionUnits;
import ua.zentix.almighty.web.behavior.TextSelection;
import ua.zentix.almighty.web.behavior.richtext.RichTextEditing;
import ua.zentix.almighty.web.behavior.richtext.RichTextNavigation;
import ua.zentix.almighty.web.behavior.richtext.RichTextOperation;
import ua.zentix.almighty.web.behavior.richtext.RichTextRange;
import ua.zentix.almighty.web.behavior.richtext.RichTextSelection;
import ua.zentix.almighty.web.event.Event;
import ua.zentix.almighty.web.event.MouseEvent;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.render.Base;
import ua.zentix.almighty.web.render.Drawer;
import ua.zentix.almighty.web.render.Graph;
import ua.zentix.almighty.web.render.Operation;
import ua.zentix.almighty.web.render.PoseMatrices;
import ua.zentix.almighty.web.style.Text;
import ua.zentix.almighty.web.ui.ContextMenu;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class RichText extends Element {
    private static final int MAX_UNDO_STACK = 128;
    private static final Set<String> REGISTERED_CONTENT_STYLE_DOCUMENTS = ConcurrentHashMap.newKeySet();

    private static final String CONTENT_CSS = String.join("",
            "[contenteditable] h1{font-size:2em;font-weight:700;margin:0.67em 0;}",
            "[contenteditable] h2{font-size:1.5em;font-weight:700;margin:0.83em 0;}",
            "[contenteditable] h3{font-size:1.17em;font-weight:700;margin:1em 0;}",
            "[contenteditable] h4{font-size:1em;font-weight:700;margin:1.33em 0;}",
            "[contenteditable] h5{font-size:0.83em;font-weight:700;margin:1.67em 0;}",
            "[contenteditable] h6{font-size:0.67em;font-weight:700;margin:2.33em 0;}",
            "[contenteditable] p{margin:1em 0;}",
            "[contenteditable] blockquote{margin:1em 40px;}",
            "[contenteditable] ul,[contenteditable] ol{margin:1em 0;padding-left:40px;}",
            "[contenteditable] hr{border:none;border-top:1px solid #000000;margin:0.5em 0;}",
            "[contenteditable] a{color:#0000EE;text-decoration:underline;}",
            "[contenteditable] code,[contenteditable] pre{font-family:monospace;}",
            "[contenteditable] i,[contenteditable] em{font-style:oblique;}",
            "[contenteditable] img{max-width:100%;}");
    private final Deque<RichTextOperation> undoStack = new ArrayDeque<>();
    private final Deque<RichTextOperation> redoStack = new ArrayDeque<>();
    private long lastBlinkTime;
    private String focusValueSnapshot = "";
    private Element draggingObject = null;
    private int dragTargetOffset = -1;

    public RichText(Document document, String tagName) {
        super(document, tagName);
        ensureContentStyles(document);
        lastBlinkTime = System.currentTimeMillis();
        addInternalEventListener("mousedown", event -> {
            if (!(event instanceof MouseEvent mouse) || document == null) return;
            if (mouse.button != 0 && mouse.button != -1) return;
            document.clearAllTextSelectionsExcept(this);
            RichTextSelection selection = document.getRichTextSelection();
            Element hit = event.target instanceof Element targetElement ? targetElement : this;
            Element objectHit = hitAtomicObject(hit, mouse.clientX, mouse.clientY);
            if (objectHit != null) {
                Element objectBlock = blockOf(objectHit);
                int objectStart = SelectionUnits.baseOffsetOfDescendant(objectBlock, objectHit);
                selection.setRange(objectBlock, objectStart, objectBlock, objectStart + 1);
                draggingObject = objectHit;
                dragTargetOffset = -1;
            } else {
                selection.setFromPoint(hit, mouse, mouse.shiftKey);
                draggingObject = null;
                dragTargetOffset = -1;
            }
            document.setFocusedElement(this);
            event.preventDefault();
        });
        addInternalEventListener("mousemove", event -> {
            if (!(event instanceof MouseEvent mouse) || document == null) return;
            RichTextSelection selection = document.getRichTextSelection();
            if (draggingObject != null) {
                Element hit = event.target instanceof Element targetElement ? targetElement : this;
                SelectionUnits.UnitOffset target = TextSelection.resolveUnitOffset(hit, mouse.clientX, mouse.clientY);
                if (target != null && target.unit() != null) {
                    dragTargetOffset = target.offset();
                    selection.setCollapsed(target.unit(), target.offset());
                }
                return;
            }
            if (!selection.isSelecting() || document.getPressedElement() == null) return;
            Element hit = event.target instanceof Element targetElement ? targetElement : this;
            SelectionUnits.UnitOffset target = TextSelection.resolveUnitOffset(hit, mouse.clientX, mouse.clientY);
            if (target != null) {
                selection.extendTo(target.unit(), target.offset());
            }
        });
        addInternalEventListener("mouseup", event -> {
            if (document == null) return;
            RichTextSelection selection = document.getRichTextSelection();
            if (draggingObject != null) {
                Element object = draggingObject;
                int target = dragTargetOffset;
                draggingObject = null;
                dragTargetOffset = -1;
                if (target >= 0) {
                    RichTextEditing.moveObject(this, object, target);
                }
                selection.setSelecting(false);
                return;
            }
            selection.setSelecting(false);
        });
        addInternalEventListener("blur", event -> {
            if (document == null) return;
            document.getRichTextSelection().setSelecting(false);
            draggingObject = null;
            dragTargetOffset = -1;
            if (!Objects.equals(focusValueSnapshot, getInnerHTML())) {
                dispatchChangeEvent();
                focusValueSnapshot = getInnerHTML();
            }
        });
        addInternalEventListener("contextmenu", event -> {
            if (!(event instanceof MouseEvent mouse) || document == null) return;

            Element hit = event.target instanceof Element targetElement ? targetElement : this;
            SelectionUnits.UnitOffset target = TextSelection.resolveUnitOffset(hit, mouse.clientX, mouse.clientY);
            if (target != null) {
                RichTextSelection selection = document.getRichTextSelection();
                int[] range = selection.localRangeForUnit(target.unit());
                boolean inside = range != null && target.offset() >= range[0] && target.offset() <= range[1];
                if (!inside) {
                    selection.setCollapsed(target.unit(), target.offset());
                }
            }
            showContextMenu(mouse);
            event.preventDefault();
        });
        addInternalEventListener("focus", event -> focusValueSnapshot = getInnerHTML());
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private static void ensureContentStyles(Document document) {
        if (document == null) return;
        if (!REGISTERED_CONTENT_STYLE_DOCUMENTS.add(document.getUuid().toString())) return;
        document.registerUaStylesheet(CONTENT_CSS, "<richtext-content>");
    }

    private static Element hitAtomicObject(Element current, double x, double y) {
        if (current == null) return null;
        for (Node child : current.getRenderChildNodes()) {
            if (!(child instanceof Element childElement)) continue;
            if (SelectionUnits.isAtomicObject(childElement)) {
                Element.DOMRect rect = childElement.getBoundingClientRect();
                if (rect != null && rect.width > 0 && rect.height > 0
                        && x >= rect.x && x <= rect.x + rect.width
                        && y >= rect.y && y <= rect.y + rect.height) {
                    return childElement;
                }
                continue;
            }
            if (childElement instanceof AbstractText) continue;
            Element hit = hitAtomicObject(childElement, x, y);
            if (hit != null) return hit;
        }
        return null;
    }

    private static List<Element> collectAtomicObjects(Element current) {
        List<Element> objects = new ArrayList<>();
        collectAtomicObjectsRecursive(current, objects);
        return objects;
    }

    private static void collectAtomicObjectsRecursive(Element current, List<Element> out) {
        for (Node child : current.getRenderChildNodes()) {
            if (!(child instanceof Element childElement)) continue;
            if (SelectionUnits.isAtomicObject(childElement)) {
                out.add(childElement);
                continue;
            }
            if (childElement instanceof AbstractText) continue;
            collectAtomicObjectsRecursive(childElement, out);
        }
    }

    private static Element blockOf(Element object) {
        Element root = rootOf(object);
        for (Element e = object.parentElement; e != null; e = e.parentElement) {
            if (e == root) break;
            if (SelectionUnits.isSelectionUnit(e) && e != root) return e;
        }
        return root;
    }

    private static Element rootOf(Element element) {
        for (Element e = element; e != null; e = e.parentElement) {
            if (e instanceof RichText) return e;
        }
        return null;
    }

    private void showContextMenu(MouseEvent mouse) {
        if (document == null) return;
        RichTextSelection selection = document.getRichTextSelection();
        boolean hasSelection = selection != null && selection.isActive();
        boolean hasClipboard = Operation.getInternalClipboardHtml() != null
                || (Operation.getClipboardText() != null && !Operation.getClipboardText().isEmpty());
        List<ContextMenu.Item> items = new ArrayList<>();
        items.add(ContextMenu.Item.header("TEXT"));
        ContextMenu.Item cut = ContextMenu.Item.action("Cut", ContextMenu.Icons.DELETE, "Ctrl+X", this::cutSelection);
        ContextMenu.Item copy = ContextMenu.Item.action("Copy", ContextMenu.Icons.COPY, "Ctrl+C", this::copySelection);
        ContextMenu.Item paste = ContextMenu.Item.action("Paste", ContextMenu.Icons.REFRESH, "Ctrl+V", this::pasteClipboard);
        if (!hasSelection) {
            cut = cut.disabled();
            copy = copy.disabled();
        }
        if (!hasClipboard) {
            paste = paste.disabled();
        }
        items.add(cut);
        items.add(copy);
        items.add(paste);
        items.add(ContextMenu.Item.separator());
        items.add(ContextMenu.Item.action("Select All", ContextMenu.Icons.EDIT, "Ctrl+A", this::selectAllContent));
        ContextMenu.show(document, new Position(mouse.clientX, mouse.clientY), items);
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private void cutSelection() {
        copySelection();
        RichTextEditing.deleteSelection(this);
    }

    private void copySelection() {
        if (document == null) return;
        RichTextSelection selection = document.getRichTextSelection();
        if (selection == null || !selection.isActive()) return;
        RichTextRange range = selection.toRange();
        Operation.setClipboardText(selection.getSelectedText());
        Operation.setInternalClipboardHtml(range == null ? null : range.toHtml());
    }

    private void pasteClipboard() {
        if (document == null) return;
        String html = Operation.getInternalClipboardHtml();
        if (html != null) {
            RichTextEditing.pasteHtml(this, html);
        } else {
            RichTextEditing.pasteText(this, Operation.getClipboardText());
        }
    }

    private void selectAllContent() {
        if (document == null) return;
        document.getRichTextSelection().selectAllInRoot();
    }

    @Override
    public boolean canFocus() {
        return true;
    }

    public boolean canEditText() {
        String ce = getAttribute("contenteditable");
        if (ce != null && "false".equalsIgnoreCase(ce.trim())) return false;
        return !hasAttribute("readonly");
    }

    public void pushUndo(RichTextOperation operation) {
        if (operation == null) return;
        RichTextOperation top = undoStack.peek();
        if (top != null && operation.mergeableWith(top)) {
            undoStack.push(operation.merge(top));
        } else {
            undoStack.push(operation);
        }
        while (undoStack.size() > MAX_UNDO_STACK) undoStack.removeLast();
        redoStack.clear();
    }

    public boolean undoInternal() {
        if (undoStack.isEmpty()) return false;
        RichTextOperation operation = undoStack.pop();
        redoStack.push(operation);
        RichTextEditing.applyOperation(this, operation.inverse());
        RichTextRange.normalize(this);
        markHistoryDirty();
        return true;
    }

    public boolean redoInternal() {
        if (redoStack.isEmpty()) return false;
        RichTextOperation operation = redoStack.pop();
        undoStack.push(operation);
        RichTextEditing.applyOperation(this, operation);
        RichTextRange.normalize(this);
        markHistoryDirty();
        return true;
    }

    private void markHistoryDirty() {
        getRenderer().text.clear();
        if (document != null) {
            document.markDirty(this, Drawer.RELAYOUT | Drawer.REPAINT);
        }
    }

    private void dispatchChangeEvent() {
        if (document == null) return;
        Event event = new Event(this, "change", true);
        Event.markTrustedFromCurrentDispatch(event);
        Event.tiggerEvent(event);
    }

    @Override
    public void drawPhase(PoseStack poseStack, Base.RenderPhase phase) {
        super.drawPhase(poseStack, phase);
        if (phase != Base.RenderPhase.BODY || document == null) return;
        RichTextSelection selection = document.getRichTextSelection();
        if (selection == null) return;

        if (selection.isActive() && selection.getAnchorUnit() != null
                && rootOf(selection.getAnchorUnit()) == this) {
            drawObjectSelectionFrames(poseStack, selection);
        }

        if (!Element.isElementFocusing(this)) return;
        if (!selection.hasAnchor() || !selection.collapsed()) return;
        Element unit = selection.getAnchorUnit();
        if (unit == null || rootOf(unit) != this) return;

        RichTextNavigation.Caret caret = RichTextNavigation.caretPosition(unit, selection.getAnchorOffset());
        Text text = Text.of(unit == this ? this : unit);
        Graph.drawCursor(PoseMatrices.of(poseStack), (float) caret.x(), (float) caret.y(),
                (float) Math.max(caret.lineHeight(), Size.DEFAULT_LINE_HEIGHT),
                Text.getFontColor(unit), lastBlinkTime);
    }

    private void drawObjectSelectionFrames(PoseStack poseStack, RichTextSelection selection) {
        int[] range = selection.localRangeForUnit(this);
        if (range == null) return;
        for (Element object : collectAtomicObjects(this)) {
            Element block = blockOf(object);
            int objectStart = SelectionUnits.baseOffsetOfDescendant(block, object);
            if (objectStart < range[0] || objectStart >= range[1]) continue;
            Element.DOMRect rect = object.getBoundingClientRect();
            if (rect == null || rect.width <= 0 || rect.height <= 0) continue;
            drawSelectionFrame(poseStack, rect);
        }
    }

    private void drawSelectionFrame(PoseStack poseStack, Element.DOMRect rect) {
        int color = 0xFF1E90FF;
        float x0 = (float) rect.x - 1;
        float y0 = (float) rect.y - 1;
        float x1 = (float) (rect.x + rect.width) + 1;
        float y1 = (float) (rect.y + rect.height) + 1;
        Graph.drawFillRect(PoseMatrices.of(poseStack), x0, y0, x1, y0 + 1, color);
        Graph.drawFillRect(PoseMatrices.of(poseStack), x0, y1 - 1, x1, y1, color);
        Graph.drawFillRect(PoseMatrices.of(poseStack), x0, y0, x0 + 1, y1, color);
        Graph.drawFillRect(PoseMatrices.of(poseStack), x1 - 1, y0, x1, y1, color);
        float handle = 3f;
        float[][] corners = {{x0, y0}, {x1 - handle, y0}, {x0, y1 - handle}, {x1 - handle, y1 - handle}};
        for (float[] corner : corners) {
            Graph.drawFillRect(PoseMatrices.of(poseStack), corner[0], corner[1], corner[0] + handle, corner[1] + handle, color);
        }
    }
}
