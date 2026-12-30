/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.style.Transform;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Orders top-level documents by the transforms applied to their root chain.
 */
public final class DocumentLayerOrder {
    public static List<Document> backToFront(Collection<Document> documents) {
        List<Document> ordered = copyNonNull(documents);
        if (ordered.size() < 2) return ordered;

        Map<Document, Double> translateZByDocument = new IdentityHashMap<>(ordered.size() * 2);
        for (Document document : ordered) {
            translateZByDocument.put(document, translateZ(document));
        }
        ordered.sort(Comparator.comparingDouble(translateZByDocument::get));
        return ordered;
    }

    public static List<Document> frontToBack(Collection<Document> documents) {
        List<Document> ordered = backToFront(documents);
        Collections.reverse(ordered);
        return ordered;
    }

    /**
     * Returns whether a persistent screen overlay that is rendered above the excluded
     * document intercepts the pointer at the supplied screen position.
     */
    public static boolean hasPersistentScreenDocumentAt(Collection<Document> documents,
                                                        Document excludedDocument,
                                                        Position screenPosition) {
        if (documents == null || screenPosition == null) return false;
        for (Document document : frontToBack(documents)) {
            if (document == excludedDocument
                    || document.inWorld
                    || document.isManuallyRendered()
                    || !document.isReloadPersistent()) {
                continue;
            }
            if (document.interceptsMouseEventsAt(screenPosition)) return true;
        }
        return false;
    }

    static double translateZ(Document document) {
        if (document == null) return 0.0d;
        try (Document.ContextScope ignored = Document.withContext(document)) {
            return elementTranslateZ(document.documentElement) + elementTranslateZ(document.body);
        }
    }

    private static double elementTranslateZ(Element element) {
        if (element == null) return 0.0d;
        double value = Transform.getTranslateZ(element.getComputedStyle().transform);
        return Double.isFinite(value) ? value : 0.0d;
    }

    private static List<Document> copyNonNull(Collection<Document> documents) {
        List<Document> result = new ArrayList<>();
        if (documents == null) return result;
        for (Document document : documents) {
            if (document != null) result.add(document);
        }
        return result;
    }
}
