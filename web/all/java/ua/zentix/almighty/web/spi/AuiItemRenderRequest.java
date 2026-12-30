/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.spi;

import com.mojang.blaze3d.vertex.PoseStack;

/**
 * Loader-neutral request for drawing one Minecraft item in the active paint
 * node. The stack and native context remain opaque to common so each target can
 * bind its own item model and GUI extraction API.
 */
public record AuiItemRenderRequest(
        PoseStack poseStack,
        Object stack,
        int seed,
        boolean decorations,
        String overlayText,
        float decorationOffsetY,
        boolean ghost
) {
}
