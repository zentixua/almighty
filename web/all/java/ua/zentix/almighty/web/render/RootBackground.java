package ua.zentix.almighty.web.render;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.parser.Color;
import ua.zentix.almighty.web.style.Background;

/**
 * As in a browser, the root's background covers the whole page, whatever its box; where it has none, the body's does
 * (CSS Backgrounds 3, 2.11.2). Written for Almighty.
 */
final class RootBackground {
    private RootBackground() {}

    static boolean isRoot(Element e) {
        return e.document != null && (e == e.document.documentElement || e == e.document.body);
    }

    /** Whose background the whole page has, or null. */
    static Element of(Document page) {
        return has(page.documentElement) ? page.documentElement : has(page.body) ? page.body : null;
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
