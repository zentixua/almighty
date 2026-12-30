package ua.zentix.almighty.client.page;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.resource.Pictures;
import ua.zentix.almighty.web.spi.AuiResourceService;
import ua.zentix.almighty.web.spi.AuiServices;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a page may read: the resource packs and its own data, nothing of the network or the player's files. */
final class PageLoaderTest {
    private final List<String> asked = new ArrayList<>();

    @BeforeEach
    void packs() {
        AuiServices.setResources((AuiResourceService) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{AuiResourceService.class}, (on, method, args) -> {
            if (!method.getName().equals("openResource")) throw new AssertionError(method);
            asked.add((String) args[0]);
            return args[0].equals("minecraft:textures/item/apple.png") ? Optional.of(new ByteArrayInputStream(new byte[]{7})) : Optional.empty();
        }));
    }

    @AfterEach
    void none() {
        AuiServices.setResources(null);
    }

    @Test
    void packsAndDataOnly() throws IOException {
        assertArrayEquals(new byte[]{7}, Loader.bytes("minecraft:textures/item/apple.png"));
        assertArrayEquals(new byte[]{(byte) 0x89, 'P', 0}, Loader.bytes("data:image/png,%89P%00"));
        assertArrayEquals("é".getBytes(StandardCharsets.UTF_8), Loader.bytes("data:text/plain;base64," + Base64.getEncoder().encodeToString("é".getBytes(StandardCharsets.UTF_8))));
        asked.clear();
        for (String out : List.of("https://example.invalid/a.png", "HTTP://example.invalid/a", "file:///etc/hostname", "jar:file:/x.jar!/a", "../../options.txt", "a/../../b", "data:nothing")) {
            assertNull(Loader.getResourceStream(out), out);
            assertThrows(IOException.class, () -> Loader.bytes(out), out);
        }
        // What is left is a name asked of the packs alone, never a path or an address.
        assertTrue(asked.stream().noneMatch(a -> a.contains("//") || a.contains("..")), asked::toString);
    }

    @Test
    void fontsComeFromPacks() {
        assertThrows(IOException.class, () -> Loader.pack("data:font/ttf;base64,AAEAAA=="));
    }

    @Test
    void addresses() {
        assertEquals("c.png", Loader.resolve("a/b.html", "../../../c.png"));
        assertEquals("minecraft:a.png", Loader.resolve("a/b.html", "minecraft:a.png"));
    }

    @Test
    void hugePicturesAreRefused() {
        assertTrue(Pictures.fits(png(64, 64)));
        assertFalse(Pictures.fits(png(30_000, 30_000)));
    }

    /** Java's reader goes over the whole picture for every pass a JPEG names, and a pass may be ten bytes long. */
    @Test
    void aJpegOfEndlessPassesIsRefused() throws IOException {
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpg", out);
        assertTrue(Pictures.fits(out.toByteArray()));
        for (int i = 0; i < 40; i++) out.writeBytes(new byte[]{(byte) 0xff, (byte) 0xda});
        assertTrue(assertThrows(IOException.class, () -> Pictures.check(out.toByteArray())).getMessage().contains("passes"));
    }

    /** A PNG's header, which is all that is read of it here. */
    private static byte[] png(int width, int height) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(45);
        b.putLong(0x89504E470D0A1A0AL).putInt(13).putInt(0x49484452).putInt(width).putInt(height).put(new byte[]{8, 6, 0, 0, 0});
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(b.array(), 12, 17);
        b.putInt((int) crc.getValue()).putInt(0).putInt(0x49454E44).putInt(0xAE426082);
        return b.array();
    }
}
