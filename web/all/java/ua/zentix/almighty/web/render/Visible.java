package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.dom.CommentNode;
import ua.zentix.almighty.web.element.AbstractText;
import ua.zentix.almighty.web.element.Canvas;
import ua.zentix.almighty.web.element.Img;
import ua.zentix.almighty.web.element.ItemElement;
import ua.zentix.almighty.web.element.Model;
import ua.zentix.almighty.web.element.Select;
import ua.zentix.almighty.web.element.Sprite;
import ua.zentix.almighty.web.element.Svg;
import ua.zentix.almighty.web.element.Texture;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.layout.Box;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.resource.async.image.ImageAsyncHandler;
import ua.zentix.almighty.web.style.Background;
import ua.zentix.almighty.web.style.Style;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;

/**
 * What of a page can be seen. Written for Almighty: a window that shows nothing would hold the player's mouse and keys for
 * nothing. It goes by the boxes and the clips the painting goes by, and doubts in favour of the page: a word in the colour
 * of what is behind it counts as seen.
 */
public final class Visible {
    private double left = Double.MAX_VALUE, top = Double.MAX_VALUE, right = -Double.MAX_VALUE, bottom = -Double.MAX_VALUE;
    private final boolean any;

    private Visible(boolean any) {
        this.any = any;
    }

    /** Whether anything of the page can be seen: it stops at the first. */
    public static boolean any(Document page) {
        return look(page, true).seen();
    }

    /** The size of the part of the page's area in which something can be seen, nothing: 0 x 0. */
    public static Size size(Document page) {
        Visible v = look(page, false);
        return v.seen() ? new Size(v.right - v.left, v.bottom - v.top) : Size.ZERO;
    }

    private static Visible look(Document page, boolean any) {
        Visible v = new Visible(any);
        Size view = page.getViewportSize();
        v.walk(page.documentElement, new double[]{0, 0, view.width(), view.height()});
        return v;
    }

    private boolean seen() {
        return right > left;
    }

    private void walk(Element e, double[] clip) {
        Style style = e.getComputedStyle();
        if ("none".equals(style.display) || Size.resolveLength(style.opacity, 1, 1) <= 0) return;
        double[] here = null;
        if (e.isVisible && paints(e, style)) {
            // The root's and the body's background is the whole page's.
            here = RootBackground.isRoot(e) && RootBackground.of(e.document) != null ? clip : meet(e, clip);
            if (here[2] > here[0] && here[3] > here[1]) {
                left = Math.min(left, here[0]);
                top = Math.min(top, here[1]);
                right = Math.max(right, here[2]);
                bottom = Math.max(bottom, here[3]);
            }
        }
        if (any && seen()) return;
        if (style.clipsOverflow() && !RootBackground.isRoot(e)) {
            clip = here != null ? here : meet(e, clip);
            if (clip[2] <= clip[0] || clip[3] <= clip[1]) return;
        }
        for (Element c : e.getRenderChildren()) {
            walk(c, clip);
            if (any && seen()) return;
        }
    }

    private static double[] meet(Element e, double[] clip) {
        var r = e.getBoundingClientRect();
        return new double[]{Math.max(clip[0], r.left), Math.max(clip[1], r.top), Math.min(clip[2], r.right), Math.min(clip[3], r.bottom)};
    }

    /** Whether there is anything to it but its box. */
    private static boolean paints(Element e, Style style) {
        boolean own = switch (e) {
            case Img i -> i.getNaturalWidth() > 0;
            case ItemElement i -> !i.stack().isEmpty();
            case Model m -> m.getPreview() != null;
            case Svg s -> true;
            case Canvas c -> drawn(c);
            default -> e instanceof AbstractText || e instanceof Select || e instanceof Sprite || e instanceof Texture;
        };
        if (own) return true;
        Background b = Background.of(e);
        if (RootBackground.shows(b.color)) return true;
        for (Background.Layer l : b.getLayers()) {
            if (l.gradient != null || !"unset".equals(l.imagePath) && ImageAsyncHandler.INSTANCE.request(l.imagePath, e, false).texture() != null) return true;
        }
        Box box = Box.of(e);
        if (box.getBorderHorizontal() + box.getBorderVertical() > 0 || !box.shadows.isEmpty()) return true;
        if (!"unset".equals(style.color) && !RootBackground.shows(style.color)) return false;
        for (Node n : e.getChildNodes()) if (!(n instanceof Element) && !(n instanceof CommentNode) && !n.getTextContent().isBlank()) return true;
        return !e.innerText.isBlank();
    }

    /** Whether a program has left anything on it: a blank one is as good as none. */
    private static boolean drawn(Canvas c) {
        BufferedImage s = c.getSurface();
        for (int pixel : ((DataBufferInt) s.getRaster().getDataBuffer()).getData()) if (pixel >>> 24 != 0) return true;
        return false;
    }
}
