/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.canvas;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

public class CanvasBlob {
    private final byte[] bytes;
    private final String type;

    public CanvasBlob(byte[] bytes, String type) {
        this.bytes = bytes == null ? new byte[0] : bytes.clone();
        this.type = type == null || type.isBlank() ? "application/octet-stream" : type;
    }

    public int getSize() {
        return bytes.length;
    }

    public String getType() {
        return type;
    }

    public byte[] arrayBuffer() {
        return bytes.clone();
    }

    public String text() {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    public String toDataURL() {
        return "data:" + type + ";base64," + Base64.getEncoder().encodeToString(bytes);
    }
}
