package ua.zentix.almighty.client.page;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.web.loader.Loader;
import ua.zentix.almighty.web.resource.Image;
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
    void theseKindsAloneAreReadByJava() throws IOException {
        for (String format : List.of("png", "jpg", "gif", "bmp")) Pictures.check(picture(format));
        for (String format : List.of("tiff", "wbmp")) {
            refused("PNG, JPEG, WebP, GIF, BMP or SVG", picture(format));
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
        refused("65535 x 65535", screen);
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

    /** A pointer that moves names its icons by number, each as often as it likes: a broken one is tried once. */
    @Test
    void thePointersStepsAreCounted() throws IOException {
        byte[] icon = icon(4), broken = java.util.Arrays.copyOf(icon(1_000), 3_000_000);
        // As long as it says, and yet too short for its picture: each try costs a copy of it.
        java.nio.ByteBuffer.wrap(broken).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(14, broken.length - 22);
        var good = Image.decode("a.ani", ani(10, icon));
        assertEquals(10, good.getFrames().size());
        good.getFrames().forEach(com.mojang.blaze3d.platform.NativeImage::close);
        assertThrows(IOException.class, () -> Image.decode("a.ani", ani(1_001, icon)));
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(5), () -> {
            assertThrows(IOException.class, () -> Image.decode("a.ani", ani(1_000, broken)));
            assertThrows(IOException.class, () -> Image.decode("a.ani", ani(1_000_000, broken)));
        });
    }

    /** One icon, so many steps. */
    private static byte[] ani(int steps, byte[] icon) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(12 + 8 + 4 * steps + 12 + 8 + icon.length).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(b.capacity() - 8).put("ACONseq ".getBytes(StandardCharsets.US_ASCII)).putInt(4 * steps);
        b.position(b.position() + 4 * steps);
        b.put("LIST".getBytes(StandardCharsets.US_ASCII)).putInt(12 + icon.length).put("framicon".getBytes(StandardCharsets.US_ASCII)).putInt(icon.length).put(icon);
        return b.array();
    }

    /** A square pointer of 24 bits a pixel. */
    private static byte[] icon(int side) {
        int size = 40 + side * (side * 3 + 3 & ~3) + side * ((side + 7) / 8 + 3 & ~3);
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(22 + size).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 0).putShort((short) 2).putShort((short) 1).put((byte) side).put((byte) side).putShort((short) 0).putInt(0).putInt(size).putInt(22);
        b.putInt(40).putInt(side).putInt(2 * side).putShort((short) 1).putShort((short) 24);
        return b.array();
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
