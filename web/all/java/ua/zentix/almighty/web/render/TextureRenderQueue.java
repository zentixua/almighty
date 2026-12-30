/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.spi.RenderHandle;
import org.joml.Matrix4f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

final class TextureRenderQueue {
    private static final int MAX_QUEUED_QUADS = 8192;

    private final List<Draw> draws = new ArrayList<>();
    private final ArrayDeque<Draw> drawPool = new ArrayDeque<>();
    private final ArrayDeque<Batch> batchPool = new ArrayDeque<>();
    private final List<Batch> batchesScratch = new ArrayList<>();
    private final IdentityHashMap<RenderHandle, Batch> batchByHandle = new IdentityHashMap<>();

    void add(RenderHandle renderHandle, boolean depthTest, Matrix4f matrix,
             float x, float y, float width, float height,
             float u0, float v0, float u1, float v1) {
        add(renderHandle, depthTest, matrix, x, y, width, height, u0, v0, u1, v1, 0xFFFFFFFF);
    }

    void add(RenderHandle renderHandle, boolean depthTest, Matrix4f matrix,
             float x, float y, float width, float height,
             float u0, float v0, float u1, float v1, int tintArgb) {
        if (draws.size() >= MAX_QUEUED_QUADS) flush();
        Draw draw = drawPool.pollFirst();
        if (draw == null) draw = new Draw();
        draw.set(renderHandle, depthTest, matrix, x, y, width, height, u0, v0, u1, v1, tintArgb);
        draws.add(draw);
    }

    void flush() {
        if (draws.isEmpty()) return;

        try {
            int segmentStart = 0;
            while (segmentStart < draws.size()) {
                boolean depthTest = draws.get(segmentStart).depthTest;
                int segmentEnd = segmentStart + 1;
                while (segmentEnd < draws.size()
                        && draws.get(segmentEnd).depthTest == depthTest) {
                    segmentEnd++;
                }

                if (depthTest) {
                    flushDepthTestedSegment(segmentStart, segmentEnd);
                } else {
                    flushOverlaySegment(segmentStart, segmentEnd);
                }
                segmentStart = segmentEnd;
            }
        } finally {
            for (int i = 0; i < draws.size(); i++) drawPool.offerFirst(draws.get(i));
            draws.clear();
        }
    }

    private void flushDepthTestedSegment(int start, int end) {
        batchesScratch.clear();
        batchByHandle.clear();
        for (int i = start; i < end; i++) {
            Draw draw = draws.get(i);
            Batch batch = batchByHandle.get(draw.renderHandle);
            if (batch == null) {
                batch = obtainBatch(draw.renderHandle);
                batchByHandle.put(draw.renderHandle, batch);
                batchesScratch.add(batch);
            }
            batch.draws.add(draw);
        }
        flushBatches();
    }

    private void flushOverlaySegment(int start, int end) {
        batchesScratch.clear();
        Batch previous = null;
        for (int i = start; i < end; i++) {
            Draw draw = draws.get(i);
            if (previous == null || previous.renderHandle != draw.renderHandle) {
                previous = obtainBatch(draw.renderHandle);
                batchesScratch.add(previous);
            }
            previous.draws.add(draw);
        }
        flushBatches();
    }

    private Batch obtainBatch(RenderHandle renderHandle) {
        Batch batch = batchPool.pollFirst();
        if (batch == null) batch = new Batch();
        batch.renderHandle = renderHandle;
        batch.draws.clear();
        return batch;
    }

    private void flushBatches() {
        for (int i = 0; i < batchesScratch.size(); i++) {
            Batch batch = batchesScratch.get(i);
            Object token = AuiServices.render().beginTextureBatch(batch.renderHandle);
            List<Draw> batchDraws = batch.draws;
            for (int j = 0; j < batchDraws.size(); j++) {
                Draw draw = batchDraws.get(j);
                AuiServices.render().emitTextureQuad(token, draw.matrix,
                        draw.x, draw.y, draw.width, draw.height,
                        draw.u0, draw.v0, draw.u1, draw.v1, draw.tintArgb);
            }
            AuiServices.render().flushTextureBatch(token, batch.renderHandle);
            RenderBatchStats.recordImageFlush();
            batch.renderHandle = null;
            batchPool.offerFirst(batch);
        }
        batchesScratch.clear();
    }

    private static final class Draw {
        final Matrix4f matrix = new Matrix4f();
        RenderHandle renderHandle;
        boolean depthTest;
        float x, y, width, height, u0, v0, u1, v1;
        int tintArgb;

        void set(RenderHandle renderHandle, boolean depthTest, Matrix4f source,
                 float x, float y, float width, float height,
                 float u0, float v0, float u1, float v1, int tintArgb) {
            this.renderHandle = renderHandle;
            this.depthTest = depthTest;
            this.matrix.set(source);
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.u0 = u0;
            this.v0 = v0;
            this.u1 = u1;
            this.v1 = v1;
            this.tintArgb = tintArgb;
        }
    }

    private static final class Batch {
        final List<Draw> draws = new ArrayList<>();
        RenderHandle renderHandle;
    }
}
