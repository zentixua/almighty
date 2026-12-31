/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.resource.async.image;

import ua.zentix.almighty.web.task.AbstractAsyncHandler;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.resource.Image;
import ua.zentix.almighty.web.resource.Pictures;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class ImageHandle {
    private final String path;
    private final ConcurrentHashMap<UUID, RequesterRef> requesters = new ConcurrentHashMap<>();
    private volatile long generation;
    private volatile AbstractAsyncHandler.AsyncState state = AbstractAsyncHandler.AsyncState.NEW;
    private volatile Image.ITexture texture;
    private volatile Throwable error;
    private volatile long failedAtMs;
    private volatile long asked;
    private boolean said;
    private long held;

    private volatile java.lang.ref.WeakReference<Document> by;
    private volatile long wanted;
    private java.lang.ref.WeakReference<Document> holder = new java.lang.ref.WeakReference<>(null);

    private Document page() {
        return by == null ? null : by.get();
    }

    /** The page that asks first pays for it, and if it has no room left, another that asks and has. */
    void asked(long now, Element requester) {
        asked = now;
        if (requester == null || state == AbstractAsyncHandler.AsyncState.READY) return;
        Document payer = page();
        if (payer == null || !Pictures.room(payer, wanted) && Pictures.room(requester.document, wanted)) by = new java.lang.ref.WeakReference<>(requester.document);
    }

    /** Whether its failure is not in the log yet: it is tried again every few seconds. */
    synchronized boolean unsaid() {
        boolean first = !said;
        said = true;
        return first;
    }

    long idle(long now) {
        return now - asked;
    }

    /** Counts its pixels among all pages': false when there is no room. */
    synchronized boolean hold(long pixels) {
        Document page = page();
        wanted = pixels;
        if (!Pictures.hold(page, pixels)) return false;
        holder = new java.lang.ref.WeakReference<>(page);
        held = pixels;
        return true;
    }

    private void release() {
        Pictures.release(holder.get(), held);
        held = 0;
    }

    /** False while it is being read: then it goes the next time. */
    synchronized boolean leave() {
        if (state == AbstractAsyncHandler.AsyncState.LOADING || state == AbstractAsyncHandler.AsyncState.APPLYING) return false;
        destroyTextureIfPresent();
        state = AbstractAsyncHandler.AsyncState.STALE;
        return true;
    }

    public ImageHandle(String path, long generation) {
        this.path = path;
        this.generation = generation;
    }

    public String path() {
        return path;
    }

    public long generation() {
        return generation;
    }

    public AbstractAsyncHandler.AsyncState state() {
        return state;
    }

    public Image.ITexture texture() {
        return texture;
    }

    public Throwable error() {
        return error;
    }

    public long failedAtMs() {
        return failedAtMs;
    }

    public synchronized void reset(long newGeneration) {
        generation = newGeneration;
        state = AbstractAsyncHandler.AsyncState.NEW;
        error = null;
        failedAtMs = 0L;
    }

    public synchronized boolean tryEnterLoading() {
        if (state != AbstractAsyncHandler.AsyncState.NEW) return false;
        state = AbstractAsyncHandler.AsyncState.LOADING;
        return true;
    }

    public synchronized boolean tryEnterApplying() {
        if (state != AbstractAsyncHandler.AsyncState.LOADING) return false;
        state = AbstractAsyncHandler.AsyncState.APPLYING;
        return true;
    }

    public synchronized void markReady(Image.ITexture readyTexture) {
        texture = readyTexture;
        error = null;
        state = AbstractAsyncHandler.AsyncState.READY;
    }

    public synchronized void markFailed(Throwable throwable, long nowMs) {
        release();
        error = throwable;
        failedAtMs = nowMs;
        state = AbstractAsyncHandler.AsyncState.FAILED;
    }

    public synchronized void markStale() {
        release();
        state = AbstractAsyncHandler.AsyncState.STALE;
    }

    public synchronized void destroyTextureIfPresent() {
        release();
        if (texture == null) return;
        texture.destroy();
        texture = null;
    }

    public void addRequester(Element element, boolean needRelayout) {
        if (element == null) return;
        requesters.compute(element.uuid, (uuid, oldValue) -> {
            if (oldValue == null) {
                return new RequesterRef(element, needRelayout);
            }
            oldValue.needRelayout = oldValue.needRelayout || needRelayout;
            return oldValue;
        });
    }

    public List<RequesterRef> drainRequesters() {
        ArrayList<RequesterRef> values = new ArrayList<>(requesters.values());
        requesters.clear();
        return values;
    }

    public static final class RequesterRef {
        private final WeakReference<Element> elementRef;
        private volatile boolean needRelayout;

        private RequesterRef(Element element, boolean needRelayout) {
            this.elementRef = new WeakReference<>(element);
            this.needRelayout = needRelayout;
        }

        public Element getElement() {
            return elementRef.get();
        }

        public boolean needRelayout() {
            return needRelayout;
        }
    }
}
