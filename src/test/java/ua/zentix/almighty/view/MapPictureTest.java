package ua.zentix.almighty.view;

import net.minecraft.world.level.material.MapColor;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MapPictureTest {
    private static byte[] file(BufferedImage image, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, format, out));
        return out.toByteArray();
    }

    private static BufferedImage plain(int w, int h, int color) {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) image.setRGB(x, y, color);
        return image;
    }

    @Test
    void keepsItsShapeAndLeavesTheRestEmpty() throws Exception {
        MapPicture p = MapPicture.read(file(plain(200, 100, 0xFF0000), "png"), 1);
        assertEquals(1, p.high);
        byte[] map = p.map(0, 0);
        assertEquals((byte) (MapColor.FIRE.id * 4 + 2), map[0]);
        assertEquals((byte) (MapColor.FIRE.id * 4 + 2), map[63 * 128 + 127]);
        assertEquals(0, map[64 * 128]);
    }

    /** A colour maps do not have is mixed of those they have: its mean over the map is near the picture's. */
    @Test
    void mixesTheColoursMapsDoNotHave() throws Exception {
        Png shown = MapPicture.read(file(plain(64, 64, 0xB07850), "jpg"), 1).shown();
        long r = 0, g = 0, b = 0;
        for (int y = 0; y < 128; y++) {
            for (int x = 0; x < 128; x++) {
                int c = shown.get(x, y);
                r += c >> 16 & 255;
                g += c >> 8 & 255;
                b += c & 255;
            }
        }
        assertEquals(0xB0, r / 16384.0, 12);
        assertEquals(0x78, g / 16384.0, 12);
        assertEquals(0x50, b / 16384.0, 12);
    }

    @Test
    void whatItCannotShowIsRefusedWithTheReason() throws Exception {
        byte[] tall = file(plain(10, 2000, 0), "png");
        assertTrue(assertThrows(RpcException.class, () -> MapPicture.read(tall, 1)).getMessage().contains("at most 100"));
        assertTrue(assertThrows(RpcException.class, () -> MapPicture.read("RIFF....WEBP".getBytes(), 1)).getMessage().contains("not a PNG"));
    }
}
