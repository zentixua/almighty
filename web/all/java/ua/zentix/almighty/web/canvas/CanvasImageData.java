/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.canvas;

public class CanvasImageData {
    public final int width;
    public final int height;
    public final int[] data;

    public CanvasImageData(int width, int height) {
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        this.data = new int[this.width * this.height * 4];
    }
}
