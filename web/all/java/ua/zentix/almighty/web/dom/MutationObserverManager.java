/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.dom;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import ua.zentix.almighty.web.init.Document;

public final class MutationObserverManager {
    private final Document document;
    private final CopyOnWriteArrayList<Document.MutationObserver> observers = new CopyOnWriteArrayList<>();

    public MutationObserverManager(Document document) {
        this.document = document;
    }

    public Document.MutationObserver create(Consumer<Object> callback) {
        Document.MutationObserver observer = new Document.MutationObserver(document, callback);
        if (document.isActive()) {
            observers.add(observer);
        } else {
            observer.disconnect();
        }
        return observer;
    }

    public void remove(Document.MutationObserver observer) {
        observers.remove(observer);
    }

    public void queue(Document.MutationRecord record) {
        if (record == null || !document.isActive()) return;
        if (record.target != null) {
            record.target.invalidateSubtreeMutationVersion();
        }
        for (Document.MutationObserver observer : observers) {
            if (observer != null) observer.enqueue(record);
        }
    }

    public void flush() {
        if (!document.isActive()) return;
        for (Document.MutationObserver observer : observers) {
            if (observer == null) continue;
            observer.flush();
            if (observer.disconnected) {
                observers.remove(observer);
            }
        }
    }

    public void clearAll() {
        for (Document.MutationObserver observer : observers) {
            if (observer != null) observer.disconnect();
        }
        observers.clear();
    }
}
