package ua.zentix.almighty.client.page;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.client.page.Sheet.Place;
import ua.zentix.almighty.web.canvas.CanvasPixels;
import ua.zentix.almighty.web.client.Client;
import ua.zentix.almighty.web.element.AbstractText;
import ua.zentix.almighty.web.element.Body;
import ua.zentix.almighty.web.element.Canvas;
import ua.zentix.almighty.web.element.Div;
import ua.zentix.almighty.web.element.Head;
import ua.zentix.almighty.web.element.Html;
import ua.zentix.almighty.web.element.Img;
import ua.zentix.almighty.web.element.Input;
import ua.zentix.almighty.web.element.ItemElement;
import ua.zentix.almighty.web.element.Model;
import ua.zentix.almighty.web.element.Option;
import ua.zentix.almighty.web.element.Path;
import ua.zentix.almighty.web.element.Pre;
import ua.zentix.almighty.web.element.Select;
import ua.zentix.almighty.web.element.Span;
import ua.zentix.almighty.web.element.Sprite;
import ua.zentix.almighty.web.element.Svg;
import ua.zentix.almighty.web.element.TextArea;
import ua.zentix.almighty.web.element.Texture;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Window;
import ua.zentix.almighty.web.layout.LayoutClock;
import ua.zentix.almighty.web.layout.Owner;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.parser.CSS;
import ua.zentix.almighty.web.parser.HTML;
import ua.zentix.almighty.web.parser.Selector;
import ua.zentix.almighty.web.platform.ClientService;
import ua.zentix.almighty.web.platform.ItemRenderService;
import ua.zentix.almighty.web.platform.RenderService;
import ua.zentix.almighty.web.platform.ResourceService;
import ua.zentix.almighty.web.model.ModelRenderService;
import ua.zentix.almighty.web.render.Base;
import ua.zentix.almighty.web.render.Drawer;
import ua.zentix.almighty.web.render.GuiItemDepths;
import ua.zentix.almighty.web.render.PageGuard;
import ua.zentix.almighty.web.resource.async.image.ImageAsyncHandler;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.style.Animation;
import ua.zentix.almighty.web.task.AbstractAsyncHandler;
import ua.zentix.almighty.web.task.FrameScheduler;
import ua.zentix.almighty.web.task.MouseMoveEngine;
import ua.zentix.almighty.web.world.WorldWindow;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Every program's page on this client, and the engine that draws them ({@code web/}): started with the first page, given its
 * ticks and frames, its pages drawn where they are shown. The loaders call {@link #tick}, {@link #hud} and {@link #world}.
 * Client thread.
 */
public final class Pages {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");
    /**
     * A blank page over the whole window, in which a pixel is half the game's GUI pixel: it grows with the player's GUI scale,
     * and is never under 640 x 480, for the game keeps 320 x 240. What a program writes goes in by its records.
     */
    private static final String FLAT = "program.html";
    private static final String BLANK = "<!doctype html><html><head><meta name=\"aui-viewport\" content=\"%s,user-scalable=no\"></head><body></body></html>";

    private static final List<Sheet> SHOWN = new ArrayList<>();
    /** Every page that has a document, shown or not: a hidden one changes and is laid out as well. */
    private static final List<Sheet> LIVE = new ArrayList<>();
    private static boolean started;
    private static @Nullable Size size;

    private Pages() {}

    // ---- the engine

    private static void start() {
        if (started) return;
        started = true;
        AuiServices.setClient(ClientService.INSTANCE);
        AuiServices.setResources(ResourceService.INSTANCE);
        AuiServices.setRender(RenderService.INSTANCE);
        AuiServices.setItems(ItemRenderService.INSTANCE);
        AuiServices.setModels(ModelRenderService.INSTANCE);
        Map<String, Function<Document, Element>> kinds = Map.ofEntries(Map.entry(Body.TAG_NAME, Body::new), Map.entry(Canvas.TAG_NAME, Canvas::new),
                Map.entry(Div.TAG_NAME, Div::new), Map.entry(Head.TAG_NAME, Head::new), Map.entry(Html.TAG_NAME, Html::new), Map.entry(Img.TAG_NAME, Img::new),
                Map.entry(Input.TAG_NAME, Input::new), Map.entry(ItemElement.TAG_NAME, ItemElement::new), Map.entry(Model.TAG_NAME, Model::new),
                Map.entry(Option.TAG_NAME, Option::new), Map.entry(Path.TAG_NAME, Path::new), Map.entry(Pre.TAG_NAME, Pre::new), Map.entry(Select.TAG_NAME, Select::new),
                Map.entry(Span.TAG_NAME, Span::new), Map.entry(Sprite.TAG_NAME, Sprite::new), Map.entry(Svg.TAG_NAME, Svg::new),
                Map.entry(TextArea.TAG_NAME, TextArea::new), Map.entry(Texture.TAG_NAME, Texture::new));
        kinds.forEach((tag, make) -> Element.register(tag, (document, name) -> make.apply(document)));
        ItemElement.read = Pages::item;
        LayoutClock.late = document -> {
            for (Sheet p : LIVE) if (same(p, document)) p.fault("timeout: the page held the game too long: nest fewer flex boxes, show and change fewer elements");
        };
        PageGuard.fault = Pages::fault;
        HTML.putTemple(FLAT, BLANK.formatted("mode=gui,zoom=0.5"));
    }

    private static ItemStack item(String text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return ItemStack.EMPTY;
        try {
            var read = new ItemParser(mc.level.registryAccess()).parse(new StringReader(text));
            return new ItemStack(read.item(), 1, read.components());
        } catch (CommandSyntaxException | RuntimeException unknown) {
            return ItemStack.EMPTY;
        }
    }

    /** A new document, as wide as the window, or of this fixed size. */
    static Document document(@Nullable String path) {
        start();
        Document d = Document.create(path == null ? FLAT : path);
        d.setReloadPersistent(true);
        d.setManuallyRendered(true);
        return d;
    }

    static WorldWindow worldWindow(float width, float height) {
        start();
        int w = (int) Math.clamp(width, 1, 4096), h = (int) Math.clamp(height, 1, 4096);
        String path = "program-" + w + "x" + h + ".html";
        HTML.putTemple(path, BLANK.formatted("mode=fixed,width=" + w + ",height=" + h));
        WorldWindow window = new WorldWindow(path, Vec3.ZERO, 64);
        window.setDepthTest(true);
        return window;
    }

    static void live(Sheet page) {
        LIVE.add(page);
    }

    /** The page is closed: what it had goes now. */
    static void gone(Sheet page) {
        LIVE.remove(page);
        if (page.document() != null) {
            Animation.forget(page.document());
            CanvasPixels.forget(page.document(), LIVE.isEmpty());
        }
        if (!LIVE.isEmpty() || !started) return;
        AbstractAsyncHandler.clearAllAndBumpGeneration();
        CSS.clearCompiledStylesheets();
        Selector.clearCompiledCache();
    }

    /** A file under {@code media/} is another now: styles name it by its address, which they keep; an {@code <img>} looks by itself. */
    public static void mediaChanged() {
        for (Sheet p : LIVE) {
            if (p.document() == null) continue;
            for (Element e : p.document().getElements()) {
                forget(e);
                e.getRenderChildren().forEach(Pages::forget);
            }
            p.document().markDirty(Drawer.REPAINT);
        }
    }

    private static void forget(Element e) {
        e.getRenderer().background.clear();
        e.getRenderer().maskLayers.clear();
    }

    // ---- places

    static void show(Sheet page, Place to) {
        Place was = page.place;
        page.place = to;
        Minecraft mc = Minecraft.getInstance();
        if (was == Place.HIDDEN && to != Place.HIDDEN) SHOWN.add(page);
        if (was != Place.HIDDEN && to == Place.HIDDEN) SHOWN.remove(page);
        if (page.world != null) {
            WorldWindow.windows.remove(page.world);
            if (to == Place.WORLD) WorldWindow.windows.add(page.world);
        }
        if (page.document() != null) {
            page.document().setManuallyRendered(to != Place.WINDOW);
            // Hidden, it is what it was: it may come back.
            if (to != Place.HIDDEN) page.document().window(to == Place.WINDOW);
        }
        if (to == Place.WINDOW) {
            if (!(ClientMc.screen(mc) instanceof PageScreen s && s.page == page)) ClientMc.setScreen(mc, new PageScreen(page));
            resized(page);
        } else if (ClientMc.screen(mc) instanceof PageScreen s && s.page == page) {
            ClientMc.closeScreen(mc);
        }
    }

    /** The player closed it, or another screen took its place: hidden. The program hears {@code close} from its host. */
    static void closed(PageScreen screen) {
        Sheet page = screen.page;
        if (page.place != Place.WINDOW) return;
        page.place = Place.HIDDEN;
        SHOWN.remove(page);
        if (page.document() != null) {
            page.document().clearFocus();
            page.document().setManuallyRendered(true);
        }
    }

    // ---- the game's ticks and frames

    public static void tick() {
        Sounds.tick();
        //? if <26.1
        if (SHOWN.isEmpty()) ua.zentix.almighty.web.render.PageTarget.free();
        if (LIVE.isEmpty()) return;
        try {
            var w = Minecraft.getInstance().getWindow();
            Size now = new Size(w.getWidth() + w.getGuiScale() * 1e-3, w.getHeight());
            if (!now.equals(size)) {
                size = now;
                for (Document d : Document.getAll()) if (!d.isDisposed()) d.applyViewport(true);
                Window.window.fireResizeEvent();
                SHOWN.forEach(Pages::resized);
            }
            FrameScheduler.tick();
            ImageAsyncHandler.sweep();
        } catch (RuntimeException | StackOverflowError | OutOfMemoryError | LinkageError | AssertionError e) {
            fault(null, e);
        }
        // Between frames: a program found at fault while its page was drawn ends here.
        for (Sheet p : List.copyOf(LIVE)) p.settle();
    }

    private static void resized(Sheet page) {
        if (page.document() == null) return;
        Size view = page.document().getViewportSize();
        page.tell(Map.of("type", "resize", "width", view.width(), "height", view.height()));
    }

    /** Whether they are on one program's account: what it measures with is in no sheet. */
    private static boolean same(Sheet page, Document document) {
        return page.document() != null && Owner.same(page.document(), document);
    }

    /** What the engine throws ends that page's program, not the game. */
    private static void fault(@Nullable Document document, Throwable e) {
        LOG.warn("Almighty: a program's page could not be shown", e);
        for (Sheet p : List.copyOf(LIVE)) if (document == null || same(p, document)) p.fault("error: its page could not be shown: " + e);
    }

    /** The pages over the game's picture. Under a program's window they are drawn with it. */
    //? if >=26.1 {
    /*public static void hud(GuiGraphicsExtractor g) {
    *///?} else
    public static void hud(GuiGraphics g) {
        if (SHOWN.isEmpty()) return;
        moved(null);
        if (!(ClientMc.screen(Minecraft.getInstance()) instanceof PageScreen)) draw(g, null);
    }

    //? if >=26.1 {
    /*static void window(GuiGraphicsExtractor g, PageScreen screen) {
    *///?} else
    static void window(GuiGraphics g, PageScreen screen) {
        moved(screen.page.document());
        draw(g, screen.page);
    }

    /** The pointer may have moved. Each page that hears of it is guarded by itself; what is left is the open window's. */
    private static void moved(@Nullable Document window) {
        PageGuard.run(window, () -> MouseMoveEngine.poll(Client::getMousePosition));
    }

    //? if >=26.1 {
    /*private static void draw(GuiGraphicsExtractor g, @Nullable Sheet window) {
    *///?} else
    private static void draw(GuiGraphics g, @Nullable Sheet window) {
        List<Document> back = new ArrayList<>();
        for (Sheet p : SHOWN) if (p.place == Place.HUD) {
            back.add(p.document());
            p.drawn();
        }
        if (window != null && window.document() != null) {
            back.add(window.document());
            window.drawn();
        }
        if (back.isEmpty()) return;
        //? if >=26.1 {
        /*// Recorded here and drawn with the rest of the interface, as one picture (PageGuard holds what a page throws there).
        var picture = new ua.zentix.almighty.web.client.gui.pip.ApricityUiPipRenderState(g.guiWidth(), g.guiHeight(), null, back);
        //? if neoforge {
        g.submitPictureInPictureRenderState(picture);
        //?} else
        g.guiRenderState.addPicturesInPictureState(picture);
        *///?} else {
        g.flush();
        var own = ua.zentix.almighty.web.render.PageTarget.open(false);
        try {
            for (int i = 0; i < back.size(); i++) {
                Document page = back.get(i);
                float z = i * GuiItemDepths.FLAT_DOCUMENT_LAYER_STEP;
                PageGuard.run(page, () -> Base.drawOverlayDocument(g.pose(), page, z));
            }
        } finally {
            own.close();
        }
        //?}
    }

    /** The pages standing in the world, drawn as the level's last thing. {@code view}: the camera's turn, which {@code pose} lacks. */
    public static void world(PoseStack pose, Matrix4f view, Matrix4f projection) {
        if (WorldWindow.windows.isEmpty()) return;
        //? if >=26.1 {
        /*float partial = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
        *///?} else
        float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
        //? if >=26.1 && <26.3 {
        /*// What the engine draws through its own passes takes the level's projection, which is put back after.
        var before = com.mojang.blaze3d.systems.RenderSystem.getProjectionMatrixBuffer();
        var kind = com.mojang.blaze3d.systems.RenderSystem.getProjectionType();
        RenderService.INSTANCE.setProjectionMatrix(new Matrix4f(projection));
        *///?}
        for (Sheet p : SHOWN) if (p.world != null) p.drawn();
        //? if <26.1 {
        // Under a shader pack a page in the world has to go through the game's own target to be seen; its corners do not clip there.
        var own = new ArrayList<ua.zentix.almighty.web.spi.AuiRenderService.RenderStateScope>(1);
        boolean through = ua.zentix.almighty.compat.Compat.shaderPack();
        // The first that is in sight opens the target: it costs two copies of the world's depth.
        WorldWindow.drawing = () -> {
            if (!through && own.isEmpty()) own.add(ua.zentix.almighty.web.render.PageTarget.open(true));
        };
        try {
        //?}
        for (WorldWindow w : List.copyOf(WorldWindow.windows)) PageGuard.run(w.document, () -> w.render(pose, view, projection, partial));
        //? if <26.1 {
        } finally {
            WorldWindow.drawing = () -> { };
            own.forEach(ua.zentix.almighty.web.spi.AuiRenderService.RenderStateScope::close);
        }
        //?}
        //? if >=26.1 && <26.3
        /*com.mojang.blaze3d.systems.RenderSystem.setProjectionMatrix(before, kind);*/
    }

    // ---- the pointer

    /** The item under the pointer in this window, for its tooltip: an {@code <item>}, or the slot around one. */
    static ItemStack itemAt(Sheet page, double x, double y) {
        Document d = page.document();
        if (d == null) return ItemStack.EMPTY;
        ItemStack[] found = {ItemStack.EMPTY};
        PageGuard.run(d, () -> {
            Element at = d.hitTestIfComplete(d.screenToDocumentPosition(new Position(x, y)));
            if (at instanceof ItemElement i) found[0] = i.stack();
            else if (at != null) for (Element c : at.children) if (c instanceof ItemElement i) found[0] = i.stack();
        });
        return found[0];
    }

    static boolean hearsPointer(WorldWindow w) {
        for (Sheet p : SHOWN) if (p.world == w) return p.hearsPointer();
        return false;
    }

    /** Whether a page's field takes letters now. */
    static boolean typing(Sheet page) {
        return page.document() != null && page.document().getFocusedElement() instanceof AbstractText t && t.canEditText();
    }
}
