/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.dom;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Node;
import java.util.ArrayList;

public class DocumentFragment extends Node {
    public static final short DOCUMENT_FRAGMENT_NODE = 11;

    public DocumentFragment(Document document) {
        super(document);
    }

    @Override
    public short getNodeType() {
        return DOCUMENT_FRAGMENT_NODE;
    }

    @Override
    public String getNodeName() {
        return "#document-fragment";
    }

    @Override
    public String getTextContent() {
        StringBuilder builder = new StringBuilder();
        for (Node child : childNodes) {
            if (child == null) continue;
            String text = child.getTextContent();
            if (text != null) builder.append(text);
        }
        return builder.toString();
    }

    @Override
    public void setTextContent(String value) {
        for (Node child : new ArrayList<>(childNodes)) {
            removeChild(child);
        }
        if (value == null || value.isEmpty()) return;
        appendChild(new TextNode(document, value));
    }
}
