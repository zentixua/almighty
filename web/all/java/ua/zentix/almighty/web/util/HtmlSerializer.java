/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.util;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

import ua.zentix.almighty.web.dom.CommentNode;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;
import ua.zentix.almighty.web.dom.TextNode;

public final class HtmlSerializer {
    private static final Set<String> VOID_ELEMENTS = Set.of(
            "area", "base", "br", "col", "embed", "hr", "img", "input",
            "link", "meta", "param", "source", "track", "wbr"
    );

    public static String serializeNode(Node node) {
        if (node == null) return "";
        if (node instanceof TextNode textNode) {
            return escapeHtml(textNode.getTextContent());
        }
        if (node instanceof CommentNode commentNode) {
            return "<!--" + escapeHtml(commentNode.getTextContent()) + "-->";
        }
        if (!(node instanceof Element element)) {
            return "";
        }
        return serializeHtml(element);
    }

    public static String serializeHtml(Element element) {
        if (element == null) return "";
        StringBuilder builder = new StringBuilder();
        builder.append('<').append(element.tagName.toLowerCase(Locale.ROOT));
        for (Map.Entry<String, String> entry : element.getAttributes().entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) continue;
            builder.append(' ').append(key);
            String value = entry.getValue();
            if (value != null && !value.isEmpty()) {
                builder.append("=\"").append(escapeHtml(value)).append('"');
            }
        }
        builder.append('>');
        String tagName = element.tagName.toLowerCase(Locale.ROOT);
        if (VOID_ELEMENTS.contains(tagName)) return builder.toString();
        if (!element.childNodes.isEmpty()) {
            for (Node child : element.childNodes) {
                builder.append(serializeNode(child));
            }
        } else if (!element.innerText.isEmpty()) {
            builder.append(escapeHtml(element.innerText));
        }
        builder.append("</").append(tagName).append('>');
        return builder.toString();
    }

    public static String escapeHtml(String value) {
        if (value == null || value.isEmpty()) return "";
        return value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
