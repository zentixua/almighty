/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.style;

import com.mojang.blaze3d.platform.cursor.CursorType;
import com.mojang.blaze3d.platform.cursor.CursorTypes;
import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.behavior.SelectionUnits;
import ua.zentix.almighty.web.behavior.TextSelection;
import ua.zentix.almighty.web.element.AbstractText;
import ua.zentix.almighty.web.element.TextArea;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.render.Base;
import ua.zentix.almighty.web.render.DocumentLayerOrder;
import ua.zentix.almighty.web.render.ImageDrawer;
import ua.zentix.almighty.web.resource.Image;
import ua.zentix.almighty.web.resource.async.image.ImageAsyncHandler;
import ua.zentix.almighty.web.resource.async.image.ImageHandle;
import net.minecraft.client.Minecraft;
import org.lwjgl.sdl.SDLMouse;

import java.util.List;
import java.util.Locale;

import ua.zentix.almighty.web.task.AbstractAsyncHandler;
import ua.zentix.almighty.web.parser.CSS;

/**
 * CSS {@code cursor} handling: maps a CSS cursor value onto a vanilla
 * {@link CursorType} and keeps the {@code cursor: url(...)} pseudo cursor.
 *
 * <p>26.3 owns the standard cursors itself ({@link CursorTypes}) and applies the per-frame
 * request from {@code GuiGraphicsExtractor}; the game therefore no longer keeps a GLFW cursor
 * handle per shape. {@link #applyCssCursor} only records the request, and the GUI layer
 * ({@code ApricityGuiLayers}) forwards {@link #pendingType()} through
 * {@code GuiGraphicsExtractor.requestCursor} during the extraction pass — a
 * {@code Window.selectCursor} call made from an input event would be overwritten by
 * {@code Gui.applyCursor} at the end of the same frame.</p>
 */
public class Cursor {
    /**
     * The diagonal resize arrow AUI maps {@code se-resize}/{@code nwse-resize} onto; vanilla has
     * no {@code CursorTypes} constant for it.
     */
    private static final int SDL_SYSTEM_CURSOR_NWSE_RESIZE = SDLMouse.SDL_SYSTEM_CURSOR_NWSE_RESIZE;

    private static CursorType resizeNwse;
    private static boolean initialized = false;
    /** Per-frame cursor request; {@code null} means "leave the cursor to vanilla". */
    private static volatile CursorType pending = null;
    private static volatile boolean pointerOverLayer;
    private static boolean systemCursorHidden = false;
    private static CursorUrlSpec pseudoCursorSpec = null;

    /**
     * Creates the cursor AUI needs but vanilla does not expose.
     *
     * <p>Deliberately not done in a static initialiser: {@code SDL_CreateSystemCursor} returns
     * 0 until the SDL video subsystem is up, and a failed creation would be latched for the
     * whole session. By the time this runs (first mouse event, after the window exists) the
     * subsystem is always initialised.</p>
     */
    public static void init() {
        if (initialized) return;
        initialized = true;
        resizeNwse = CursorType.createStandardCursor(SDL_SYSTEM_CURSOR_NWSE_RESIZE, "resize_nwse", CursorTypes.RESIZE_ALL);
    }

    public static void applyCssCursor(String cssValue) {
        applyCssCursor(null, cssValue);
    }

    public static void applyCssCursor(String contextPath, String cssValue) {
        init();

        CursorUrlSpec urlSpec = parseUrlCursor(contextPath, cssValue);
        if (urlSpec != null) {
            ImageHandle handle = ImageAsyncHandler.INSTANCE.request(urlSpec.path());
            if (handle != null
                    && handle.state() == AbstractAsyncHandler.AsyncState.READY
                    && handle.texture() != null) {
                enablePseudoCursor(urlSpec);
            } else {
                disablePseudoCursor();
                pending = CursorTypes.ARROW;
            }
            return;
        }

        disablePseudoCursor();
        pending = mapCssToStandardCursor(cssValue);
    }

    /**
     * The cursor AUI wants this frame, or {@code null} when it has no opinion.
     *
     * <p>The GUI extraction pass forwards a non-null value through
     * {@code GuiGraphicsExtractor.requestCursor}.</p>
     */
    public static CursorType pendingType() {
        return pending;
    }

    public static boolean isPointerOverLayer() {
        return pointerOverLayer;
    }

    public static void resetToDefault() {
        pending = null;
        disablePseudoCursor();
    }

    public static void refreshFromDocuments() {
        refreshFromDocuments(AuiServices.client().getMousePositionDirectly());
    }

    public static void refreshFromDocuments(Position mousePosition) {
        pointerOverLayer = false;
        if (mousePosition == null) {
            resetToDefault();
            return;
        }

        boolean covered = false;
        List<Document> documents = DocumentLayerOrder.frontToBack(Document.getAll());
        for (Document document : documents) {
            if (document.inWorld || document.isManuallyRendered()) continue;

            Position documentPosition = document.screenToDocumentPosition(mousePosition);
            Element target = document.hitTestIfComplete(documentPosition);
            if (target == null) continue;
            covered = true;
            if (target == document.body) continue;

            pointerOverLayer = true;
            applyCssCursor(document.getPath(), resolveCssCursor(target, documentPosition));
            return;
        }
        if (covered) {
            applyCssCursor(null, "default");
        } else {
            resetToDefault();
        }
    }

    private static String resolveCssCursor(Element target, Position mousePosition) {
        if (target instanceof TextArea textArea
                && textArea.isResizeHandleAt(mousePosition)) {
            return textArea.getResizeCursor();
        }
        String cached = target.getRenderer().cursor.get();
        if (cached != null) return cached;

        for (Element element = target; element != null; element = element.parentElement) {
            String value = element.getComputedStyle().cursor;
            if (value == null) continue;
            value = value.trim();
            if (!value.isEmpty() && !value.equalsIgnoreCase("unset") && !value.equalsIgnoreCase("auto")) {
                target.getRenderer().cursor.set(value);
                return value;
            }
        }

        String fallback = isTextCursorTarget(target, mousePosition) ? "text" : "default";
        target.getRenderer().cursor.set(fallback);
        return fallback;
    }

    private static boolean isTextCursorTarget(Element target, Position mousePosition) {
        if (target == null || mousePosition == null) return false;
        if (target instanceof AbstractText) return true;
        String tag = target.tagName == null ? "" : target.tagName.trim().toUpperCase(Locale.ROOT);

        if ("BUTTON".equals(tag) || "SELECT".equals(tag) || "OPTION".equals(tag)) return false;

        Element unit = SelectionUnits.resolveUnit(target);
        return unit != null
                && TextSelection.isPositionOverSelectableText(unit, mousePosition.x, mousePosition.y);
    }

    /**
     * Flushes and draws the pseudo cursor. Loaders call this from their GUI render pass.
     */
    public static void drawPseudoCursor(PoseStack poseStack) {
        if (poseStack == null || pseudoCursorSpec == null) return;

        ImageHandle handle = ImageAsyncHandler.INSTANCE.request(pseudoCursorSpec.path());
        if (handle == null || handle.state() != AbstractAsyncHandler.AsyncState.READY) return;

        Image.ITexture texture = handle.texture();
        if (texture == null || texture.getKey() == null) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null) return;

        double guiScale = mc.getWindow().getGuiScale();
        if (guiScale <= 0) guiScale = 1.0;

        float width = (float) (texture.getWidth() / guiScale);
        float height = (float) (texture.getHeight() / guiScale);
        if (width <= 0 || height <= 0) return;

        int hotspotX = pseudoCursorSpec.hotspotX() >= 0 ? pseudoCursorSpec.hotspotX() : texture.getHotspotX();
        int hotspotY = pseudoCursorSpec.hotspotY() >= 0 ? pseudoCursorSpec.hotspotY() : texture.getHotspotY();
        float drawHotspotX = (float) (hotspotX / guiScale);
        float drawHotspotY = (float) (hotspotY / guiScale);

        Position mouse = AuiServices.client().getMousePositionDirectly();
        if (mouse == null) mouse = AuiServices.client().getMousePosition();
        float drawX = (float) mouse.x - drawHotspotX;
        float drawY = (float) mouse.y - drawHotspotY;

        Base.commitDraws();
        ImageDrawer.drawOverlay(poseStack, AuiServices.resources().locationOf(texture.getKey()), drawX, drawY, width, height, false);
        ImageDrawer.flushBatch();
    }

    private static void enablePseudoCursor(CursorUrlSpec spec) {
        pseudoCursorSpec = spec;
        setSystemCursorHidden(true);
    }

    private static void disablePseudoCursor() {
        pseudoCursorSpec = null;
        setSystemCursorHidden(false);
    }

    /**
     * Hides the OS cursor while the texture cursor is drawn. SDL keeps the hidden state until
     * it is shown again, so this only has to run on the transition — vanilla never touches
     * {@code SDL_ShowCursor}/{@code SDL_HideCursor}.
     */
    private static void setSystemCursorHidden(boolean hidden) {
        if (systemCursorHidden == hidden) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null) return;

        if (hidden) {
            SDLMouse.SDL_HideCursor();
        } else {
            SDLMouse.SDL_ShowCursor();
        }
        systemCursorHidden = hidden;
    }

    private static CursorType mapCssToStandardCursor(String v) {
        if (v == null) return CursorTypes.ARROW;
        v = v.trim().toLowerCase(Locale.ROOT);

        return switch (v) {
            case "auto", "default" -> CursorTypes.ARROW;
            case "pointer" -> CursorTypes.POINTING_HAND;
            case "text" -> CursorTypes.IBEAM;
            case "crosshair" -> CursorTypes.CROSSHAIR;
            case "ew-resize" -> CursorTypes.RESIZE_EW;
            case "ns-resize" -> CursorTypes.RESIZE_NS;
            case "se-resize", "nwse-resize" -> resizeNwse == null ? CursorTypes.RESIZE_ALL : resizeNwse;
            default -> CursorTypes.ARROW;
        };
    }

    private static CursorUrlSpec parseUrlCursor(String contextPath, String cssValue) {
        if (cssValue == null) return null;
        String v = cssValue.trim();
        if (v.isEmpty()) return null;

        int start = v.toLowerCase(Locale.ROOT).indexOf("url(");
        if (start < 0) return null;
        int end = v.indexOf(')', start + 4);
        if (end < 0) return null;

        String raw = v.substring(start + 4, end).replace("\"", "").replace("'", "").trim();
        if (raw.isEmpty()) return null;
        String resolved = contextPath == null ? raw : Loader.resolve(contextPath, raw);

        int hotspotX = -1;
        int hotspotY = -1;
        String tail = v.substring(end + 1).trim();
        if (!tail.isEmpty()) {
            String[] parts = tail.split("\\s+");
            if (parts.length >= 2) {
                try {
                    hotspotX = Integer.parseInt(parts[0]);
                    hotspotY = Integer.parseInt(parts[1]);
                } catch (NumberFormatException ignored) {
                }
            }
        }

        return new CursorUrlSpec(resolved, hotspotX, hotspotY);
    }

    private record CursorUrlSpec(String path, int hotspotX, int hotspotY) {
    }
}
