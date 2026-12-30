/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.element;

import ua.zentix.almighty.web.init.Document;
import ua.zentix.almighty.web.init.Element;

public class Pre extends Element {
    public static final String TAG_NAME = "PRE";

    public Pre(Document document) {
        super(document, TAG_NAME);
    }

    @Override
    protected void onInitFromDom(Element origin) {
        // Keep line breaks for preformatted text.
        this.innerText = origin.innerText;
    }
}
