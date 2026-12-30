/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior.richtext;

import ua.zentix.almighty.web.dom.TextNode;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;

import java.util.List;

public class TreeWalkerBridge {
    public static final int SHOW_ALL = 0xFFFFFFFF;
    public static final int SHOW_TEXT = 4;

    private final List<TextNode> nodes;
    private int index = -1;

    public TreeWalkerBridge(Element root, int whatToShow) {
        this.nodes = RangeBridge.collectTextNodes(root, whatToShow);
    }

    public Node nextNode() {
        index++;
        return index < nodes.size() ? nodes.get(index) : null;
    }

    public Node getCurrentNode() {
        return index >= 0 && index < nodes.size() ? nodes.get(index) : null;
    }

    public String getNodeValue() {
        Node current = getCurrentNode();
        return current == null ? null : current.getNodeValue();
    }
}
