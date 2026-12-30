/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior.richtext;

import ua.zentix.almighty.web.behavior.SelectionUnits;
import ua.zentix.almighty.web.dom.TextNode;
import ua.zentix.almighty.web.element.RichText;
import ua.zentix.almighty.web.event.Event;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.render.Drawer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class RichTextEditing {
    private static final Set<String> ALLOWED_TAGS = Set.of(
            "DIV", "SPAN", "B", "STRONG", "I", "EM", "U", "S", "BR", "A", "IMG", "P",
            "H1", "H2", "H3", "H4", "H5", "H6", "BLOCKQUOTE", "UL", "OL", "LI");
    private static final Set<String> DANGEROUS_TAGS = Set.of(
            "SCRIPT", "STYLE", "LINK", "IFRAME", "OBJECT", "EMBED");

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public static boolean insertText(RichText element, String text) {
        if (element == null || text == null || text.isEmpty()) return false;
        return transform(element, "insertText", text, (rich, selection) -> {
            Element unit = selection.getAnchorUnit();
            int anchor = selection.getAnchorOffset();
            List<RichTextOperation> ops = new ArrayList<>();
            int at = replaceSelectionOps(unit, selection, anchor, ops);
            ops.add(RichTextOperation.insertText(unit, at, text, at, at + text.length()));
            return ops;
        });
    }

    public static boolean deleteBackward(RichText element) {
        return transform(element, "deleteContentBackward", null, (rich, selection) -> {
            Element unit = selection.getAnchorUnit();
            int offset = selection.getAnchorOffset();
            if (selection.collapsed()) {
                if (unit != null && unit != rich && offset <= 0) {
                    Element previous = previousSiblingBlock(unit);
                    if (previous == null || !previous.tagName.equals(unit.tagName)) return List.of();
                    int mergeOffset = flattenedLength(previous);
                    return List.of(RichTextOperation.mergeBackward(unit, mergeOffset, offset, mergeOffset));
                }
                if (offset <= 0) return List.of();
                return List.of(deleteHtmlOp(unit, offset - 1, offset, offset, offset - 1));
            }
            return deleteSelectionOps(rich, selection);
        });
    }

    public static boolean deleteForward(RichText element) {
        return transform(element, "deleteContentForward", null, (rich, selection) -> {
            Element unit = selection.getAnchorUnit();
            int offset = selection.getAnchorOffset();
            if (selection.collapsed()) {
                int length = flattenedLength(unit);

                if (unit != null && unit != rich && offset >= length) {
                    Element next = nextSiblingBlock(unit);
                    if (next == null || !next.tagName.equals(unit.tagName)) return List.of();
                    int nextLength = flattenedLength(next);
                    return List.of(RichTextOperation.mergeForward(unit, nextLength, next.tagName, offset, offset));
                }
                if (offset >= length) return List.of();
                return List.of(deleteHtmlOp(unit, offset, offset + 1, offset, offset));
            }
            return deleteSelectionOps(rich, selection);
        });
    }

    public static boolean insertParagraph(RichText element) {
        return transform(element, "insertParagraph", null, (rich, selection) -> {
            Element unit = selection.getAnchorUnit();
            int anchor = selection.getAnchorOffset();
            List<RichTextOperation> ops = new ArrayList<>();
            int at = replaceSelectionOps(unit, selection, anchor, ops);
            if (unit != null && unit != rich) {
                ops.add(RichTextOperation.splitBlock(unit, at, unit.tagName, at, 0));
            } else {
                ops.add(RichTextOperation.insertBr(unit != null ? unit : rich, at, at, at + 1));
            }
            return ops;
        });
    }

    public static boolean deleteSelection(RichText element) {
        return transform(element, "deleteByCut", null, (rich, selection) -> deleteSelectionOps(rich, selection));
    }

    public static boolean moveObject(RichText element, Element object, int targetOffset) {
        if (element == null || object == null || element.document == null || !element.canEditText()) return false;
        if (object.getParentNode() == null) return false;
        RichTextSelection selection = element.document.getRichTextSelection();
        if (selection == null || !selection.hasAnchor()) return false;
        Element objectUnit = blockOf(element, object);
        if (selection.getAnchorUnit() != objectUnit) return false;
        int objectStart = SelectionUnits.baseOffsetOfDescendant(objectUnit, object);
        if (objectStart == targetOffset) return false;

        int insertAt = targetOffset > objectStart ? targetOffset - 1 : targetOffset;
        int before = selection.getAnchorOffset();
        String html = RichTextRange.fromUnitOffsets(objectUnit, objectStart, objectStart + 1).toHtml();
        if (html.isEmpty()) return false;
        List<RichTextOperation> operations = new ArrayList<>();
        operations.add(RichTextOperation.deleteHtml(objectUnit, objectStart, objectStart + 1, html, before, objectStart));
        operations.add(RichTextOperation.insertHtml(objectUnit, insertAt, html, insertAt, insertAt + 1));
        return transformOperations(element, "moveObject", html, operations);
    }

    public static boolean pasteText(RichText element, String text) {
        if (element == null || text == null || text.isEmpty()) return false;
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.isEmpty()) return false;
        return transform(element, "insertFromPaste", normalized, (rich, selection) -> {
            Element unit = selection.getAnchorUnit();
            int anchor = selection.getAnchorOffset();
            List<RichTextOperation> ops = new ArrayList<>();
            int at = replaceSelectionOps(unit, selection, anchor, ops);
            ops.add(RichTextOperation.insertText(unit, at, normalized, at, at + normalized.length()));
            return ops;
        });
    }

    public static boolean pasteHtml(RichText element, String html) {
        if (element == null || html == null) return false;
        String insertHtml = protectWhitespace(sanitizeHtml(element, protectWhitespace(html)));
        if (insertHtml.isEmpty()) return false;
        int insertedLength = htmlTextLength(element, insertHtml);
        if (insertedLength <= 0) return false;
        return transform(element, "insertFromPaste", insertHtml, (rich, selection) -> {
            Element unit = selection.getAnchorUnit();
            int anchor = selection.getAnchorOffset();
            List<RichTextOperation> ops = new ArrayList<>();
            int at = replaceSelectionOps(unit, selection, anchor, ops);
            ops.add(RichTextOperation.insertHtml(unit, at, insertHtml, at, at + insertedLength));
            return ops;
        });
    }

    public static boolean undo(RichText element) {
        if (element == null || !element.canEditText()) return false;
        if (!dispatchBeforeInput(element, "historyUndo", null)) return false;
        if (!element.undoInternal()) return false;
        dispatchInput(element, "historyUndo", null);
        return true;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public static boolean redo(RichText element) {
        if (element == null || !element.canEditText()) return false;
        if (!dispatchBeforeInput(element, "historyRedo", null)) return false;
        if (!element.redoInternal()) return false;
        dispatchInput(element, "historyRedo", null);
        return true;
    }

    private static int replaceSelectionOps(Element unit, RichTextSelection selection, int anchor,
                                           List<RichTextOperation> ops) {
        if (!selection.collapsed()) {
            int[] range = selectionRangeIn(selection, unit);
            if (range == null) return anchor;
            ops.add(deleteHtmlOp(unit, range[0], range[1], anchor, range[0]));
            return range[0];
        }
        return anchor;
    }

    private static int[] selectionRangeIn(RichTextSelection selection, Element unit) {
        int[] range = selection.localRangeForUnit(unit);
        if (range != null) return range;
        return new int[]{0, flattenedLength(unit)};
    }

    private static List<RichTextOperation> deleteSelectionOps(RichText rich, RichTextSelection selection) {
        if (selection.collapsed()) return List.of();
        Element anchor = selection.getAnchorUnit();
        Element end = selection.getEndUnit();
        if (anchor == null || end == null) return List.of();
        if (anchor == end) {
            int[] range = selectionRangeIn(selection, anchor);
            return List.of(deleteHtmlOp(anchor, range[0], range[1],
                    selection.getAnchorOffset(), range[0]));
        }

        List<Element> units = richTextUnits(rich);
        int anchorIndex = units.indexOf(anchor);
        int endIndex = units.indexOf(end);
        if (anchorIndex < 0 || endIndex < 0) return List.of();
        int minIndex = Math.min(anchorIndex, endIndex);
        int maxIndex = Math.max(anchorIndex, endIndex);
        boolean reversed = anchorIndex > endIndex
                || (anchorIndex == endIndex && selection.getAnchorOffset() > selection.getEndOffset());
        List<RichTextOperation> ops = new ArrayList<>();
        for (int i = minIndex; i <= maxIndex; i++) {
            Element unit = units.get(i);
            int length = flattenedLength(unit);
            int start;
            int endOffset;
            if (i == minIndex) {
                int boundary = reversed ? selection.getEndOffset() : selection.getAnchorOffset();
                start = Math.min(boundary, length);
                endOffset = length;
            } else if (i == maxIndex) {
                int boundary = reversed ? selection.getAnchorOffset() : selection.getEndOffset();
                start = 0;
                endOffset = Math.max(0, Math.min(boundary, length));
            } else {
                start = 0;
                endOffset = length;
            }
            if (start >= endOffset) continue;
            ops.add(deleteHtmlOp(unit, start, endOffset, selection.getAnchorOffset(), start));
        }
        return ops;
    }

    private static RichTextOperation deleteHtmlOp(Element unit, int start, int end, int before, int after) {
        RichTextRange range = RichTextRange.fromUnitOffsets(unit, start, end);
        String html = range == null ? "" : range.toHtml();
        return RichTextOperation.deleteHtml(unit, start, end, html, before, after);
    }

    private static List<Element> richTextUnits(RichText rich) {
        List<Element> result = new ArrayList<>();
        if (SelectionUnits.isSelectionUnit(rich)) result.add(rich);
        collectUnits(rich, result);
        return result;
    }

    private static void collectUnits(Element current, List<Element> out) {
        for (Node child : current.getChildNodes()) {
            if (!(child instanceof Element childElement)) continue;
            if (SelectionUnits.isSelectionUnit(childElement)) {
                out.add(childElement);
                continue;
            }
            collectUnits(childElement, out);
        }
    }

    private static Element previousSiblingBlock(Element block) {
        Node previous = block.getPreviousSibling();
        return previous instanceof Element element ? element : null;
    }

    private static Element nextSiblingBlock(Element block) {
        Node next = block.getNextSibling();
        return next instanceof Element element ? element : null;
    }

    private static boolean isInRichText(Element richtext, Element unit) {
        for (Element e = unit; e != null; e = e.parentElement) {
            if (e == richtext) return true;
        }
        return false;
    }

    private static Element blockOf(RichText rich, Element object) {
        for (Element e = object.parentElement; e != null; e = e.parentElement) {
            if (e == rich) break;
            if (e != rich && SelectionUnits.isSelectionUnit(e)) return e;
        }
        return rich;
    }

    private static int flattenedLength(Element unit) {
        String flattened = SelectionUnits.flattenedSelectableText(unit);
        return flattened == null ? 0 : flattened.length();
    }

    private static int htmlTextLength(RichText rich, String protectedHtml) {
        Element wrapper = rich.document.createHTML("<div contenteditable>" + protectedHtml + "</div>");
        if (wrapper == null) return 0;
        return rawCharCount(wrapper);
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private static int rawCharCount(Element element) {
        int count = 0;
        for (Node child : element.getChildNodes()) {
            if (child instanceof TextNode textNode) {
                count += textNode.getTextContent().length();
            } else if (child instanceof Element childElement) {
                if (SelectionUnits.isLineBreak(childElement) || SelectionUnits.isAtomicObject(childElement)) {
                    count += 1;
                } else {
                    count += rawCharCount(childElement);
                }
            }
        }
        return count;
    }

    public static void applyOperation(RichText element, RichTextOperation operation) {
        if (element == null || element.document == null || operation == null) return;
        RichTextSelection selection = element.document.getRichTextSelection();
        boolean customCaret = false;
        switch (operation.type()) {
            case "insertText" -> insertNodesAt(operation.unit(), operation.start(),
                    List.of(element.document.createTextNode(operation.text())));
            case "deleteText" -> deleteRange(operation.unit(), operation.start(),
                    operation.start() + operation.text().length(), false);
            case "insertHtml" -> insertHtmlAt(operation.unit(), operation.start(), operation.html());
            case "deleteHtml" -> deleteRange(operation.unit(), operation.start(), operation.end(), true);
            case "insertBr" -> insertNodesAt(operation.unit(), operation.start(),
                    List.of(element.document.createElement("BR")));
            case "deleteBr" -> deleteRange(operation.unit(), operation.start(), operation.start() + 1, true);
            case "splitBlock" -> {
                Element newBlock = splitBlockAt(element, selection, operation);
                if (newBlock != null) selection.setCollapsed(newBlock, 0);
                customCaret = true;
            }
            case "mergeBackward" -> {
                Element merged = mergeBackwardAt(element, selection, operation);
                if (merged != null) selection.setCollapsed(merged, operation.start());
                customCaret = true;
            }
            case "mergeForward" -> {
                Element merged = mergeForwardAt(element, selection, operation);
                if (merged != null) selection.setCollapsed(merged, operation.start());
                customCaret = true;
            }
            default -> throw new IllegalStateException("unknown operation type: " + operation.type());
        }
        if (!customCaret && selection != null && selection.hasAnchor()) {
            Element unit = operation.unit();
            if (!isInRichText(element, unit)) unit = element;
            int length = flattenedLength(unit);
            selection.setCollapsed(unit, Math.max(0, Math.min(operation.cursorAfter(), length)));
        }
    }

    private static Element splitBlockAt(RichText element, RichTextSelection selection, RichTextOperation operation) {
        Element block = selection != null && selection.getAnchorUnit() != null
                ? selection.getAnchorUnit() : operation.unit();
        if (block == null) return null;
        int offset = Math.max(0, Math.min(operation.start(), flattenedLength(block)));
        RichTextRange.RichTextEndpoint point = RichTextRange.fromUnitOffset(block, offset);
        Node startNode;
        if (point.container() instanceof TextNode textNode) {
            int nodeOffset = Math.max(0, Math.min(point.offset(), textNode.getTextContent().length()));
            if (nodeOffset >= textNode.getTextContent().length()) {
                startNode = textNode.getNextSibling();
            } else if (nodeOffset <= 0) {
                startNode = textNode;
            } else {
                startNode = textNode.splitText(nodeOffset);
            }
        } else if (point.container() instanceof Element containerElement) {
            int index = Math.max(0, Math.min(point.offset(), containerElement.getChildNodes().size()));
            startNode = index < containerElement.getChildNodes().size()
                    ? containerElement.getChildNodes().get(index) : null;
        } else {
            startNode = null;
        }
        String tag = operation.html() != null && !operation.html().isEmpty() ? operation.html() : block.tagName;
        Element newBlock = element.document.createElement(tag);
        for (Node node = startNode; node != null; ) {
            Node next = node.getNextSibling();
            newBlock.appendChild(node);
            node = next;
        }
        block.getParentNode().insertBefore(newBlock, block.getNextSibling());
        return newBlock;
    }

    private static Element mergeBackwardAt(RichText element, RichTextSelection selection, RichTextOperation operation) {
        Element block = selection != null && selection.getAnchorUnit() != null
                ? selection.getAnchorUnit() : operation.unit();
        if (block == null) return null;
        Node previous = block.getPreviousSibling();
        if (!(previous instanceof Element previousBlock)) return null;
        List<Node> children = new ArrayList<>(block.getChildNodes());
        for (Node child : children) {
            previousBlock.appendChild(child);
        }
        Node parent = block.getParentNode();
        if (parent != null) parent.removeChild(block);
        return previousBlock;
    }

    private static Element mergeForwardAt(RichText element, RichTextSelection selection, RichTextOperation operation) {
        Element block = selection != null && selection.getAnchorUnit() != null
                ? selection.getAnchorUnit() : operation.unit();
        if (block == null) return null;
        Node next = block.getNextSibling();
        if (!(next instanceof Element nextBlock)) return null;
        List<Node> children = new ArrayList<>(nextBlock.getChildNodes());
        for (Node child : children) {
            block.appendChild(child);
        }
        Node parent = nextBlock.getParentNode();
        if (parent != null) parent.removeChild(nextBlock);
        return block;
    }

    private static void deleteRange(Element unit, int start, int end, boolean removeElements) {
        RichTextRange range = RichTextRange.fromUnitOffsets(unit, start, end);
        if (range != null) range.deleteContents(removeElements);
    }

    private static void insertHtmlAt(Element unit, int at, String html) {
        if (unit == null || unit.document == null) return;
        Element wrapper = unit.document.createHTML("<div contenteditable>" + protectWhitespace(html) + "</div>");
        if (wrapper == null) return;
        List<Node> nodes = new ArrayList<>(wrapper.getChildNodes());
        insertNodesAt(unit, at, nodes);
    }

    static String protectWhitespace(String html) {
        if (html == null || html.isEmpty()) return html;
        if (html.trim().isEmpty()) return "&#32;";
        return html.replaceAll("(^|>)([ \\t\\r\\n]+)", "$1&#32;");
    }

    private static void insertNodesAt(Element unit, int at, List<Node> nodes) {
        if (unit == null || nodes.isEmpty()) return;
        RichTextRange.RichTextEndpoint point = RichTextRange.fromUnitOffset(unit, at);
        Node parent;
        Node reference;
        if (point.container() instanceof TextNode textNode) {
            int offset = Math.max(0, Math.min(point.offset(), textNode.getTextContent().length()));
            if (offset >= textNode.getTextContent().length()) {
                parent = textNode.getParentNode();
                reference = textNode.getNextSibling();
            } else if (offset <= 0) {
                parent = textNode.getParentNode();
                reference = textNode;
            } else {
                TextNode tail = textNode.splitText(offset);
                parent = textNode.getParentNode();
                reference = tail;
            }
        } else if (point.container() instanceof Element containerElement) {
            int index = Math.max(0, Math.min(point.offset(), containerElement.getChildNodes().size()));
            parent = containerElement;
            reference = index < containerElement.getChildNodes().size()
                    ? containerElement.getChildNodes().get(index) : null;
        } else {
            return;
        }
        for (Node node : nodes) {
            parent.insertBefore(node, reference);
        }
    }

    private static boolean transform(RichText element, String inputType, String data, OpFactory factory) {
        if (element == null || element.document == null || !element.canEditText()) return false;
        RichTextSelection selection = element.document.getRichTextSelection();
        if (selection == null || !selection.hasAnchor()) return false;
        if (!isInRichText(element, selection.getAnchorUnit())) {

            String flat = SelectionUnits.flattenedSelectableText(element);
            int length = flat == null ? 0 : flat.length();
            selection.setCollapsed(element, length);
            if (!isInRichText(element, selection.getAnchorUnit())) return false;
        }
        if (!dispatchBeforeInput(element, inputType, data)) return false;

        List<RichTextOperation> operations = factory.create(element, selection);
        if (operations.isEmpty()) return false;
        return applyAndRecord(element, operations, inputType, data);
    }

    private static boolean transformOperations(RichText element, String inputType, String data,
                                               List<RichTextOperation> operations) {
        if (element == null || element.document == null || !element.canEditText()) return false;
        RichTextSelection selection = element.document.getRichTextSelection();
        if (selection == null || !selection.hasAnchor()) return false;
        if (!isInRichText(element, selection.getAnchorUnit())) return false;
        if (operations == null || operations.isEmpty()) return false;
        if (!dispatchBeforeInput(element, inputType, data)) return false;
        return applyAndRecord(element, operations, inputType, data);
    }

    private static boolean applyAndRecord(RichText element, List<RichTextOperation> operations,
                                          String inputType, String data) {
        for (RichTextOperation operation : operations) {
            applyOperation(element, operation);
            element.pushUndo(operation);
        }
        RichTextRange.normalize(element);
        markTransformDirty(element);
        dispatchInput(element, inputType, data);
        return true;
    }

    private static void markTransformDirty(RichText element) {
        element.getRenderer().text.clear();
        element.addDirtyFlags(Drawer.REPAINT);
        if (element.document != null) {
            element.document.markDirty(element, Drawer.RELAYOUT | Drawer.REPAINT);
        }
    }

    private static boolean dispatchBeforeInput(RichText element, String inputType, String data) {
        Event.InputEvent event = new Event.InputEvent(element, "beforeinput", true, inputType, data);
        event.cancelable = true;
        Event.markTrustedFromCurrentDispatch(event);
        Event.tiggerEvent(event);
        return !event.defaultPrevented;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private static void dispatchInput(RichText element, String inputType, String data) {
        Event.InputEvent event = new Event.InputEvent(element, "input", true, inputType, data);
        Event.markTrustedFromCurrentDispatch(event);
        Event.tiggerEvent(event);
    }

    public static String sanitizeHtml(RichText element, String html) {
        if (html == null || html.isEmpty()) return "";
        Element wrapper;
        try {
            wrapper = element.document.createHTML("<div contenteditable>" + html + "</div>");
        } catch (Exception ignored) {
            return "";
        }
        if (wrapper == null) return "";
        sanitizeNode(wrapper);
        return wrapper.getInnerHTML();
    }

    private static void sanitizeNode(Element element) {
        List<Node> children = new ArrayList<>(element.getChildNodes());
        for (Node child : children) {
            if (!(child instanceof Element childElement)) continue;
            String tag = childElement.tagName.toUpperCase(Locale.ROOT);
            if (!ALLOWED_TAGS.contains(tag)) {
                if (DANGEROUS_TAGS.contains(tag)) {
                    element.removeChild(childElement);
                } else {
                    sanitizeNode(childElement);
                    Node next = childElement.getNextSibling();
                    List<Node> lifted = new ArrayList<>(childElement.getChildNodes());
                    for (Node node : lifted) {
                        element.insertBefore(node, next);
                    }
                    element.removeChild(childElement);
                }
                continue;
            }
            filterAttributes(childElement);
            sanitizeNode(childElement);
        }
    }

    private static void filterAttributes(Element element) {
        Map<String, String> attributes = element.getAttributes();
        for (String name : new ArrayList<>(attributes.keySet())) {
            String lower = name.toLowerCase(Locale.ROOT);
            boolean allowed = "style".equals(lower)
                    || ("href".equals(lower) && "A".equals(element.tagName))
                    || (("src".equals(lower) || "alt".equals(lower)) && "IMG".equals(element.tagName));
            if (!allowed) {
                attributes.remove(name);
            }
        }
    }

    private interface OpFactory {
        List<RichTextOperation> create(RichText element, RichTextSelection selection);
    }
}

