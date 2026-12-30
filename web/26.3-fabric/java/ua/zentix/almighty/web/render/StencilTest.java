package ua.zentix.almighty.web.render;

import com.mojang.renderpearl.api.pipeline.CompareOp;

/**
 * Written for Almighty: vanilla 26.3 has no stencil test (NeoForge adds one, 26.4 has its own). The engine still speaks of
 * it, never turns it on here, and clips by rectangles.
 */
public record StencilTest(StencilPerFaceTest face, int readMask, int writeMask, int ref) {}

record StencilPerFaceTest(StencilOperation fail, StencilOperation depthFail, StencilOperation pass, CompareOp compare) {}

enum StencilOperation { KEEP, ZERO, REPLACE, INCR, DECR, INVERT, INCR_WRAP, DECR_WRAP }
