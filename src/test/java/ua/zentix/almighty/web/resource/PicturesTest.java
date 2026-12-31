package ua.zentix.almighty.web.resource;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pictures by their kinds: each of these is 60 x 40, its left half red and its right half blue. */
final class PicturesTest {
    private static final String
            LOSSY = "UklGRoQAAABXRUJQVlA4IHgAAACQBgCdASo8ACgAPm00lUckIyIhKqgAgA2JYwDQyQA/ADTAfgBRgPwArQD+AZQB+gAEkVV2pjo9SycLJT4AAP7wm0FphSR7XXkdvyA/5Af/x85raJpo0Q25lXOhkZorQ1VdS8uupXpFsPTQ6B6PT/WpZ/GQH2yUAAA=",
            LOSSLESS = "UklGRioAAABXRUJQVlA4TB0AAAAvO8AJAA8Q87//8x8OCLONanb+VFO4Z0T/oxr8BgA=",
            MOVES = "UklGRqIAAABXRUJQVlA4WAoAAAACAAAAOwAAJwAAQU5JTQYAAAAAAAAAAABBTk1GNgAAAAAAAAAAADsAACcAAGQAAAJWUDhMHQAAAC87wAkADxDzv//zHw4Is41qdv5UU7hnRP+jGtwGAEFOTUY4AAAAAAAAAAAAOwAAJwAAZAAAAFZQOEwfAAAALzvACQAPEPO///MfDgizjWYwf5szm8I9I/ofwCpvEwA=",
            TURNED = "/9j/4AAQSkZJRgABAQAAAQABAAD/4QAiRXhpZgAATU0AKgAAAAgAAQESAAMAAAABAAYAAAAAAAD/2wBDAAUDBAQEAwUEBAQFBQUGBwwIBwcHBw8LCwkMEQ8SEhEPERETFhwXExQaFRERGCEYGh0dHx8fExciJCIeJBweHx7/2wBDAQUFBQcGBw4ICA4eFBEUHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh4eHh7/wAARCAAoADwDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDyyiiivzo/ssKzPFH/ACArj/gP/oQrTrM8Uf8AICuP+A/+hCvouEP+SgwP/X6n/wClxPC4p/5EeM/69VP/AEhnD0UUV/dx/F4UUUUAel0UUV/nef3aFZnij/kBXH/Af/QhWnWZ4o/5AVx/wH/0IV9Fwh/yUGB/6/U//S4nhcU/8iPGf9eqn/pDOHooor+7j+LwooooA9Looor/ADvP7tCszxR/yArj/gP/AKEKKK+i4Q/5KDA/9fqf/pcTwuKf+RHjP+vVT/0hnD0UUV/dx/F4UUUUAf/Z",
            TURNEDWEBP = "UklGRl4AAABXRUJQVlA4WAoAAAAIAAAAOwAAJwAAVlA4TB0AAAAvO8AJAA8Q87//8x8OCLONanb+VFO4Z0T/oxr8BgBFWElGGgAAAE1NACoAAAAIAAEBEgADAAAAAQAGAAAAAAAA",
            BMP = "Qk2GAAAAAAAAADYAAAAoAAAABgAAAAQAAAABABgAAAAAAFAAAADEDgAAxA4AAAAAAAAAAAAAAAD/AAD/AAD//wAA/wAA/wAAAAAAAP8AAP8AAP//AAD/AAD/AAAAAAAA/wAA/wAA//8AAP8AAP8AAAAAAAD/AAD/AAD//wAA/wAA/wAAAAA=";

    private static byte[] file(String base64) {
        return Base64.getDecoder().decode(base64);
    }

    private static void looks(String what, BufferedImage p, int width, int height, int redX, int redY, int blueX, int blueY) {
        assertEquals(width + " x " + height, p.getWidth() + " x " + p.getHeight(), what);
        int red = p.getRGB(redX, redY), blue = p.getRGB(blueX, blueY);
        assertTrue((red >> 16 & 255) > 200 && (red & 255) < 60 && (blue >> 16 & 255) < 60 && (blue & 255) > 200, what + ": " + Integer.toHexString(red) + ", " + Integer.toHexString(blue));
    }

    @Test
    void webpAndBmpAreRead() throws IOException {
        looks("lossy", Pictures.read(file(LOSSY)), 60, 40, 5, 20, 55, 20);
        looks("lossless", Pictures.read(file(LOSSLESS)), 60, 40, 5, 20, 55, 20);
        looks("the first of one that moves", Pictures.read(file(MOVES)), 60, 40, 5, 20, 55, 20);
        looks("bmp", Pictures.read(file(BMP)), 6, 4, 0, 2, 5, 2);
    }

    /** A phone held upright writes the picture lying and says so: a browser turns it. */
    @Test
    void aPhotoStandsAsItWasTaken() throws IOException {
        looks("a jpeg", Pictures.read(file(TURNED)), 40, 60, 20, 5, 20, 55);
        looks("a webp", Pictures.read(file(TURNEDWEBP)), 40, 60, 20, 5, 20, 55);
        // Each of the eight, on a picture of 3 x 2 whose pixels are numbered.
        String[] stands = {"012345", "210543", "543210", "345012", "031425", "304152", "524130", "251403"};
        for (int turn = 1; turn <= 8; turn++) {
            BufferedImage p = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
            for (int i = 0; i < 6; i++) p.setRGB(i % 3, i / 3, i);
            BufferedImage t = Pictures.turned(p, turn);
            assertEquals(turn > 4 ? 2 : 3, t.getWidth());
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < 6; i++) s.append(t.getRGB(i % t.getWidth(), i / t.getWidth()) & 255);
            assertEquals(stands[turn - 1], s.toString(), "turn " + turn);
        }
    }

    @Test
    void aBrokenOneSaysSo() {
        byte[] cut = java.util.Arrays.copyOf(file(LOSSLESS), 24), large = file(LOSSLESS), within = file(TURNEDWEBP), claims = file(LOSSLESS);
        assertThrows(IOException.class, () -> Pictures.read(cut));
        // Its head says 16384 x 16384.
        for (int i = 21; i < 24; i++) large[i] = (byte) 0xff;
        assertTrue(assertThrows(IOException.class, () -> Pictures.read(large)).getMessage().contains("too large"));
        // The picture within says so, the head does not; a part longer than the file.
        for (int i = 39; i < 42; i++) within[i] = (byte) 0xff;
        assertTrue(assertThrows(IOException.class, () -> Pictures.check(within)).getMessage().contains("broken"));
        claims[19] = 0x7f;
        assertTrue(assertThrows(IOException.class, () -> Pictures.check(claims)).getMessage().contains("broken"));
        // A bitmap with a PNG inside, for which Java would take any reader there is.
        byte[] png = file(BMP), colours = file(BMP);
        png[30] = 5;
        assertThrows(IOException.class, () -> Pictures.check(png));
        colours[49] = 0x7f;
        assertThrows(IOException.class, () -> Pictures.check(colours));
        byte[] turn = file(TURNED);
        for (int i = 20; i < 200; i++) {
            byte was = turn[i];
            turn[i] = (byte) 0xff;
            Pictures.turn(turn);
            turn[i] = was;
        }
    }
}
