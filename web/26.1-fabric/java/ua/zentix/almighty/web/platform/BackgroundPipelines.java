/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.platform;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.UniformType;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;

final class BackgroundPipelines {
    private static final Map<RenderPipeline, RenderPipeline> PIPELINES = new IdentityHashMap<>();

    static RenderPipeline shader() {
        return adapt(PipelineRegistry.getFilterCopy());
    }

    static RenderPipeline adapt(RenderPipeline source) {
        return PIPELINES.computeIfAbsent(source, pipeline -> RenderPipeline.builder(
                        RenderPipelines.MATRICES_PROJECTION_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("almighty", "pipeline/background_" + PIPELINES.size()))
                .withVertexShader(Identifier.fromNamespaceAndPath("almighty", "core/background"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("almighty", "core/background"))
                .withVertexFormat(pipeline.getVertexFormat(), pipeline.getVertexFormatMode())
                .withDepthStencilState(Optional.ofNullable(pipeline.getDepthStencilState()))
                .withColorTargetState(pipeline.getColorTargetState())
                .withCull(pipeline.isCull())
                .withSampler("Sampler0")
                .withUniform("BackgroundParams", UniformType.UNIFORM_BUFFER)
                .build());
    }
}
