/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.element;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.render.Base;
import ua.zentix.almighty.web.render.ImageDrawer;
import ua.zentix.almighty.web.render.Rect;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.spi.TextureKey;
import ua.zentix.almighty.web.parser.CSS;

/**
 * Renders a texture already managed by Minecraft's texture manager.
 * The {@code src} attribute is a {@link ResourceLocation}; authors must provide
 * the element's rendered width and height through CSS.
 */
public class Texture extends Element {
    public static final String TAG_NAME = "TEXTURE";

    private String observedSrc = "";
    private TextureKey textureLocation;

    public Texture(Document document) {
        super(document, TAG_NAME);
    }

    public TextureKey getTextureLocation() {
        syncSource();
        return textureLocation;
    }

    public String getCurrentSrc() {
        TextureKey location = getTextureLocation();
        return location == null ? "" : location.toString();
    }

    @Override
    protected void onInitFromDom(Element origin) {
        syncSource();
    }

    @Override
    public void setAttribute(String name, String value) {
        super.setAttribute(name, value);
        if ("src".equals(name)) syncSource();
    }

    @Override
    public void removeAttribute(String name) {
        super.removeAttribute(name);
        if ("src".equals(name)) syncSource();
    }

    @Override
    public void drawPhase(PoseStack poseStack, Base.RenderPhase phase) {
        Rect rectRenderer = Rect.of(this);
        switch (phase) {
            case SHADOW -> rectRenderer.drawShadow(poseStack);
            case BODY -> {
                rectRenderer.drawBody(poseStack);
                drawTexture(poseStack, rectRenderer);
            }
            case BORDER -> rectRenderer.drawBorder(poseStack);
        }
    }

    private void drawTexture(PoseStack poseStack, Rect rectRenderer) {
        TextureKey location = getTextureLocation();
        if (location == null) return;

        Position position = rectRenderer.getBodyRectPosition();
        Size size = rectRenderer.getBodyRectSize();
        if (size.width() <= 0 || size.height() <= 0) return;

        ImageDrawer.draw(
                poseStack,
                location,
                (float) position.x,
                (float) position.y,
                (float) size.width(),
                (float) size.height(),

                ImageDrawer.usesLinearFiltering(getComputedStyle(), 0)
        );
    }

    private void syncSource() {
        String src = getAttribute("src");
        src = src == null ? "" : src.trim();
        if (src.equals(observedSrc)) return;
        observedSrc = src;
        textureLocation = AuiServices.resources().tryParseTextureKey(src);
    }
}
