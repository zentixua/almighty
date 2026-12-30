/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior.richtext;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Node;

public class SelectionBridge {
    private final Document document;

    public SelectionBridge(Document document) {
        this.document = document;
    }

    private RichTextSelection selection() {
        return document == null ? null : document.getRichTextSelection();
    }

    public Node getAnchorNode() {
        RichTextSelection s = selection();
        if (s == null || !s.hasAnchor() || s.getAnchorUnit() == null) return null;
        return RichTextRange.fromUnitOffset(s.getAnchorUnit(), s.getAnchorOffset()).container();
    }

    public int getAnchorOffset() {
        RichTextSelection s = selection();
        if (s == null || !s.hasAnchor() || s.getAnchorUnit() == null) return 0;

        RichTextRange.RichTextEndpoint ep =
                RichTextRange.fromUnitOffset(s.getAnchorUnit(), s.getAnchorOffset());
        return ep == null ? 0 : ep.offset();
    }

    public Node getFocusNode() {
        RichTextSelection s = selection();
        if (s == null || !s.hasAnchor() || s.getEndUnit() == null) return null;
        return RichTextRange.fromUnitOffset(s.getEndUnit(), s.getEndOffset()).container();
    }

    public int getFocusOffset() {
        RichTextSelection s = selection();
        if (s == null || !s.hasAnchor() || s.getEndUnit() == null) return 0;
        RichTextRange.RichTextEndpoint ep =
                RichTextRange.fromUnitOffset(s.getEndUnit(), s.getEndOffset());
        return ep == null ? 0 : ep.offset();
    }

    public int getRangeCount() {
        RichTextSelection s = selection();

        return s != null && s.hasAnchor() ? 1 : 0;
    }

    public RangeBridge getRangeAt(int index) {
        RichTextSelection s = selection();
        if (s == null || !s.hasAnchor() || index != 0 || s.getAnchorUnit() == null) return null;
        return RangeBridge.fromUnitOffsets(s.getAnchorUnit(),
                Math.min(s.getAnchorOffset(), s.getEndOffset()),
                Math.max(s.getAnchorOffset(), s.getEndOffset()));
    }

    public void setBaseAndExtent(Node anchorNode, int anchorOffset, Node focusNode, int focusOffset) {
        RichTextSelection s = selection();
        if (s == null) return;
        RangeBridge.RangeAnchor anchor = RangeBridge.resolveAnchor(anchorNode, anchorOffset);
        RangeBridge.RangeAnchor focus = RangeBridge.resolveAnchor(focusNode, focusOffset);
        if (anchor == null || focus == null) return;
        if (anchor.unit() == focus.unit()) {
            s.setRange(anchor.unit(), anchor.offset(), focus.unit(), focus.offset());
        } else {
            s.setRange(anchor.unit(), anchor.offset(), anchor.unit(),
                    RangeBridge.toUnitOffset(anchor.unit(), focusNode, focusOffset));
        }
    }

    public void removeAllRanges() {
        RichTextSelection s = selection();
        if (s != null) s.clear();
    }

    public void collapse(Node node, int offset) {
        RichTextSelection s = selection();
        if (s == null) return;
        RangeBridge.RangeAnchor anchor = RangeBridge.resolveAnchor(node, offset);
        if (anchor == null) return;
        s.setCollapsed(anchor.unit(), anchor.offset());
    }

    public void extend(Node node, int offset) {
        RichTextSelection s = selection();
        if (s == null) return;
        RangeBridge.RangeAnchor focus = RangeBridge.resolveAnchor(node, offset);
        if (focus == null) return;
        s.extendTo(focus.unit(), focus.offset());
    }
}
