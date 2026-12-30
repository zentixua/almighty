/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.spi;

import ua.zentix.almighty.web.model.ModelSpec;

/** Each element owns a preview; native entities never enter the world. */
@FunctionalInterface
public interface AuiModelRenderService {
    Preview create(ModelSpec source);

    interface Preview extends AutoCloseable {
        void render(AuiModelRenderRequest request);
        default boolean tick() { return false; }
        @Override
        void close();
    }
}
