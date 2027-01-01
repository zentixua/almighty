#!/usr/bin/env python3
"""The web engine of client programs: take ApricityUI (LGPL-2.1) into web/, relocated and cut to what a program's page uses.

    git clone https://github.com/Tower-of-Sighs/AUI <checkout> && git -C <checkout> checkout <COMMIT below>
    python3 scripts/sync_apricity.py <checkout>           write the vendored files
    python3 scripts/sync_apricity.py <checkout> --check   fail if the committed files are not what this script writes

Every change to an upstream file is made here, as text, and nowhere else: edit this script, never a vendored file. A
change that no longer finds its place in a newer upstream stops the script. Files of web/ that say "Written for
Almighty" are ours: they stand where upstream has the parts left out (files, network, loader events).

Upstream keeps one tree for every game version (common/) and one per version (targets/). The same split is written here
by content: web/<versions>/, where <versions> names the game versions that share a file, "all" or joined by "+"
(26.1-fabric: that loader only). gradle/web.gradle picks the folders of a node.
"""
import re
import sys
from pathlib import Path

COMMIT = "dc84ad0f444d7b9cde682037f4bdef70d56b260b"  # branch snow, 28.12.2026, after version 1.3.3-fix.1
MODIFIED = "2026-12-30"
REPO = Path(__file__).resolve().parent.parent
OUT = REPO / "web"
OLD, NEW = "com.sighs.apricityui", "ua.zentix.almighty.web"
OLD_DIR, NEW_DIR = OLD.replace(".", "/"), NEW.replace(".", "/")

# Node group -> upstream's target. Its files replace the common ones of the same name.
TARGETS = {"1.21.1": "neoforge-1.21.1", "26.1-neoforge": "neoforge-26.1", "26.1-fabric": "neoforge-26.1",
           "26.3-neoforge": "neoforge-26.3", "26.3-fabric": "neoforge-26.3", "26.4": "neoforge-26.4"}

# Vanilla 26.1 has no stencil, which NeoForge adds: these of upstream's Fabric build clip by rectangles instead.
FABRIC_26_1 = ("render/PipelineCache.java", "fabric/RenderService.java", "fabric/PipelineRegistry.java", "fabric/BackgroundPipelines.java", "client/gui/pip/ApricityUiPipRenderer.java")
# Vanilla 26.3 has none either (26.4 does), and upstream has no Fabric build for it: NeoForge's files without the stencil.
FABRIC_26_3 = {
    "neoforge/FeatureRenderBridge.java": [("        @Override public void setViewport(int x, int y, int width, int height) { delegate.setViewport(x, y, width, height); }\n", "")],
    "render/PipelineCache.java": [("import net.neoforged.neoforge.client.stencil.StencilOperation;\n", ""), ("import net.neoforged.neoforge.client.stencil.StencilPerFaceTest;\n", ""),
                                  ("import net.neoforged.neoforge.client.stencil.StencilTest;\n", ""), ("scale, constant, stencil));", "scale, constant));"),
                                  ("biasScale, biasUnits,\n                        new StencilTest(face, key.stencilReadMask(), key.stencilWriteMask(), key.stencilRef())));", "biasScale, biasUnits));")],
    "neoforge/RenderService.java": [("        RenderSystem.getDevice().createCommandEncoder().clearStencilTexture(depthTexture, 0);\n", ""),
                                    ("""            if (depth.getFormat().hasStencilAspect()) {
                encoder.clearStencilTexture(depth, 0);
            }
""", ""), ("return depth.getFormat().hasStencilAspect();", "return false;"), ("return depthTexture != null && depthTexture.getFormat().hasStencilAspect();", "return false;"),
                                    ("depth != null, depth != null && depth.getFormat().hasStencilAspect(),", "depth != null, false,")],
    "client/gui/pip/ApricityUiPipRenderer.java": [("""            if (depth.getFormat().hasStencilAspect()) {
                encoder.clearStencilTexture(depth, 0);
            }
""", "")],
}

# Left out of the common tree: browser, network, files, sound, developer tools, scripts, containers, and our own instead.
SKIP = [r"dev/(?!perf/)", r"(webview|network|media|startup|container|mixin|registry|screen)/", r"util/(kjs|spi|common)/", r"resource/async/(network|audio)/",
        r"element/(A|Audio|Iframe|ThemeSwitcher|ContainerDeclaration)\.java", r"ui/(FilePicker|ZoomHudManager)\.java",
        r"util/(AnnotationScanUtil|LocalStorage|Markdown)\.java", r"loader/", r"ApricityUI\.java", r"parser/(JS|ResourceUsageIndex)\.java", r"client/CursorReleaseController\.java",
        r"spi/(AuiAudioService|AuiBinding\w+|AuiNetworkService|AuiPendingMenu|AuiWebViewService)\.java"]
# Taken of a target, beside the files that replace a common one.
TAKE = [r"client/Client\.java", r"client/gui/pip/ApricityUiPipRenderer\.java", r"model/\w+\.java",
        r"(neoforge|fabric)/(ClientService|BackgroundPipelines|FeatureRenderBridge|ItemRenderService|PipelineRegistry|RenderService|ResourceService|ShaderRegistry)\.java",
        r"render/(OutputTargets|PipelineCache|RenderCompatibility|SampledDynamicTexture|SmoothRenderType)\.java", r"world/WorldProjection\.java"]
SHADERS = r"assets/apricityui/shaders/.*"

NOTE = f"""/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, {MODIFIED}: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * {COMMIT}.
 */
"""

# Members cut out, by the text their declaration starts with; and texts replaced: (old, new, how many times it is there).
# A leading ? marks what only some versions' files have.
DROP: dict[str, list[str]] = {
    "spi/AuiServices.java": [f"{how} {t} " for how in ("private static volatile", "public static", "static final")
                             for t in ("AuiNetworkService", "AuiAudioService", "AuiWebViewService")]
        + [f"public static void set{n}(" for n in ("Network", "Audio", "WebView")]
        + ["public Path getGameDirectory(", "public Path getConfigDirectory(", "public void openUri(", "public void openFile(", "public void openScreen(",
           "public void addScanPackage(", "public void addScanPackages(", "public void scanAnnotationClasses("],
    "spi/AuiClientService.java": ["Path getGameDirectory(", "Path getConfigDirectory(", "void openUri(", "void openFile(", "void openScreen(", "default void closeScreen(",
                                  "void addScanPackage(", "void addScanPackages(", "void scanAnnotationClasses(", "default void scanAnnotationStaticMethods("],
    "spi/AuiScriptService.java": ["default void startupPhase("],
    "spi/DeveloperTools.java": ["private static DeveloperTools load("],
    "init/Window.java": ["public FetchPromise fetch(", "public static class FetchPromise", "public static class FetchResponse", "public Audio createAudio(",
                         "public final LocalStorage localStorage", "public LocalStorage getLocalStorage("],
    "parser/HTML.java": ["public static void scan(", "public static boolean reload(", "public static List<TemplateTag> templateTags("],
    "resource/Font.java": ["public static boolean registerFont(String key, File ", "public static boolean registerFont(String key, Path "],
    "element/Input.java": ["private void openFileDialog(", "private static String resolveFilePattern(", "private static boolean acceptsFile(", "private static String mimeForPath(",
                           "?private void applyFileDialogResult(", "?private void retireFileDialogResources(", "?private static String sdlFilterPattern(", "?private void freeRetiredFileDialogResources(",
                           "?private SDL_Dialog", "?private ByteBuffer pendingFilter", "?private ArrayList<Object> retiredFileDialogResources"],
    "viewport/ApricityViewport.java": ["private static void ensureZoomStoreLoaded(", "private static Path zoomStorePath(", "private static Path configDir(",
                                       "private static volatile boolean zoomStoreLoaded"],
    "client/Client.java": ["private static boolean handleViewportZoomAtMouse(", "private static boolean handleViewportZoomKeyAtMouse(", "private static Document findViewportZoomTargetAtMouse(",
                           "private static boolean isControlModifier(", "private static boolean isControlDown(", "private static int lastWindow", "private static int lastFramebuffer",
                           "private static double lastGuiScale", "public static void drawFrameTimingHud("],
    "platform/ClientService.java": ["public void openScreen(", "public void closeScreen(", "public Path getGameDirectory(", "public Path getConfigDirectory(", "public void addScanPackage(",
                                    "public void addScanPackages(", "public void scanAnnotationClasses(", "public void scanAnnotationStaticMethods(", "public void openUri(", "public void openFile("],
    "platform/ShaderRegistry.java": ["public static void init("],
    "platform/RenderService.java": ["?public void drawScreenTexture(", "?private static void enableFabulousChainStencil(", "?private static void enableStencilIfPresent(", "?public void reconcileFabulousChainStencil(", "?private static boolean isMainFramebuffer("], "spi/AuiRenderService.java": ["default void drawScreenTexture("],
    "render/SampledDynamicTexture.java": ["?public void dump("],
    "platform/ItemRenderService.java": ["?private static final class EmptyDecorators"],
    "render/Operation.java": ["private static boolean handleFrameworkShortcut("],
    "canvas/CanvasRenderingContext2D.java": ["private void renderPatternShape(Graphics2D g, Shape shape, CanvasPattern pattern) {"],
    "style/Animation.java": ["public static boolean affectsTransform("],
}
FILES: dict[str, list[tuple[str, str, int]]] = {
    # How large a program's canvas, letter and picture may get (resource/Pictures).
    "element/Canvas.java": [("    private void applyRasterSurface(int newBitmapWidth, int newBitmapHeight,\n                                    double width, double height, double scale, boolean preserveContent) {\n",
                             """    private void applyRasterSurface(int newBitmapWidth, int newBitmapHeight,
                                    double width, double height, double scale, boolean preserveContent) {
        newBitmapWidth = com.sighs.apricityui.resource.Pictures.side(newBitmapWidth);
        newBitmapHeight = com.sighs.apricityui.resource.Pictures.side(newBitmapHeight);
        com.sighs.apricityui.resource.Pictures.canvas(document, this, (long) newBitmapWidth * newBitmapHeight);
""", 1),
                            ("        if (surface == null) {\n            surface = new", "        if (surface == null) {\n            com.sighs.apricityui.resource.Pictures.canvas(document, this, (long) bitmapWidth * bitmapHeight);\n            surface = new", 1),
                            ("    private void destroyTexture() {\n", """    /** It has left the page for good: its picture goes at once, not when Java comes to it. */
    public void gone() {
        finishOperationGraphics();
        destroyTexture();
        surface = null;
        com.sighs.apricityui.resource.Pictures.canvas(document, this, 0);
    }

    /** Whether anything is left on it: a blank one is as good as none. Looked at again only once it has changed. */
    public boolean drawn() {
        if (looked == changes || surface == null) return drawn;
        looked = changes;
        drawn = false;
        for (int pixel : ((DataBufferInt) surface.getRaster().getDataBuffer()).getData()) if (pixel >>> 24 != 0) return drawn = true;
        return false;
    }

    private void destroyTexture() {
""", 1),
                            # As in a browser, what is drawn counts in the canvas's own pixels, whatever its size on the page; it is kept as fine as the screen shows it.
                            ("        applySurfaceSize(contentSize.width(), contentSize.height(), getDeviceScale(), true);\n", """        double fine = "pixelated".equals(getComputedStyle().imageRendering) || "crisp-edges".equals(getComputedStyle().imageRendering) ? 1
                : Math.max(contentSize.width() / intrinsicWidth, contentSize.height() / intrinsicHeight) * getDeviceScale();
        applySurfaceSize(intrinsicWidth, intrinsicHeight, fine(fine), true);
    }

    /** How many pixels are kept for one of the canvas's own, along each side: never fewer than one, or what was put in could not be read back. */
    private double fine(double scale) {
        double most = Math.min((double) com.sighs.apricityui.resource.Pictures.SIDE / Math.max(intrinsicWidth, intrinsicHeight),
                Math.sqrt((double) com.sighs.apricityui.resource.Pictures.roomFor(document, this) / intrinsicWidth / intrinsicHeight));
        return plain ? 1 : Math.clamp(scale, 1, Math.max(1, most));
    }

    /** It is drawn on: the first time in the page as fine as the screen, beside it in its own pixels alone. */
    public void begin(boolean shown) {
        if (shown && !begun) applySurfaceSize(intrinsicWidth, intrinsicHeight, fine(getDeviceScale()), true);
        begun = true;
    }

    /** From now on one pixel is kept for each of its own. */
    public void plain() {
        // Its new size is reckoned with the others', which may ask this one again.
        if (plain || getClass() != Canvas.class) return;
        plain = true;
        applySurfaceSize(intrinsicWidth, intrinsicHeight, 1, true);
    }

    public double getSurfaceScale() {
        return surfaceScale;
""", 1),
                            ("        applySurfaceSize(Math.max(1, width), Math.max(1, height), getDeviceScale(), !resetState);\n", "        applySurfaceSize(Math.max(1, width), Math.max(1, height), 1, !resetState);\n        if (resetState) begun = false;\n", 1),
                            ("""                (float) (bitmapWidth / scale),
                (float) (bitmapHeight / scale),
                ImageDrawer.usesLinearFiltering(getComputedStyle(), 1.0d)
""", """                (float) (Math.abs(bitmapWidth - contentSize.width() * scale) <= 1 ? bitmapWidth / scale : contentSize.width()),
                (float) (Math.abs(bitmapHeight - contentSize.height() * scale) <= 1 ? bitmapHeight / scale : contentSize.height()),
                ImageDrawer.usesLinearFiltering(getComputedStyle(), contentSize.width() * scale / bitmapWidth)
""", 1),
                            ("    private boolean surfaceDirty = true;\n", "    private boolean surfaceDirty = true;\n    private int changes, looked = -1;\n    private boolean drawn;\n    /** When the program last used it, and whether it was let go since ({@link com.sighs.apricityui.resource.Pictures#canvas}). */\n    public long used;\n    public boolean lost;\n    private boolean begun, plain;\n", 1),
                            ("        surfaceDirty = true;\n", "        surfaceDirty = true;\n        changes++;\n", 2)],
    "canvas/CanvasRenderingContext2D.java": [("Math.max(0, shadowBlur)", "Math.clamp(shadowBlur, 0, com.sighs.apricityui.resource.Pictures.SHADOW)", 1),
                                             ("double scale = canvas.getDeviceScale();", "double scale = canvas.getSurfaceScale();", 1),
                                             # A part of another canvas is named in that one's own pixels.
                                             ("""        if (source == null) return;
        drawImageInternal(source, sx, sy, sw, sh, dx, dy, dw, dh);
""", """        if (source == null) return;
        double of = image instanceof Canvas c ? c.getSurfaceScale() : 1;
        drawImageInternal(source, sx * of, sy * of, sw * of, sh * of, dx, dy, dw, dh);
""", 1),
                                             # Whole pixels as before; what lies between them, or is scaled, as it is asked.
                                             ("""                layer.drawImage(source, dstX1, dstY1, dstX2, dstY2, srcX1, srcY1, srcX2, srcY2, null);
""", """                if (state.transform.getDeterminant() == 1 && isIntegral(dx) && isIntegral(dy) && isIntegral(dw) && isIntegral(dh)) {
                    layer.drawImage(source, dstX1, dstY1, dstX2, dstY2, srcX1, srcY1, srcX2, srcY2, null);
                    return;
                }
                int x1 = Math.max(0, srcX1), y1 = Math.max(0, srcY1), x2 = Math.min(source.getWidth(), srcX2), y2 = Math.min(source.getHeight(), srcY2);
                if (x2 <= x1 || y2 <= y1) return;
                AffineTransform place = AffineTransform.getTranslateInstance(dx, dy);
                place.scale(dw / sw, dh / sh);
                place.translate(x1 - sx, y1 - sy);
                layer.drawImage(source.getSubimage(x1, y1, x2 - x1, y2 - y1), place, null);
""", 1),
                                             ("        stack.push(state.copy());", "        if (stack.size() >= 1024) throw new IllegalStateException(\"a canvas is saved at most 1024 times without a restore\");\n        stack.push(state.copy());", 1),
                                             ("    private void renderShape(Graphics2D g, Shape shape, boolean fill) {\n", """    private void renderShape(Graphics2D g, Shape shape, boolean fill) {
        double[] dash = state.lineDash;
        // Java works out every dash of the line, those beyond the canvas too.
        if (!fill && dash.length > 0 && !com.sighs.apricityui.resource.Pictures.dashes(shape, dash, state.lineDashOffset)) state.lineDash = new double[0];
        try {
            paintShape(g, shape, fill);
        } finally {
            state.lineDash = dash;
        }
    }

    /** As one paint: drawn tile by tile, one of a pixel took as many drawings as the canvas has pixels. */
    private void renderPatternShape(Graphics2D g, Shape shape, CanvasPattern pattern) {
        BufferedImage image = pattern.getImage();
        Graphics2D to = (Graphics2D) g.create();
        try {
            applyTransformAndClip(to);
            to.clip(shape);
            to.setComposite(resolveComposite((float) state.globalAlpha));
            to.transform(pattern.getTransform());
            applyImageSmoothing(to);
            Rectangle2D area = pattern.getTransform().createInverse().createTransformedShape(shape.getBounds2D()).getBounds2D();
            String way = pattern.getRepetition();
            boolean across = way.equals("repeat") || way.equals("repeat-x"), down = way.equals("repeat") || way.equals("repeat-y");
            Rectangle2D.intersect(area, new Rectangle2D.Double(across ? area.getX() : 0, down ? area.getY() : 0,
                    across ? area.getWidth() : image.getWidth(), down ? area.getHeight() : image.getHeight()), area);
            if (area.isEmpty()) return;
            to.setPaint(pattern.toPaint());
            to.fill(area);
        } catch (java.awt.geom.NoninvertibleTransformException flat) {
            // A pattern without a width or a height shows nothing.
        } finally {
            to.dispose();
        }
    }

    private void paintShape(Graphics2D g, Shape shape, boolean fill) {
""", 1)],
    # A colour in a shadow has brackets of its own, and is not the px before it.
    "canvas/CanvasFilterSupport.java": [('"([a-zA-Z-]+)\\\\(([^)]*)\\\\)"', '"([a-zA-Z-]+)\\\\(((?:[^()]|\\\\([^()]*\\\\))*)\\\\)"', 1), ("|[a-zA-Z]+)", "|(?<![\\\\w.])[a-zA-Z]+)", 1)],
    # A see-through or filtered element is drawn into a layer as large as the window: how many, and each given back once it is drawn.
    "render/FilterRenderer.java": [("            mainRenderTarget = getCurrentTarget();\n            poolPointer = 0;\n        }\n", "            mainRenderTarget = getCurrentTarget();\n        }\n        PageGuard.layer(fboStack.size());\n        poolPointer = fboStack.size();\n", 1),
                                   ("        backdropPoolPointer = 0;\n        // The", "        backdropPoolPointer = 0;\n        PageGuard.layers = 0;\n        // The", 1),
                                   ("        // A backdrop snapshot must", "        PageGuard.layer(0);\n        // A backdrop snapshot must", 1),
                                   ("            drawWithShader(filteredFbo, shadowFbo, state, dynamicRangeLimit);\n        } finally {\n", "            drawWithShader(filteredFbo, shadowFbo, state, dynamicRangeLimit);\n        } finally {\n            backdropPoolPointer = 0;\n", 1),
                                   ("            drawBlend(source, backdrop, mode);\n        } finally {\n", "            drawBlend(source, backdrop, mode);\n        } finally {\n            backdropPoolPointer = 0;\n", 1),
                                   ("            drawBackdropWithShader(source, shadowTarget, state, rect, layout[0], layout[1]);\n        } finally {\n", "            drawBackdropWithShader(source, shadowTarget, state, rect, layout[0], layout[1]);\n        } finally {\n            backdropPoolPointer = 0;\n", 1)],
    # @keyframes are the page's that wrote them.
    "style/Animation.java": [
        ("    public static void registerKeyframe(String name, double percent, Map<String, String> props) {\n", """    /** The page whose styles are read now. */
    private static Document reading;

    public static void read(Document page, boolean anew) {
        reading = page;
        if (anew) forget(page);
    }

    public static void forget(Document page) {
        String of = page.getUuid() + " ";
        KEYFRAMES.keySet().removeIf(k -> k.startsWith(of));
        KEYFRAME_PROPS.keySet().removeIf(k -> k.startsWith(of));
        PROP_INDEX.clear();
    }

    /** The page's own of this name, else the engine's (a sprite's). */
    private static String frames(Document page, String name) {
        String own = page == null ? name : page.getUuid() + " " + name;
        return KEYFRAMES.containsKey(own) ? own : name;
    }

    /** What a sheet has of them, kept with its rules: a sheet is parsed once, whoever uses it after. */
    public record Keyframe(String name, double percent, Map<String, String> props) {
        public void register() {
            if (reading != null) registerKeyframe(reading.getUuid() + " " + name, percent, props);
        }
    }

    private static final ThreadLocal<List<Keyframe>> FOUND = ThreadLocal.withInitial(ArrayList::new);

    public static void found(String name, double percent, Map<String, String> props) {
        FOUND.get().add(new Keyframe(name, percent, props));
    }

    /** Those found by the parser since this was asked. */
    public static List<Keyframe> found() {
        List<Keyframe> all = List.copyOf(FOUND.get());
        FOUND.remove();
        return all;
    }

    public static void registerKeyframe(String name, double percent, Map<String, String> props) {
""", 1),
        ("affectsFilter(Style style)", "affectsFilter(Document page, Style style)", 1),
        ("KEYFRAME_PROPS.get(config.name)", "KEYFRAME_PROPS.get(frames(page, config.name))", 1),
        ('        if ("none".equals(config.name) || !KEYFRAMES.containsKey(config.name)) return;\n', '        String frames = frames(element.document, config.name);\n        if ("none".equals(config.name) || !KEYFRAMES.containsKey(frames)) return;\n', 1),
        ("renderFrame(element, style, config.name,", "renderFrame(element, style, frames,", 3),
        ("import com.sighs.apricityui.init.Element;\n", "import com.sighs.apricityui.init.Document;\nimport com.sighs.apricityui.init.Element;\n", 1)],
    "render/Drawer.java": [("Animation.affectsFilter(style)", "Animation.affectsFilter(element.document, style)", 1)],
    # The semicolon of a data: address ends no declaration, in a sheet as in an element's own style.
    "style/InlineStyleDeclaration.java": [
        ("""        List<Entry> entries = new ArrayList<>();
        if (source == null || source.isBlank()) return entries;
""", """        List<Entry> entries = new ArrayList<>();
        for (String raw : split(source)) addEntry(entries, raw);
        return entries;
    }

    /** The declarations of a rule: a semicolon in quotes or brackets is part of one. */
    public static List<String> split(String source) {
        List<String> entries = new ArrayList<>();
        if (source == null || source.isBlank()) return entries;
""", 1), ("                addEntry(entries, declaration.toString());\n", "                entries.add(declaration.toString());\n", 1)],
    "parser/CSS.java": [("Animation.registerKeyframe(", "Animation.found(", 1),
                        ("                case \"transition\" -> {\n                    ShorthandParser", "                case \"font\" -> com.sighs.apricityui.style.FontShorthand.expand(declaration.value()).forEach((longhand, value) ->\n                        putDeclaration(properties, longhand, new Declaration(value, declaration.important())));\n                case \"transition\" -> {\n                    ShorthandParser", 1),
                        ("            String[] pairs = rules.split(\";\");\n            for (String pair : pairs) {\n", "            for (String pair : com.sighs.apricityui.style.InlineStyleDeclaration.split(rules)) {\n", 1),
                        ("        int ruleCount = Parser.parse(css, rules, debugRules, contextPath, 0, viewport);\n", "        Animation.found();\n        int ruleCount = Parser.parse(css, rules, debugRules, contextPath, 0, viewport);\n        List<Animation.Keyframe> keyframes = Animation.found();\n", 1),
                        ("                Set.copyOf(fontFamilies.keySet())\n", "                Set.copyOf(fontFamilies.keySet()),\n                keyframes\n", 1),
                        ("            Set<String> fontFamilies\n    ) {\n", "            Set<String> fontFamilies,\n            List<Animation.Keyframe> keyframes\n    ) {\n", 1),
                        ("            if (targetCache == null) return orderStart;\n", "            if (targetCache == null) return orderStart;\n            keyframes.forEach(Animation.Keyframe::register);\n", 1),
                        # A page may write a new sheet every moment.
                        ("        return COMPILED_STYLESHEETS.computeIfAbsent(", "        if (COMPILED_STYLESHEETS.size() >= 32 && !COMPILED_STYLESHEETS.containsKey(key)) {\n            COMPILED_STYLESHEETS.clear();\n            Selector.clearCompiledCache();\n        }\n        return COMPILED_STYLESHEETS.computeIfAbsent(", 1)],
    "parser/Selector.java": [("        SELECTOR_CACHE.clear();\n", "        SELECTOR_CACHE.clear();\n        SELECTOR_DIAGNOSTICS.clear();\n", 1)],
    "init/Element.java": [("            Svg.applyPresentationAttributes(this, computedStyle);\n", "            Svg.applyPresentationAttributes(this, computedStyle);\n            com.sighs.apricityui.render.Root.present(this, computedStyle);\n            if (this instanceof com.sighs.apricityui.element.Img picture) picture.present(computedStyle);\n", 1)],
    # A box off the screen, or of no height, hides what is in it only where it clips: its blocks may stand elsewhere (position: absolute).
    # One that opens a layer (opacity, a filter) is worth a look at all that is in it: a layer costs the whole screen, and a page has 64.
    "world/WorldWindow.java": [
        # Who draws the windows hears that one is in sight, before anything of it is drawn.
        ("    public static final List<WorldWindow> windows = new ArrayList<>();\n", "    public static final List<WorldWindow> windows = new ArrayList<>();\n    /** Run before a window in sight is drawn. */\n    public static Runnable drawing = () -> { };\n", 1),
        ("        poseStack.translate(-viewportWidth / 2.0f, -viewportHeight / 2.0f, 0);\n", "        drawing.run();\n        poseStack.translate(-viewportWidth / 2.0f, -viewportHeight / 2.0f, 0);\n", 1),
    ],
    "render/Base.java": [
        ("enteredSubtrees.add(target) && shouldSkipSubtree(target)", "enteredSubtrees.add(target) && shouldSkipSubtree(target, !(node instanceof RenderNode.ElementPhaseNode))", 1),
        ("    private static boolean shouldSkipSubtree(Element target) {\n", """    /** Whether something in it meets the clip though its own box does not. */
    private static boolean reaches(Element target, AABB clip) {
        for (Element child : target.getRenderChildren()) {
            if ("none".equals(child.getComputedStyle().display)) continue;
            if (!RenderNode.isFullyCulled(Rect.of(child), clip)) return true;
            if (!child.getComputedStyle().clipsOverflow() && reaches(child, clip)) return true;
        }
        return false;
    }

    private static boolean shouldSkipSubtree(Element target, boolean layer) {
""", 1),
        ("        Rect cachedRect = RectFrameCache.get(target);\n", "        Rect cachedRect = layer ? Rect.of(target) : RectFrameCache.get(target);\n", 1),
        ("        return RenderNode.isFullyCulled(cachedRect, currentClip);", """        return RenderNode.isFullyCulled(cachedRect, currentClip)
                && (target.getComputedStyle().clipsOverflow() || target.getRenderChildren().isEmpty() || layer && !reaches(target, currentClip));""", 1)],
    # In a window the root's background is the page's (render/Root).
    # A picture behind a rounded box is as round as the box.
    "render/Rect.java": [("""            ImageDrawer.drawComplexBackground(
                    poseStack,
                    (float) p.x,
                    (float) p.y,
                    (float) s.width(),
                    (float) s.height(),
                    imageOnlyLayer,
                    element
            );
""", "            drawPicture(poseStack, p, s, radii, imageOnlyLayer);\n", 1),
        ("ImageDrawer.drawComplexBackground(poseStack, (float) p.x, (float) p.y, (float) s.width(), (float) s.height(), layer, element);", "drawPicture(poseStack, p, s, radii, layer);", 1),
        ("    private Background.Layer resolveImageOnlyLayer(Background background) {\n", """    private void drawPicture(PoseStack poseStack, Position p, Size s, float[] radii, Background.Layer layer) {
        boolean round = false;
        if (radii != null) for (float r : radii) round |= r > 0.001f;
        if (round) {
            ImageDrawer.flushBatch();
            Mask.pushMask(poseStack, (float) p.x, (float) p.y, (float) s.width(), (float) s.height(), radii);
        }
        ImageDrawer.drawComplexBackground(poseStack, (float) p.x, (float) p.y, (float) s.width(), (float) s.height(), layer, element);
        if (round) {
            ImageDrawer.flushBatch();
            Mask.popMask(poseStack, (float) p.x, (float) p.y, (float) s.width(), (float) s.height(), radii);
        }
    }

    private Background.Layer resolveImageOnlyLayer(Background background) {
""", 1),
        ("""        Background background = Background.of(element);
        Position p = getBodyRectPosition();
        float[] radii = getBodyRadius();
""", """        Background background = Background.of(element);
        Position p = getBodyRectPosition();
        float[] radii = getBodyRadius();
        Element whose = Root.is(element) ? Root.background(element.document) : null;
        if (whose == element && element == element.document.body) return;
        if (whose != null && element == element.document.documentElement) {
            background = Background.of(whose);
            p = Position.ZERO;
            s = element.document.getViewportSize();
            radii = ImageDrawer.NO_RADIUS;
        }
""", 1)],
    # What one page throws under the pointer or in its tick is that page's fault, not the others'.
    "event/MouseEvent.java": [("    public static boolean tiggerEvent(MouseEvent event, Document document) {\n", """    public static boolean tiggerEvent(MouseEvent event, Document document) {
        boolean[] consumed = {false};
        com.sighs.apricityui.render.PageGuard.run(document, () -> consumed[0] = tell(event, document));
        return consumed[0];
    }

    private static boolean tell(MouseEvent event, Document document) {
""", 1)],
    "task/FrameScheduler.java": [("            document.tickFrame();", "            com.sighs.apricityui.render.PageGuard.run(document, document::tickFrame);", 1)],
    "render/GlyphCache.java": [("int width = entry.inkW + entry.pad * 2;", "int width = com.sighs.apricityui.resource.Pictures.side(entry.inkW + entry.pad * 2);", 1),
                               ("int height = entry.inkH + entry.pad * 2;", "int height = com.sighs.apricityui.resource.Pictures.side(entry.inkH + entry.pad * 2);", 1)],
    # Why a picture is not shown is told, so nothing is logged here for it; the game reads PNG alone, Java the rest (its window system stays closed: the game sets it headless).
    # Round gradients are pictures of the box they fill; a gradient's tile repeats, as every background of the standard does.
    "style/Style.java": [("        if (\"mask\".equals(styleName)) {\n            ShorthandParser", "        if (\"font\".equals(styleName)) {\n            FontShorthand.expand(value).forEach(this::update);\n            return;\n        }\n        if (\"mask\".equals(styleName)) {\n            ShorthandParser", 1)],
    "resource/Font.java": [("    private static java.awt.Font resolveSingleFamily(String family) {\n        if (family == null || family.isBlank()) return null;\n", "    private static java.awt.Font resolveSingleFamily(String family) {\n        if (family == null || family.isBlank()) return null;\n        SystemFonts.ready();\n", 1),
                           ("    private static java.awt.Font resolveInstalledFont(String family) {\n        if (family == null || family.isBlank()) return null;\n", "    private static java.awt.Font resolveInstalledFont(String family) {\n        if (family == null || family.isBlank()) return null;\n        SystemFonts.ready();\n", 1)],
    "style/Background.java": [("        int urlStart = lowered.indexOf(\"url(\");\n", """        String round = com.sighs.apricityui.resource.RoundGradient.address(image, currentColor);
        if (round != null) {
            layer.imagePath = round;
            return layer;
        }
        int urlStart = lowered.indexOf("url(");
""", 1),
        ("            layer.repeat = normalizeLayerValue(pickLayerToken(repeats, i, defaultRepeat), defaultRepeat);\n", """            String usual = layer.gradient != null || layer.imagePath.startsWith(com.sighs.apricityui.resource.RoundGradient.ADDRESS) ? "repeat" : defaultRepeat;
            layer.repeat = normalizeLayerValue(pickLayerToken(repeats, i, usual), usual);
""", 1)],
    "render/ImageDrawer.java": [("        String path = layer.imagePath;\n", """        String path = layer.imagePath;
        GradientTile tile = path != null && path.startsWith(com.sighs.apricityui.resource.RoundGradient.ADDRESS) ? resolveGradientTile(layer, width, height) : null;
        if (tile != null) path = com.sighs.apricityui.resource.RoundGradient.sized(path, tile.width(), tile.height());
""", 1),
        ("        float[] renderSize = resolveRenderSize(layer.size, width, height, tw, th);\n", "        float[] renderSize = tile != null ? new float[]{tile.width(), tile.height()} : resolveRenderSize(layer.size, width, height, tw, th);\n", 1)],
    # A percentage of a circle is of the box's diagonal (CSS shapes), not of its nearest side.
    "render/ClipPath.java": [("        float r = parseLength(args.split(\" at \")[0], closestSide);\n", """        String radius = args.split(" at ")[0].trim();
        float r = radius.isEmpty() || radius.startsWith("closest") || radius.startsWith("at ") ? closestSide : parseLength(radius, (float) (Math.hypot(w, h) / Math.sqrt(2)));
""", 1)],
    # A place before the last one is that one's (CSS images 3.5.1): `red 25%, blue 0` is a sharp edge at 25%.
    "parser/Gradient.java": [("        Collections.sort(stops);\n", """        for (int i = 1; i < stops.size(); i++) {
            // Pixels and parts are compared once the length is known (scaledTo).
            if (stops.get(i).absolutePx != stops.get(i - 1).absolutePx || stops.get(i).position >= stops.get(i - 1).position) continue;
            stops.get(i).position = stops.get(i - 1).position;
        }
""", 1)],
    "canvas/CanvasPattern.java": [("    private final BufferedImage image;\n", "    private BufferedImage image;\n", 1),
                                  ("    BufferedImage getImage() {\n", """    public long pixels() {
        return image == null ? 0 : (long) image.getWidth() * image.getHeight();
    }

    /** Let go: whoever draws with it hears so. */
    public void gone() {
        image = null;
    }

    BufferedImage getImage() {
        if (image == null) throw new IllegalStateException("this pattern was let go: a page's patterns hold at most 4194304 pixels together, a canvas of 2048 x 2048. Make one once, and smaller");
""", 1)],
    "resource/Image.java": [
        ("    private static DecodedImage loadStaticTexture(byte[] data) {\n", """    /** A radial or conic gradient, by its address. */
    public static DecodedImage gradient(String address) {
        try {
            return DecodedImage.ofStatic(convertToNative(RoundGradient.picture(address)));
        } catch (RuntimeException wrong) {
            return DecodedImage.ofStatic(convertToNative(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)));
        }
    }

    private static DecodedImage loadStaticTexture(byte[] data) {
""", 1),
        # A canvas draws the same: only this thread may reckon what an SVG has in it.
        ("if (fileName.endsWith(\".gif\") || ImageFormatSniffer.isGif(data)) {\n", "if (Pictures.webp(data)) {\n            format = \"webp\";\n            decoded = loadWebp(data);\n        } else if (fileName.endsWith(\".gif\") || ImageFormatSniffer.isGif(data)) {\n", 1),
        ("    private static DecodedImage loadGifTexture(byte[] data) {\n", """    private static DecodedImage loadWebp(byte[] data) throws IOException {
        List<NativeImage> frames = new ArrayList<>();
        List<Integer> delays = new ArrayList<>();
        boolean made = false;
        int turn = Pictures.turn(data);
        try (org.glavo.webp.WebPImageReader in = org.glavo.webp.WebPImageReader.open(new ByteArrayInputStream(Pictures.sound(data)))) {
            for (org.glavo.webp.WebPFrame f; (f = in.readNextFrame()) != null; delays.add(f.getDurationMillis())) {
                frames.add(convertToNative(Pictures.turned(Pictures.frame(f), turn)));
                // Its head may name fewer than it has.
                if (frames.size() * (long) f.getWidth() * f.getHeight() > Pictures.MOST) throw new IOException("too large");
            }
            if (frames.isEmpty()) return null;
            DecodedImage all = frames.size() == 1 ? DecodedImage.ofStatic(frames.get(0)) : DecodedImage.ofAnimated(frames, delays);
            made = all != null;
            return all;
        } finally {
            if (!made) frames.forEach(NativeImage::close);
        }
    }

    private static DecodedImage loadGifTexture(byte[] data) {
""", 1),
        ("decoded = loadSvgTexture(data);", "decoded = loadSvgTexture(cacheKey, data);", 1), ("loadSvgTexture(byte[] data) {", "loadSvgTexture(String address, byte[] data) {", 1),
        ("convertToNative(SvgImageDecoder.rasterize(data))", "convertToNative(com.sighs.apricityui.canvas.CanvasPixels.svg(address, SvgImageDecoder.rasterize(data)))", 1),
        ("    public static DecodedImage decode(String cacheKey, byte[] data) {\n", "    public static DecodedImage decode(String cacheKey, byte[] data) throws IOException {\n        Pictures.check(data);\n", 1),
        ("""        if (data == null || data.length == 0) {
            ApricityUI.LOGGER.warn("[AUI Image] image data is empty path={}", cacheKey);
            return null;
        }
        if (ImageFormatSniffer.looksLikeHtmlOrJsonError(data)) {
            ApricityUI.LOGGER.warn("[AUI Image] rejected HTML/JSON payload path={} bytes={}", cacheKey, data.length);
            return null;
        }
""", "", 1),
        ("""        if (decoded == null) {
            ApricityUI.LOGGER.warn(
                    "[AUI Image] image decode returned no result path={} format={} bytes={}",
                    cacheKey,
                    format,
                    data.length
            );
        }
        return decoded;
""", """        if (decoded == null) throw new IOException("the file is broken, or a " + format + " of a kind that is not read here");
        return decoded;
""", 1),
        ("            NativeImage image = NativeImage.read(bis);\n            return DecodedImage.ofStatic(image);\n", """            if (ImageFormatSniffer.isPng(data)) return DecodedImage.ofStatic(NativeImage.read(bis));
            BufferedImage image = Pictures.read(data);
            return image == null ? null : DecodedImage.ofStatic(convertToNative(image));
""", 1),
        ("        } catch (IOException e) {\n            ApricityUI.LOGGER.error(\"[AUI Image] static image decode failed bytes={}\", data.length, e);\n", "        } catch (IOException | RuntimeException e) {\n", 1),
        ('            ApricityUI.LOGGER.error("[AUI Image] SVG decode failed bytes={}", data.length, e);\n', "", 1),
        ('            ApricityUI.LOGGER.error("[AUI Image] GIF decode failed bytes={}", data.length, e);\n', "", 1),
        ('            ApricityUI.LOGGER.error("[AUI Image] ANI decode failed bytes={}", data.length, e);\n', "", 1),
        # A picture of 8 million pixels is not held three times over.
        ("""        int[] argb = bi.getRGB(0, 0, w, h, null, 0, w);
        int[] abgr = new int[argb.length];
        for (int i = 0; i < argb.length; i++) {
            int pixel = argb[i];
            abgr[i] = (pixel & 0xFF00FF00) | ((pixel >>> 16) & 0xFF) | ((pixel & 0xFF) << 16);
        }
        AuiServices.render().writeImagePixels(nativeImage, 0, 0, w, h, abgr);
""", """        for (int y = 0; y < h; y += 64) {
            int lines = Math.min(64, h - y);
            int[] pixels = bi.getRGB(0, y, w, lines, null, 0, w);
            for (int i = 0; i < pixels.length; i++) {
                int pixel = pixels[i];
                pixels[i] = (pixel & 0xFF00FF00) | ((pixel >>> 16) & 0xFF) | ((pixel & 0xFF) << 16);
            }
            AuiServices.render().writeImagePixels(nativeImage, 0, y, w, lines, pixels);
        }
""", 1),
        # By its first bytes, as a browser: a name says nothing of what is in the file.
        ("""fileName.endsWith(".svg") || ImageFormatSniffer.looksLikeSvg(data)""", "ImageFormatSniffer.looksLikeSvg(data)", 1),
        ("""fileName.endsWith(".gif") || ImageFormatSniffer.isGif(data)""", "ImageFormatSniffer.isGif(data)", 1),
        ("""fileName.endsWith(".cur")""", "ImageFormatSniffer.isPointer(data)", 1),
        ("""fileName.endsWith(".ani") || ImageFormatSniffer.isAni(data)""", "ImageFormatSniffer.isAni(data)", 1),
        ("""        String fileName = cacheKey == null ? "" : cacheKey.toLowerCase(Locale.ROOT).split("[?#]", 2)[0];\n""", "", 1),
        ("""        try (InputStream bis = new ByteArrayInputStream(data);
             ImageInputStream stream = ImageIO.createImageInputStream(bis)) {
            var readers = ImageIO.getImageReadersBySuffix("gif");
            if (!readers.hasNext()) {
                ApricityUI.LOGGER.error("[AUI Image] no GIF ImageIO reader is installed");
                return null;
            }

            ImageReader reader = readers.next();
""", """        try (ImageInputStream stream = Pictures.input(data)) {
            ImageReader reader = Pictures.reader("gif");
""", 1),
        # The size inside a pointer's file is its own word as well.
        ("            try (InputStream input = new ByteArrayInputStream(imageData)) {\n                return NativeImage.read(input);\n", "            try (InputStream input = new ByteArrayInputStream(imageData)) {\n                Pictures.check(imageData);\n                return NativeImage.read(input);\n", 1),
        ("        if (height <= 0) height = entryHeight;\n", "        if (height <= 0) height = entryHeight;\n        if ((long) width * height > Pictures.MOST) return null;\n", 1),
        ("                frames.add(frame.image);\n", "                frames.add(frame.image);\n                pixels += (long) frame.image.getWidth() * frame.image.getHeight();\n                if (pixels > Pictures.MOST || frames.size() > Pictures.FRAMES) throw new IOException(\"too large\");\n", 1),
        # The game, and mods that name textures for a debugger, keep the name: a picture's whole data: address is none.
        ("    public static ITexture uploadDecoded(String cacheKey, DecodedImage decodedImage) {\n", "    public static ITexture uploadDecoded(String address, DecodedImage decodedImage) {\n        String cacheKey = Pictures.name(address);\n", 1),
        # A step names an icon by its number: a broken one ends the picture, or a small file could name it a million times.
        ("            for (int i = 0; i < steps; i++) {\n                int iconIndex", "            if (steps > Pictures.FRAMES) throw new IOException(\"too long\");\n            for (int i = 0; i < steps; i++) {\n                int iconIndex", 1),
        ("                if (frame == null || frame.image == null) continue;\n", "                if (frame == null || frame.image == null) throw new IOException(\"a broken icon\");\n", 1),
        ("""            } catch (IOException e) {
                ApricityUI.LOGGER.error(
                        "[AUI Image] cursor PNG frame decode failed bytes={} entry={}x{}",
                        imageData.length,
                        entryWidth,
                        entryHeight,
                        e
                );
""", "            } catch (IOException e) {\n", 1),
        # Out of memory, too, what is unpacked already goes.
        ("""        } catch (Exception e) {
            frames.forEach(NativeImage::close);
            return null;
""", """        } catch (Throwable e) {
            frames.forEach(NativeImage::close);
            if (e instanceof Error error) throw error;
            return null;
""", 2),
        ("        int hotspotX = 0;\n        int hotspotY = 0;\n\n        try {\n", "        int hotspotX = 0;\n        int hotspotY = 0;\n        long pixels = 0;\n\n        try {\n", 1)],
    "resource/ImageFormatSniffer.java": [("    public static boolean isGif(byte[] data) {\n", """    public static boolean isPng(byte[] data) {
        return starts(data, 1, "PNG");
    }

    /** Whether the bytes at {@code at} are these letters. */
    static boolean starts(byte[] data, int at, String letters) {
        if (data.length < at + letters.length()) return false;
        for (int i = 0; i < letters.length(); i++) if (data[at + i] != letters.charAt(i)) return false;
        return true;
    }

    /** A pointer's file (.cur, .ico). */
    static boolean isPointer(byte[] data) {
        return data.length > 3 && data[0] == 0 && data[1] == 0 && (data[2] == 1 || data[2] == 2) && data[3] == 0;
    }

    public static boolean isGif(byte[] data) {
""", 1)],
    # An img is as large as its attributes say, else as its picture is, and keeps the picture's proportions; the page's rules win.
    "element/Img.java": [
        ("    public boolean isComplete() {\n", """    public Size getIntrinsicSize() {
        return new Size(getNaturalWidth(), getNaturalHeight());
    }

    /** What the attributes and the picture say of its size, before the page's rules (HTML 15.4.3, presentational hints). */
    public void present(Style style) {
        Matcher width = DIMENSION.matcher(String.valueOf(getAttribute("width"))), height = DIMENSION.matcher(String.valueOf(getAttribute("height")));
        boolean across = width.lookingAt(), down = height.lookingAt();
        if (across) style.update("width", width.group(1) + (width.group(2).isEmpty() ? "px" : "%"));
        if (down) style.update("height", height.group(1) + (height.group(2).isEmpty() ? "px" : "%"));
        Size natural = getIntrinsicSize();
        if (natural.width() > 0 && natural.height() > 0) style.update("aspect-ratio", natural.width() + " / " + natural.height());
        else if (across && down && width.group(2).isEmpty() && height.group(2).isEmpty()) style.update("aspect-ratio", width.group(1) + " / " + height.group(1));
    }

    /** The picture is another one, or has come: what was open in its size is worked out anew. */
    private void pictured() {
        Style style = getComputedStyle();
        if (style.widthLength().hasNumber() && style.heightLength().hasNumber()) return;
        invalidateStyle();
        document.markDirty(this, Drawer.RELAYOUT | Drawer.REPAINT);
    }

    public boolean isComplete() {
""", 1),
        ("    private void dispatchResourceEvent(String type) {\n", "    private void dispatchResourceEvent(String type) {\n        pictured();\n", 1),
        ("    private ResourceState resourceState = ResourceState.IDLE;\n", "    private static final Pattern DIMENSION = Pattern.compile(\"\\\\s*(\\\\d{1,5}(?:\\\\.\\\\d{1,5})?)(%?)\");\n    private ResourceState resourceState = ResourceState.IDLE;\n", 1),
        ("import com.sighs.apricityui.render.Base;\n", "import com.sighs.apricityui.layout.Size;\nimport com.sighs.apricityui.render.Base;\nimport com.sighs.apricityui.render.Drawer;\n", 1),
        ("import com.sighs.apricityui.resource.async.image.ImageHandle;\n", "import com.sighs.apricityui.resource.async.image.ImageHandle;\nimport com.sighs.apricityui.style.Style;\n\nimport java.util.regex.Matcher;\nimport java.util.regex.Pattern;\n", 1)],
    # Layout runs on the render thread, and nested flex boxes cost it twice as much a level: here every size is worked out.
    "layout/Size.java": [("    private static Size computeSize(Element element, boolean allowFlexAdjustments, boolean naturalCacheMiss) {\n", """    private static Size computeSize(Element element, boolean allowFlexAdjustments, boolean naturalCacheMiss) {
        if (!LayoutClock.enter(element.document)) return ZERO;
        try {
            return measureSize(element, allowFlexAdjustments, naturalCacheMiss);
        } finally {
            LayoutClock.leave();
        }
    }

    private static Size measureSize(Element element, boolean allowFlexAdjustments, boolean naturalCacheMiss) {
""", 1),
                         # The page's height is the body's with its margins, borders and padding, as in a browser whose page says no doctype.
                         ("        return Math.max(0, parentOwnHeight);\n    }\n", """        return Math.max(0, parentOwnHeight - bodyEdges(element));
    }

    /** Whether a box is as high as what is in it, not as another box makes it: a part of its height is then no height (CSS 2.1, 10.5). */
    private static boolean growsWithContent(Element box) {
        Element parent = box.parentElement;
        return Layout.isInFlow(box.getComputedStyle()) && (parent == null || !parent.getComputedStyle().isFlexDisplay() && !parent.getComputedStyle().isGridDisplay());
    }

    private static double bodyEdges(Element element) {
        if (element.document == null || element != element.document.body) return 0;
        Box box = Box.of(element);
        return box.getMarginVertical() + (box.isBorderBox() ? 0 : box.getBorderVertical() + box.getPaddingVertical());
    }
""", 1),
                         ("            contentSize = canvas.getIntrinsicSize();\n", "            contentSize = canvas.getIntrinsicSize();\n        } else if (element instanceof com.sighs.apricityui.element.Img picture) {\n            contentSize = picture.getIntrinsicSize();\n", 1),
                         ("        return element instanceof com.sighs.apricityui.element.Canvas\n", "        return element instanceof com.sighs.apricityui.element.Canvas\n                || element instanceof com.sighs.apricityui.element.Img\n", 1),
                         ("        boolean unsetHeight = heightLength.resolve(parentHeight) == null;\n", "        boolean unsetHeight = heightLength.resolve(parentHeight) == null\n                || element instanceof com.sighs.apricityui.element.Img && heightLength.isPercent() && explicitParentHeight == null && growsWithContent(element.parentElement);\n", 1),
                         # CSS 2.1, 10.4: a picture's limits leave its proportions alone.
                         ("        contentWidth = constrainedContentWidth;\n", """        if (element instanceof com.sighs.apricityui.element.Img && unsetWidth && unsetHeight && aspectRatio != null && aspectRatio > 0
                && !flexMainHeightAssigned && !flexCrossHeightStretched) {
            constrainedContentHeight = clampContentExtent(aspectHeightFromWidth(constrainedContentWidth, aspectRatio, borderBox, horizontalBox, verticalBox),
                    verticalBox, minHeightLength, maxHeightLength, parentHeight, definiteParentHeight != null);
            constrainedContentWidth = clampContentExtent(aspectWidthFromHeight(constrainedContentHeight, aspectRatio, borderBox, horizontalBox, verticalBox),
                    horizontalBox, minWidthLength, maxWidthLength, parentWidth, true);
        }
        contentWidth = constrainedContentWidth;
""", 1),
                         ("        return Math.max(0, parentSize.height() - parentBox.getBorderVertical() - parentBox.getPaddingVertical());", "        return Math.max(0, parentSize.height() - parentBox.getBorderVertical() - parentBox.getPaddingVertical() - bodyEdges(element));", 1)],
    "canvas/CanvasImageSupport.java": [("""        if (image instanceof Window.FetchResponse response) {
            return readImageBytes(response.bytes());
        }
""", "", 1), ("""                BufferedImage result = ImageIO.read(stream);
""", """                BufferedImage kept = CanvasPixels.kept(img, resolvedPath);
                if (kept == null) kept = CanvasPixels.svg(resolvedPath);
                if (kept != null) return kept;
                BufferedImage result = CanvasPixels.keep(img, resolvedPath, readImageBytes(stream.readAllBytes()));
""", 1), ("            BufferedImage result = ImageIO.read(stream);\n", "            BufferedImage result = readImageBytes(stream.readAllBytes());\n", 1),
                                       ("""        try (ByteArrayInputStream stream = new ByteArrayInputStream(bytes)) {
            return ImageIO.read(stream);
        } catch (IOException exception) {
            ApricityUI.LOGGER.error("[AUI Canvas] failed to decode image bytes size={}", bytes.length, exception);
""", """        try {
            return com.sighs.apricityui.resource.Pictures.read(bytes);
        } catch (IOException | RuntimeException refused) {
""", 1)],
    "spi/DeveloperTools.java": [("TOOLS = load()", "TOOLS = new DeveloperTools()", 1)],
    # A page's words are never code of the engine: scripts of a page, and what they would have been run by, are not here.
    "parser/HTML.java": [
        ("            document.JSCache.addAll(blueprint.scripts);\n", "", 1),
        ("        JS.Extractor jsExtractor = new JS.Extractor(path);\n        String cleanHtml = normalizeDocumentMarkup(jsExtractor.handle(htmlAfterCss));",
         "        String cleanHtml = normalizeDocumentMarkup(htmlAfterCss);", 1),
        ("                jsExtractor.sourceSnapshot(),\n                jsExtractor.loadScripts(),\n", "", 1),
        ("            List<String> externalScriptSrcs,\n            List<String> scripts,\n", "", 1)],
    "init/Document.java": [
        ("    public Html documentElement;\n", """    public Html documentElement;
    /** Whether this page is a window now (render/Root). */
    public boolean window;

    public void window(boolean now) {
        if (window == now) return;
        window = now;
        documentElement.invalidateStyle();
        body.invalidateStyle();
        markDirty(documentElement, Drawer.RELAYOUT | Drawer.REPAINT);
    }
""", 1),
        ("    public final List<String> JSCache = new ArrayList<>();\n", "", 1), ("            JSCache.clear();\n", "", 1),
        ("""                String globalJS = Loader.readGlobalJS();
                if (globalJS != null && !globalJS.isBlank()) {
                    AuiServices.script().evalGlobal(globalJS, uuid.toString());
                }
""", "", 1),
        ("""                for (String js : JSCache) {
                    AuiServices.script().eval(js, null, path + "#script");
                }
""", "", 1),
        ("CSSCache.size(),\n                        JSCache.size()", "CSSCache.size(),\n                        0", 1),
        ("        CSS.readCSS(", "        com.sighs.apricityui.style.Animation.read(this, false);\n        CSS.readCSS(", 2)],
    "element/Sprite.java": [("图片尺寸非法", "not a size of a picture", 1), ("推导后的帧尺寸非法", "not a size of a frame", 1),
                            ("Sprite 帧尺寸推导失败：{}，src={}，steps={}，direction={}，texture={}x{}", "a sprite's frame has no size: {}, src={}, steps={}, direction={}, texture={}x{}", 1)],
    "element/Input.java": [("            openFileDialog();\n", "            // A program's page has no files.\n", 1)],
    "viewport/ApricityViewport.java": [
        ("        ensureZoomStoreLoaded();\n", "", 2),
        ("""            Path file = zoomStorePath();
            try {
                Files.createDirectories(file.getParent());
                try (OutputStream out = Files.newOutputStream(file)) {
                    STORED_ZOOMS.store(out, "ApricityUI viewport zoom values");
                }
            } catch (IOException ignored) {
            }
""", "", 1)],
    # Keys are the open window's alone: only its page is not drawn by hand (client/page/Pages.show).
    "render/Operation.java": [("        for (Document document : Document.getAll()) {\n", "        for (Document document : Document.getAll()) {\n            if (document.inWorld || document.isManuallyRendered()) continue;\n", 3),
                              ("""        if (!repeat && handleFrameworkShortcut(key)) {
            return true;
        }
""", "", 1)],
    "resource/async/image/ImageAsyncHandler.java": [("""        if (Loader.isRemotePath(path)) {
            return NetworkAsyncHandler.INSTANCE.fetchBytes(path, NetworkAsyncHandler.ResourceKind.ASSET);
        }
        try (InputStream stream = ClientLoader.getResourceStream(path)) {
            if (stream == null) {
                throw new IllegalStateException("未找到图片资源: " + path);
            }
            return stream.readAllBytes();
        }
""", "        return Loader.bytes(path);\n", 1), ("图片解码失败: ", "not a picture: ", 1),
        ("        if (requester != null && handle.state() != AsyncState.READY) {\n", "        Wanted.by(requester, handle);\n        if (requester != null && handle.state() != AsyncState.READY) {\n", 1),
        # What all pages' pictures may hold together, and what none asks for any more goes.
        ("        if (handle.generation() != currentGeneration()) {\n", """        if (!handle.hold(Pictures.size(decodedImage))) {
            decodedImage.close();
            if (Pictures.tell()) ApricityUI.LOGGER.warn("[AUI Image] the pages' pictures hold over {} pixels together: {} is not shown", Pictures.ALL, AuiLog.compact(handle.path()));
            handle.markFailed(new IllegalStateException("no room: a page's pictures hold at most " + Pictures.ALL / 2 + " pixels together, all pages' " + Pictures.ALL), System.currentTimeMillis());
            return;
        }
        if (handle.generation() != currentGeneration()) {
""", 1),
        ("    public ImageHandle request(String path) {\n", """    /** Lets go of the pictures no page has asked for lately: at once when they are many. */
    public static void sweep() {
        long idle = Pictures.many(HANDLES.size()) ? 2_000 : 30_000, now = System.currentTimeMillis();
        HANDLES.values().removeIf(handle -> handle.idle(now) > idle && handle.leave());
    }

    public ImageHandle request(String path) {
""", 1),
        ("        long generation = currentGeneration();\n        long now = System.currentTimeMillis();\n        ImageHandle handle = HANDLES.compute(path, (key, existing) -> prepareHandle(existing, key, generation, now));\n",
         "        long generation = currentGeneration();\n        long now = System.currentTimeMillis();\n        ImageHandle handle = HANDLES.compute(path, (key, existing) -> prepareHandle(existing, key, generation, now));\n        handle.asked(now, requester);\n", 1),
        ('            ApricityUI.LOGGER.error("[AUI Image] image load/decode failed path={}", handle.path(), exception);', '            if (handle.unsaid()) ApricityUI.LOGGER.warn("[AUI Image] not shown: {}: {}", AuiLog.compact(handle.path()), exception.getMessage());', 1),
        ("import com.sighs.apricityui.resource.Image;\n", "import com.sighs.apricityui.resource.Image;\nimport com.sighs.apricityui.resource.Pictures;\n", 1), ("上传纹理失败: ", "no texture for ", 1),
        # An Error too: else it is on its way for ever, and nobody hears why. The page's own lack of memory is no end of the game.
        ("        } catch (Exception exception) {\n            if (decodedImage != null) decodedImage.close();\n", """        } catch (Exception | Error thrown) {
            Throwable exception = thrown instanceof IOException ? thrown : new IllegalStateException(thrown instanceof OutOfMemoryError ? "no memory for it" : "the file is broken: " + thrown);
""", 1),
        ("        } catch (Exception exception) {\n            ApricityUI.LOGGER.error(\"[AUI Image] texture apply failed", "        } catch (Exception | Error exception) {\n            ApricityUI.LOGGER.error(\"[AUI Image] texture apply failed", 1),
        # No room in the queue is no fault of the picture's: it is asked for again in the next frame.
        ("""                ex -> {
                    ApricityUI.LOGGER.error("[AUI Image] decode worker rejected path={}", handle.path(), ex);
                    handle.markFailed(ex, System.currentTimeMillis());
                }
""", "                full -> handle.reset(handle.generation())\n", 1),
        ("import java.util.Collection;\n", "import java.io.IOException;\nimport java.util.Collection;\n", 1),
        # This runs on the client's thread already.
        ("            Minecraft.getInstance().execute(() -> {\n                for (ImageHandle.RequesterRef requesterRef : requesters) {\n", "            {\n                for (ImageHandle.RequesterRef requesterRef : requesters) {\n", 1),
        ("                    element.document.markDirty(element, dirtyMask);\n                }\n            });\n", "                    element.document.markDirty(element, dirtyMask);\n                }\n            }\n", 1),
        # A round gradient is made at once: one that turns is another picture each frame, and would blink.
        ("        submitDecodeIfNeeded(handle);\n        return handle;\n", """        if (gradient(handle)) paint(handle);
        else submitDecodeIfNeeded(handle);
        return handle;
""", 1),
        ("    public void prefetch(Collection<String> paths) {\n", """    /** What a moment has for them on the game's thread; the rest is made beside it, as other pictures are. */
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
        return handle.path().startsWith(com.sighs.apricityui.resource.RoundGradient.ADDRESS);
    }

    public void prefetch(Collection<String> paths) {
""", 1),
        ("        if (path == null || path.isBlank() || \"unset\".equals(path)) return;\n        target.add(path);\n", "        if (path == null || path.isBlank() || \"unset\".equals(path) || path.startsWith(com.sighs.apricityui.resource.RoundGradient.ADDRESS)) return;\n        target.add(path);\n", 1),
        # Why it is not shown (Wanted) is said by what threw.
        ("""            if (decodedImage == null) {
                handle.markFailed(new IllegalStateException("not a picture: " + handle.path()), System.currentTimeMillis());
                return;
            }
""", "", 1),
        ("            byte[] bytes = readResourceBytes(handle.path());\n            decodedImage = Image.decode(handle.path(), bytes);\n", "            decodedImage = gradient(handle) ? Image.gradient(handle.path()) : Image.decode(handle.path(), readResourceBytes(handle.path()));\n", 1)],
    "task/AbstractAsyncHandler.java": [("            ApricityUI.LOGGER.error(\n                    \"[AUI Async] worker queue rejected task handler={} queued={}\",\n                    id,\n                    workers.getQueue().size(),\n                    ex\n            );\n", "", 1)],
    "resource/async/image/ImageHandle.java": [
        ("    private volatile long failedAtMs;\n", """    private volatile long failedAtMs;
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
""", 1),
        ("        error = throwable;\n", "        release();\n        error = throwable;\n", 1),
        ("    public synchronized void markStale() {\n", "    public synchronized void markStale() {\n        release();\n", 1),
        ("    public synchronized void destroyTextureIfPresent() {\n", "    public synchronized void destroyTextureIfPresent() {\n        release();\n", 1),
        ("import com.sighs.apricityui.resource.Image;\n", "import com.sighs.apricityui.init.Document;\nimport com.sighs.apricityui.resource.Image;\nimport com.sighs.apricityui.resource.Pictures;\n", 1)],
    "resource/async/style/StyleAsyncHandler.java": [
        ("        return parsedCssCache.computeIfAbsent(", "        if (parsedCssCache.size() >= 32 && !parsedCssCache.containsKey(key)) parsedCssCache.clear();\n        return parsedCssCache.computeIfAbsent(", 1),
        ("        document.CSSDebugRules.clear();\n        int order = 0;\n", "        document.CSSDebugRules.clear();\n        com.sighs.apricityui.style.Animation.read(document, true);\n        int order = 0;\n", 1),("""        if (Loader.isRemotePath(path)) {
            return NetworkAsyncHandler.INSTANCE.fetchBytes(path, NetworkAsyncHandler.ResourceKind.ASSET);
        }
        try (InputStream stream = ClientLoader.getResourceStream(path)) {
            if (stream == null) {
                throw new IOException("stylesheet resource not found: " + path);
            }
            return stream.readAllBytes();
        }
""", "        return Loader.bytes(path);\n", 1),
        # A font is parsed by native code: the packs' only, as the game's own.
        ("Font.decodeBaseFont(fetchBytes(source.path))", "Font.decodeBaseFont(Loader.pack(source.path))", 1)],
}
ITEM_FONT = """        if (!stack.isEmpty()) {
            Font customFont = IClientItemExtensions.of(stack).getFont(stack, FontContext.ITEM_COUNT);
            if (customFont != null) font = customFont;
        }
"""
COPY = """    /** A pipeline as a builder of the same: what NeoForge adds to the game as toBuilder(), from the game's own getters. */
    public static RenderPipeline.Builder copy(RenderPipeline source) {
        RenderPipeline.Builder copy = RenderPipeline.builder().withLocation(source.getLocation()).withCull(source.isCull())
                .withPolygonMode(source.getPolygonMode()).withPrimitiveTopology(source.getPrimitiveTopology())
                .withPushConstantSize(source.pushConstantSize()).withDepthStencilState(Optional.ofNullable(source.getDepthStencilState()))
                .withVertexShader(source.getShaders().get(com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX)).withFragmentShader(source.getShaders().get(com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT));
        source.getShaderDefines().flags().forEach(copy::withShaderDefine);
        source.getShaderDefines().values().forEach((name, value) -> {
            if (value.matches("-?[0-9]+")) copy.withShaderDefine(name, Integer.parseInt(value));
            else copy.withShaderDefine(name, Float.parseFloat(value));
        });
        source.getBindGroupLayouts().forEach(copy::withBindGroupLayout);
        for (int i = 0; i < source.getColorTargetStates().size(); i++) {
            if (source.getColorTargetStates().get(i) != null) copy.withColorTargetState(i, source.getColorTargetStates().get(i));
        }
        for (int i = 0; i < source.getVertexFormatBindings().size(); i++) {
            if (source.getVertexFormatBindings().get(i) != null) copy.withVertexBinding(i, source.getVertexFormatBindings().get(i));
        }
        return copy;
    }

"""
# Changes of a file as far as it has them: a version's own file may not.
WHERE_FOUND: dict[str, list[tuple[str, str]]] = {
    "render/PipelineCache.java": [("    private static RenderPipeline buildAdapted(", COPY + "    private static RenderPipeline buildAdapted("), ("source.toBuilder()", "copy(source)")],
    "platform/BackgroundPipelines.java": [("pipeline -> pipeline.toBuilder()", "pipeline -> com.sighs.apricityui.render.PipelineCache.copy(pipeline)")],
    "element/Input.java": [("        freeRetiredFileDialogResources();\n", "")],
    # Methods only NeoForge's game has.
    "model/NativeModelCapture.java": [("        @Override\n        public void submitMultiLayerBlockModel(", "        public void submitMultiLayerBlockModel(")],
    "client/gui/pip/ApricityUiPipRenderer.java": [("    @Override\n    public boolean canBeReusedFor(", "    public boolean canBeReusedFor(")],
    "platform/ItemRenderService.java": [
        (ITEM_FONT, ""),
        # 1.21.1: what other mods draw over an item goes through NeoForge.
        ("""        ItemDecoratorHandler decorators = stack.isEmpty() ? null : ItemDecoratorHandler.of(stack);
        boolean hasDecorators = decorators != null && decorators != EmptyDecorators.HANDLER;
""", ""), (" && !hasDecorators", ""), ("""            if (hasDecorators) {
                GuiGraphics guiGraphics = new GuiGraphics(minecraft, bufferSource);
                guiGraphics.pose().last().pose().set(poseStack.last().pose());
                guiGraphics.pose().last().normal().set(poseStack.last().normal());
                decorators.render(guiGraphics, font, stack, 0, 0);
                bufferSource.endBatch();
            }
""", "")],
    "platform/RenderService.java": [("        polygonOffset = true;\n", "        // Text and pictures have pipelines of their own, which a depth bias does not reach: with it, fills hide them.\n        polygonOffset = false;\n"),
        
        # 1.21.1: the game's own target stays as it is, for other mods copy its depth; pages have one of their own (render/PageTarget).
        ("        if (renderTarget == Minecraft.getInstance().getMainRenderTarget()) {\n            enableFabulousChainStencil();\n        }\n",
         "        if (renderTarget == Minecraft.getInstance().getMainRenderTarget() || renderTarget instanceof com.sighs.apricityui.render.PageTarget) return;\n"),
        ("        return isMainFramebuffer(framebufferId);\n", "        return com.sighs.apricityui.render.PageTarget.is(framebufferId);\n"),
        # The game's own target has no stencil here (a page draws into targets of its own, which have): each target is asked.
        ("            if (depth != null) return depth.getFormat().hasStencilAspect();\n", ""),
        ("            if (texture instanceof SampledDynamicTexture dynamic) dynamic.dump(identifier, directory);\n", "")],
    # 26.4 draws no entity that has no number.
    "model/ModelRenderService.java": [("entity = entityType.create(level, EntitySpawnReason.COMMAND);\n", "entity = entityType.create(level, EntitySpawnReason.COMMAND);\n                    if (entity != null) entity.setId(1);\n"),
                                      ('case "bakedmodel", "gecko" -> {\n                    if (spec.type().equals("gecko") && !ModList.get().isLoaded("geckolib"))\n'
                                       '                        throw new IllegalArgumentException("GeckoLib is not loaded");\n', 'case "bakedmodel" -> {\n')],
    "platform/ClientService.java": [("return FMLEnvironment.production;", "return true;")],
    # The shaders themselves are the pipeline's: who registers them is the loader's part.
    "platform/PipelineRegistry.java": [("public static void registerPipelines(RegisterRenderPipelinesEvent event) {", "public static void registerPipelines(java.util.function.Consumer<RenderPipeline> to) {"),
                                       ("event.registerPipeline(", "to.accept("), ("event.registerStaticPipeline(pipeline, RenderPassLayouts.COLOR_ONLY)", "to.accept(pipeline)"), ("public static void registerPipelines() {", "public static void registerPipelines(java.util.function.Consumer<RenderPipeline> to) {")],
    "platform/ShaderRegistry.java": [("public static void register(RegisterShadersEvent event) throws IOException {",
                                      "/** One shader, and who takes it when it is ready. */\n    public interface Sink {\n        void add(ShaderInstance shader, java.util.function.Consumer<ShaderInstance> ready);\n    }\n\n"
                                      "    public static void register(net.minecraft.server.packs.resources.ResourceProvider from, Sink to) throws IOException {"),
                                     ("event.registerShader(", "to.add("), ("event.getResourceProvider()", "from")],
}
MET: set[tuple[str, str]] = set()
# 26.x: one picture of the pages that are asked for, not of every page there is (client/page/Pages).
PICTURE = [(re.compile(r"for \(Document document : flatLayers\.orderedDocuments\(\)\)"), "for (Document document : renderState.documents())"),
           (re.compile(r"Base\.drawOverlayDocument\(guiPose, document, flatLayers\.baseZOf\(document\)\);"),
            "com.sighs.apricityui.render.PageGuard.run(document, () -> Base.drawOverlayDocument(guiPose, document,\n                        "
            "flatLayers.baseZOf(document) + renderState.documents().indexOf(document) * com.sighs.apricityui.render.GuiItemDepths.FLAT_DOCUMENT_LAYER_STEP));"),
           (re.compile(r"Base\.getFlatOverlayZ\(\) \+"), "Base.getFlatOverlayZ() + (DOCUMENTS) * com.sighs.apricityui.render.GuiItemDepths.FLAT_DOCUMENT_LAYER_STEP +"),
           (re.compile(r"^ +guiPose\.pushPose\(\);\n +guiPose\.translate\(0\.0F, 0\.0F, flatLayers\.overlayZ\(\)\);\n.*?guiPose\.popPose\(\);\n +\}\n", re.M | re.S), ""),
           (re.compile(r" else if \(renderState\.mode\(\) == ApricityUiPipRenderState\.Mode\.CURSOR\) \{.*?drawPseudoCursor\(guiPose\);\n +\}", re.S), ""),
           (re.compile(r"if \(renderState\.mode\(\) == ApricityUiPipRenderState\.Mode\.UI\) \{"), "{")]
# Whole statements left out wherever they are: the parts they speak to are not here.
GONE = re.compile(r"^[ \t]*(?:ResourceUsageIndex\.record\w+|ZoomHudManager\.\w+|TOOLS\.(?:drawPreview|drawWorldPreview|handleInspectMouseMove|installLogBridge|refresh)"
                  r"|AudioAsyncHandler\.INSTANCE\.tickApplyQueue|AudioEngine\.\w+)\([^;\n]*\);\n", re.M)


def member_end(s: str, at: int) -> int:
    """The end of the member declared at `at`: its closing brace, or the semicolon of a field or an abstract method."""
    depth = paren = 0
    i = at
    while i < len(s):
        c = s[i]
        if s.startswith("//", i):
            i = s.index("\n", i)
        elif s.startswith("/*", i):
            i = s.index("*/", i) + 1
        elif c in "\"'":
            if s.startswith('"""', i):
                i = s.index('"""', i + 3) + 2
            else:
                j = i + 1
                while s[j] != c:
                    j += 2 if s[j] == "\\" else 1
                i = j
        elif c in "([":
            paren += 1
        elif c in ")]":
            paren -= 1
        elif c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0 and paren == 0 and not re.match(r"\s*[;.]", s[i + 1:i + 20]):
                return i + 1
        elif c == ";" and depth == 0 and paren == 0:
            return i + 1
        i += 1
    raise SystemExit("a member without an end")


def drop(rel: str, s: str, start: str) -> str:
    """The member whose declaration line begins with `start`, with its comment and annotations; every overload of it."""
    pattern = re.compile(r"(?:^[ \t]*/\*\*(?:(?!\*/).)*?\*/[ \t]*\n)?(?:^[ \t]*(?:@[^\n]*|//[^\n]*)\n)*^[ \t]+(?=" + re.escape(start.lstrip("?")) + ")", re.M | re.S)
    found = 0
    while m := pattern.search(s):
        end = member_end(s, m.end())
        s = s[:m.start()] + s[end:].lstrip("\n")
        found += 1
    if not found and not start.startswith("?"):
        raise SystemExit(f"{rel}: no member {start!r}")
    return s


def comments(s: str) -> str:
    """Comments that are not in English are left out: this repository is in English."""
    out, i = [], 0
    while i < len(s):
        c = s[i]
        if s.startswith("//", i) or s.startswith("/*", i):
            end = s.index("\n", i) if s[i + 1] == "/" else s.index("*/", i) + 2
            if s[i:end].isascii() or not re.search(r"[\u3000-\u9fff\uff00-\uffef]", s[i:end]):
                out.append(s[i:end])
            i = end
        elif c in "\"'":
            if s.startswith('"""', i):
                end = s.index('"""', i + 3) + 3
            else:
                end = i + 1
                while s[end] != c:
                    end += 2 if s[end] == "\\" else 1
                end += 1
            out.append(s[i:end])
            i = end
        else:
            out.append(c)
            i += 1
    s = re.sub(r"[ \t]+$", "", "".join(out), flags=re.M)
    return re.sub(r"\n{3,}", "\n\n", re.sub(r"\{\n\n", "{\n", s))


def convert(rel: str, s: str) -> str:
    """One upstream file as it is committed. `rel` is its path in the package, without the loader's folder name."""
    s = s.replace("\r\n", "\n")
    s = re.sub(r"^[ \t]*@HideFromJS\n", "", s, flags=re.M)
    # The loader's events: src/main/java/ua/zentix/almighty/client/page/ calls the engine instead.
    while "@SubscribeEvent" in s:
        at = s.index("@SubscribeEvent")
        s = drop(rel, s, s[s.index("\n", at):].split("\n")[1].strip())
    s = re.sub(r"^@EventBusSubscriber.*\n", "", s, flags=re.M)
    s = re.sub(r"^@ElementRegister.*\n", "", s, flags=re.M)
    for start in DROP.get(rel, []):
        s = drop(rel, s, start)
    for old, new, times in FILES.get(rel, []):
        if s.count(old) != times:
            raise SystemExit(f"{rel}: expected {times} of {old!r}, found {s.count(old)}")
        s = s.replace(old, new)
    for old, new in WHERE_FOUND.get(rel, []):
        if old in s:
            MET.add((rel, old))
            s = s.replace(old, new)
    if rel == "client/gui/pip/ApricityUiPipRenderer.java":
        for pattern, new in PICTURE:
            s, n = pattern.subn(new, s)
            if n != 1:
                raise SystemExit(f"{rel}: {n} of {pattern.pattern}")
        s = s.replace("(DOCUMENTS)", "state.documents().size()" if "ApricityUiPipRenderState state," in s else "renderState.documents().size()")
    s = GONE.sub("", s).replace("ClientLoader", "Loader")
    # Its timings are for who works on it: a player's log has none.
    s = s.replace("LOGGER.info(", "LOGGER.debug(")
    s = s.replace(OLD, NEW).replace('"apricityui', '"almighty').replace(NEW + ".neoforge", NEW + ".platform").replace(NEW + ".fabric", NEW + ".platform")
    s = comments(s)
    body = re.sub(r"^import [^\n]*\n", "", s, flags=re.M)
    # What the cuts left without a use, and what is only a marker of the loader.
    s = re.sub(r"^import (?:static )?[\w.]+\.(\w+);\n", lambda m: m.group(0) if re.search(rf"\b{m.group(1)}\b", body) else "", s, flags=re.M)
    s = NOTE + s.lstrip()
    for word in ("net.neoforged", "net.fabricmc", "java.net.URL;", "HttpURL", "java.nio.file", "java.io.File", "tinyfd", "openUri", "javax.script", "ProcessBuilder"):
        if word in s.replace("net.neoforged.neoforge.client.stencil", ""):
            raise SystemExit(f"{rel}: still names {word}")
    return s


def resource(rel: str, s: str, group: str) -> str:
    """A shader. The background's is written for 1.21.1 upstream, whose build makes it the later versions' (gradle/target-conventions/background-shaders.gradle)."""
    s = comments(s.replace("\r\n", "\n").replace("apricityui:", "almighty:"))
    if group == "1.21.1" or "/background." not in rel:
        return s
    pearl = group.startswith(("26.3", "26.4"))
    out = []
    for line in s.split("\n"):
        if line == "#version 150":
            line = "#version 330" + ("\n#extension GL_ARB_separate_shader_objects : require" if pearl else "")
            if rel.endswith(".vsh"):
                line += "".join(f"\n{'#include' if pearl else '#moj_import'} <minecraft:{f}.glsl>" for f in ("dynamictransforms", "projection"))
        elif line in ("uniform mat4 ProjMat;", "uniform mat4 ModelViewMat;"):
            continue
        elif line.startswith("uniform vec4 Background"):
            first, last = line == "uniform vec4 BackgroundBox;", line == "uniform vec4 BackgroundColor15;"
            line = ("layout(std140) uniform BackgroundParams {\n" if first else "") + line.replace("uniform ", "    ") + ("\n};" if last else "")
        elif pearl:
            line = {"in vec3 Position;": "layout(location = 0) in vec3 Position;", "in vec2 UV0;": "layout(location = 1) in vec2 UV0;",
                    "out vec2 backgroundCoord;": "layout(location = 0) out vec2 backgroundCoord;", "in vec2 backgroundCoord;": "layout(location = 0) in vec2 backgroundCoord;",
                    "out vec4 fragColor;": "layout(location = 0) out vec4 fragColor;"}.get(line, line)
        out.append(line)
    return "\n".join(out)


def generate(upstream: Path) -> dict[str, bytes]:
    nodes: dict[str, dict[str, str]] = {}
    common = upstream / "common/src/main"
    shared = {}
    for f in sorted((common / "java" / OLD_DIR).rglob("*.java")):
        rel = str(f.relative_to(common / "java" / OLD_DIR))
        if not any(re.match(p, rel) for p in SKIP):
            shared[rel] = f
    for group, target in TARGETS.items():
        root = upstream / "targets" / target / "src/main"
        files = dict(shared)
        for f in sorted((root / "java" / OLD_DIR).rglob("*.java")):
            rel = str(f.relative_to(root / "java" / OLD_DIR))
            if rel in shared or any(re.fullmatch(p, rel) for p in TAKE):
                files[re.sub(r"^(neoforge|fabric)/", "platform/", rel)] = f
        if group == "26.1-fabric":
            for rel in FABRIC_26_1:
                files[rel.replace("fabric/", "platform/")] = upstream / "targets/fabric-26.1/src/main/java" / OLD_DIR / rel
        out = {}
        for rel, f in files.items():
            text = f.read_text(encoding="utf-8").replace("\r\n", "\n")
            for old, new in FABRIC_26_3.get(rel.replace("platform/", "neoforge/"), []) if group == "26.3-fabric" else []:
                if old not in text:
                    raise SystemExit(f"{rel}: no longer has {old!r}")
                text = text.replace(old, new)
            out[f"java/{NEW_DIR}/{rel}"] = convert(rel, text)
        for base in (common / "resources", root / "resources"):
            for f in sorted(base.rglob("*")):
                rel = str(f.relative_to(base))
                if f.is_file() and re.fullmatch(SHADERS, rel):
                    text = resource(rel, f.read_text(encoding="utf-8"), group)
                    if text is not None:
                        out["resources/" + rel.replace("apricityui", "almighty")] = text
        nodes[group] = out
    result: dict[str, bytes] = {}
    for path in sorted(set().union(*nodes.values())):
        same: dict[str, list[str]] = {}
        for group, files in nodes.items():
            if path in files:
                same.setdefault(files[path], []).append(group)
        for text, groups in same.items():
            result[f"{folder(groups)}/{path}"] = text.encode()
    return result


def folder(groups: list[str]) -> str:
    if len(groups) == len(TARGETS):
        return "all"
    for version in ("26.1", "26.3"):
        if {f"{version}-neoforge", f"{version}-fabric"} <= set(groups):
            groups = [g.replace("-neoforge", "") if g.startswith(version) else g for g in groups if g != f"{version}-fabric"]
    return "+".join(groups)


def main() -> None:
    args = [a for a in sys.argv[1:] if a != "--check"]
    if len(args) != 1:
        raise SystemExit(__doc__)
    upstream = Path(args[0])
    head = upstream / ".git/HEAD"
    if head.exists():
        at = head.read_text().strip()
        if at.startswith("ref: "):
            at = (upstream / ".git" / at[5:]).read_text().strip()
        if at != COMMIT:
            raise SystemExit(f"{upstream} is not at {COMMIT}")
    files = generate(upstream)
    if lost := {(rel, old) for rel, all_ in WHERE_FOUND.items() for old, _ in all_} - MET:
        raise SystemExit(f"no longer anywhere upstream: {sorted(lost)}")
    # Only what this script writes: <versions>/java and <versions>/resources. The rest of web/ is not its business.
    there = [p for kind in ("java", "resources") for p in OUT.glob(f"*/{kind}/**/*") if p.is_file()]
    ours = {str(p.relative_to(OUT)) for p in there if b"Written for Almighty" in p.read_bytes()}
    if clash := ours & files.keys():
        raise SystemExit(f"both ours and upstream's: {sorted(clash)}")
    present = {str(p.relative_to(OUT)) for p in there} - ours
    if "--check" in sys.argv:
        stale = sorted(present - files.keys()) + [p for p, b in files.items() if not (OUT / p).exists() or (OUT / p).read_bytes() != b]
        if stale:
            raise SystemExit("not what this script writes: " + ", ".join(stale))
    else:
        for p in present - files.keys():
            (OUT / p).unlink()
        for p, b in files.items():
            (OUT / p).parent.mkdir(parents=True, exist_ok=True)
            if not (OUT / p).exists() or (OUT / p).read_bytes() != b:
                (OUT / p).write_bytes(b)
        for d in sorted({d for p in present - files.keys() for d in (OUT / p).parents if OUT in d.parents}, reverse=True):
            if d.is_dir() and not any(d.iterdir()):
                d.rmdir()
    print(f"{len(files)} files, {sum(b.count(bytes([10])) for b in files.values())} lines")


if __name__ == "__main__":
    main()
