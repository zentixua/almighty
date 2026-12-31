/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.resource.async.image;

import ua.zentix.almighty.web.init.*;
import ua.zentix.almighty.web.ApricityUI;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.resource.Image;
import ua.zentix.almighty.web.resource.Pictures;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.style.Background;
import ua.zentix.almighty.web.util.AuiLog;

import java.io.IOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import ua.zentix.almighty.web.task.AbstractAsyncHandler;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.render.Drawer;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.style.Style;

public final class ImageAsyncHandler extends AbstractAsyncHandler<ImageAsyncHandler.ApplyTask> {
    public static final ImageAsyncHandler INSTANCE = new ImageAsyncHandler();

    private static final long FAILED_RETRY_MS = 5_000L;
    private static final Map<String, ImageHandle> HANDLES = new ConcurrentHashMap<>();

    private ImageAsyncHandler() {
        super("image", 256, 1, 1_500_000L, "ApricityUI-ImageWorker");
    }

    public static void prefetchImages(Document document) {
        if (document == null) return;
        Set<String> paths = new HashSet<>();
        for (Element element : document.getElements()) {
            collectImageSources(document, element, paths);

            for (Element renderChild : element.getRenderChildren()) {
                if (renderChild.isPseudoElement()) {
                    collectImageSources(document, renderChild, paths);
                }
            }
        }
        INSTANCE.prefetch(paths);
    }

    private static void collectImageSources(Document document, Element element, Set<String> paths) {
        String src = element.getAttribute("src");
        if (src != null && !src.isEmpty() && "IMG".equals(element.tagName)) {
            addIfValid(paths, Loader.resolve(document.getPath(), src));
        }

        Style style = element.getRawComputedStyle();
        if (style == null) return;
        for (String backgroundPath : Background.resolveImagePaths(document.getPath(), style.backgroundImage)) {
            addIfValid(paths, backgroundPath);
        }
        String borderSource = firstNonUnset(style.borderImageSource, style.borderImage);
        addIfValid(paths, resolveCssUrl(document.getPath(), borderSource));

        for (String maskPath : Background.resolveImagePaths(document.getPath(), style.maskImage)) {
            addIfValid(paths, maskPath);
        }
    }

    private static ImageHandle prepareHandle(ImageHandle existing, String path, long generation, long now) {
        ImageHandle handle = existing;
        if (handle == null || handle.generation() != generation || handle.state() == AsyncState.STALE) {
            if (handle != null) handle.destroyTextureIfPresent();
            return new ImageHandle(path, generation);
        }
        if (handle.state() == AsyncState.FAILED && now - handle.failedAtMs() >= FAILED_RETRY_MS) {
            handle.reset(generation);
        }
        return handle;
    }

    private static void addIfValid(Set<String> target, String path) {
        if (path == null || path.isBlank() || "unset".equals(path) || path.startsWith(ua.zentix.almighty.web.resource.RoundGradient.ADDRESS)) return;
        target.add(path);
    }

    private static String firstNonUnset(String first, String second) {
        if (first != null && !first.isBlank() && !"unset".equals(first)) return first;
        if (second != null && !second.isBlank() && !"unset".equals(second)) return second;
        return null;
    }

    private static String resolveCssUrl(String contextPath, String cssValue) {
        if (cssValue == null || cssValue.isBlank() || "unset".equals(cssValue)) return null;
        int start = cssValue.indexOf("url(");
        if (start < 0) return null;
        int end = cssValue.indexOf(')', start + 4);
        if (end < 0) return null;
        String raw = cssValue.substring(start + 4, end).replace("\"", "").replace("'", "").trim();
        if (raw.isBlank()) return null;
        return Loader.resolve(contextPath, raw);
    }

    /** Lets go of the pictures no page has asked for lately: at once when they are many. */
    public static void sweep() {
        long idle = Pictures.many(HANDLES.size()) ? 2_000 : 30_000, now = System.currentTimeMillis();
        HANDLES.values().removeIf(handle -> handle.idle(now) > idle && handle.leave());
    }

    public ImageHandle request(String path) {
        return request(path, null, false);
    }

    public ImageHandle request(String path, Element requester, boolean needRelayout) {
        if (path == null || path.isBlank() || "unset".equals(path)) {
            ApricityUI.LOGGER.warn(
                    "[AUI Image] ignored empty image request requester={}",
                    AuiLog.element(requester)
            );
            return null;
        }

        long generation = currentGeneration();
        long now = System.currentTimeMillis();
        ImageHandle handle = HANDLES.compute(path, (key, existing) -> prepareHandle(existing, key, generation, now));
        handle.asked(now, requester);
        Wanted.by(requester, handle);
        if (requester != null && handle.state() != AsyncState.READY) {
            handle.addRequester(requester, needRelayout);
        }
        if (gradient(handle)) paint(handle);
        else submitDecodeIfNeeded(handle);
        return handle;
    }

    /** What a moment has for them on the game's thread; the rest is made beside it, as other pictures are. */
    private static final long MOMENT = 50_000_000, PAINTING = 8_000_000;
    private long moment = System.nanoTime() - MOMENT, painted;

    private void paint(ImageHandle handle) {
        long begin = System.nanoTime();
        if (begin - moment > MOMENT) {
            moment = begin;
            painted = 0;
            // One that moves is another each frame: those of a moment ago go.
            long now = System.currentTimeMillis();
            HANDLES.values().removeIf(old -> old != handle && gradient(old) && old.idle(now) > 500 && old.leave());
        }
        if (painted > PAINTING) {
            submitDecodeIfNeeded(handle);
            return;
        }
        if (!handle.tryEnterLoading()) return;
        DecodedImage image = Image.gradient(handle.path());
        if (!handle.hold(Pictures.size(image))) {
            image.close();
            handle.markFailed(new IllegalStateException("no room for it"), System.currentTimeMillis());
        } else if (handle.tryEnterApplying()) applyOnRenderThread(new ApplyTask(handle, image, handle.generation()));
        else image.close();
        painted += System.nanoTime() - begin;
    }

    private static boolean gradient(ImageHandle handle) {
        return handle.path().startsWith(ua.zentix.almighty.web.resource.RoundGradient.ADDRESS);
    }

    public void prefetch(Collection<String> paths) {
        if (paths == null || paths.isEmpty()) return;
        HashSet<String> uniquePaths = new HashSet<>(paths);
        for (String path : uniquePaths) {
            request(path);
        }
    }

    private void submitDecodeIfNeeded(ImageHandle handle) {
        if (handle == null || !handle.tryEnterLoading()) return;
        submitWorker(
                () -> decodeOnWorker(handle),
                full -> handle.reset(handle.generation())
        );
    }

    private void decodeOnWorker(ImageHandle handle) {
        DecodedImage decodedImage = null;
        try {
            decodedImage = gradient(handle) ? Image.gradient(handle.path()) : Image.decode(handle.path(), readResourceBytes(handle.path()));
        } catch (Exception | Error thrown) {
            Throwable exception = thrown instanceof IOException ? thrown : new IllegalStateException(thrown instanceof OutOfMemoryError ? "no memory for it" : "the file is broken: " + thrown);
            if (handle.unsaid()) ApricityUI.LOGGER.warn("[AUI Image] not shown: {}: {}", AuiLog.compact(handle.path()), exception.getMessage());
            handle.markFailed(exception, System.currentTimeMillis());
            return;
        }

        if (!handle.hold(Pictures.size(decodedImage))) {
            decodedImage.close();
            if (Pictures.tell()) ApricityUI.LOGGER.warn("[AUI Image] the pages' pictures hold over {} pixels together: {} is not shown", Pictures.ALL, AuiLog.compact(handle.path()));
            handle.markFailed(new IllegalStateException("no room: a page's pictures hold at most " + Pictures.ALL / 2 + " pixels together, all pages' " + Pictures.ALL), System.currentTimeMillis());
            return;
        }
        if (handle.generation() != currentGeneration()) {
            decodedImage.close();
            handle.markStale();
            return;
        }
        if (!handle.tryEnterApplying()) {
            decodedImage.close();
            return;
        }
        enqueueApplyTask(new ApplyTask(handle, decodedImage, handle.generation()));
    }

    private byte[] readResourceBytes(String path) throws Exception {
        return Loader.bytes(path);
    }

    @Override
    protected void applyOnMainThread(ApplyTask task, long currentGeneration) {
        if (!AuiServices.render().isOnRenderThread()) {
            AuiServices.render().recordRenderCall(() -> applyOnRenderThread(task));
            return;
        }
        applyOnRenderThread(task);
    }

    private void applyOnRenderThread(ApplyTask task) {
        long generationNow = currentGeneration();
        if (task.generation != generationNow || task.handle.generation() != task.generation) {
            task.decodedImage.close();
            task.handle.markStale();
            return;
        }

        Image.ITexture texture;
        try {
            texture = Image.uploadDecoded(task.handle.path(), task.decodedImage);
        } catch (Exception | Error exception) {
            ApricityUI.LOGGER.error("[AUI Image] texture apply failed path={}", task.handle.path(), exception);
            task.handle.markFailed(exception, System.currentTimeMillis());
            return;
        }
        if (texture == null) {
            ApricityUI.LOGGER.error("[AUI Image] texture upload returned null path={}", task.handle.path());
            task.handle.markFailed(new IllegalStateException("no texture for " + task.handle.path()), System.currentTimeMillis());
            return;
        }

        if (task.handle.state() != AsyncState.APPLYING) {
            texture.destroy();
            return;
        }
        task.handle.markReady(texture);

        var requesters = task.handle.drainRequesters();
        if (!requesters.isEmpty()) {
            {
                for (ImageHandle.RequesterRef requesterRef : requesters) {
                    Element element = requesterRef.getElement();
                    if (element == null || element.document == null) {
                        ApricityUI.LOGGER.debug("[AUI Image] requester disappeared before apply path={}", task.handle.path());
                        continue;
                    }
                    int dirtyMask = requesterRef.needRelayout() ? Drawer.RELAYOUT : Drawer.REPAINT;
                    element.document.markDirty(element, dirtyMask);
                }
            }
        }
    }

    @Override
    protected void onBeforeClear(long nextGeneration) {
        for (ImageHandle handle : HANDLES.values()) {
            handle.destroyTextureIfPresent();
            handle.markStale();
        }
        HANDLES.clear();
    }

    @Override
    protected void onDiscardApplyTask(ApplyTask task) {
        if (task == null || task.decodedImage == null) return;
        task.decodedImage.close();
    }

    public record ApplyTask(ImageHandle handle, DecodedImage decodedImage, long generation) {
    }
}
