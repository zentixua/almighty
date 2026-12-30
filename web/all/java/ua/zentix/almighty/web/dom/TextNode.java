/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.dom;

import java.util.Objects;

import ua.zentix.almighty.web.layout.LayoutInvalidation;
import ua.zentix.almighty.web.render.Drawer;
import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;
import ua.zentix.almighty.web.init.Node;

public class TextNode extends Node {
    private String data;

    public TextNode(Document document, String data) {
        super(document);
        this.data = data == null ? "" : data;
    }

    public String getData() {
        return data;
    }

    public void setData(String value) {
        setTextContent(value);
    }

    @Override
    public short getNodeType() {
        return TEXT_NODE;
    }

    @Override
    public String getNodeName() {
        return "#text";
    }

    @Override
    public String getNodeValue() {
        return data;
    }

    @Override
    public String getTextContent() {
        return data;
    }

    @Override
    public void setTextContent(String value) {
        String normalized = value == null ? "" : value;
        String oldValue = data;
        data = normalized;
        if (parentNode instanceof Element parentElement) {
            LayoutInvalidation.textCachesChanged(parentElement);
            if (document != null) {
                document.markDirty(parentElement, Drawer.RELAYOUT | Drawer.REPAINT);
            }
        }

        if (document != null) {
            document.bumpSelectionCache();
        }
        if (document != null && !Objects.equals(oldValue, normalized)) {
            document.queueMutation(Document.MutationRecord.characterData(this, oldValue));
        }
    }

    public void replaceData(int offset, int count, String replacement) {
        int len = data.length();
        int start = Math.max(0, Math.min(offset, len));
        int end = Math.max(start, Math.min(start + Math.max(0, count), len));
        String next = data.substring(0, start) + (replacement == null ? "" : replacement) + data.substring(end);
        setTextContent(next);
    }

    public TextNode splitText(int offset) {
        int len = data.length();
        int split = Math.max(0, Math.min(offset, len));
        String head = data.substring(0, split);
        String tail = data.substring(split);
        setTextContent(head);
        TextNode tailNode = new TextNode(document, tail);
        if (parentNode != null) {
            parentNode.insertBefore(tailNode, getNextSibling());
        }
        return tailNode;
    }

    @Override
    public String toString() {
        return data;
    }
}
