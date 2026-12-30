/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.platform;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;

public class ShaderRegistry {
    private static ShaderInstance filterShader;
    private static ShaderInstance filterBlurShader;
    private static ShaderInstance filterBlendShader;
    private static ShaderInstance filterMaskShader;
    private static ShaderInstance filterMaskIntersectShader;
    private static ShaderInstance filterMaskSubtractShader;
    private static ShaderInstance filterMaskExcludeShader;

    private static ShaderInstance backgroundShader;

    public static ShaderInstance getBackgroundShader() {
        return backgroundShader;
    }

    /** One shader, and who takes it when it is ready. */
    public interface Sink {
        void add(ShaderInstance shader, java.util.function.Consumer<ShaderInstance> ready);
    }

    public static void register(net.minecraft.server.packs.resources.ResourceProvider from, Sink to) throws IOException {
        to.add(new ShaderInstance(from,
                ResourceLocation.fromNamespaceAndPath("almighty", "background"), DefaultVertexFormat.POSITION_TEX),
                instance -> backgroundShader = instance);
        to.add(new ShaderInstance(from,
                ResourceLocation.fromNamespaceAndPath("almighty", "filter"), DefaultVertexFormat.POSITION_TEX), (instance) -> {
            filterShader = instance;
        });
        to.add(new ShaderInstance(from,
                ResourceLocation.fromNamespaceAndPath("almighty", "filter_blur"), DefaultVertexFormat.POSITION_TEX), (instance) -> {
            filterBlurShader = instance;
        });
        to.add(new ShaderInstance(from,
                ResourceLocation.fromNamespaceAndPath("almighty", "filter_blend"), DefaultVertexFormat.POSITION_TEX), (instance) -> {
            filterBlendShader = instance;
        });
        to.add(new ShaderInstance(from,
                ResourceLocation.fromNamespaceAndPath("almighty", "filter_mask"), DefaultVertexFormat.POSITION_TEX), (instance) -> {
            filterMaskShader = instance;
        });
        to.add(new ShaderInstance(from,
                ResourceLocation.fromNamespaceAndPath("almighty", "filter_mask_intersect"), DefaultVertexFormat.POSITION_TEX), (instance) -> {
            filterMaskIntersectShader = instance;
        });
        to.add(new ShaderInstance(from,
                ResourceLocation.fromNamespaceAndPath("almighty", "filter_mask_subtract"), DefaultVertexFormat.POSITION_TEX), (instance) -> {
            filterMaskSubtractShader = instance;
        });
        to.add(new ShaderInstance(from,
                ResourceLocation.fromNamespaceAndPath("almighty", "filter_mask_exclude"), DefaultVertexFormat.POSITION_TEX), (instance) -> {
            filterMaskExcludeShader = instance;
        });
    }

    public static ShaderInstance getFilterShader() {
        return filterShader;
    }

    public static ShaderInstance getFilterBlurShader() {
        return filterBlurShader;
    }

    public static ShaderInstance getFilterBlendShader() {
        return filterBlendShader;
    }

    public static ShaderInstance getFilterMaskShader() {
        return filterMaskShader;
    }

    public static ShaderInstance getFilterMaskIntersectShader() {
        return filterMaskIntersectShader;
    }

    public static ShaderInstance getFilterMaskSubtractShader() {
        return filterMaskSubtractShader;
    }

    public static ShaderInstance getFilterMaskExcludeShader() {
        return filterMaskExcludeShader;
    }
}
