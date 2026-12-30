/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.TextureHandle;


/** AUI-owned GPU texture: 26.4 removed DynamicTexture, so the handle is implemented here. */
public final class SampledDynamicTexture implements TextureHandle {
    private final String name;
    private NativeImage pixels;
    private GpuTexture texture;
    private GpuTextureView textureView;
    private GpuSampler sampler;

    public SampledDynamicTexture(String name, NativeImage image, boolean linear) {
        this.name = name;
        this.pixels = image;
        create(image.getWidth(), image.getHeight());
        upload();
        setLinear(linear);
    }

    public SampledDynamicTexture(String name, int width, int height, boolean linear) {
        this.name = name;
        this.pixels = new NativeImage(width, height, true);
        create(width, height);
        setLinear(linear);
    }

    private void create(int width, int height) {
        texture = RenderSystem.getDevice().createTexture(() -> name, 5, GpuFormat.RGBA8_UNORM, width, height, 1, 1);
        textureView = RenderSystem.getDevice().createTextureView(texture);
    }

    private void upload() {
        if (texture == null) return;
        pixels.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), texture);
    }

    public GpuTexture getTexture() {
        return texture;
    }

    public GpuTextureView getTextureView() {
        return textureView;
    }

    public GpuSampler getSampler() {
        return sampler;
    }

    public void setLinear(boolean linear) {
        sampler = RenderSystem.getSamplerCache().getClampToEdge(linear ? FilterMode.LINEAR : FilterMode.NEAREST);
    }

    @Override
    public GpuTextureView textureView() {
        return textureView;
    }

    @Override
    public GpuSampler sampler() {
        return sampler;
    }

    public void close() {
        if (textureView != null) {
            textureView.close();
            textureView = null;
        }
        if (texture != null) {
            texture.close();
            texture = null;
        }
        if (pixels != null) {
            pixels.close();
            pixels = null;
        }
    }
}
