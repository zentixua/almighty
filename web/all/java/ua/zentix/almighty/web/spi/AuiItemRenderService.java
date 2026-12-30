/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.spi;

/**
 * Loader-side backend for rendering a Minecraft item from an AUI paint node.
 */
@FunctionalInterface
public interface AuiItemRenderService {
    void render(AuiItemRenderRequest request);

    /**
     * Lets common paint code reject an empty platform stack before flushing AUI batches.
     */
    default boolean isEmptyStack(Object stack) {
        return stack == null;
    }
}
