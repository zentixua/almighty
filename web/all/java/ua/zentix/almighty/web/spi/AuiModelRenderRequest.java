/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.spi;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.model.ModelSpec;

public record AuiModelRenderRequest(PoseStack poseStack, ModelSpec spec, float x, float y,
                                    float width, float height) { }
