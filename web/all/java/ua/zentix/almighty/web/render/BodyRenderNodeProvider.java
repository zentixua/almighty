/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.render.RenderNode;

import java.util.List;

/**
 * Optional extension point for elements that need custom BODY render nodes.
 * <p>
 * Returning an empty list means fallback to the default BODY phase node.
 */
public interface BodyRenderNodeProvider {
    List<RenderNode> createBodyRenderNodes();
}

