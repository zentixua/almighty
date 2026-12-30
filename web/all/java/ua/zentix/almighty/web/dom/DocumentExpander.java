/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.dom;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Node;

/**
 * One-time document expansion entry point run after a document refresh.
 *
 * <p>The concrete loader-side implementation applies container and recipe
 * expansion (recipe expansion requires the Minecraft recipe manager, so it
 * lives in the loader). Registered through
 * {@link ua.zentix.almighty.web.spi.AuiServices}.</p>
 */
public interface DocumentExpander {
    void apply(Document document);

    /**
     * Returns false only when expansion is known not to change DOM or styling inputs.
     */
    default boolean applyAndReportChanges(Document document) {
        apply(document);
        return true;
    }

    /**
     * Opts a parent into setInnerHTML's bulk clear and fragment insertion.
     * Return true only when restoring once after clear and validating all new
     * roots before attaching any is equivalent to sequential removal/insertion,
     * including partial failure. Unknown implementations retain the legacy path.
     */
    default boolean supportsInnerHtmlBatch(Document document, Node parent) {
        return false;
    }

    /**
     * Validates loader-specific DOM hierarchy before a connected runtime insertion.
     * Implementations may replace incompatible siblings before the insertion.
     */
    default void validateRuntimeInsertion(Document document, Node parent, Node child) {
    }

    /**
     * Normalizes loader-specific child constraints after a connected fragment insertion.
     */
    default void normalizeRuntimeChildren(Document document, Node parent) {
    }

    /**
     * Restores loader-specific required children after a connected runtime removal.
     */
    default void restoreRequiredContent(Document document, Node parent) {
    }
}
