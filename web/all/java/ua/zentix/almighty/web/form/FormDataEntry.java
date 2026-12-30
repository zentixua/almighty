/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.form;

/**
 * One successful control contribution in form submission order.
 */
public record FormDataEntry(String name, String value, String filename) {
    public FormDataEntry(String name, String value) {
        this(name, value, "");
    }

    public String getName() {
        return name;
    }

    public String getValue() {
        return value;
    }

    public String getFilename() {
        return filename;
    }
}
