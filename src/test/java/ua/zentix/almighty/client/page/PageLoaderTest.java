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

    /** "A web address stays unread, and its reason names what to do instead"; {@code media/<name>} is the server's file, in the address its version. */
    @Test
    void theServersFilesByName() throws IOException {
        assertTrue(assertThrows(IOException.class, () -> Loader.bytes("https://example.invalid/a.png")).getMessage().contains("path: \"media/<name>\", text: {url:"));
        List<String> read = new ArrayList<>();
        Loader.media = new Loader.Media() {
            @Override
            public String address(String path) {
                return path + "#2";
            }

            @Override
            public byte[] now(String path) {
                return null;
            }

            @Override
            public byte[] read(String path) {
                read.add(path);
                return new byte[]{9};
            }
        };
        try {
            String address = Loader.resolve("program.html", "/media/Map.png");
            assertEquals("media/map.png#2", address);
            assertEquals(address, Loader.resolve("program.html", "/" + address), "as a style names it again");
            assertEquals("media/b.png#2", Loader.resolve("media/a.css", "b.png"));
            assertArrayEquals(new byte[]{9}, Loader.bytes(address));
            assertEquals(List.of("media/map.png"), read);
            assertNull(Loader.getResourceStream(address), "not here yet: a canvas waits for nothing");
            assertThrows(IOException.class, () -> Loader.pack("media/font.ttf"));
            assertThrows(IOException.class, () -> Loader.bytes("media/../../options.txt"));
            assertTrue(asked.isEmpty(), "no pack is asked for it");
        } finally {
            Loader.media = null;
        }
    }

    @Test
    void addresses() {
        assertEquals("c.png", Loader.resolve("a/b.html", "../../../c.png"));
        assertEquals("minecraft:a.png", Loader.resolve("a/b.html", "minecraft:a.png"));
    }

    @Test
    void hugePicturesAreRefused() throws IOException {
        Pictures.check(png(64, 64));
        refused("too large", png(30_000, 30_000));
    }

    private static void refused(String why, byte[] data) {
        String said = assertThrows(IOException.class, () -> Pictures.check(data)).getMessage();
        assertTrue(said.contains(why), said);
    }

    private static byte[] picture(String format) throws IOException {
        var out = new java.io.ByteArrayOutputStream();
        assertTrue(javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_BYTE_BINARY), format, out), format);
        return out.toByteArray();
    }

    /** What Java, or another mod, reads beside them goes by no limit of ours. */
    @Test
    void threeKindsAloneAreReadByJava() throws IOException {
        for (String format : List.of("png", "jpg", "gif")) Pictures.check(picture(format));
        for (String format : List.of("bmp", "tiff", "wbmp")) {
            refused("PNG, JPEG, GIF or SVG", picture(format));
            byte[] data = picture(format);
            assertThrows(IOException.class, () -> Pictures.read(data));
        }
    }

    /** Each frame of a GIF has a size of its own. */
    @Test
    void theFramesOfAGifAreReckonedTogether() throws IOException {
        Pictures.check(gif(List.of(10, 200, 200)));
        refused("3 frames", gif(List.of(1, 2_500, 2_500)));
        refused("too long", gif(java.util.Collections.nCopies(1_001, 1)));
        byte[] screen = gif(List.of(1));
        java.util.Arrays.fill(screen, 6, 10, (byte) 0xff);
        refused("too large", screen);
    }

    private static byte[] gif(List<Integer> sides) throws IOException {
        var out = new java.io.ByteArrayOutputStream();
        var writer = javax.imageio.ImageIO.getImageWritersByFormatName("gif").next();
        try (var to = javax.imageio.ImageIO.createImageOutputStream(out)) {
            writer.setOutput(to);
            writer.prepareWriteSequence(null);
            for (int side : sides) writer.writeToSequence(new javax.imageio.IIOImage(new java.awt.image.BufferedImage(side, side, java.awt.image.BufferedImage.TYPE_BYTE_BINARY), null, null), null);
            writer.endWriteSequence();
        }
        return out.toByteArray();
    }

    /** Java's reader goes over the whole picture for every pass a JPEG names, and a pass may be ten bytes long. */
    @Test
    void aJpegOfEndlessPassesIsRefused() throws IOException {
        var out = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(8, 8, java.awt.image.BufferedImage.TYPE_INT_RGB), "jpg", out);
        Pictures.check(out.toByteArray());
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
