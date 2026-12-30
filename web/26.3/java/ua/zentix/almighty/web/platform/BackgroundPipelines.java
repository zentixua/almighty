/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.platform;

import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.resources.Identifier;

import java.util.IdentityHashMap;
import java.util.Map;

final class BackgroundPipelines {
    private static final Map<RenderPipeline, RenderPipeline> PIPELINES = new IdentityHashMap<>();
    private static final BindGroupLayout PARAMS = BindGroupLayout.builder()
            .withUniform("BackgroundParams", UniformType.UNIFORM_BUFFER).build();

    static RenderPipeline shader() {
        return adapt(PipelineRegistry.getFilterCopy());
    }

    static RenderPipeline adapt(RenderPipeline source) {
        return PIPELINES.computeIfAbsent(source, pipeline -> ua.zentix.almighty.web.render.PipelineCache.copy(pipeline)
                .withLocation(Identifier.fromNamespaceAndPath("almighty", "pipeline/background_" + PIPELINES.size()))
                .withVertexShader(Identifier.fromNamespaceAndPath("almighty", "core/background"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("almighty", "core/background"))
                .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                .withBindGroupLayout(PARAMS)
                .build());
    }
}
