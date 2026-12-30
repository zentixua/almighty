/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.style;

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
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import ua.zentix.almighty.web.task.AbstractAsyncHandler;

public class Cursor {
    private static final int GLFW_RESIZE_NWSE_CURSOR = 0x00036007;
    private static final Map<Integer, Long> STANDARD = new HashMap<>();
    private static boolean initialized = false;
    private static long currentHandle = 0L;
    private static boolean systemCursorHidden = false;
    private static CursorUrlSpec pseudoCursorSpec = null;

    public static void init() {
        if (initialized) return;
        initialized = true;

        put(GLFW.GLFW_ARROW_CURSOR);
        put(GLFW.GLFW_IBEAM_CURSOR);
        put(GLFW.GLFW_CROSSHAIR_CURSOR);
        put(GLFW.GLFW_HAND_CURSOR);
        put(GLFW.GLFW_HRESIZE_CURSOR);
        put(GLFW.GLFW_VRESIZE_CURSOR);
    }

    private static void put(int shape) {
        long handle = 0L;
        try {
            handle = GLFW.glfwCreateStandardCursor(shape);
        } catch (Throwable ignored) {
        }
        STANDARD.put(shape, handle);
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
                setWindowCursor(STANDARD.getOrDefault(GLFW.GLFW_ARROW_CURSOR, 0L));
            }
            return;
        }

        disablePseudoCursor();
        int shape = mapCssToStandardCursor(cssValue);
        long handle = STANDARD.getOrDefault(shape, STANDARD.getOrDefault(GLFW.GLFW_ARROW_CURSOR, 0L));
        if (handle == 0L) return;
        setWindowCursor(handle);
    }

    public static void resetToDefault() {
        applyCssCursor("default");
    }

    public static void refreshFromDocuments() {
        refreshFromDocuments(AuiServices.client().getMousePositionDirectly());
    }

    public static void refreshFromDocuments(Position mousePosition) {
        if (mousePosition == null) {
            resetToDefault();
            return;
        }

        List<Document> documents = DocumentLayerOrder.frontToBack(Document.getAll());
        for (Document document : documents) {
            if (document.inWorld || document.isManuallyRendered()) continue;

            Element target = document.hitTestIfComplete(document.screenToDocumentPosition(mousePosition));
            if (target == null || target == document.body) continue;

            applyCssCursor(document.getPath(), resolveCssCursor(target, document.screenToDocumentPosition(mousePosition)));
            return;
        }
        resetToDefault();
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

    private static void setSystemCursorHidden(boolean hidden) {
        if (systemCursorHidden == hidden) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null) return;

        long window = AuiServices.client().getWindowHandle();
        if (window == 0L) return;

        GLFW.glfwSetInputMode(window, GLFW.GLFW_CURSOR, hidden ? GLFW.GLFW_CURSOR_HIDDEN : GLFW.GLFW_CURSOR_NORMAL);
        systemCursorHidden = hidden;
    }

    private static void setWindowCursor(long handle) {
        if (handle == 0L || handle == currentHandle) return;
        currentHandle = handle;

        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null) return;

        long window = AuiServices.client().getWindowHandle();
        if (window == 0L) return;

        GLFW.glfwSetCursor(window, handle);
    }

    private static int mapCssToStandardCursor(String v) {
        if (v == null) return GLFW.GLFW_ARROW_CURSOR;
        v = v.trim().toLowerCase(Locale.ROOT);

        return switch (v) {
            case "auto", "default" -> GLFW.GLFW_ARROW_CURSOR;
            case "pointer" -> GLFW.GLFW_HAND_CURSOR;
            case "text" -> GLFW.GLFW_IBEAM_CURSOR;
            case "crosshair" -> GLFW.GLFW_CROSSHAIR_CURSOR;
            case "ew-resize" -> GLFW.GLFW_HRESIZE_CURSOR;
            case "ns-resize" -> GLFW.GLFW_VRESIZE_CURSOR;
            case "se-resize", "nwse-resize" -> GLFW_RESIZE_NWSE_CURSOR;
            default -> GLFW.GLFW_ARROW_CURSOR;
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
