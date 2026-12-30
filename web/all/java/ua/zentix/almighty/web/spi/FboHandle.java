/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.spi;

/**
 * Opaque handle to the loader's framebuffer object (e.g. {@code RenderTarget} /
 * {@code TextureTarget}). Carries a size snapshot so common filter geometry
 * code can read the target's dimensions without naming the loader type.
 */
public final class FboHandle {
    public final int width;
    public final int height;
    private final Object impl;

    FboHandle(Object impl, int width, int height) {
        this.impl = impl;
        this.width = width;
        this.height = height;
    }

    public static FboHandle of(Object impl, int width, int height) {
        return new FboHandle(impl, width, height);
    }

    /**
     * The wrapped loader framebuffer object, cast to the caller's type.
     */
    @SuppressWarnings("unchecked")
    public <T> T as() {
        return (T) impl;
    }
}
