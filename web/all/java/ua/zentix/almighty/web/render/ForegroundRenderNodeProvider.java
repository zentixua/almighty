/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import java.util.List;

/**
 * Optional extension point for elements that need render nodes above their
 * children while still participating in the element's overflow scope.
 */
public interface ForegroundRenderNodeProvider {
    List<RenderNode> createForegroundRenderNodes();
}
