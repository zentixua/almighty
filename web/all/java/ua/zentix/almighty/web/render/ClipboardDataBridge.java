/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

public class ClipboardDataBridge {
    public String getData(String type) {
        if (type == null) return null;
        if ("text/plain".equalsIgnoreCase(type)) return Operation.getClipboardText();
        if ("text/html".equalsIgnoreCase(type)) return Operation.getInternalClipboardHtml();
        return null;
    }

    public void setData(String type, String value) {
        if (type == null) return;
        if ("text/plain".equalsIgnoreCase(type)) Operation.setClipboardText(value);
        else if ("text/html".equalsIgnoreCase(type)) Operation.setInternalClipboardHtml(value);
    }
}
