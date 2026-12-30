/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

import com.mojang.blaze3d.platform.NativeImage;
import ua.zentix.almighty.web.ApricityUI;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.spi.TextureKey;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphMetrics;
import java.awt.font.GlyphVector;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class GlyphCache {
    static final FontRenderContext FRC = new FontRenderContext((AffineTransform) null, true, true);

    private static final int ATLAS_SIZE = clampInt(
            Integer.getInteger("almighty.fontRaster.atlasSize", 4096), 512, 8192);

    private static final int MAX_PAGES = 2;

    private static final int CELL_GAP = 1;

    private static final int CACHE_LIMIT = 16384;

    private static final int RASTER_BUDGET_PER_FRAME = 400;
    private static final long BUDGET_WINDOW_NANOS = 4_000_000L;
    private static final Color WHITE = new Color(255, 255, 255, 255);

    private static final Object LOCK = new Object();
    private static final Map<Key, Glyph> CACHE = new LinkedHashMap<>(1024, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Key, Glyph> eldest) {
            if (size() <= CACHE_LIMIT) return false;
            Glyph evicted = eldest.getValue();
            if (evicted != null) evicted.release();
            return true;
        }
    };
    private static final List<Page> PAGES = new ArrayList<>();
    private static int rasterBudget = RASTER_BUDGET_PER_FRAME;
    private static long budgetWindowStart = System.nanoTime();

    private static NativeImage whiteTilePixels;
    private static TextureKey whiteTileLocation;
    private static int clock;

    public static void beginFrame() {
        synchronized (LOCK) {
            rasterBudget = RASTER_BUDGET_PER_FRAME;
            budgetWindowStart = System.nanoTime();
        }
    }

    private static boolean claimRasterBudget() {
        long now = System.nanoTime();
        if (now - budgetWindowStart >= BUDGET_WINDOW_NANOS) {
            budgetWindowStart = now;
            rasterBudget = RASTER_BUDGET_PER_FRAME;
        }
        if (rasterBudget <= 0) return false;
        rasterBudget--;
        return true;
    }

    public static Glyph entry(Font font, int codePoint, int pad) {
        if (font == null) return null;
        int safePad = Math.max(0, pad);
        Key key = new Key(font, codePoint, safePad);
        Glyph entry;
        synchronized (LOCK) {
            entry = CACHE.get(key);
            if (entry == null) {
                entry = measure(font, codePoint, safePad);
                CACHE.put(key, entry);
            }
        }
        if (entry != null && !entry.pixels && entry.hasInk) {
            rasterize(font, codePoint, entry);
        }
        return entry;
    }

    public static TextureKey whiteTile() {
        if (whiteTileLocation != null) return whiteTileLocation;
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, 1, 1, true);

        AuiServices.render().setImagePixel(image, 0, 0, 0xFFFFFFFF);
        Object texture = AuiServices.render().createDynamicTexture("almighty:font/deco-white", image, true);
        TextureKey location = TextureKey.of("font/deco-white");
        AuiServices.render().registerTexture(texture, AuiServices.resources().textureLocation(location));

        whiteTilePixels = image;
        whiteTileLocation = location;
        return location;
    }

    public static int[] storageState() {
        synchronized (LOCK) {
            int used = 0;
            boolean exhausted = PAGES.size() >= MAX_PAGES;
            for (Page page : PAGES) {
                used = Math.max(used, page.usedPercent());
                if (!page.isFull()) exhausted = false;
            }
            return new int[]{PAGES.size(), used, exhausted ? 1 : 0};
        }
    }

    public static int cachedGlyphs() {
        synchronized (LOCK) {
            return CACHE.size();
        }
    }

    /**
     * Drops glyphs built from a font instance that was just replaced (e.g. a web font re-registered
     * under the same family). Everything else stays cached: a newly decoded font is a new instance,
     * so its glyphs are missed naturally and no global reset is needed.
     *
     * @return number of removed cache entries
     */
    public static int evictFont(Font font) {
        if (font == null) return 0;
        synchronized (LOCK) {
            int removed = 0;
            Iterator<Map.Entry<Key, Glyph>> iterator = CACHE.entrySet().iterator();
            while (iterator.hasNext()) {
                Map.Entry<Key, Glyph> candidate = iterator.next();
                Key key = candidate.getKey();
                if (key == null || key.font() == null || !key.font().equals(font)) continue;
                Glyph entry = candidate.getValue();
                if (entry != null) entry.release();
                iterator.remove();
                removed++;
            }
            return removed;
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            for (Glyph entry : CACHE.values()) {
                if (entry != null) entry.release();
            }
            CACHE.clear();
            for (Page page : PAGES) page.close();
            PAGES.clear();
            if (whiteTilePixels != null) {
                if (whiteTileLocation != null) {
                    try {
                        AuiServices.render().releaseTexture(AuiServices.resources().textureLocation(whiteTileLocation));
                    } catch (RuntimeException ignored) {
                    }
                }
                try {
                    whiteTilePixels.close();
                } catch (RuntimeException ignored) {
                }
                whiteTilePixels = null;
                whiteTileLocation = null;
            }
        }
    }

    private static Glyph measure(Font font, int codePoint, int pad) {
        String glyph = new String(Character.toChars(codePoint));
        GlyphVector vector = font.createGlyphVector(FRC, glyph);
        float advance = 0f;
        for (int i = 0; i < vector.getNumGlyphs(); i++) {
            GlyphMetrics metrics = vector.getGlyphMetrics(i);
            if (metrics != null) advance += metrics.getAdvanceX();
        }

        Rectangle bounds = vector.getPixelBounds(FRC, 0f, 0f);
        boolean hasInk = bounds.width > 0 && bounds.height > 0;
        return new Glyph(advance, bounds.x, bounds.y, Math.max(0, bounds.width), Math.max(0, bounds.height), hasInk, pad);
    }

    private static void rasterize(Font font, int codePoint, Glyph entry) {
        synchronized (LOCK) {
            if (!claimRasterBudget()) return;
        }
        long startNs = System.nanoTime();
        try {
            int width = ua.zentix.almighty.web.resource.Pictures.side(entry.inkW + entry.pad * 2);
            int height = ua.zentix.almighty.web.resource.Pictures.side(entry.inkH + entry.pad * 2);
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = image.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.setComposite(AlphaComposite.Clear);
                g.fillRect(0, 0, width, height);
                g.setComposite(AlphaComposite.SrcOver);
                g.setColor(WHITE);
                GlyphVector vector = font.createGlyphVector(FRC, new String(Character.toChars(codePoint)));
                float originX = entry.pad - entry.inkX;
                float originY = entry.pad - entry.inkY;
                if (entry.pad > 0) {

                    g.setStroke(new BasicStroke(entry.pad * 2.0f,
                            BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                    for (int i = 0; i < vector.getNumGlyphs(); i++) {
                        g.draw(vector.getGlyphOutline(i, originX, originY));
                    }
                }
                g.drawGlyphVector(vector, originX, originY);
            } finally {
                g.dispose();
            }

            int[] argb = readPixels(image);
            int[] abgr = new int[argb.length];
            for (int i = 0; i < argb.length; i++) {
                abgr[i] = argbToAbgr(argb[i]);
            }
            upload(width, height, abgr, entry);
        } catch (RuntimeException exception) {
            ApricityUI.LOGGER.warn("[AUI Font] glyph raster failed cp=U+{}",
                    Integer.toHexString(codePoint), exception);
        } finally {
            RenderBatchStats.recordRaster(System.nanoTime() - startNs);
        }
    }

    private static void upload(int width, int height, int[] abgr, Glyph entry) {
        Page page;
        int x = 0;
        int y = 0;
        synchronized (LOCK) {
            page = allocate(width + CELL_GAP, height + CELL_GAP);
            if (page != null) {
                x = page.cursorX;
                y = page.cursorY;
                AuiServices.render().writeImagePixels(page.pixels, x, y, width, height, abgr);
                page.cursorX += width + CELL_GAP;
                page.rowHeight = Math.max(page.rowHeight, height + CELL_GAP);
            }
        }
        if (page == null) {
            uploadStandalone(width, height, abgr, entry);
            return;
        }
        AuiServices.render().uploadTextureRegion(page.texture, page.pixels, x, y, width, height, true);
        entry.location = page.location;
        entry.texW = ATLAS_SIZE;
        entry.texH = ATLAS_SIZE;
        entry.regionX = x;
        entry.regionY = y;
        entry.imgW = width;
        entry.imgH = height;
        entry.pixels = true;
    }

    private static void uploadStandalone(int width, int height, int[] abgr, Glyph entry) {
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, width, height, true);
        try {
            AuiServices.render().writeImagePixels(image, 0, 0, width, height, abgr);
            String name = "almighty:font/glyph/" + Integer.toHexString(UUID.randomUUID().hashCode());
            Object texture = AuiServices.render().createDynamicTexture(name, image, true);
            if (texture == null) {
                image.close();
                return;
            }
            entry.location = TextureKey.of(name.substring("almighty:".length()));
            entry.standaloneTexture = texture;
            entry.texW = width;
            entry.texH = height;
            entry.regionX = 0;
            entry.regionY = 0;
            entry.imgW = width;
            entry.imgH = height;
            entry.pixels = true;
        } catch (RuntimeException exception) {
            image.close();
            entry.pixels = false;
        }
    }

    private static Page allocate(int width, int height) {
        for (Page page : PAGES) {
            if (page.allocate(width, height)) return page;
        }
        if (PAGES.size() < MAX_PAGES) {
            Page created = new Page(PAGES.size());
            PAGES.add(created);
            return created.allocate(width, height) ? created : null;
        }

        Page victim = PAGES.get(0);
        for (Page page : PAGES) {
            if (page.lastUsed < victim.lastUsed) victim = page;
        }
        evictPage(victim);
        victim.reset();
        return victim.allocate(width, height) ? victim : null;
    }

    private static void evictPage(Page victim) {
        Iterator<Map.Entry<Key, Glyph>> it = CACHE.entrySet().iterator();
        while (it.hasNext()) {
            Glyph entry = it.next().getValue();
            if (entry != null && victim.owns(entry)) {
                entry.release();
                it.remove();
            }
        }
    }

    private static int[] readPixels(BufferedImage image) {
        if (image.getRaster().getDataBuffer() instanceof DataBufferInt pixels) {
            return pixels.getData();
        }
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }

    private static int argbToAbgr(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return (a << 24) | (b << 16) | (g << 8) | r;
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public record Key(Font font, int codePoint, int pad) {
    }

    public static final class Glyph {
        final float advance;

        final int inkX;
        final int inkY;
        final int inkW;
        final int inkH;
        final boolean hasInk;

        final int pad;

        TextureKey location;
        int texW;
        int texH;
        int regionX;
        int regionY;
        int imgW;
        int imgH;
        boolean pixels;
        Object standaloneTexture;

        Glyph(float advance, int inkX, int inkY, int inkW, int inkH, boolean hasInk, int pad) {
            this.advance = advance;
            this.inkX = inkX;
            this.inkY = inkY;
            this.inkW = inkW;
            this.inkH = inkH;
            this.hasInk = hasInk;
            this.pad = pad;
        }

        public boolean drawable() {
            return pixels && hasInk && location != null;
        }

        public TextureKey location() {
            return location;
        }

        public int regionX() {
            return regionX;
        }

        public int regionY() {
            return regionY;
        }

        public int imageWidth() {
            return imgW;
        }

        public int imageHeight() {
            return imgH;
        }

        public int textureWidth() {
            return texW;
        }

        public int textureHeight() {
            return texH;
        }

        public float advance() {
            return advance;
        }

        public int inkLeft() {
            return inkX;
        }

        public int inkTop() {
            return inkY;
        }

        public int inkWidth() {
            return inkW;
        }

        public int inkHeight() {
            return inkH;
        }

        public int pad() {
            return pad;
        }

        void release() {
            if (standaloneTexture != null) {
                try {
                    AuiServices.render().closeTexture(standaloneTexture);
                } catch (RuntimeException ignored) {
                }
                standaloneTexture = null;
            }
            pixels = false;
        }
    }

    private static final class Page {
        final TextureKey location;
        final String name;
        NativeImage pixels;
        Object texture;
        int cursorX;
        int cursorY;
        int rowHeight;
        int lastUsed;

        Page(int index) {
            this.location = TextureKey.of("font/glyphs-" + index);
            this.name = "almighty:font/glyphs-" + index;
        }

        boolean allocate(int width, int height) {
            if (width > ATLAS_SIZE || height > ATLAS_SIZE) return false;
            if (cursorX + width > ATLAS_SIZE) {
                cursorX = 0;
                cursorY += rowHeight;
                rowHeight = 0;
            }
            if (cursorY + height > ATLAS_SIZE) return false;
            ensureTexture();
            if (texture == null) return false;
            lastUsed = ++clock;
            return true;
        }

        boolean isFull() {
            return cursorY + Math.max(rowHeight, 1) >= ATLAS_SIZE;
        }

        void reset() {
            cursorX = 0;
            cursorY = 0;
            rowHeight = 0;
        }

        int usedPercent() {
            long used = (long) cursorY * ATLAS_SIZE + cursorX;
            return (int) Math.min(100L, Math.round(100.0d * used / ((long) ATLAS_SIZE * ATLAS_SIZE)));
        }

        boolean owns(Glyph entry) {
            return entry != null && entry.pixels && entry.location == location
                    && entry.textureWidth() == ATLAS_SIZE && entry.standaloneTexture == null;
        }

        void ensureTexture() {
            if (texture != null) return;
            NativeImage image = new NativeImage(NativeImage.Format.RGBA, ATLAS_SIZE, ATLAS_SIZE, true);
            Object created = AuiServices.render().createDynamicTexture(name, image, true);
            if (created == null) {
                // Headless/test backends do not create GPU textures. Reusing the
                // failed page would allocate a fresh full-size image for every glyph.
                image.close();
                return;
            }
            pixels = image;
            texture = created;
            AuiServices.render().registerTexture(created, AuiServices.resources().textureLocation(location));
        }

        void close() {
            if (texture != null) {
                try {
                    AuiServices.render().releaseTexture(AuiServices.resources().textureLocation(location));
                } catch (RuntimeException ignored) {
                }
                texture = null;
            }
            // Headless backends return null from createDynamicTexture; the CPU image
            // still has to be freed even though there is no GPU texture to release.
            if (pixels != null) {
                pixels.close();
                pixels = null;
            }
        }
    }
}
