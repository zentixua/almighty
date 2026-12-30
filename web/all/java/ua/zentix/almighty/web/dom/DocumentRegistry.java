/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.dom;

import ua.zentix.almighty.web.ApricityUI;
import ua.zentix.almighty.web.parser.HTML;
import ua.zentix.almighty.web.dev.perf.PageOpenTiming;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import ua.zentix.almighty.web.init.Document;

public final class DocumentRegistry {
    private static final List<Document> documents = new CopyOnWriteArrayList<>();
    private static final ThreadLocal<Document> contextDocument = new ThreadLocal<>();
    private static final Object createTimingLock = new Object();
    private static final Set<String> createdPaths = new HashSet<>();
    private static boolean createdAnyDocument;

    public static Document getContext() {
        return contextDocument.get();
    }

    public static void setContext(Document document) {
        if (document == null) contextDocument.remove();
        else contextDocument.set(document);
    }

    public static void refreshAll() {
        for (Document document : documents) {
            if (document == null || document.isReloadPersistent() || document.isDisposed()) continue;
            document.refresh();
        }
    }

    public static void resetCreateTimingState() {
        synchronized (createTimingLock) {
            createdPaths.clear();
            createdAnyDocument = false;
        }
    }

    public static Document create(String path) {
        return createInternal(path, PageOpenTiming.start(path, "document.create"), false);
    }

    public static Document create(String path, PageOpenTiming opening) {
        if (opening != null && opening.isBound()) opening = PageOpenTiming.start(path, "document.create");
        return createInternal(path, opening, true);
    }

    private static Document createInternal(String path, PageOpenTiming opening, boolean deferInitialCommit) {
        if (HTML.getTemple(path) == null) {
            if (opening != null) opening.finish("missing-template");
            ApricityUI.LOGGER.error("[AUI Document] cannot create document: template is missing path={}", path);
            return null;
        }
        CreateTiming timing = beginCreateTiming(path);
        Document document = null;
        try {
            document = new Document(path, false);
            document.setPageOpenTiming(opening);
            document.deferInitialCommit(deferInitialCommit);
            documents.add(document);
            document.applyViewport(false);
            document.refresh();
            document.applyViewport(false);
            PageOpenTiming current = document.activePageOpenTiming();
            if (current != null) current.mark(PageOpenTiming.Stage.DOCUMENT_CREATED);
            return document;
        } catch (RuntimeException | LinkageError failure) {
            if (opening != null) opening.finish("create-failed");
            if (document != null) document.remove();
            throw failure;
        } finally {
            logCreateTiming(path, timing);
        }
    }

    public static Document createInWorld(String path) {
        PageOpenTiming opening = PageOpenTiming.start(path, "document.createInWorld");
        if (HTML.getTemple(path) == null) {
            if (opening != null) opening.finish("missing-template");
            ApricityUI.LOGGER.error("[AUI Document] cannot create world document: template is missing path={}", path);
            return null;
        }
        CreateTiming timing = beginCreateTiming(path);
        try {
            Document document = new Document(path, true);
            document.setPageOpenTiming(opening);
            documents.add(document);
            // World documents use the same viewport contract as screen documents.
            // Their world transform is applied by WorldWindow, not by layout.
            document.applyViewport(false);
            document.refresh();
            PageOpenTiming current = document.activePageOpenTiming();
            if (current != null) current.mark(PageOpenTiming.Stage.DOCUMENT_CREATED);
            return document;
        } catch (RuntimeException | LinkageError failure) {
            if (opening != null) opening.finish("create-failed");
            throw failure;
        } finally {
            logCreateTiming(path, timing);
        }
    }

    private static CreateTiming beginCreateTiming(String path) {
        synchronized (createTimingLock) {
            boolean firstGlobal = !createdAnyDocument;
            boolean firstPath = createdPaths.add(path == null ? "" : path);
            createdAnyDocument = true;
            return new CreateTiming(System.nanoTime(), firstGlobal, firstPath);
        }
    }

    private static void logCreateTiming(String path, CreateTiming timing) {
        if (timing == null) return;
        long totalMs = (System.nanoTime() - timing.startedNs) / 1_000_000L;
        if (!timing.firstGlobal && !timing.firstPath && totalMs < 50L) return;
        ApricityUI.LOGGER.debug(
                "[AUI Document] create timing path={} total={}ms firstGlobal={} firstPath={}",
                path,
                totalMs,
                timing.firstGlobal,
                timing.firstPath
        );
    }

    public static ArrayList<Document> get(String path) {
        ArrayList<Document> result = new ArrayList<>();
        for (Document document : documents) {
            if (!document.isDisposed() && document.getPath().equals(path)) result.add(document);
        }
        return result;
    }

    public static Document getByUUID(String uuid) {
        for (Document document : documents) {
            if (!document.isDisposed() && document.getUuid().toString().equals(uuid)) return document;
        }
        return null;
    }

    public static List<Document> getAll() {
        return documents;
    }

    public static void remove(String path) {
        documents.removeIf(document -> {
            if (!document.is(path)) return false;
            document.disposeLifecycle();
            return true;
        });
    }

    public static void remove(UUID uuid) {
        documents.removeIf(document -> {
            if (!document.is(uuid)) return false;
            document.disposeLifecycle();
            return true;
        });
    }

    public static void applyViewportForPath(String path, boolean relayout) {
        for (Document document : documents) {
            if (document == null || document.inWorld || document.isDisposed() || !document.is(path)) continue;
            document.applyViewport(relayout);
        }
    }

    private record CreateTiming(long startedNs, boolean firstGlobal, boolean firstPath) {
    }
}
