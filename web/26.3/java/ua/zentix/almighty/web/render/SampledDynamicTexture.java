/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import net.minecraft.client.renderer.texture.DynamicTexture;

/** DynamicTexture exposes its sampler read-only; retain sampling on the texture itself. */
public final class SampledDynamicTexture extends DynamicTexture {
    public SampledDynamicTexture(String name, NativeImage image, boolean linear) {
        super(() -> name, image);
        setLinear(linear);
    }

    public SampledDynamicTexture(String name, int width, int height, boolean linear) {
        super(() -> name, width, height, true);
        setLinear(linear);
    }

    public void setLinear(boolean linear) {
        sampler = RenderSystem.getSamplerCache().getClampToEdge(linear ? FilterMode.LINEAR : FilterMode.NEAREST);
    }
}
