/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.behavior.richtext.RichTextEditing;
import ua.zentix.almighty.web.behavior.richtext.RichTextRange;
import ua.zentix.almighty.web.behavior.richtext.RichTextSelection;
import ua.zentix.almighty.web.element.AbstractText;
import ua.zentix.almighty.web.element.EmbeddedFrame;
import ua.zentix.almighty.web.element.Input;
import ua.zentix.almighty.web.element.RichText;
import ua.zentix.almighty.web.element.Select;
import ua.zentix.almighty.web.event.KeyEvent;
import ua.zentix.almighty.web.event.MouseEvent;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.layout.Position;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import org.lwjgl.sdl.SDLScancode;
import ua.zentix.almighty.web.event.Event;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.world.WorldWindow;

import java.util.ArrayList;
import java.util.List;

import static ua.zentix.almighty.web.spi.DeveloperTools.TOOLS;

public class Operation {
    private static final long KEY_DEDUP_WINDOW_NS = 5_000_000L; // 5ms
    public static Position cachedMousePosition = null;
    private static int mouseButtons = 0;
    private static long lastKeyEventTimeNs = 0L;
    private static int lastKeyCode = -1;
    private static int lastScanCode = -1;
    private static int lastAction = -1;
    private static int lastModifiers = -1;
    private static boolean lastDevToolsInspectConsumed;

    private static String internalClipboardHtml = null;

    public static boolean onMouseDown() {
        return onMouseDown(-1);
    }

    public static boolean onMouseDown(int button) {
        lastDevToolsInspectConsumed = false;
        mouseButtons |= buttonMask(button);
        Position mousePosition = getMousePositionDirectly();
        if (TOOLS.handleInspectMouseDown(mousePosition, button)) {
            lastDevToolsInspectConsumed = true;
            return true;
        }
        MouseEvent event = new MouseEvent("mousedown", mousePosition, button);
        event.setTrusted(true);
        MouseEvent.tiggerEvent(event);
        return event.isNativeConsumed();
    }

    public static boolean onMouseUp() {
        return onMouseUp(-1);
    }

    public static boolean onMouseUp(int button) {
        lastDevToolsInspectConsumed = false;
        mouseButtons &= ~buttonMask(button);
        if (TOOLS.handleInspectMouseUp(button)) {
            lastDevToolsInspectConsumed = true;
            return true;
        }
        MouseEvent event = new MouseEvent("mouseup", getMousePositionDirectly(), button);
        event.setTrusted(true);
        MouseEvent.tiggerEvent(event);
        return event.isNativeConsumed();
    }

    /**
     * Returns whether the most recent mouse press/release was consumed by DevTools picking.
     */
    public static boolean wasDevToolsInspectConsumed() {
        return lastDevToolsInspectConsumed;
    }

    public static void onMouseMoveFrame(Position currentMousePosition) {
        onMouseMove(currentMousePosition);
        for (WorldWindow window : new ArrayList<>(WorldWindow.windows)) {
            if (window != null) window.dispatchMouseMove();
        }
    }

    public static void onMouseMove(Position currentMousePosition) {
        if (currentMousePosition == null) {
            currentMousePosition = getMousePositionDirectly();
        }
        if (currentMousePosition == null) {
            return;
        }
        if (cachedMousePosition != null) {
            if (Double.compare(currentMousePosition.x, cachedMousePosition.x) == 0
                    && Double.compare(currentMousePosition.y, cachedMousePosition.y) == 0) {
                return;
            }
            MouseEvent mouseEvent = new MouseEvent("mousemove", currentMousePosition);
            mouseEvent.movementX = currentMousePosition.x - cachedMousePosition.x;
            mouseEvent.movementY = currentMousePosition.y - cachedMousePosition.y;
            mouseEvent.setTrusted(true);
            MouseEvent.tiggerEvent(mouseEvent);
        }
        cachedMousePosition = currentMousePosition;
    }

    public static boolean scroll(double delta) {
        MouseEvent mouseEvent = new MouseEvent("wheel", getMousePositionDirectly());
        mouseEvent.deltaY = -delta * 50;
        mouseEvent.scrollDelta = mouseEvent.deltaY;
        mouseEvent.cancelable = true;
        mouseEvent.setTrusted(true);
        MouseEvent.tiggerEvent(mouseEvent);
        return mouseEvent.isNativeConsumed();
    }

    public static int getMouseButtons() {
        return mouseButtons;
    }

    public static boolean shouldBlockScreenMouseEvents() {
        return AuiServices.config().blockMouseEventsWhenCursorHidden()
                && AuiServices.client().isMouseGrabbed();
    }

    private static int buttonMask(int button) {
        return switch (button) {
            case 0 -> 1;
            case 1 -> 2;
            case 2 -> 4;
            case 3 -> 8;
            case 4 -> 16;
            default -> 0;
        };
    }

    public static boolean onCharTyped(char code) {
        return onCharTyped((int) code);
    }

    public static boolean onCharTyped(int codePoint) {
        if (!Character.isValidCodePoint(codePoint)) return false;
        String content = new String(Character.toChars(codePoint));
        boolean shouldCancel = false;
        for (Document document : Document.getAll()) {
            if (document.inWorld || document.isManuallyRendered()) continue;
            Element focusedElement = document.getFocusedElement();
            if (focusedElement instanceof AbstractText textElement && textElement.canEditText()) {
                Event.runTrustedAction(() -> textElement.insertText(content));
                shouldCancel = true;
            } else if (focusedElement instanceof RichText richText && richText.canEditText()) {
                Event.runTrustedAction(() -> RichTextEditing.insertText(richText, content));
                shouldCancel = true;
            } else if (focusedElement instanceof EmbeddedFrame iframe && iframe.canEditText()) {
                Event.runTrustedAction(() -> iframe.insertText(content));
                shouldCancel = true;
            }
        }
        return shouldCancel;
    }

    public static boolean onKeyPressed(int key, int scanCode, int modifiers, boolean repeat, KeyEvent.Source source) {
        Document selectionTargetDocument = resolveSelectionTargetDocument();
        boolean cancel = false;
        for (Document document : Document.getAll()) {
            if (document.inWorld || document.isManuallyRendered()) continue;
            final boolean[] documentCanceled = {false};
            Event.runTrustedAction(() -> {
                KeyEvent keyEvent = KeyEvent.triggerEvent(document, "keydown", key, scanCode, modifiers, repeat, source);
                if (keyEvent != null && keyEvent.defaultPrevented) {
                    documentCanceled[0] = true;
                    return;
                }
                Element focusedElement = document.getFocusedElement();
                String selectedText = resolveSelectedText(document, focusedElement);
                boolean ctrlDown = isCtrlDown();

                if (focusedElement instanceof Input input && input.handleRangeKey(key)) {
                    documentCanceled[0] = true;
                    return;
                }

                if (focusedElement instanceof RichText) {
                    RichTextSelection selection = document.getRichTextSelection();
                    if (selection == null || !selection.hasAnchor()) {
                        selection.setCollapsed(focusedElement, 0);
                    }
                    boolean keepSelection = isShiftDown();
                    boolean handled = true;
                    if (key == InputConstants.KEY_LEFT) {
                        selection.moveLeft(keepSelection);
                    } else if (key == InputConstants.KEY_RIGHT) {
                        selection.moveRight(keepSelection);
                    } else if (key == InputConstants.KEY_UP) {
                        selection.moveUp(keepSelection);
                    } else if (key == InputConstants.KEY_DOWN) {
                        selection.moveDown(keepSelection);
                    } else if (key == InputConstants.KEY_HOME) {
                        selection.moveToHome(keepSelection);
                    } else if (key == InputConstants.KEY_END) {
                        selection.moveToEnd(keepSelection);
                    } else if (key == InputConstants.KEY_A && ctrlDown) {
                        selection.selectAll(focusedElement);
                    } else if (key == InputConstants.KEY_ESCAPE) {
                        document.clearFocus();
                    } else if (key == InputConstants.KEY_BACKSPACE) {
                        RichTextEditing.deleteBackward((RichText) focusedElement);
                    } else if (key == InputConstants.KEY_DELETE) {
                        RichTextEditing.deleteForward((RichText) focusedElement);
                    } else if (key == InputConstants.KEY_RETURN) {
                        RichTextEditing.insertParagraph((RichText) focusedElement);
                    } else if (ctrlDown && key == InputConstants.KEY_Z && !isShiftDown()) {
                        RichTextEditing.undo((RichText) focusedElement);
                    } else if (ctrlDown && (key == InputConstants.KEY_Y || (key == InputConstants.KEY_Z && isShiftDown()))) {
                        RichTextEditing.redo((RichText) focusedElement);
                    } else if (ctrlDown && key == InputConstants.KEY_V) {
                        Event clipboard = new Event(focusedElement, "paste", true);
                        clipboard.cancelable = true;
                        clipboard.clipboardData = new ClipboardDataBridge();
                        Event.markTrustedFromCurrentDispatch(clipboard);
                        Event.tiggerEvent(clipboard);
                        if (!clipboard.defaultPrevented) {
                            String internalHtml = getInternalClipboardHtml();
                            if (internalHtml != null) {
                                RichTextEditing.pasteHtml((RichText) focusedElement, internalHtml);
                            } else {
                                RichTextEditing.pasteText((RichText) focusedElement, getClipboardText());
                            }
                        }
                    } else if (ctrlDown && key == InputConstants.KEY_C && !selection.collapsed()) {
                        Event clipboard = new Event(focusedElement, "copy", true);
                        clipboard.cancelable = true;
                        clipboard.clipboardData = new ClipboardDataBridge();
                        Event.markTrustedFromCurrentDispatch(clipboard);
                        Event.tiggerEvent(clipboard);
                        if (clipboard.defaultPrevented) {
                            handled = false;
                        } else {
                            setClipboardText(selection.getSelectedText());
                            RichTextRange copyRange = selection.toRange();
                            setInternalClipboardHtml(copyRange == null ? null : copyRange.toHtml());
                        }
                    } else if (ctrlDown && key == InputConstants.KEY_X && !selection.collapsed()) {
                        Event clipboard = new Event(focusedElement, "cut", true);
                        clipboard.cancelable = true;
                        clipboard.clipboardData = new ClipboardDataBridge();
                        Event.markTrustedFromCurrentDispatch(clipboard);
                        Event.tiggerEvent(clipboard);
                        if (clipboard.defaultPrevented) {
                            handled = false;
                        } else {
                            setClipboardText(selection.getSelectedText());
                            RichTextRange cutRange = selection.toRange();
                            setInternalClipboardHtml(cutRange == null ? null : cutRange.toHtml());
                            RichTextEditing.deleteSelection((RichText) focusedElement);
                        }
                    } else if (shouldConsumeTextEntryKey(focusedElement, key)) {
                        handled = true;
                    } else {
                        handled = false;
                    }
                    if (handled) {
                        documentCanceled[0] = true;
                        return;
                    }
                }

                if (focusedElement != null && ("BUTTON".equalsIgnoreCase(focusedElement.tagName)
                        || (focusedElement instanceof Input input
                        && ("submit".equalsIgnoreCase(input.getType())
                        || "reset".equalsIgnoreCase(input.getType())
                        || "button".equalsIgnoreCase(input.getType()))))
                        && (key == InputConstants.KEY_RETURN || key == InputConstants.KEY_SPACE)) {
                    focusedElement.click();
                    documentCanceled[0] = true;
                    return;
                }

                if (focusedElement instanceof Select select && select.handleKeyDownDefault(keyEvent)) {
                    documentCanceled[0] = true;
                    return;
                }

                if (focusedElement instanceof AbstractText textElement) {
                    if (ctrlDown) {
                        if (key == InputConstants.KEY_A) {
                            if (textElement.canSelectText()) {
                                textElement.selectAll();
                                documentCanceled[0] = true;
                                return;
                            }
                        }
                        if (key == InputConstants.KEY_C) {
                            if (textElement.canSelectText() && !selectedText.isEmpty()) {
                                Event clipboard = new Event(focusedElement, "copy", true);
                                clipboard.cancelable = true;
                                Event.markTrustedFromCurrentDispatch(clipboard);
                                Event.tiggerEvent(clipboard);
                                if (!clipboard.defaultPrevented) {
                                    setClipboardText(selectedText);
                                    documentCanceled[0] = true;
                                    return;
                                }
                            }
                        }
                        if (key == InputConstants.KEY_X) {
                            if (textElement.canEditText() && textElement.hasSelection()) {
                                Event clipboard = new Event(focusedElement, "cut", true);
                                clipboard.cancelable = true;
                                Event.markTrustedFromCurrentDispatch(clipboard);
                                Event.tiggerEvent(clipboard);
                                if (!clipboard.defaultPrevented) {
                                    if (!selectedText.isEmpty()) setClipboardText(selectedText);
                                    textElement.replaceSelection("", "deleteByCut");
                                    documentCanceled[0] = true;
                                    return;
                                }
                            }
                        }
                        if (key == InputConstants.KEY_V) {
                            if (textElement.canEditText()) {
                                Event clipboard = new Event(focusedElement, "paste", true);
                                clipboard.cancelable = true;
                                clipboard.clipboardData = new ClipboardDataBridge();
                                Event.markTrustedFromCurrentDispatch(clipboard);
                                Event.tiggerEvent(clipboard);
                                if (!clipboard.defaultPrevented) {
                                    textElement.insertText(getClipboardText(), "insertFromPaste");
                                    documentCanceled[0] = true;
                                    return;
                                }
                            }
                        }
                        if (key == InputConstants.KEY_Z) {
                            if (textElement.canEditText() && textElement.undo()) {
                                documentCanceled[0] = true;
                                return;
                            }
                        }
                    }

                    if (focusedElement instanceof Input input && key == InputConstants.KEY_SPACE && input.handleSpaceKey()) {
                        documentCanceled[0] = true;
                        return;
                    }

                    if (!textElement.canEditText()) return;

                    if (key == InputConstants.KEY_BACKSPACE) {
                        textElement.deleteBackward();
                        documentCanceled[0] = true;
                    } else if (key == InputConstants.KEY_DELETE) {
                        textElement.deleteForward();
                        documentCanceled[0] = true;
                    } else if (key == InputConstants.KEY_LEFT) {
                        textElement.moveCursor(-1, isShiftDown() && textElement.canSelectText());
                        documentCanceled[0] = true;
                    } else if (key == InputConstants.KEY_RIGHT) {
                        textElement.moveCursor(1, isShiftDown() && textElement.canSelectText());
                        documentCanceled[0] = true;
                    } else if (key == InputConstants.KEY_HOME) {
                        textElement.moveCursorToHome(isShiftDown() && textElement.canSelectText());
                        documentCanceled[0] = true;
                    } else if (key == InputConstants.KEY_END) {
                        textElement.moveCursorToEnd(isShiftDown() && textElement.canSelectText());
                        documentCanceled[0] = true;
                    } else if (key == InputConstants.KEY_UP) {
                        textElement.moveCursorByLine(-1, isShiftDown() && textElement.canSelectText());
                        documentCanceled[0] = true;
                    } else if (key == InputConstants.KEY_DOWN) {
                        textElement.moveCursorByLine(1, isShiftDown() && textElement.canSelectText());
                        documentCanceled[0] = true;
                    } else if (key == InputConstants.KEY_RETURN) {
                        if (textElement.isMultiline()) {
                            textElement.insertText("\n");
                        } else {
                            if (!focusedElement.submitEnclosingForm()) {
                                document.clearFocus();
                            }
                        }
                        documentCanceled[0] = true;
                    } else if (key == InputConstants.KEY_ESCAPE) {
                        document.clearFocus();
                        documentCanceled[0] = true;
                    } else if (shouldConsumeTextEntryKey(focusedElement, key)) {
                        // Character insertion arrives through CharacterTyped. Consume the
                        // preceding key press so Minecraft shortcuts do not run first.
                        documentCanceled[0] = true;
                    }
                } else {
                    if (ctrlDown) {
                        if (key == InputConstants.KEY_A && document == selectionTargetDocument && document.selectAllDocumentText()) {
                            documentCanceled[0] = true;
                            return;
                        }
                        if (key == InputConstants.KEY_C && !selectedText.isEmpty()) {
                            setClipboardText(selectedText);
                            documentCanceled[0] = true;
                            return;
                        }
                    }
                    if (key == InputConstants.KEY_ESCAPE && document.hasDocumentSelection()) {
                        document.clearDocumentSelection();
                        document.clearFocus();
                        documentCanceled[0] = true;
                    }
                }
            });
            cancel |= documentCanceled[0];
        }
        return cancel;
    }

    public static Document resolveSelectionTargetDocument() {
        List<Document> documents = DocumentLayerOrder.frontToBack(Document.getAll());
        for (Document document : documents) {
            if (document != null && document.hasDocumentSelection()) return document;
        }
        if (cachedMousePosition != null) {
            for (Document document : documents) {
                if (document != null && document.interceptsMouseEventsAt(cachedMousePosition)) {
                    return document;
                }
            }
        }
        return Document.getContextDocument();
    }

    public static boolean shouldConsumeTextEntryKey(Element focusedElement, int key) {
        if (focusedElement instanceof RichText richText && richText.canEditText()) {
            return isTextEntryKey(key);
        }
        if (focusedElement instanceof EmbeddedFrame iframe && iframe.canEditText()) {
            return isTextEntryKey(key);
        }
        if (!(focusedElement instanceof AbstractText textElement) || !textElement.canEditText()) {
            return false;
        }
        return isTextEntryKey(key);
    }

    /**
     * Keys that produce a character through {@code CharacterTyped}, and therefore have to consume
     * the preceding key press.
     *
     * <p>Values are SDL scancodes on 26.3: {@code A..Z} is 4..29 and the digit row is 30..39
     * ({@link InputConstants#KEY_0} = 39 is the <em>last</em> of the row, not the first). The keypad
     * is not one contiguous range: 1..9 then 0 are 89..98, with {@code /} (84), {@code *} (85),
     * {@code -} (86), {@code +} (87), Enter (88), {@code .} (99), {@code =} (103), {@code ,} (133)
     * and the decimal key (220) around them. 26.1 covered the whole keypad block, so it is covered
     * again here.</p>
     */
    private static boolean isTextEntryKey(int key) {
        boolean keypad = (key >= SDLScancode.SDL_SCANCODE_KP_DIVIDE && key <= InputConstants.KEY_NUMPAD0)
                || key == SDLScancode.SDL_SCANCODE_KP_PERIOD
                || key == InputConstants.KEY_NUMPADEQUALS
                || key == SDLScancode.SDL_SCANCODE_KP_COMMA
                || key == SDLScancode.SDL_SCANCODE_KP_DECIMAL;
        return (key >= InputConstants.KEY_A && key <= InputConstants.KEY_Z)
                || (key >= InputConstants.KEY_1 && key <= InputConstants.KEY_0)
                || keypad
                || key == InputConstants.KEY_SPACE
                || key == InputConstants.KEY_APOSTROPHE
                || key == InputConstants.KEY_COMMA
                || key == InputConstants.KEY_MINUS
                || key == InputConstants.KEY_PERIOD
                || key == InputConstants.KEY_SLASH
                || key == InputConstants.KEY_SEMICOLON
                || key == InputConstants.KEY_EQUALS
                || key == InputConstants.KEY_LBRACKET
                || key == InputConstants.KEY_BACKSLASH
                || key == InputConstants.KEY_RBRACKET
                || key == InputConstants.KEY_GRAVE
                || key == 100   // SDL_SCANCODE_WORLD_1 — no InputConstants constant
                || key == 50;   // SDL_SCANCODE_WORLD_2
    }

    public static void onKeyReleased(int key) {
        onKeyReleased(key, 0, 0, KeyEvent.Source.INPUT_EVENT);
    }

    public static void onKeyReleased(int key, int scanCode, int modifiers, KeyEvent.Source source) {
        for (Document document : Document.getAll()) {
            if (document.inWorld || document.isManuallyRendered()) continue;
            KeyEvent.triggerEvent(document, "keyup", key, scanCode, modifiers, false, source);
        }
    }

    private static String resolveSelectedText(Document document, Element focusedElement) {
        if (document != null) {
            String docSelection = document.getDocumentSelectedText();
            if (docSelection != null && !docSelection.isEmpty()) return docSelection;
        }

        if (focusedElement instanceof AbstractText textElement) {
            String selected = textElement.getSelectedText();
            if (selected != null && !selected.isEmpty()) return selected;
        }
        return "";
    }

    public static Position getMousePosition() {
        return cachedMousePosition;
    }

    public static Position getMousePositionDirectly() {
        Position live = AuiServices.client().getMousePositionDirectly();
        if (live != null) {
            if (cachedMousePosition == null) {
                cachedMousePosition = live;
            }
            return live;
        }
        return cachedMousePosition;
    }

    private static boolean isCtrlDown() {
        // Minecraft polls SDL_GetKeyboardState (LCONTROL|RCONTROL) directly, so this works while a
        // screen is open — unlike a KeyMapping lookup. Fall back to the loader bridge outside a live
        // client (headless preview/screenshot runs), where Minecraft.getInstance() is not usable.
        try {
            return Minecraft.getInstance().hasControlDown();
        } catch (Throwable ignored) {
            return isKeyPressed("key.keyboard.left.control") || isKeyPressed("key.keyboard.right.control");
        }
    }

    private static boolean isShiftDown() {
        try {
            return Minecraft.getInstance().hasShiftDown();
        } catch (Throwable ignored) {
            return isKeyPressed("key.keyboard.left.shift") || isKeyPressed("key.keyboard.right.shift");
        }
    }

    public static String getClipboardText() {
        return Base.getClipboardText();
    }

    public static void setClipboardText(String text) {
        Base.setClipboardText(text);
    }

    public static String getInternalClipboardHtml() {
        return internalClipboardHtml;
    }

    public static void setInternalClipboardHtml(String html) {
        internalClipboardHtml = (html == null || html.isEmpty()) ? null : html;
    }

    public static boolean isKeyPressed(String key) {
        return AuiServices.client().isKeyPressed(key);
    }

    /**
     * Entry point for the loader's key hooks.
     *
     * @param key      the event's SDL scancode (26.3; {@code InputConstants.KEY_*})
     * @param scanCode the event's SDL keycode ({@code SDLK_*}), only forwarded to {@link KeyEvent}
     * @param action   {@link InputConstants#PRESS} / {@link InputConstants#RELEASE} / {@link InputConstants#REPEAT}
     */
    public static boolean handleKeyInput(int key, int scanCode, int action, int modifiers, boolean repeat, KeyEvent.Source source) {
        if (isDuplicateKeyEvent(key, scanCode, action, modifiers)) {
            return false;
        }
        if (action == InputConstants.RELEASE) {
            onKeyReleased(key, scanCode, modifiers, source);
            return false;
        }
        return onKeyPressed(key, scanCode, modifiers, repeat, source);
    }

    private static boolean isDuplicateKeyEvent(int key, int scanCode, int action, int modifiers) {
        long now = System.nanoTime();
        if (key == lastKeyCode
                && scanCode == lastScanCode
                && action == lastAction
                && modifiers == lastModifiers
                && (now - lastKeyEventTimeNs) <= KEY_DEDUP_WINDOW_NS) {
            return true;
        }
        lastKeyEventTimeNs = now;
        lastKeyCode = key;
        lastScanCode = scanCode;
        lastAction = action;
        lastModifiers = modifiers;
        return false;
    }

}
