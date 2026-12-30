/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.init;

import ua.zentix.almighty.web.ApricityUI;
import ua.zentix.almighty.web.element.Body;
import ua.zentix.almighty.web.element.Head;
import ua.zentix.almighty.web.element.Html;
import ua.zentix.almighty.web.canvas.CanvasPath2D;
import ua.zentix.almighty.web.canvas.DOMMatrix;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.render.ScreenDocumentCache;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.render.RenderNode;
import ua.zentix.almighty.web.render.Operation;
import ua.zentix.almighty.web.parser.CSS;
import ua.zentix.almighty.web.parser.HTML;
import ua.zentix.almighty.web.resource.async.image.ImageAsyncHandler;
import ua.zentix.almighty.web.resource.async.style.StyleAsyncHandler;
import ua.zentix.almighty.web.style.Text;
import ua.zentix.almighty.web.viewport.ApricityViewport;
import ua.zentix.almighty.web.layout.Layout;
import ua.zentix.almighty.web.layout.LayoutInvalidation;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import net.minecraft.client.Minecraft;

import java.util.*;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import ua.zentix.almighty.web.util.BrowserLocation;
import ua.zentix.almighty.web.event.Event;
import ua.zentix.almighty.web.parser.Selector;
import ua.zentix.almighty.web.style.Style;
import ua.zentix.almighty.web.style.StyleFrameCache;
import ua.zentix.almighty.web.style.StyleScope;
import ua.zentix.almighty.web.render.Drawer;
import ua.zentix.almighty.web.render.Operation;
import ua.zentix.almighty.web.render.RenderQueue;
import ua.zentix.almighty.web.behavior.DocumentSelection;
import ua.zentix.almighty.web.behavior.FocusRing;
import ua.zentix.almighty.web.behavior.richtext.RangeBridge;
import ua.zentix.almighty.web.behavior.richtext.RichTextSelection;
import ua.zentix.almighty.web.behavior.richtext.TreeWalkerBridge;
import ua.zentix.almighty.web.behavior.MotionTrack;
import ua.zentix.almighty.web.behavior.SelectionUnits;
import ua.zentix.almighty.web.dom.CommentNode;
import ua.zentix.almighty.web.dom.DocumentFragment;
import ua.zentix.almighty.web.dom.DocumentRegistry;
import ua.zentix.almighty.web.dev.perf.PageOpenTiming;
import ua.zentix.almighty.web.dom.ElementTree;
import ua.zentix.almighty.web.layout.LayoutLifecycle;
import ua.zentix.almighty.web.layout.LayoutCommit;
import ua.zentix.almighty.web.dom.TextNode;
import ua.zentix.almighty.web.dom.MutationObserverManager;
import ua.zentix.almighty.web.style.Animation;

public class Document {
    private static final String MOUSE_EVENTS_META_NAME = "aui-mouse-events";
    private static final String HYPHEN_BREAK_META_NAME = "aui-hyphen-break";
    private static final long SLOW_REFRESH_LOG_THRESHOLD_NS = 50_000_000L;

    private static final double CLICK_PRESS_SLOP_PX = 4.0d;

    private static final double TEXT_DRAG_SLOP_PX = 4.0d;
    public final Map<String, Map<String, CSS.Declaration>> CSSCache = new LinkedHashMap<>();
    public final List<CSS.DebugRule> CSSDebugRules = new ArrayList<>();
    public final boolean inWorld;
    private final ElementTree tree = new ElementTree(this);
    private final LayoutLifecycle layout = new LayoutLifecycle(this);
    private final RenderQueue render = new RenderQueue(this);
    private final String path;
    private final UUID uuid = UUID.randomUUID();
    private final ApricityViewport.State viewportState;
    private final MutationObserverManager mutationManager = new MutationObserverManager(this);

    private final IdentityHashMap<Element, Integer> runtimeStylesheetOrders = new IdentityHashMap<>();
    private final StyleScope style = new StyleScope(this);
    private final MotionTrack motion = new MotionTrack(this);
    private final FocusRing focus = new FocusRing(this);
    private final DocumentSelection documentSelection = new DocumentSelection(this);
    private final RichTextSelection richTextSelection = new RichTextSelection(this);

    private final IdentityHashMap<Element, SelectionCacheEntry> selectionCache = new IdentityHashMap<>();
    private final Set<Element> activeScrollElements = ConcurrentHashMap.newKeySet();
    private final Set<Element> mutableInlineStyleElements =
            Collections.newSetFromMap(new WeakHashMap<>());

    private final TextDragState textDrag = new TextDragState();
    private final ArrayList<ScrollShift> scrollShifts = new ArrayList<>();
    public Html documentElement;
    /** Whether this page is a window now (render/Root). */
    public boolean window;

    public void window(boolean now) {
        if (window == now) return;
        window = now;
        documentElement.invalidateStyle();
        body.invalidateStyle();
        markDirty(documentElement, Drawer.RELAYOUT | Drawer.REPAINT);
    }
    public Head head;
    public Body body;
    private volatile boolean reloadPersistent = false;
    private volatile boolean interceptMouseEvents;

    private volatile boolean hyphenBreak = true;
    /**
     * A document rendered by an owning surface instead of the global document pass.
     */
    private volatile boolean manuallyRendered = false;
    private volatile long refreshGeneration = 0L;
    private volatile LifecycleState lifecycleState = LifecycleState.LOADING;
    private volatile String readyState = LifecycleState.LOADING.readyStateValue;
    private volatile Element lastClickTarget = null;
    private volatile int lastClickButton = -1;
    private volatile long lastClickTimeNs = 0L;
    private volatile int clickCount = 0;
    private volatile double pressX = 0.0d;
    private volatile double pressY = 0.0d;
    private volatile double viewportScaleX = 1.0d;
    private volatile double viewportScaleY = 1.0d;
    private volatile double viewportOffsetX = 0.0d;
    private volatile double viewportOffsetY = 0.0d;
    private volatile long viewportVersion = 1L;
    private volatile ApricityViewport viewport = new ApricityViewport(1, 1, 1.0f, 1.0d);

    private List<Element> selectionUnitsCache = null;

    private volatile PageOpenTiming pageOpenTiming;

    private volatile boolean initialCommitDeferred;

    public boolean isInitialCommitDeferred() {
        return initialCommitDeferred;
    }

    public void deferInitialCommit(boolean deferred) {
        this.initialCommitDeferred = deferred;
    }

    public PageOpenTiming getPageOpenTiming() {
        return pageOpenTiming;
    }

    public PageOpenTiming activePageOpenTiming() {
        PageOpenTiming timing = pageOpenTiming;
        return timing != null && timing.isActive() ? timing : null;
    }

    public void setPageOpenTiming(PageOpenTiming timing) {
        if (pageOpenTiming != null && pageOpenTiming != timing) pageOpenTiming.finish("replaced");
        pageOpenTiming = timing;
    }

    public void recordOpenPaint(PageOpenTiming timing, long expectedGeneration, boolean painted, long elapsedNs) {
        if (timing == null || timing != pageOpenTiming || expectedGeneration != refreshGeneration || !timing.isActive()) return;
        var handle = StyleAsyncHandler.peekHandle(this);
        int cssPending = handle == null ? 0 : handle.pendingCss();
        int fontsPending = handle == null ? 0 : handle.pendingFonts();
        boolean pending = style.hasPendingUpdates() || render.hasPendingWork() || layout.needsInitialFullCommit();
        if (handle != null && handle.pendingCount() > cssPending + fontsPending) pending = true;
        timing.rendered(painted, pending, handle, handle == null ? 0 : handle.revision(),
                handle == null ? 0 : handle.cssRevision(), cssPending, fontsPending,
                handle == null ? 0 : handle.failures(), elapsedNs);
    }

    public Document(String path, boolean inWorld) {
        this.path = path;
        this.inWorld = inWorld;
        this.viewportState = ApricityViewport.spec(path).createState(path);
        this.interceptMouseEvents = parseMouseEventInterception(HTML.findMetaContent(path, MOUSE_EVENTS_META_NAME));
        this.hyphenBreak = parseHyphenBreak(HTML.findMetaContent(path, HYPHEN_BREAK_META_NAME));
    }

    private static boolean parseMouseEventInterception(String raw) {
        if (raw == null || raw.isBlank()) return false;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "intercept", "block", "true", "yes", "on", "1" -> true;
            default -> false;
        };
    }

    private static boolean parseHyphenBreak(String raw) {
        if (raw == null || raw.isBlank()) return true;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "none", "off", "false", "no", "0", "disable", "disabled" -> false;
            default -> true;
        };
    }

    private static boolean isUnavailableClientRuntime(NoClassDefFoundError error) {
        String missing = error.getMessage();
        if (missing == null) return false;
        String className = missing.replace('.', '/');
        return className.startsWith("net/minecraft/client/")
                || className.equals("com/mojang/blaze3d/platform/Window");
    }

    private static String attributeIgnoreCase(Element element, String name) {
        String direct = element.getAttribute(name);
        if (direct != null) return direct;
        for (Map.Entry<String, String> entry : element.getAttributes().entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) return entry.getValue();
        }
        return null;
    }

    private static boolean isStylesheetRel(String rel) {
        if (rel == null || rel.isBlank()) return false;
        for (String token : Layout.splitTopLevelWhitespace(rel.trim())) {
            if ("stylesheet".equalsIgnoreCase(token)) return true;
        }
        return false;
    }

    public static void refreshAll() {
        DocumentRegistry.refreshAll();
    }

    public static Document create(String path) {
        return DocumentRegistry.create(path);
    }

    public static Document create(String path, PageOpenTiming timing) {
        return DocumentRegistry.create(path, timing);
    }

    public static Document createInWorld(String path) {
        return DocumentRegistry.createInWorld(path);
    }

    public static ArrayList<Document> get(String path) {
        return DocumentRegistry.get(path);
    }

    public static Document getByUUID(String uuid) {
        return DocumentRegistry.getByUUID(uuid);
    }

    public static List<Document> getAll() {
        return DocumentRegistry.getAll();
    }

    public static Document getContextDocument() {
        return DocumentRegistry.getContext();
    }

    public static void runWithContext(Document document, Runnable runnable) {
        if (runnable == null) return;
        try (ContextScope ignored = withContext(document)) {
            runnable.run();
        }
    }

    public static ContextScope withContext(Document document) {
        Document previous = DocumentRegistry.getContext();
        DocumentRegistry.setContext(document);
        return new ContextScope(previous);
    }

    public static void remove(String path) {
        DocumentRegistry.remove(path);
    }

    public static void remove(UUID uuid) {
        DocumentRegistry.remove(uuid);
    }

    public boolean interceptsMouseEvents() {
        return interceptMouseEvents;
    }

    public boolean interceptsMouseEventsAt(Position screenPosition) {
        return interceptMouseEvents && hitTest(screenToDocumentPosition(screenPosition)) != null;
    }

    public boolean allowsHyphenBreak() {
        return hyphenBreak;
    }

    public UUID getUuid() {
        return uuid;
    }

    public void setViewportTransform(double scaleX, double scaleY, double offsetX, double offsetY) {
        viewportScaleX = scaleX > 0 && Double.isFinite(scaleX) ? scaleX : 1.0d;
        viewportScaleY = scaleY > 0 && Double.isFinite(scaleY) ? scaleY : 1.0d;
        viewportOffsetX = Double.isFinite(offsetX) ? offsetX : 0.0d;
        viewportOffsetY = Double.isFinite(offsetY) ? offsetY : 0.0d;
    }

    /**
     * Converts a position in Minecraft GUI coordinates (the space used by
     * {@code GuiGraphics}, screen mouse events and {@code Window#getGuiScaledWidth()})
     * into this document's CSS coordinates.
     *
     * <p>The two spaces are identical in {@code gui} viewport mode while the Minecraft
     * GUI scale is &le; 5. Above that the document keeps laying out at GUI scale 5
     * ({@link ApricityViewport} caps the document scale to bound layout cost) and is
     * upscaled when rendered, so GUI coordinates no longer map 1:1 onto document
     * coordinates — always convert through this method instead of mixing raw
     * {@code Client}/{@code Window} values into document math.</p>
     */
    public Position screenToDocumentPosition(Position screenPosition) {
        if (screenPosition == null) return Position.ZERO;
        return new Position(
                (screenPosition.x - viewportOffsetX) / viewportScaleX,
                (screenPosition.y - viewportOffsetY) / viewportScaleY
        );
    }

    /**
     * Inverse of {@link #screenToDocumentPosition(Position)}.
     */
    public Position documentToScreenPosition(Position documentPosition) {
        if (documentPosition == null) return Position.ZERO;
        return new Position(
                documentPosition.x * viewportScaleX + viewportOffsetX,
                documentPosition.y * viewportScaleY + viewportOffsetY
        );
    }

    /**
     * Alias of {@link #screenToDocumentPosition(Position)} with a name that states the
     * input space explicitly: Minecraft GUI-scaled coordinates.
     */
    public Position guiToDocumentPosition(Position guiPosition) {
        return screenToDocumentPosition(guiPosition);
    }

    /**
     * Alias of {@link #documentToScreenPosition(Position)} with a name that states the
     * output space explicitly: Minecraft GUI-scaled coordinates.
     */
    public Position documentToGuiPosition(Position documentPosition) {
        return documentToScreenPosition(documentPosition);
    }

    /**
     * Returns the current mouse cursor position in this document's CSS coordinates,
     * or {@link Position#ZERO} when no cursor position is available. This is the
     * one-call answer for overlay/canvas effects that track the cursor: it reads the
     * live GUI-space cursor and applies the document viewport transform.
     */
    public Position getMouseDocumentPosition() {
        return screenToDocumentPosition(Operation.getMousePositionDirectly());
    }

    /**
     * Returns this document's CSS viewport size in logical pixels. Overlay canvases
     * should size themselves from this (not from the raw window size) so they stay
     * aligned with document coordinates at any GUI scale.
     */
    public Size getViewportSize() {
        ApricityViewport current = viewport;
        return new Size(current.layoutWidth(), current.layoutHeight());
    }

    public double getViewportScaleX() {
        return viewportScaleX;
    }

    public double getViewportScaleY() {
        return viewportScaleY;
    }

    /**
     * Returns the resolved logical viewport. In {@code gui} mode the document GUI scale
     * is capped at 5: at Minecraft GUI scale 6+ the layout viewport stays at scale 5
     * (larger CSS viewport than the MC GUI viewport) and the rendered output is upscaled.
     * Use {@link #guiToDocumentPosition(Position)} / {@link #documentToGuiPosition(Position)}
     * to convert coordinates between the two spaces.
     */
    public ApricityViewport getViewport() {
        return viewport;
    }

    public boolean isManuallyRendered() {
        return manuallyRendered;
    }

    public void setManuallyRendered(boolean manuallyRendered) {
        this.manuallyRendered = manuallyRendered;
    }

    public long getViewportVersion() {
        return viewportVersion;
    }

    public void applyViewport(boolean relayout) {
        ApricityViewport previous = viewport;
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null) {
                Size fallback = Size.getHeadlessWindowSize();
                viewport = viewportState.resolveHeadless((int) Math.round(fallback.width()), (int) Math.round(fallback.height()));
            } else {
                viewport = viewportState.resolve(minecraft.getWindow());
            }
        } catch (NoClassDefFoundError unavailableClientRuntime) {
            if (!isUnavailableClientRuntime(unavailableClientRuntime)) throw unavailableClientRuntime;
            Size fallback = Size.getHeadlessWindowSize();
            viewport = viewportState.resolveHeadless((int) Math.round(fallback.width()), (int) Math.round(fallback.height()));
        }
        setViewportTransform(viewport.renderScale(), viewport.renderScale(), 0.0d, 0.0d);
        if (!viewport.equals(previous)) {
            viewportVersion++;
            StyleAsyncHandler.INSTANCE.handleViewportChange(this);
        }
        if (relayout) {
            markDirty(Drawer.RELAYOUT | Drawer.REPAINT | Drawer.REORDER);
        }
    }

    public boolean handleViewportZoom(boolean zoomIn) {
        if (!viewportState.canUserScale()) return false;
        boolean changed = zoomIn ? viewportState.zoomIn() : viewportState.zoomOut();
        if (!changed) return false;
        DocumentRegistry.applyViewportForPath(path, true);
        ApricityUI.LOGGER.debug(
                "[AUI Viewport] zoom path={} zoom={} viewport={}x{}",
                path,
                String.format(Locale.ROOT, "%.2f", viewport.zoom()),
                viewport.layoutWidth(),
                viewport.layoutHeight()
        );
        return true;
    }

    public boolean resetViewportZoom() {
        if (!viewportState.canUserScale()) return false;
        if (!viewportState.resetZoom()) return false;
        DocumentRegistry.applyViewportForPath(path, true);
        return true;
    }

    /**
     * Applies an editor-controlled zoom value without requiring user-scalable metadata.
     */
    public boolean setViewportZoom(double zoom) {
        boolean changed = viewportState.setZoom(zoom);
        if (!changed) return false;
        if (inWorld) applyViewport(true);
        else DocumentRegistry.applyViewportForPath(path, true);
        ApricityUI.LOGGER.debug(
                "[AUI Viewport] editor zoom path={} zoom={} viewport={}x{}",
                path,
                String.format(Locale.ROOT, "%.2f", viewport.zoom()),
                viewport.layoutWidth(),
                viewport.layoutHeight()
        );
        return true;
    }

    public void refreshStyles() {
        String rawHtml = HTML.getTemple(path);
        if (rawHtml == null) return;
        CSS.Extractor cssExtractor = new CSS.Extractor(path);
        cssExtractor.handle(rawHtml);
        List<CSS.StylesheetSource> sources = cssExtractor.orderedStylesheetSources();
        if (documentElement != null) {
            Map<String, Integer> connectedLinks = new HashMap<>();
            ArrayDeque<Element> pending = new ArrayDeque<>();
            pending.push(documentElement);
            while (!pending.isEmpty()) {
                Element element = pending.pop();
                if ("LINK".equals(element.tagName) && isStylesheetRel(attributeIgnoreCase(element, "rel"))) {
                    String href = attributeIgnoreCase(element, "href");
                    if (href != null && !href.isBlank()) {
                        String resolved = Loader.resolve(path, href);
                        if (resolved != null) connectedLinks.merge(resolved, 1, Integer::sum);
                    }
                }
                for (Element child : element.children) pending.push(child);
            }
            List<CSS.StylesheetSource> retained = new ArrayList<>();
            for (CSS.StylesheetSource source : sources) {
                if (source.external()) {
                    String resolved = Loader.resolve(path, source.value());
                    int count = connectedLinks.getOrDefault(resolved, 0);
                    if (count == 0) continue;
                    connectedLinks.put(resolved, count - 1);
                }
                retained.add(source);
            }
            sources = retained;
        }
        List<String> external = new ArrayList<>();
        List<String> inline = new ArrayList<>();
        for (CSS.StylesheetSource source : sources) {
            (source.external() ? external : inline).add(source.value());
        }
        StyleAsyncHandler.INSTANCE.attach(this, path, external, inline, sources);

        runtimeStylesheetOrders.clear();
        StyleAsyncHandler.INSTANCE.bindTemplateLinks(this, documentElement);
        reattachRuntimeStylesheets();
        reapplyStylesFromCache();
    }

    private void reattachRuntimeStylesheets() {
        if (documentElement == null) return;
        ArrayDeque<Element> pending = new ArrayDeque<>();
        pending.push(documentElement);
        while (!pending.isEmpty()) {
            Element element = pending.pop();
            if ("STYLE".equals(element.tagName) || "LINK".equals(element.tagName)) {
                attachRuntimeStylesheet(element);
            }
            for (int i = element.children.size() - 1; i >= 0; i--) {
                pending.push(element.children.get(i));
            }
        }
    }

    public void refresh() {
        long refreshStartNs = System.nanoTime();
        beginRefreshLifecycle();
        PageOpenTiming opening = activePageOpenTiming();
        ApricityViewport.spec(path).createState(path);
        interceptMouseEvents = parseMouseEventInterception(HTML.findMetaContent(path, MOUSE_EVENTS_META_NAME));
        hyphenBreak = parseHyphenBreak(HTML.findMetaContent(path, HYPHEN_BREAK_META_NAME));
        applyViewport(false);
        ContextScope contextScope = withContext(this);
        long resetEndNs = System.nanoTime();
        String stage = "reset";
        try {
            Size.clearRootFontOverride();
            CSSCache.clear();
            CSSDebugRules.clear();
            mutableInlineStyleElements.clear();
            tree.clear();
            render.reset();
            motion.clear();
            invalidateSelectorIndex();
            stage = "html/css/js extraction";
            HTML.DocumentRoot root = HTML.create(this, path);
            try {
                if (root == null || root.body() == null) {
                    if (opening != null) opening.finish("missing-body");
                    ApricityUI.LOGGER.error("[AUI Document] refresh produced no body path={} stage={}", path, stage);
                    return;
                }
                if (body != null) root.body().setEventListeners(body.EventListener);
                documentElement = root.documentElement();
                head = root.head();
                body = root.body();
                rebuildElementIndexFromBody();
                long extractionEndNs = System.nanoTime();
                if (opening != null) opening.mark(PageOpenTiming.Stage.EXTRACTION);

                stage = "initial style calculation";
                if (documentElement != null) {
                    Size.setRootFontOverride(resolveRootFontSize());
                    LayoutInvalidation.refreshMetrics(documentElement);
                    style.recomputeSubtree(documentElement);
                }
                long initialStyleEndNs = System.nanoTime();
                if (opening != null) opening.mark(PageOpenTiming.Stage.INITIAL_STYLE);
                stage = "document expanders";
                boolean expansionChanged = AuiServices.expander().applyAndReportChanges(this);
                long expandersEndNs = System.nanoTime();
                if (opening != null) opening.mark(PageOpenTiming.Stage.EXPANDERS);

                stage = "final style calculation";
                if (expansionChanged) {
                    LayoutInvalidation.refreshMetrics(documentElement);
                    style.recomputeSubtree(documentElement);
                }
                long finalStyleEndNs = System.nanoTime();
                if (opening != null) opening.mark(PageOpenTiming.Stage.FINAL_STYLE);
                tree.getElements().forEach(Element::clearDirtyFlags);
                render.reset();
                render.rebuildPaintList();
                ImageAsyncHandler.prefetchImages(this);
                enterInteractive();
                long paintPrefetchEndNs = System.nanoTime();
                if (opening != null) opening.mark(PageOpenTiming.Stage.PAINT_LIST);

                stage = "global javascript";
                if (opening != null) opening.mark(PageOpenTiming.Stage.GLOBAL_SCRIPT);
                stage = "document javascript";
                long scriptsEndNs = System.nanoTime();
                if (opening != null) opening.mark(PageOpenTiming.Stage.PAGE_SCRIPTS);
                stage = "lifecycle events";
                fireLifecycleEvent("DOMContentLoaded", false);
                enterComplete();
                fireLifecycleEvent("load", false);
                long lifecycleEndNs = System.nanoTime();
                if (opening != null) opening.mark(PageOpenTiming.Stage.LIFECYCLE);
                ApricityUI.LOGGER.debug(
                        "[AUI Document] refresh complete path={} elements={} cssRules={} scripts={}",
                        path,
                        tree.getElements().size(),
                        CSSCache.size(),
                        0
                );
                logSlowRefreshTiming(
                        refreshStartNs,
                        resetEndNs,
                        extractionEndNs,
                        initialStyleEndNs,
                        expandersEndNs,
                        finalStyleEndNs,
                        paintPrefetchEndNs,
                        scriptsEndNs,
                        lifecycleEndNs
                );
                if (opening != null) opening.mark(PageOpenTiming.Stage.REFRESH_COMPLETE);
            } catch (Exception exception) {
                if (opening != null) opening.finish("refresh-failed");
                ApricityUI.LOGGER.error("[AUI Document] refresh failed path={} stage={}", path, stage, exception);
            }
        } catch (RuntimeException | LinkageError failure) {
            if (opening != null) opening.finish("refresh-failed");
            throw failure;
        } finally {
            contextScope.close();
        }
    }

    private void logSlowRefreshTiming(long refreshStartNs,
                                      long resetEndNs,
                                      long extractionEndNs,
                                      long initialStyleEndNs,
                                      long expandersEndNs,
                                      long finalStyleEndNs,
                                      long paintPrefetchEndNs,
                                      long scriptsEndNs,
                                      long lifecycleEndNs) {
        long totalNs = lifecycleEndNs - refreshStartNs;
        if (totalNs < SLOW_REFRESH_LOG_THRESHOLD_NS) return;
        ApricityUI.LOGGER.debug(
                "[AUI Document] refresh timing path={} total={}ms resetViewport={}ms extraction={}ms "
                        + "initialStyle={}ms expanders={}ms finalStyle={}ms paintPrefetch={}ms scripts={}ms lifecycle={}ms",
                path,
                totalNs / 1_000_000L,
                (resetEndNs - refreshStartNs) / 1_000_000L,
                (extractionEndNs - resetEndNs) / 1_000_000L,
                (initialStyleEndNs - extractionEndNs) / 1_000_000L,
                (expandersEndNs - initialStyleEndNs) / 1_000_000L,
                (finalStyleEndNs - expandersEndNs) / 1_000_000L,
                (paintPrefetchEndNs - finalStyleEndNs) / 1_000_000L,
                (scriptsEndNs - paintPrefetchEndNs) / 1_000_000L,
                (lifecycleEndNs - scriptsEndNs) / 1_000_000L
        );
    }

    private double resolveRootFontSize() {
        double defaultFontSize = Text.DEFAULT_FONT_SIZE;
        if (documentElement == null) return defaultFontSize;
        documentElement.getComputedStyle();
        String declared = documentElement.getInlineStylePropertyValue("font-size");
        if (declared == null || declared.isBlank() || declared.equals("unset")) {
            CSS.Declaration declaredCss = documentElement.cssCache.get("font-size");
            declared = declaredCss == null ? null : declaredCss.value();
        }
        if (declared == null || declared.equals("unset")) {
            CSS.Declaration declaredCss = documentElement.cssCache.get("fontSize");
            declared = declaredCss == null ? null : declaredCss.value();
        }
        Double parsed = Size.tryResolveLength(declared, defaultFontSize, defaultFontSize);
        return parsed == null || parsed <= 0 ? defaultFontSize : parsed;
    }

    private void beginRefreshLifecycle() {
        refreshGeneration++;
        if (pageOpenTiming == null || pageOpenTiming.isBound()) {
            if (pageOpenTiming != null) pageOpenTiming.finish("refreshed");
            pageOpenTiming = PageOpenTiming.start(path, "document.refresh");
        }
        if (pageOpenTiming != null) {
            pageOpenTiming.bind(uuid, refreshGeneration);
            pageOpenTiming.mark(PageOpenTiming.Stage.REFRESH_BEGIN);
        }

        layout.endInitialCommitSlice();
        lifecycleState = LifecycleState.LOADING;
        readyState = lifecycleState.readyStateValue;
        Window.window.clearIntersectionObservers(this);
        clearMutationObservers();

        bumpSelectionCache();

        runtimeStylesheetOrders.clear();
    }

    private void enterInteractive() {
        if (lifecycleState == LifecycleState.DISPOSED) return;
        lifecycleState = LifecycleState.INTERACTIVE;
        readyState = lifecycleState.readyStateValue;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    private void enterComplete() {
        if (lifecycleState == LifecycleState.DISPOSED) return;
        lifecycleState = LifecycleState.COMPLETE;
        readyState = lifecycleState.readyStateValue;
    }

    public void disposeLifecycle() {
        if (lifecycleState == LifecycleState.DISPOSED) return;
        lifecycleState = LifecycleState.DISPOSED;
        if (pageOpenTiming != null) pageOpenTiming.finish("closed");
        // A document that goes away takes its elements with it, and an element that holds a
        // resource outside the DOM has to hear about it: <iframe> owns an offscreen browser
        // view, <select> owns a popup. Removing an element already reports this
        // (ElementTree.removeNode), but closing the whole document used to skip it and the
        // view simply outlived the page that hosted it.
        for (Element element : new ArrayList<>(getElements())) {
            try {
                element.onDisconnectedFromDocument();
            } catch (RuntimeException ignored) {
                // One element failing to clean up must not strand the rest.
            }
        }
        Window.window.clearIntersectionObservers(this);
        clearMutationObservers();

        bumpSelectionCache();
        focus.clearFocus();
        focus.setPressedElement(null);
        focus.setPreviousCursorElement(null);
        documentSelection.clear();
        textDrag.clear();
        lastClickTarget = null;
        lastClickButton = -1;
        lastClickTimeNs = 0L;
        clickCount = 0;
        pressX = 0.0d;
        pressY = 0.0d;
    }

    private void fireLifecycleEvent(String type, boolean bubbles) {
        if (body == null || type == null || type.isBlank() || !isActive()) return;
        Event event = new Event(body, type, null, false);
        event.bubbles = bubbles;
        event.setTrusted(true);
        Event.triggerSingle(event);
    }

    private void rebuildElementIndexFromBody() {
        tree.rebuildFromRoot(documentElement);
    }

    public ArrayList<RenderNode> getPaintList() {
        return render.getPaintList();
    }

    public void markHitTestDirtyAll() {
        render.markHitTestDirty();
    }

    public Element hitTest(Position documentPosition) {
        if (!isActive()) return null;
        try (ContextScope ignored = withContext(this)) {

            ensureGeometryForInput();
            return render.hitTest(documentPosition);
        }
    }

    private boolean synchronizingGeometry;

    void ensureGeometryForInput() {
        if (!isActive() || synchronizingGeometry) return;
        synchronizingGeometry = true;
        try (ContextScope ignored = withContext(this)) {
            commitStyleRecalc();
            if (render.hasPendingWork() || layout.needsInitialFullCommit()) render.commitForHitTest();
        } finally {
            synchronizingGeometry = false;
        }
    }

    /**
     * Passive probe for hover/cursor styling.
     *
     * <p>Unlike {@link #hitTest(Position)} this never forces the deferred initial geometry to be
     * built synchronously: while the render-frame slicer is still working it reports "nothing here",
     * so a mouse move right after opening a page cannot turn the sliced build into one long frame.
     * Real input (press/click/wheel) must keep using {@link #hitTest(Position)}.</p>
     */
    public Element hitTestIfComplete(Position documentPosition) {
        if (!isActive() || getLayout().needsInitialFullCommit()) return null;
        return hitTest(documentPosition);
    }

    public void updateElement(Element element) {
        tree.updateElement(element);
    }

    public Set<Element> getDirtyElements() {
        return render.getDirtyElements();
    }

    public void requestStyleRecalc(Element element) {
        if (element == null) return;
        if (element.document != this) return;
        style.requestRecalc(element);
    }

    public void requestInlineStyleRecalc(Element element, Style previousStyle) {
        if (element == null || element.document != this) return;
        style.requestInlineRecalc(element, previousStyle);
    }

    public void requestPseudoStyleRecalc(Element element, String pseudoName) {
        if (element == null) return;
        if (element.document != this) return;
        style.requestPseudoRecalc(element, pseudoName);
    }

    public void flushPendingStyleUpdates() {
        style.flushPendingUpdates();
    }

    public void tickFrame() {
        if (!isActive()) return;
        try (ContextScope ignored = withContext(this)) {
            StyleFrameCache.begin();
            try {
                commitStyleRecalc();
                tickElements();

                commitStyleRecalc();
                flushMutationObservers();
                commitRenderState();
            } finally {
                StyleFrameCache.end();
            }
            tickOpenTiming();
        }
    }

    private void tickOpenTiming() {
        PageOpenTiming timing = activePageOpenTiming();
        if (timing == null) return;
        var handle = StyleAsyncHandler.peekHandle(this);
        boolean pending = style.hasPendingUpdates() || render.hasPendingWork() || layout.needsInitialFullCommit();
        timing.tick(pending, handle, handle == null ? 0 : handle.revision(),
                handle == null ? 0 : handle.cssRevision(),
                handle == null ? 0 : handle.pendingCss(),
                handle == null ? 0 : handle.pendingFonts(),
                handle == null ? 0 : handle.failures());
    }

    public void commitStyleRecalc() {
        if (!isActive()) return;
        commitMutableInlineStyles();
        style.flushPendingUpdates();
    }

    /**
     * Commits interaction-driven style changes at the start of a paint frame.
     * CSS hover transitions must begin on the next render frame rather than wait
     * for Minecraft's 20 Hz client tick.
     */
    public boolean commitPendingStyleRecalcForRender() {
        if (!isActive()) return false;
        commitMutableInlineStyles();
        return style.flushPendingUpdates();
    }

    void trackMutableInlineStyle(Element element) {
        if (element != null) mutableInlineStyleElements.add(element);
    }

    private void commitMutableInlineStyles() {
        // CSSOM method writes commit immediately. Only legacy public-field writes need polling,
        // so limit it to elements whose mutable Style object has actually escaped.
        for (Element element : new ArrayList<>(mutableInlineStyleElements)) {
            element.commitPendingInlineStyleMutations();
        }
    }

    /** Samples motion after preparing pending styles, also for callers outside the paint frame. */
    public boolean stepMotionRender() {
        commitPendingStyleRecalcForRender();
        return sampleMotion();
    }

    private boolean sampleMotion() {
        boolean requiresGeometryCommit = motion.stepRender();
        if (motion.hasVisualChanges()) render.markVisualDirty();
        return requiresGeometryCommit;
    }

    /** Prepares the inputs for a paint frame, then publishes its geometry. */
    public boolean prepareRender() {
        LayoutCommit.beginInitialCommitFrame(this);
        boolean styleChanged = commitPendingStyleRecalcForRender();
        boolean queuedGeometry = (styleChanged || render.hasPendingWork()) && commitRenderStateForMotion();
        boolean motionGeometry = sampleMotion();
        boolean scrollChanged = stepScrollRender();
        return layout.commitFrame(queuedGeometry, motionGeometry, scrollChanged);
    }

    public void commitMotionHitTest() {
        render.updateHitTestSubtrees(motion.drainHitTestRoots());
    }

    public Set<Element> drainMotionLayoutRoots() {
        return motion.drainLayoutRoots();
    }

    public Set<Element> drainMotionSubtreeLayoutRoots() {
        return motion.drainSubtreeLayoutRoots();
    }

    public Set<Element> drainMotionGeometryRoots() {
        return motion.drainGeometryRoots();
    }

    /**
     * Advances smooth scrolling once per paint frame and reports whether a visible offset changed.
     */
    public boolean stepScrollRender() {
        scrollShifts.clear();
        if (!isActive()) return false;
        if (activeScrollElements.isEmpty()) return false;
        boolean changed = false;
        for (Element element : new ArrayList<>(activeScrollElements)) {
            if (element == null || !element.isConnected()) {
                activeScrollElements.remove(element);
                continue;
            }
            boolean elementChanged = element.stepScrollRender();
            if (elementChanged) {
                element.getLayout().invalidateScrollVersion();
                render.markHitTestDirty(element);
                scrollShifts.add(new ScrollShift(
                        element,
                        element.getScrollRenderStepDeltaLeft(),
                        element.getScrollRenderStepDeltaTop()
                ));
                changed = true;
            }
            if (!element.needsScrollRenderStep()) {
                activeScrollElements.remove(element);
            }
        }
        if (changed) render.markVisualDirty();
        return changed;
    }

    public List<ScrollShift> getScrollShifts() {
        return scrollShifts;
    }

    public void discardScrollShifts() {
        scrollShifts.clear();
    }

    void registerActiveScroll(Element element) {
        if (element == null || !element.isConnected()) return;
        activeScrollElements.add(element);
    }

    /** A shrinking scroll range may require settling an otherwise idle offset. */
    public void onScrollMetricsCommitted(Element element) {
        if (element.needsScrollRenderStep()) registerActiveScroll(element);
    }

    /** Thumb dragging publishes the new offset before scroll listeners run. */
    public void commitImmediateScroll(Element element, double dx, double dy) {
        if (dx == 0 && dy == 0) return;
        element.getLayout().invalidateScrollVersion();
        if (!isActive() || !element.isConnected()) return;
        try (ContextScope ignored = withContext(this)) {
            LayoutCommit.commitScrollTranslation(this, List.of(new ScrollShift(element, dx, dy)));
            render.updateHitTestSubtrees(Set.of(element));
            render.markVisualDirty();
        }
    }

    public void tickElements() {
        if (!isActive()) return;
        render.tickElements();
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public void commitRenderState() {
        if (!isActive()) return;
        render.commit();
    }

    /**
     * Render-frame style commits must not commit target geometry before an
     * immediately-created transition has supplied its first interpolated style.
     */
    public boolean commitRenderStateForMotion() {
        if (!isActive()) return false;
        return render.commit(false);
    }

    public boolean hasPendingRenderState() {
        return render.hasPendingWork();
    }

    public long getVisualVersion() {
        return render.getVisualVersion();
    }

    public boolean hasPendingVisualWork() {
        return render.hasPendingVisualWork();
    }

    public int getGlobalDirtyMask() {
        return render.getGlobalDirtyMask();
    }

    public void markDirty(int mask) {
        render.markDirty(mask);
    }

    public void markDirty(Element element, int mask) {
        render.markDirty(element, mask);
    }

    public void registerStylesheet(String css, String contextPath, int orderStart) {
        if (css == null || css.isBlank()) return;
        Size viewport = new Size(
                getViewport().layoutWidth(),
                getViewport().layoutHeight());
        ua.zentix.almighty.web.style.Animation.read(this, false);
        CSS.readCSS(css, CSSCache, CSSDebugRules, contextPath, orderStart, viewport);
        rebuildSelectorIndex();
        reapplyStylesFromCache();
    }

    public void registerUaStylesheet(String css, String contextPath) {
        if (css == null || css.isBlank()) return;
        Map<String, Map<String, CSS.Declaration>> uaRules = new LinkedHashMap<>();
        Size viewport = new Size(
                getViewport().layoutWidth(),
                getViewport().layoutHeight());
        ua.zentix.almighty.web.style.Animation.read(this, false);
        CSS.readCSS(css, uaRules, CSSDebugRules, contextPath, -1000, viewport);
        Map<String, Map<String, CSS.Declaration>> merged = new LinkedHashMap<>();
        merged.putAll(uaRules);
        merged.putAll(CSSCache);
        CSSCache.clear();
        CSSCache.putAll(merged);
        rebuildSelectorIndex();
        reapplyStylesFromCache();
    }

    public void reapplyStylesFromCache() {
        if (body == null) return;
        if (documentElement != null) {
            documentElement.invalidateStyle();
            markDirty(documentElement, Drawer.REPAINT);
        }
        body.invalidateStyle();
        markDirty(body, Drawer.RELAYOUT | Drawer.REPAINT);
    }

    public void onElementsAttached(List<Element> elements) {
        if (elements == null || elements.isEmpty()) return;
        for (int i = 0; i < elements.size(); i++) {
            attachRuntimeStylesheet(elements.get(i));
        }
    }

    public void onElementsDetached(List<Element> elements) {
        if (elements == null || elements.isEmpty()) return;
        for (int i = 0; i < elements.size(); i++) {
            detachRuntimeStylesheet(elements.get(i));
        }
    }

    public boolean ownsRuntimeStylesheet(Element element, int order) {
        if (element == null) return false;
        Integer current = runtimeStylesheetOrders.get(element);
        return current != null && current == order;
    }

    /**
     * Associates a parsed template link with its already registered stylesheet slot.
     */
    public void registerTemplateStylesheet(Element element, int order) {
        if (element != null) runtimeStylesheetOrders.put(element, order);
    }

    private void attachRuntimeStylesheet(Element element) {
        if (element == null || runtimeStylesheetOrders.containsKey(element)) return;
        if ("LINK".equals(element.tagName)) {
            if (!isStylesheetRel(attributeIgnoreCase(element, "rel"))) return;
            String href = attributeIgnoreCase(element, "href");
            if (href == null || href.isBlank()) return;
            int order = StyleAsyncHandler.INSTANCE.attachExternalStylesheet(this, href, element);
            if (order >= 0) runtimeStylesheetOrders.put(element, order);
            return;
        }
        if ("STYLE".equals(element.tagName)) {
            int order = StyleAsyncHandler.INSTANCE.attachInlineStylesheet(this, element.getTextContent());
            if (order >= 0) runtimeStylesheetOrders.put(element, order);

        }
    }

    private void detachRuntimeStylesheet(Element element) {
        if (element == null) return;
        Integer order = runtimeStylesheetOrders.remove(element);
        if (order == null) return;
        StyleAsyncHandler.INSTANCE.detachStylesheet(this, order);
    }

    /**
     * Invalidates used text and intrinsic sizes after a web font becomes available.
     * Browsers reflow font-dependent layout when a FontFace finishes loading.
     */
    public void invalidateFontMetrics() {
        if (documentElement == null) return;
        documentElement.getLayout().invalidateLayoutSubtree();
        markDirty(documentElement, Drawer.RELAYOUT | Drawer.REPAINT);
    }

    public void invalidateSelectorIndex() {
        style.invalidateSelectorIndex();
    }

    public void rebuildSelectorIndex() {
        style.rebuildSelectorIndex();
    }

    public Selector.Index getSelectorIndex() {
        return style.getSelectorIndex();
    }

    public ElementTree getTree() {
        return tree;
    }

    public boolean is(String path) {
        return this.path.equals(path);
    }

    public boolean is(UUID uuid) {
        return this.uuid.equals(uuid);
    }

    public String getPath() {
        return path;
    }

    public boolean isReloadPersistent() {
        return reloadPersistent;
    }

    public void setReloadPersistent(boolean reloadPersistent) {
        this.reloadPersistent = reloadPersistent;
    }

    public LayoutLifecycle getLayout() {
        return layout;
    }

    public long getRefreshGeneration() {
        return refreshGeneration;
    }

    public boolean isDisposed() {
        return lifecycleState == LifecycleState.DISPOSED;
    }

    public boolean isActive() {
        return lifecycleState != LifecycleState.DISPOSED;
    }

    public boolean isCurrentGeneration(long generation) {
        return isActive() && refreshGeneration == generation;
    }

    public Element createHTML(String html) {
        return HTML.createElement(this, html);
    }

    public Element createElement(String tagName) {
        return new Element(this, tagName);
    }

    public TextNode createTextNode(String text) {
        return new TextNode(this, text);
    }

    public CommentNode createComment(String text) {
        return new CommentNode(this, text);
    }

    public DocumentFragment createDocumentFragment() {
        return new DocumentFragment(this);
    }

    public void createRelation(Node child, Node parent, boolean head) {
        tree.createRelation(child, parent, head);
    }

    public Node createRelationAndReturn(Node child, Node parent, boolean head) {
        tree.createRelation(child, parent, head);
        return child;
    }

    public List<Element> querySelectorAll(String selector) {
        return Selector.querySelectorAll(documentElement, selector);
    }

    public Element querySelector(String selector) {
        return Selector.querySelector(documentElement, selector);
    }

    public void recordID(Element element) {
        tree.recordId(element);
    }

    public void removeID(String id, Element element) {
        tree.removeId(id, element);
    }

    public Element getElementById(String id) {
        return tree.getElementById(id);
    }

    public Element getDocumentElement() {
        return documentElement;
    }

    public Element getHead() {
        return head;
    }

    public String getURL() {
        return path;
    }

    public String getDocumentURI() {
        return path;
    }

    public String getBaseURI() {
        return path;
    }

    public BrowserLocation getLocation() {
        return new BrowserLocation(path);
    }

    public String getReadyState() {
        return readyState;
    }

    public boolean hasFocus() {
        return getFocusedElement() != null;
    }

    public void blur() {
        clearFocus();
    }

    public Node appendChild(Node element) {
        if (body == null) return null;
        return body.appendChild(element);
    }

    public void scrollTo(double x, double y) {
        if (body == null) return;
        body.scrollTo(x, y);
    }

    public void scrollBy(double x, double y) {
        if (body == null) return;
        body.scrollBy(x, y);
    }

    public Node prepend(Node element) {
        if (body == null || element == null) return null;
        body.insertBefore(element, body.getFirstChild());
        return element;
    }

    public void addEventListener(String type, Consumer<Event> listener) {
        if (body == null) return;
        body.addEventListener(type, listener);
    }

    public void addEventListener(String type, Consumer<Event> listener, boolean useCapture) {
        if (body == null) return;
        body.addEventListener(type, listener, useCapture);
    }

    public void addEventListener(String type, Consumer<Event> listener, boolean useCapture, boolean once) {
        if (body == null) return;
        body.addEventListener(type, listener, useCapture, once);
    }

    public void removeEventListener(String type, Consumer<Event> listener) {
        removeEventListener(type, listener, false);
    }

    public void removeEventListener(String type, Consumer<Event> listener, boolean useCapture) {
        if (body == null) return;
        body.removeEventListener(type, listener, useCapture);
    }

    public boolean dispatchEvent(Object event) {
        if (!(event instanceof Event targetEvent)) return false;
        if (body == null) return false;
        if (targetEvent.target == null) targetEvent.target = body;
        if (targetEvent.currentTarget == null) targetEvent.currentTarget = body;
        Event.tiggerEvent(targetEvent);
        return !targetEvent.defaultPrevented;
    }

    public List<Element> getElementsByClassName(String className) {
        if (body == null) return List.of();
        String normalized = className == null ? "" : className.trim();
        if (normalized.isEmpty()) return List.of();
        String selector = "." + String.join(".", normalized.split("\\s+"));
        return Selector.querySelectorAll(body, selector);
    }

    public List<Element> getElementsByTagName(String tagName) {
        if (body == null) return List.of();
        String normalized = tagName == null ? "" : tagName.trim();
        if (normalized.isEmpty()) return List.of();
        return Selector.querySelectorAll(body, normalized);
    }

    public List<Element> getElementsByName(String name) {
        if (body == null) return List.of();
        String normalized = name == null ? "" : name.trim();
        if (normalized.isEmpty()) return List.of();
        return Selector.querySelectorAll(body, "[name=\"" + normalized + "\"]");
    }

    public ArrayList<Element> getElements() {
        return tree.getElements();
    }

    public ArrayList<Node> getNodes() {
        return tree.getNodes();
    }

    public void remove() {
        ScreenDocumentCache.detach(this);
        DocumentRegistry.remove(uuid);
    }

    public void removeNode(Node node) {
        tree.removeNode(node);
        if (node instanceof Element element) {
            motion.removeElement(element);
        }
    }

    public void removeElement(Element element) {
        removeNode(element);
    }

    public MutationObserver createMutationObserver(Consumer<Object> callback) {
        return mutationManager.create(callback);
    }

    public CanvasPath2D createPath2D() {
        return new CanvasPath2D();
    }

    public CanvasPath2D createPath2D(Object source) {
        if (source instanceof CanvasPath2D path) return new CanvasPath2D(path);
        if (source instanceof String text) return new CanvasPath2D(text);
        return new CanvasPath2D();
    }

    public DOMMatrix createDOMMatrix() {
        return new DOMMatrix();
    }

    public DOMMatrix createDOMMatrix(Object source) {
        return new DOMMatrix(source);
    }

    public void queueMutation(MutationRecord record) {
        mutationManager.queue(record);
    }

    public void flushMutationObservers() {
        mutationManager.flush();
    }

    public void setTransitionActive(Element element, boolean active) {
        motion.setTransitionActive(element, active);
    }

    public void setHasAnimationSpec(Element element, boolean hasSpec) {
        motion.setHasAnimationSpec(element, hasSpec);
    }

    public Element getPreviousCursorElement() {
        return focus.getPreviousCursorElement();
    }

    public void setPreviousCursorElement(Element element) {
        focus.setPreviousCursorElement(element);
    }

    public Element getPressedElement() {
        return focus.getPressedElement();
    }

    public void setPressedElement(Element element) {
        focus.setPressedElement(element);
    }

    public int advanceClickSequence(Element target, int button, double x, double y, long nowNs, long thresholdNs) {
        boolean sameTarget = target != null && target == lastClickTarget;
        boolean sameButton = lastClickButton == button;
        boolean withinWindow = lastClickTimeNs != 0L && (nowNs - lastClickTimeNs) <= thresholdNs;
        boolean withinDistance = lastClickTimeNs != 0L
                && Math.abs(x - pressX) <= CLICK_PRESS_SLOP_PX
                && Math.abs(y - pressY) <= CLICK_PRESS_SLOP_PX;
        if (!sameTarget || !sameButton || !withinWindow || !withinDistance) {
            clickCount = 0;
        }
        clickCount++;
        lastClickTarget = target;
        lastClickButton = button;
        lastClickTimeNs = nowNs;
        pressX = x;
        pressY = y;
        return clickCount;
    }

    public int getClickCount() {
        return clickCount;
    }

    public boolean registerClickAndCheckDoubleClick(Element target, int button, long nowNs, long thresholdNs) {
        if (target == null || target != lastClickTarget || button != lastClickButton) return false;
        return clickCount >= 2;
    }

    public Element getActiveElement() {
        Element focused = focus.getFocusedElement();
        if (focused != null) return focused;
        return body;
    }

    public Element getFocusedElement() {
        return focus.getFocusedElement();
    }

    public void setFocusedElement(Element element) {
        focus.setFocusedElement(element);
    }

    public boolean hasAnyTextSelection() {
        return focus.hasAnyTextSelection();
    }

    public void clearAllTextSelections() {
        focus.clearAllTextSelections();
    }

    public void clearAllTextSelectionsExcept(Element keep) {
        focus.clearAllTextSelectionsExcept(keep);
    }

    public DocumentSelection getDocumentSelection() {
        return documentSelection;
    }

    public RichTextSelection getRichTextSelection() {
        return richTextSelection;
    }

    public RangeBridge createRange() {
        return new RangeBridge();
    }

    public TreeWalkerBridge createTreeWalker(Element root, int whatToShow) {
        return new TreeWalkerBridge(root, whatToShow);
    }

    public int[] resolveUnitSelectionRange(Element unit) {
        if (unit == null) return null;
        if (documentSelection.isActive()) return documentSelection.localRangeForUnit(unit);
        if (richTextSelection.isActive()) return richTextSelection.localRangeForUnit(unit);
        return null;
    }

    public boolean hasAnyActiveSelection() {
        return documentSelection.isActive() || richTextSelection.isActive();
    }

    public void clearRichTextSelection() {
        richTextSelection.clear();
    }

    public void dispatchSelectionChange() {
        if (body == null) return;
        Event event = new Event(body, "selectionchange", true);
        Event.markTrustedFromCurrentDispatch(event);
        Event.tiggerEvent(event);
    }

    public void bumpSelectionCache() {
        selectionCache.clear();
        selectionUnitsCache = null;
    }

    public String getCachedFlattened(Element element) {
        if (element == null) return "";
        SelectionCacheEntry entry = selectionCache.get(element);
        if (entry != null && entry.flattened != null) return entry.flattened;
        String value = SelectionUnits.computeFlattenedSelectableText(element);
        if (entry == null) {
            entry = new SelectionCacheEntry();
            selectionCache.put(element, entry);
        }
        entry.flattened = value;
        return value;
    }

    public SelectionUnits.RawText getCachedRaw(Element element) {
        if (element == null) return null;
        SelectionCacheEntry entry = selectionCache.get(element);
        if (entry != null && entry.raw != null) return entry.raw;
        SelectionUnits.RawText value = SelectionUnits.computeRawTextOf(element);
        if (entry == null) {
            entry = new SelectionCacheEntry();
            selectionCache.put(element, entry);
        }
        entry.raw = value;
        return value;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public boolean getCachedPaintsRuns(Element element) {
        if (element == null) return false;
        SelectionCacheEntry entry = selectionCache.get(element);
        if (entry != null && entry.paintsRuns != null) return entry.paintsRuns;
        boolean value = SelectionUnits.computePaintsTextViaRuns(element);
        if (entry == null) {
            entry = new SelectionCacheEntry();
            selectionCache.put(element, entry);
        }
        entry.paintsRuns = value;
        return value;
    }

    public List<Element> getCachedUnits() {
        if (selectionUnitsCache == null) {
            selectionUnitsCache = SelectionUnits.computeUnits(this);
        }
        return selectionUnitsCache;
    }

    public boolean hasDocumentSelection() {
        return documentSelection.isActive();
    }

    public void clearDocumentSelection() {
        documentSelection.clear();
    }

    public boolean selectAllDocumentText() {
        return documentSelection.selectAll(this);
    }

    public String getDocumentSelectedText() {
        return documentSelection.getSelectedText(this);
    }

    public boolean isTextDragPending() {
        return textDrag.text != null;
    }

    public boolean isTextDragging() {
        return textDrag.dragged;
    }

    public String getDraggedText() {
        return textDrag.text;
    }

    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    public void beginTextDrag(String text, double x, double y) {
        if (text == null || text.isEmpty()) {
            textDrag.clear();
            return;
        }
        textDrag.text = text;
        textDrag.startX = x;
        textDrag.startY = y;
        textDrag.dragged = false;
    }

    public void updateTextDrag(double x, double y) {
        if (textDrag.text == null || textDrag.dragged) return;
        if (Math.abs(x - textDrag.startX) > TEXT_DRAG_SLOP_PX
                || Math.abs(y - textDrag.startY) > TEXT_DRAG_SLOP_PX) {
            textDrag.dragged = true;
            documentSelection.setSelecting(false);
        }
    }

    public void endTextDrag() {
        textDrag.clear();
    }

    public void clearFocus() {
        focus.clearFocus();
    }

    private void clearMutationObservers() {
        mutationManager.clearAll();
    }

    private enum LifecycleState {
        LOADING("loading"),
        INTERACTIVE("interactive"),
        COMPLETE("complete"),
        DISPOSED("complete");

        private final String readyStateValue;

        LifecycleState(String readyStateValue) {
            this.readyStateValue = readyStateValue;
        }
    }

    public record ScrollShift(Element element, double dx, double dy) {
    }

    public static final class ContextScope implements AutoCloseable {
        private final Document previous;
        private boolean closed = false;

        private ContextScope(Document previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            DocumentRegistry.setContext(previous);
        }
    }

    private static final class TextDragState {
        private String text = null;
        private double startX = 0;
        private double startY = 0;
        private boolean dragged = false;

        private void clear() {
            text = null;
            startX = 0;
            startY = 0;
            dragged = false;
        }
    }

    private static final class SelectionCacheEntry {
        String flattened = null;
        SelectionUnits.RawText raw = null;
        Boolean paintsRuns = null;
    }

    public static final class MutationObserver {
        private final Document owner;
        private final Consumer<Object> callback;
        private final long ownerGeneration;
        private final CopyOnWriteArrayList<ObservedTarget> observed = new CopyOnWriteArrayList<>();
        private final ArrayList<MutationRecord> pending = new ArrayList<>();
        public volatile boolean disconnected = false;

        public MutationObserver(Document owner, Consumer<Object> callback) {
            this.owner = owner;
            this.callback = callback;
            this.ownerGeneration = owner == null ? -1L : owner.getRefreshGeneration();
        }

        private static Set<String> parseAttributeFilter(String csv) {
            if (csv == null || csv.isBlank()) return Collections.emptySet();
            LinkedHashSet<String> values = new LinkedHashSet<>();
            for (String part : csv.split(",")) {
                if (part == null) continue;
                String normalized = part.trim();
                if (!normalized.isEmpty()) values.add(normalized);
            }
            return values.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(values);
        }

        public void observe(Node target, boolean childList, boolean attributes, boolean characterData, boolean subtree,
                            boolean attributeOldValue, boolean characterDataOldValue, String attributeFilterCsv) {
            if (target == null || disconnected) return;
            observed.removeIf(entry -> entry.target == target);
            observed.add(new ObservedTarget(
                    target,
                    childList,
                    attributes,
                    characterData,
                    subtree,
                    attributeOldValue,
                    characterDataOldValue,
                    parseAttributeFilter(attributeFilterCsv)
            ));
        }

        public void disconnect() {
            disconnected = true;
            observed.clear();
            synchronized (pending) {
                pending.clear();
            }
            owner.mutationManager.remove(this);
        }

        public List<MutationRecord> takeRecords() {
            synchronized (pending) {
                ArrayList<MutationRecord> snapshot = new ArrayList<>(pending);
                pending.clear();
                return snapshot;
            }
        }

        public void enqueue(MutationRecord record) {
            if (disconnected || record == null || owner == null || !owner.isCurrentGeneration(ownerGeneration) || !matches(record))
                return;
            synchronized (pending) {
                pending.add(adapt(record));
            }
        }

        public void flush() {
            if (disconnected || callback == null || owner == null || !owner.isCurrentGeneration(ownerGeneration))
                return;
            List<MutationRecord> snapshot = takeRecords();
            if (snapshot.isEmpty()) return;
            callback.accept(snapshot);
        }

        private boolean matches(MutationRecord record) {
            for (ObservedTarget entry : observed) {
                if (entry == null || entry.target == null || !entry.accepts(record)) continue;
                if (record.target == entry.target) return true;
                if (entry.subtree && entry.target.contains(record.target)) return true;
            }
            return false;
        }

        private MutationRecord adapt(MutationRecord record) {
            if ("attributes".equals(record.type) && !record.attributeName.isBlank()) {
                for (ObservedTarget entry : observed) {
                    if (entry == null || entry.target == null || !entry.accepts(record)) continue;
                    boolean targetMatch = record.target == entry.target || (entry.subtree && entry.target.contains(record.target));
                    if (!targetMatch) continue;
                    String oldValue = entry.attributeOldValue ? record.oldValue : null;
                    return MutationRecord.attributes(record.target, record.attributeName, oldValue);
                }
            }
            if ("characterData".equals(record.type)) {
                for (ObservedTarget entry : observed) {
                    if (entry == null || entry.target == null || !entry.accepts(record)) continue;
                    boolean targetMatch = record.target == entry.target || (entry.subtree && entry.target.contains(record.target));
                    if (!targetMatch) continue;
                    return MutationRecord.characterData(record.target, entry.characterDataOldValue ? record.oldValue : null);
                }
            }
            return record;
        }
    }

    private record ObservedTarget(
            Node target,
            boolean childList,
            boolean attributes,
            boolean characterData,
            boolean subtree,
            boolean attributeOldValue,
            boolean characterDataOldValue,
            Set<String> attributeFilter
    ) {
        private boolean accepts(MutationRecord record) {
            if (record == null) return false;
            if ("childList".equals(record.type)) return childList;
            if ("attributes".equals(record.type)) {
                if (!attributes) return false;
                return attributeFilter == null || attributeFilter.isEmpty() || attributeFilter.contains(record.attributeName);
            }
            if ("characterData".equals(record.type)) return characterData;
            return false;
        }
    }

    public static final class MutationRecord {
        public final String type;
        public final Node target;
        public final List<Node> addedNodes;
        public final List<Node> removedNodes;
        public final Node previousSibling;
        public final Node nextSibling;
        public final String attributeName;
        public final String oldValue;

        private MutationRecord(String type, Node target, List<Node> addedNodes, List<Node> removedNodes,
                               Node previousSibling, Node nextSibling, String attributeName, String oldValue) {
            this.type = type == null ? "" : type;
            this.target = target;
            this.addedNodes = addedNodes == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(addedNodes));
            this.removedNodes = removedNodes == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(removedNodes));
            this.previousSibling = previousSibling;
            this.nextSibling = nextSibling;
            this.attributeName = attributeName == null ? "" : attributeName;
            this.oldValue = oldValue;
        }

        public static MutationRecord childList(Node target, List<Node> addedNodes, List<Node> removedNodes,
                                               Node previousSibling, Node nextSibling) {
            return new MutationRecord("childList", target, addedNodes, removedNodes, previousSibling, nextSibling, null, null);
        }

        public static MutationRecord attributes(Node target, String attributeName, String oldValue) {
            return new MutationRecord("attributes", target, List.of(), List.of(), null, null, attributeName, oldValue);
        }

        public static MutationRecord characterData(Node target, String oldValue) {
            return new MutationRecord("characterData", target, List.of(), List.of(), null, null, null, oldValue);
        }
    }
}
