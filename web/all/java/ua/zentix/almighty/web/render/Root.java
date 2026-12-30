package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.parser.Color;
import ua.zentix.almighty.web.style.Background;
import ua.zentix.almighty.web.style.Style;

/**
 * The html and the body of a page that is a window ({@link Document#window}): as high as it, and the background of the first that has
 * one is the whole page's, whatever its box (CSS Backgrounds 3, 2.11.2). Over the game and in the world they are boxes like any other,
 * for there the rest of the page is to be seen through. Written for Almighty.
 */
public final class Root {
    private Root() {}

    static boolean is(Element e) {
        return e.document != null && (e == e.document.documentElement || e == e.document.body);
    }

    /** Before the page's rules, which win. */
    public static void present(Element e, Style style) {
        if (is(e) && e.document.window) style.update("height", "100%");
    }

    /** Whose background the whole page has, or null. */
    static Element background(Document page) {
        return !page.window ? null : has(page.documentElement) ? page.documentElement : has(page.body) ? page.body : null;
    }

    private static boolean has(Element e) {
        if (e == null) return false;
        Background b = Background.of(e);
        return shows(b.color) || b.getLayers().stream().anyMatch(l -> l.gradient != null || !"unset".equals(l.imagePath));
    }

    static boolean shows(String color) {
        return color != null && !"unset".equals(color) && new Color(color).getValue() >>> 24 != 0;
    }
}
