/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.element;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.task.AbstractAsyncHandler;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.event.Event;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.render.Base;
import ua.zentix.almighty.web.render.Drawer;
import ua.zentix.almighty.web.render.ImageDrawer;
import ua.zentix.almighty.web.render.Rect;
import ua.zentix.almighty.web.resource.async.image.ImageAsyncHandler;
import ua.zentix.almighty.web.resource.async.image.ImageHandle;
import ua.zentix.almighty.web.style.Style;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Img extends Element {
    public static final String TAG_NAME = "IMG";
    private static final Pattern DIMENSION = Pattern.compile("\\s*(\\d{1,5}(?:\\.\\d{1,5})?)(%?)");
    private ResourceState resourceState = ResourceState.IDLE;
    private String observedResolvedSrc = "";

    public Img(Document document) {
        super(document, TAG_NAME);
    }

    public String getCurrentSrc() {
        String src = getAttribute("src");
        if (src == null || src.isBlank() || document == null) return "";
        return Loader.resolve(document.getPath(), src);
    }

    public int getNaturalWidth() {
        ImageHandle handle = resolveCurrentHandle();
        if (handle == null || handle.state() != AbstractAsyncHandler.AsyncState.READY || handle.texture() == null)
            return 0;
        return handle.texture().getWidth();
    }

    public int getNaturalHeight() {
        ImageHandle handle = resolveCurrentHandle();
        if (handle == null || handle.state() != AbstractAsyncHandler.AsyncState.READY || handle.texture() == null)
            return 0;
        return handle.texture().getHeight();
    }

    public Size getIntrinsicSize() {
        return new Size(getNaturalWidth(), getNaturalHeight());
    }

    /** What the attributes and the picture say of its size, before the page's rules (HTML 15.4.3, presentational hints). */
    public void present(Style style) {
        Matcher width = DIMENSION.matcher(String.valueOf(getAttribute("width"))), height = DIMENSION.matcher(String.valueOf(getAttribute("height")));
        boolean across = width.lookingAt(), down = height.lookingAt();
        if (across) style.update("width", width.group(1) + (width.group(2).isEmpty() ? "px" : "%"));
        if (down) style.update("height", height.group(1) + (height.group(2).isEmpty() ? "px" : "%"));
        Size natural = getIntrinsicSize();
        if (natural.width() > 0 && natural.height() > 0) style.update("aspect-ratio", natural.width() + " / " + natural.height());
        else if (across && down && width.group(2).isEmpty() && height.group(2).isEmpty()) style.update("aspect-ratio", width.group(1) + " / " + height.group(1));
    }

    /** The picture is another one, or has come: what was open in its size is worked out anew. */
    private void pictured() {
        Style style = getComputedStyle();
        if (style.widthLength().hasNumber() && style.heightLength().hasNumber()) return;
        invalidateStyle();
        document.markDirty(this, Drawer.RELAYOUT | Drawer.REPAINT);
    }

    public boolean isComplete() {
        String currentSrc = getCurrentSrc();
        if (currentSrc.isBlank()) return true;
        ImageHandle handle = resolveCurrentHandle();
        if (handle == null) return false;
        AbstractAsyncHandler.AsyncState handleState = handle.state();
        return handleState == AbstractAsyncHandler.AsyncState.READY || handleState == AbstractAsyncHandler.AsyncState.FAILED;
    }

    @Override
    public void tick() {
        super.tick();
        String src = getAttribute("src");
        if (src == null || src.isBlank()) {
            resetResourceObservation();
            return;
        }

        String resolvedSrc = Loader.resolve(document.getPath(), src);
        if (!resolvedSrc.equals(observedResolvedSrc)) {
            observedResolvedSrc = resolvedSrc;
            resourceState = ResourceState.IDLE;
        }

        updateResourceState(resolvedSrc, ImageAsyncHandler.INSTANCE.request(resolvedSrc, this, false));
    }

    @Override
    public void drawPhase(PoseStack poseStack, Base.RenderPhase phase) {
        Rect rectRenderer = Rect.of(this);
        switch (phase) {
            case SHADOW -> rectRenderer.drawShadow(poseStack);
            case BODY -> {
                rectRenderer.drawBody(poseStack);
                ImageDrawer.draw(poseStack, this, rectRenderer);
            }
            case BORDER -> rectRenderer.drawBorder(poseStack);
        }
    }

    private void updateResourceState(String resolvedSrc, ImageHandle handle) {
        if (resolvedSrc == null || resolvedSrc.isBlank() || handle == null) return;
        AbstractAsyncHandler.AsyncState handleState = handle.state();
        if (handleState == AbstractAsyncHandler.AsyncState.READY) {
            if (resourceState != ResourceState.LOADED) {
                resourceState = ResourceState.LOADED;
                dispatchResourceEvent("load");
            }
            return;
        }
        if (handleState == AbstractAsyncHandler.AsyncState.FAILED) {
            if (resourceState != ResourceState.FAILED) {
                resourceState = ResourceState.FAILED;
                dispatchResourceEvent("error");
            }
            return;
        }
        resourceState = ResourceState.LOADING;
    }

    private void dispatchResourceEvent(String type) {
        pictured();
        Event event = new Event(this, type, null, false);
        event.bubbles = false;
        Event.tiggerEvent(event);
    }

    public void testUpdateResourceState(String resolvedSrc, ImageHandle handle) {
        updateResourceState(resolvedSrc, handle);
    }

    public void testResetResourceObservation() {
        resetResourceObservation();
    }

    protected ImageHandle resolveCurrentHandle() {
        String currentSrc = getCurrentSrc();
        if (currentSrc.isBlank()) return null;
        return ImageAsyncHandler.INSTANCE.request(currentSrc, this, false);
    }

    private void resetResourceObservation() {
        observedResolvedSrc = "";
        resourceState = ResourceState.IDLE;
    }

    private enum ResourceState {
        IDLE,
        LOADING,
        LOADED,
        FAILED
    }
}
