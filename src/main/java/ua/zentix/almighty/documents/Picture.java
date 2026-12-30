package ua.zentix.almighty.documents;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * What a picture's first bytes say of it. Read by hand, as {@code view/Png} writes: Java's own reader ({@code ImageIO}) is part
 * of its graphics library, which a container server may lack, and knows no WebP.
 */
record Picture(String kind, int width, int height) {
    /** The picture these bytes are, or null: none that a page shows. */
    static Picture of(byte[] b) {
        try {
            ByteBuffer big = ByteBuffer.wrap(b), little = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
            if (big.getLong(0) == 0x89504E470D0A1A0AL) return new Picture("png", big.getInt(16), big.getInt(20));
            String head = new String(b, 0, 16, StandardCharsets.ISO_8859_1);
            if (head.startsWith("GIF8")) return new Picture("gif", little.getShort(6) & 0xffff, little.getShort(8) & 0xffff);
            if (head.startsWith("BM") && little.getInt(2) == b.length) return new Picture("bmp", little.getInt(18), Math.abs(little.getInt(22)));
            if (head.startsWith("RIFF") && head.startsWith("WEBP", 8)) {
                return switch (head.charAt(15)) {
                    case 'X' -> new Picture("webp", 1 + (little.getInt(24) & 0xffffff), 1 + (little.getInt(26) >>> 8));
                    case 'L' -> new Picture("webp", 1 + (little.getInt(21) & 0x3fff), 1 + (little.getInt(21) >>> 14 & 0x3fff));
                    default -> new Picture("webp", little.getShort(26) & 0x3fff, little.getShort(28) & 0x3fff);
                };
            }
            // A JPEG is a row of segments; the one that begins a frame has the size.
            if ((big.getInt(0) & 0xffffff00) == 0xffd8ff00) for (int at = 2; ; at += 2 + (big.getShort(at + 2) & 0xffff)) {
                while (b[at + 1] == (byte) 0xff) at++;
                int type = b[at + 1] & 0xff;
                if (type >= 0xc0 && type <= 0xcf && type != 0xc4 && type != 0xc8 && type != 0xcc) {
                    return new Picture("jpeg", big.getShort(at + 7) & 0xffff, big.getShort(at + 5) & 0xffff);
                }
            }
        } catch (IndexOutOfBoundsException cut) {
            // Shorter than its kind's beginning.
        }
        return null;
    }
}
