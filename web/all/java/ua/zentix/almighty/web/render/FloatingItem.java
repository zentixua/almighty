/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.layout.Position;

/** Geometry shared by carried stacks and the touch drag preview. */
public final class FloatingItem {
    /** Keep the source icon's size without inheriting its position, rotation or clip. */
    public static double sourceScale(Element item, double iconScale) {
        if (Base.hasVisualTransform(item)) {
            var transform = Base.prepareWorldTransform(item);
            double x = Math.hypot(transform.m00(), transform.m01());
            double y = Math.hypot(transform.m10(), transform.m11());
            // A carried icon stays square even when its source was stretched.
            iconScale *= Math.min(x, y);
        }
        return Float.isFinite((float) iconScale) && iconScale > 0 ? Math.max(0.01D, iconScale) : 1.0D;
    }

    public static RenderNode.ItemNode inDocument(Document document, Object snapshot, int screenX, int screenY,
                                                 double scale, String overlayText, int decorationOffsetY) {
        // Vanilla gives the corner of a 16x16 GUI icon. ItemNode scales around its
        // centre, so convert that anchor before subtracting the document-space half size.
        Position center = document.screenToDocumentPosition(new Position(screenX + 8, screenY + 8));
        return RenderNode.ItemNode.positioned(
                () -> snapshot, center.x - 8, center.y - 8, scale, 232, true, overlayText,
                decorationOffsetY / (document.getViewportScaleY() * scale), false
        );
    }

    /** The 26.x overlay uses GUI coordinates outside the document's scaled pose. */
    public static RenderNode.ItemNode inGui(Document document, Object snapshot, int screenX, int screenY,
                                            double scale, String overlayText, int decorationOffsetY) {
        double guiScale = document.getViewportScaleX() * scale;
        return RenderNode.ItemNode.positioned(
                () -> snapshot, screenX, screenY, guiScale, 232, true, overlayText,
                decorationOffsetY / guiScale, false
        );
    }
}
