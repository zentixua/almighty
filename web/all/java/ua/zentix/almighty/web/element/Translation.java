/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.element;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.element.Span;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.render.Base;
import ua.zentix.almighty.web.render.Rect;
import ua.zentix.almighty.web.layout.NormalFlow;
import ua.zentix.almighty.web.style.Text;
import net.minecraft.network.chat.Component;
import ua.zentix.almighty.web.parser.HTML;

public class Translation extends Span {
    public static final String TAG_NAME = "TRANSLATION";

    public Translation(Document document) {
        super(document);
        // Keep the registered tag name so HTML's closing-tag parser can match </translation>.
        this.tagName = TAG_NAME;
    }

    public String getTranslatedText() {
        return translateKey(super.getTextContent());
    }

    static String translateKey(String key) {
        return Component.translatable(key).getString();
    }

    @Override
    public void drawPhase(PoseStack poseStack, Base.RenderPhase phase) {
        if (NormalFlow.isInlineTextPaintedByAncestor(this)) return;
        Rect rectRenderer = Rect.of(this);
        switch (phase) {
            case SHADOW -> rectRenderer.drawShadow(poseStack);
            case BODY -> {
                rectRenderer.drawBody(poseStack);
                drawStaticText(poseStack, rectRenderer, Text.of(this));
            }
            case BORDER -> {
                rectRenderer.drawBorder(poseStack);
            }
        }
    }
}
