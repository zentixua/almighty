/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.behavior.richtext;

import ua.zentix.almighty.web.init.Element;

public record RichTextOperation(Element unit, String type, int start, int end, String text, String html,
                                int cursorBefore, int cursorAfter) {
    public static RichTextOperation insertText(Element unit, int at, String insertedText, int before, int after) {
        return new RichTextOperation(unit, "insertText", at, at, insertedText, null, before, after);
    }

    public static RichTextOperation deleteText(Element unit, int at, String deletedText, int before, int after) {
        return new RichTextOperation(unit, "deleteText", at, at + deletedText.length(), deletedText, null, before, after);
    }

    public static RichTextOperation insertHtml(Element unit, int at, String html, int before, int after) {
        return new RichTextOperation(unit, "insertHtml", at, at, null, html, before, after);
    }

    public static RichTextOperation deleteHtml(Element unit, int at, int end, String deletedHtml, int before, int after) {
        return new RichTextOperation(unit, "deleteHtml", at, end, null, deletedHtml, before, after);
    }

    public static RichTextOperation insertBr(Element unit, int at, int before, int after) {
        return new RichTextOperation(unit, "insertBr", at, at, null, null, before, after);
    }

    public static RichTextOperation deleteBr(Element unit, int at, int before, int after) {
        return new RichTextOperation(unit, "deleteBr", at, at + 1, null, null, before, after);
    }

    public static RichTextOperation splitBlock(Element unit, int at, String newTag, int before, int after) {
        return new RichTextOperation(unit, "splitBlock", at, at, null, newTag, before, after);
    }

    public static RichTextOperation mergeBackward(Element unit, int mergeOffset, int before, int after) {
        return new RichTextOperation(unit, "mergeBackward", mergeOffset, mergeOffset, null, null, before, after);
    }

    public static RichTextOperation mergeForward(Element unit, int nextLength, String nextTag, int before, int after) {
        return new RichTextOperation(unit, "mergeForward", nextLength, nextLength, null, nextTag, before, after);
    }

    private static String blockTagOf(Element unit) {
        return unit == null ? "P" : unit.tagName;
    }

    public RichTextOperation inverse() {
        return switch (type) {
            case "insertText" -> deleteText(unit, start, text, cursorAfter, cursorBefore);
            case "deleteText" -> insertText(unit, start, text, cursorAfter, cursorBefore);

            case "insertHtml" -> deleteHtml(unit, start, cursorAfter, html, cursorAfter, cursorBefore);
            case "deleteHtml" -> insertHtml(unit, start, html, cursorAfter, cursorBefore);
            case "insertBr" -> deleteBr(unit, start, cursorAfter, cursorBefore);
            case "deleteBr" -> insertBr(unit, start, cursorAfter, cursorBefore);

            case "splitBlock" -> mergeBackward(unit, start, cursorAfter, cursorBefore);
            case "mergeBackward" -> splitBlock(unit, start, blockTagOf(unit), cursorAfter, cursorBefore);
            case "mergeForward" -> splitBlock(unit, start, html, cursorAfter, cursorBefore);
            default -> throw new IllegalStateException("unknown operation type: " + type);
        };
    }

    public boolean mergeableWith(RichTextOperation previous) {
        return previous != null
                && previous.unit == unit
                && "insertText".equals(previous.type) && "insertText".equals(type)
                && previous.start + previous.text.length() == start;
    }

    public RichTextOperation merge(RichTextOperation previous) {
        return new RichTextOperation(unit, "insertText", previous.start, start,
                previous.text + text, null, previous.cursorBefore, cursorAfter);
    }

    @Override
    public String toString() {
        return type + "(" + (unit == null ? "?" : unit.tagName) + "@" + start + "," + end + ",'" + text + "'," + html + ")";
    }
}

