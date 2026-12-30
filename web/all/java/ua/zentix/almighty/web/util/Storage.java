/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;

public abstract class Storage {
    protected final LinkedHashMap<String, String> data = new LinkedHashMap<>();

    public String getItem(String key) {
        if (key == null || key.isBlank()) return null;
        return data.get(key);
    }

    public void setItem(String key, String value) {
        if (key == null || key.isBlank()) return;
        data.put(key, value == null ? "null" : value);
    }

    public void removeItem(String key) {
        if (key == null || key.isBlank()) return;
        data.remove(key);
    }

    public void clear() {
        data.clear();
    }

    public int getLength() {
        return data.size();
    }

    public String key(int index) {
        if (index < 0 || index >= data.size()) return null;
        return new ArrayList<>(data.keySet()).get(index);
    }
}
