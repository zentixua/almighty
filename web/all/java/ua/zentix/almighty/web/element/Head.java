/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.element;

import ua.zentix.almighty.web.init.Document;

public class Head extends Div {
    public static final String TAG_NAME = "HEAD";

    public Head(Document document) {
        super(document);
        tagName = TAG_NAME;
        setAttribute("style", "display:none;");
    }
}
