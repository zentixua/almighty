/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.render;

public record AABB(float x, float y, float width, float height) {
    public float maxX() {
        return x + width;
    }

    public float maxY() {
        return y + height;
    }

    public AABB intersection(AABB other) {
        float newX = Math.max(this.x, other.x);
        float newY = Math.max(this.y, other.y);
        float newMaxX = Math.min(this.maxX(), other.maxX());
        float newMaxY = Math.min(this.maxY(), other.maxY());
        return new AABB(newX, newY, Math.max(0, newMaxX - newX), Math.max(0, newMaxY - newY));
    }

    public boolean intersects(AABB other) {
        return this.x < other.maxX() && this.maxX() > other.x &&
                this.y < other.maxY() && this.maxY() > other.y;
    }

    public boolean isValid() {
        return width > 0 && height > 0;
    }
}