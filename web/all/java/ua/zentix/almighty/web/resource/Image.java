/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.resource;

import com.mojang.blaze3d.platform.NativeImage;
import ua.zentix.almighty.web.ApricityUI;
import ua.zentix.almighty.web.resource.async.image.DecodedImage;
import ua.zentix.almighty.web.spi.AuiRenderService;
import ua.zentix.almighty.web.spi.AuiResourceService;
import ua.zentix.almighty.web.spi.AuiServices;
import ua.zentix.almighty.web.spi.TextureKey;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.imageio.ImageReader;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

public class Image {
    public static DecodedImage decode(String cacheKey, byte[] data) throws IOException {
        Pictures.check(data);
        DecodedImage decoded;
        String format;
        if (ImageFormatSniffer.looksLikeSvg(data)) {
            format = "svg";
            decoded = loadSvgTexture(cacheKey, data);
        } else if (Pictures.webp(data)) {
            format = "webp";
            decoded = loadWebp(data);
        } else if (ImageFormatSniffer.isGif(data)) {
            format = "gif";
            decoded = loadGifTexture(data);
        } else if (ImageFormatSniffer.isPointer(data)) {
            format = "cur";
            decoded = loadCurTexture(data);
        } else if (ImageFormatSniffer.isAni(data)) {
            format = "ani";
            decoded = loadAniTexture(data);
        } else {
            format = "static";
            decoded = loadStaticTexture(data);
        }
        if (decoded == null) throw new IOException("the file is broken, or a " + format + " of a kind that is not read here");
        return decoded;
    }

    public static ITexture uploadDecoded(String address, DecodedImage decodedImage) {
        String cacheKey = Pictures.name(address);
        if (decodedImage == null) {
            ApricityUI.LOGGER.warn("[AUI Image] cannot upload an undecoded image path={}", cacheKey);
            return null;
        }
        try {
            if (decodedImage.isAnimated()) {
                List<AnimatedTexture.Frame> frames = new ArrayList<>();
                int[] delays = decodedImage.getFrameDelaysMs();
                try {
                    int index = 0;
                    for (NativeImage frameImage : decodedImage.getFrames()) {
                        TextureInfo info = uploadImage(cacheKey + "_frame_" + index, frameImage);
                        int delay = index < delays.length ? delays[index] : 100;
                        frames.add(new AnimatedTexture.Frame(info.key, info.texture, Math.max(delay, 20)));
                        index++;
                    }
                } catch (Exception e) {
                    new AnimatedTexture(
                            frames,
                            decodedImage.getWidth(),
                            decodedImage.getHeight(),
                            decodedImage.getHotspotX(),
                            decodedImage.getHotspotY()
                    ).destroy();
                    throw e;
                }
                return new AnimatedTexture(
                        frames,
                        decodedImage.getWidth(),
                        decodedImage.getHeight(),
                        decodedImage.getHotspotX(),
                        decodedImage.getHotspotY()
                );
            }

            NativeImage imageData = decodedImage.getStaticImage();
            if (imageData == null) return null;
            TextureInfo info = uploadImage(cacheKey, imageData);
            return new StaticTexture(
                    info.texture,
                    info.key,
                    info.width,
                    info.height,
                    decodedImage.getHotspotX(),
                    decodedImage.getHotspotY()
            );
        } catch (Exception e) {
            ApricityUI.LOGGER.error("[AUI Image] texture upload failed path={}", cacheKey, e);
            return null;
        } finally {
            decodedImage.close();
        }
    }

    /** A radial or conic gradient, by its address. */
    public static DecodedImage gradient(String address) {
        try {
            return DecodedImage.ofStatic(convertToNative(RoundGradient.picture(address)));
        } catch (RuntimeException wrong) {
            return DecodedImage.ofStatic(convertToNative(new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)));
        }
    }

    private static DecodedImage loadStaticTexture(byte[] data) {
        try (InputStream bis = new ByteArrayInputStream(data)) {
            if (ImageFormatSniffer.isPng(data)) return DecodedImage.ofStatic(NativeImage.read(bis));
            BufferedImage image = Pictures.read(data);
            return image == null ? null : DecodedImage.ofStatic(convertToNative(image));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static DecodedImage loadSvgTexture(String address, byte[] data) {
        try {
            return DecodedImage.ofStatic(convertToNative(ua.zentix.almighty.web.canvas.CanvasPixels.svg(address, SvgImageDecoder.rasterize(data))));
        } catch (Exception e) {
            return null;
        }
    }

    private static DecodedImage loadWebp(byte[] data) throws IOException {
        List<NativeImage> frames = new ArrayList<>();
        List<Integer> delays = new ArrayList<>();
        boolean made = false;
        int turn = Pictures.turn(data);
        try (org.glavo.webp.WebPImageReader in = org.glavo.webp.WebPImageReader.open(new ByteArrayInputStream(Pictures.sound(data)))) {
            for (org.glavo.webp.WebPFrame f; (f = in.readNextFrame()) != null; delays.add(f.getDurationMillis())) {
                frames.add(convertToNative(Pictures.turned(Pictures.frame(f), turn)));
                // Its head may name fewer than it has.
                if (frames.size() * (long) f.getWidth() * f.getHeight() > Pictures.MOST) throw new IOException("too large");
            }
            if (frames.isEmpty()) return null;
            DecodedImage all = frames.size() == 1 ? DecodedImage.ofStatic(frames.get(0)) : DecodedImage.ofAnimated(frames, delays);
            made = all != null;
            return all;
        } finally {
            if (!made) frames.forEach(NativeImage::close);
        }
    }

    private static DecodedImage loadGifTexture(byte[] data) {
        List<NativeImage> frames = new ArrayList<>();
        List<Integer> delays = new ArrayList<>();

        try (ImageInputStream stream = Pictures.input(data)) {
            ImageReader reader = Pictures.reader("gif");
            try {
                reader.setInput(stream);
                int count = reader.getNumImages(true);
                for (int i = 0; i < count; i++) {
                    BufferedImage frameImage = reader.read(i);
                    NativeImage nativeImage = convertToNative(frameImage);
                    frames.add(nativeImage);
                    delays.add(getFrameDelay(reader, i));
                }
            } finally {
                reader.dispose();
            }
            DecodedImage decodedImage = DecodedImage.ofAnimated(frames, delays);
            if (decodedImage == null) {
                frames.forEach(NativeImage::close);
            }
            return decodedImage;
        } catch (Throwable e) {
            frames.forEach(NativeImage::close);
            if (e instanceof Error error) throw error;
            return null;
        }
    }

    private static DecodedImage loadCurTexture(byte[] data) {
        CursorFrame frame = decodeCursorContainer(data);
        if (frame == null || frame.image == null) return null;
        return DecodedImage.ofStatic(frame.image, frame.hotspotX, frame.hotspotY);
    }

    private static DecodedImage loadAniTexture(byte[] data) {
        ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (buffer.remaining() < 12) return null;
        if (buffer.getInt() != fourCC("RIFF")) return null;
        buffer.getInt();
        if (buffer.getInt() != fourCC("ACON")) return null;

        ArrayList<byte[]> iconChunks = new ArrayList<>();
        ArrayList<Integer> sequence = new ArrayList<>();
        ArrayList<Integer> rates = new ArrayList<>();
        int defaultRateJiffies = 6;

        while (buffer.remaining() >= 8) {
            int chunkId = buffer.getInt();
            int chunkSize = buffer.getInt();
            if (chunkSize < 0 || chunkSize > buffer.remaining()) break;

            int chunkEnd = buffer.position() + chunkSize;
            if (chunkId == fourCC("anih")) {
                if (chunkSize >= 36) {
                    buffer.getInt(); // cbSizeOf
                    buffer.getInt(); // cFrames
                    buffer.getInt(); // cSteps
                    buffer.getInt(); // cx
                    buffer.getInt(); // cy
                    buffer.getInt(); // cBitCount
                    buffer.getInt(); // cPlanes
                    defaultRateJiffies = Math.max(1, buffer.getInt());
                    buffer.getInt(); // flags
                }
            } else if (chunkId == fourCC("rate")) {
                while (buffer.position() + 4 <= chunkEnd) {
                    rates.add(buffer.getInt());
                }
            } else if (chunkId == fourCC("seq ")) {
                while (buffer.position() + 4 <= chunkEnd) {
                    sequence.add(buffer.getInt());
                }
            } else if (chunkId == fourCC("LIST") && chunkSize >= 4) {
                int listType = buffer.getInt();
                if (listType == fourCC("fram")) {
                    while (buffer.position() + 8 <= chunkEnd) {
                        int subChunkId = buffer.getInt();
                        int subChunkSize = buffer.getInt();
                        if (subChunkSize < 0 || buffer.position() + subChunkSize > chunkEnd) break;
                        if (subChunkId == fourCC("icon")) {
                            byte[] iconData = new byte[subChunkSize];
                            buffer.get(iconData);
                            iconChunks.add(iconData);
                        } else {
                            buffer.position(buffer.position() + subChunkSize);
                        }
                        if ((subChunkSize & 1) != 0 && buffer.position() < chunkEnd) {
                            buffer.get();
                        }
                    }
                }
            }

            buffer.position(chunkEnd);
            if ((chunkSize & 1) != 0 && buffer.hasRemaining()) {
                buffer.get();
            }
        }

        if (iconChunks.isEmpty()) return null;

        ArrayList<NativeImage> frames = new ArrayList<>();
        ArrayList<Integer> delays = new ArrayList<>();
        int hotspotX = 0;
        int hotspotY = 0;
        long pixels = 0;

        try {
            int steps = sequence.isEmpty() ? iconChunks.size() : sequence.size();
            if (steps > Pictures.FRAMES) throw new IOException("too long");
            for (int i = 0; i < steps; i++) {
                int iconIndex = sequence.isEmpty() ? i : sequence.get(i);
                if (iconIndex < 0 || iconIndex >= iconChunks.size()) continue;
                CursorFrame frame = decodeCursorContainer(iconChunks.get(iconIndex));
                if (frame == null || frame.image == null) throw new IOException("a broken icon");
                if (frames.isEmpty()) {
                    hotspotX = frame.hotspotX;
                    hotspotY = frame.hotspotY;
                }
                frames.add(frame.image);
                pixels += (long) frame.image.getWidth() * frame.image.getHeight();
                if (pixels > Pictures.MOST || frames.size() > Pictures.FRAMES) throw new IOException("too large");
                int rate = i < rates.size() ? rates.get(i) : defaultRateJiffies;
                delays.add(Math.max(20, Math.max(1, rate) * 1000 / 60));
            }

            DecodedImage decodedImage = DecodedImage.ofAnimated(frames, delays, hotspotX, hotspotY);
            if (decodedImage == null) {
                frames.forEach(NativeImage::close);
            }
            return decodedImage;
        } catch (Throwable e) {
            frames.forEach(NativeImage::close);
            if (e instanceof Error error) throw error;
            return null;
        }
    }

    private static NativeImage convertToNative(BufferedImage bi) {
        int w = bi.getWidth();
        int h = bi.getHeight();
        NativeImage nativeImage = new NativeImage(w, h, false);
        for (int y = 0; y < h; y += 64) {
            int lines = Math.min(64, h - y);
            int[] pixels = bi.getRGB(0, y, w, lines, null, 0, w);
            for (int i = 0; i < pixels.length; i++) {
                int pixel = pixels[i];
                pixels[i] = (pixel & 0xFF00FF00) | ((pixel >>> 16) & 0xFF) | ((pixel & 0xFF) << 16);
            }
            AuiServices.render().writeImagePixels(nativeImage, 0, y, w, lines, pixels);
        }
        return nativeImage;
    }

    private static CursorFrame decodeCursorContainer(byte[] data) {
        if (data == null || data.length < 22) return null;
        ByteBuffer buffer = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        int reserved = Short.toUnsignedInt(buffer.getShort());
        int type = Short.toUnsignedInt(buffer.getShort());
        int count = Short.toUnsignedInt(buffer.getShort());
        if (reserved != 0 || (type != 1 && type != 2) || count <= 0) return null;

        CursorDirEntry selected = null;
        for (int i = 0; i < count; i++) {
            if (buffer.remaining() < 16) return null;
            int widthRaw = Byte.toUnsignedInt(buffer.get());
            int heightRaw = Byte.toUnsignedInt(buffer.get());
            buffer.get(); // color count
            buffer.get(); // reserved
            int hotspotX = Short.toUnsignedInt(buffer.getShort());
            int hotspotY = Short.toUnsignedInt(buffer.getShort());
            int bytesInRes = buffer.getInt();
            int imageOffset = buffer.getInt();

            int width = widthRaw == 0 ? 256 : widthRaw;
            int height = heightRaw == 0 ? 256 : heightRaw;
            CursorDirEntry entry = new CursorDirEntry(width, height, hotspotX, hotspotY, bytesInRes, imageOffset);
            if (selected == null || (entry.width * entry.height) > (selected.width * selected.height)) {
                selected = entry;
            }
        }

        if (selected == null) return null;
        int end = selected.imageOffset + selected.bytesInRes;
        if (selected.imageOffset < 0 || end > data.length || selected.imageOffset >= end) return null;

        byte[] imageData = new byte[selected.bytesInRes];
        System.arraycopy(data, selected.imageOffset, imageData, 0, selected.bytesInRes);
        NativeImage image = decodeCursorImageData(imageData, selected.width, selected.height);
        if (image == null) return null;
        return new CursorFrame(image, selected.hotspotX, selected.hotspotY);
    }

    private static NativeImage decodeCursorImageData(byte[] imageData, int entryWidth, int entryHeight) {
        if (imageData.length >= 8
                && (imageData[0] & 0xFF) == 0x89
                && imageData[1] == 0x50
                && imageData[2] == 0x4E
                && imageData[3] == 0x47) {
            try (InputStream input = new ByteArrayInputStream(imageData)) {
                Pictures.check(imageData);
                return NativeImage.read(input);
            } catch (IOException e) {
                return null;
            }
        }

        ByteBuffer dib = ByteBuffer.wrap(imageData).order(ByteOrder.LITTLE_ENDIAN);
        if (dib.remaining() < 40) return null;

        int headerSize = dib.getInt();
        if (headerSize < 40 || imageData.length < headerSize) return null;

        int width = dib.getInt();
        int storedHeight = dib.getInt();
        dib.getShort(); // planes
        int bitCount = Short.toUnsignedInt(dib.getShort());
        int compression = dib.getInt();
        dib.getInt(); // size image
        dib.getInt(); // x ppm
        dib.getInt(); // y ppm
        dib.getInt(); // clr used
        dib.getInt(); // clr important

        if (width <= 0) width = entryWidth;
        int height = storedHeight > 0 ? storedHeight / 2 : entryHeight;
        if (height <= 0) height = entryHeight;
        if ((long) width * height > Pictures.MOST) return null;

        int xorOffset = headerSize;
        if (bitCount <= 8) {
            int colorCount = 1 << bitCount;
            xorOffset += colorCount * 4;
        }
        if (xorOffset >= imageData.length) return null;

        int rowStride;
        boolean hasAlpha = false;
        if (compression == 0 && bitCount == 32) {
            rowStride = width * 4;
            hasAlpha = scanForAlpha(imageData, xorOffset, width, height, rowStride);
        } else if (compression == 0 && bitCount == 24) {
            rowStride = align4(width * 3);
        } else if (compression == 0 && bitCount == 8) {
            rowStride = align4(width);
        } else {
            return null;
        }

        int andOffset = xorOffset + rowStride * height;
        int andStride = align4((width + 7) / 8);
        NativeImage image = new NativeImage(width, height, false);

        for (int y = 0; y < height; y++) {
            int srcY = height - 1 - y;
            int xorRow = xorOffset + srcY * rowStride;
            int andRow = andOffset + srcY * andStride;
            for (int x = 0; x < width; x++) {
                int a = 255;
                int r;
                int g;
                int b;
                if (bitCount == 32) {
                    int pixelOffset = xorRow + x * 4;
                    if (pixelOffset + 3 >= imageData.length) {
                        image.close();
                        return null;
                    }
                    b = imageData[pixelOffset] & 0xFF;
                    g = imageData[pixelOffset + 1] & 0xFF;
                    r = imageData[pixelOffset + 2] & 0xFF;
                    a = imageData[pixelOffset + 3] & 0xFF;
                    if (!hasAlpha && isMaskTransparent(imageData, andRow, x)) {
                        a = 0;
                    }
                } else if (bitCount == 24) {
                    int pixelOffset = xorRow + x * 3;
                    if (pixelOffset + 2 >= imageData.length) {
                        image.close();
                        return null;
                    }
                    b = imageData[pixelOffset] & 0xFF;
                    g = imageData[pixelOffset + 1] & 0xFF;
                    r = imageData[pixelOffset + 2] & 0xFF;
                    if (isMaskTransparent(imageData, andRow, x)) {
                        a = 0;
                    }
                } else {
                    int pixelOffset = xorRow + x;
                    if (pixelOffset >= imageData.length) {
                        image.close();
                        return null;
                    }
                    int paletteOffset = headerSize + (imageData[pixelOffset] & 0xFF) * 4;
                    if (paletteOffset + 3 >= imageData.length) {
                        image.close();
                        return null;
                    }
                    b = imageData[paletteOffset] & 0xFF;
                    g = imageData[paletteOffset + 1] & 0xFF;
                    r = imageData[paletteOffset + 2] & 0xFF;
                    if (isMaskTransparent(imageData, andRow, x)) {
                        a = 0;
                    }
                }
                int abgr = (a << 24) | (b << 16) | (g << 8) | r;
                AuiServices.render().setImagePixel(image, x, y, abgr);
            }
        }

        return image;
    }

    private static boolean scanForAlpha(byte[] imageData, int xorOffset, int width, int height, int rowStride) {
        for (int y = 0; y < height; y++) {
            int row = xorOffset + y * rowStride;
            for (int x = 0; x < width; x++) {
                int pixelOffset = row + x * 4 + 3;
                if (pixelOffset >= imageData.length) return false;
                if ((imageData[pixelOffset] & 0xFF) != 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isMaskTransparent(byte[] imageData, int andRow, int x) {
        int byteOffset = andRow + (x / 8);
        if (byteOffset < 0 || byteOffset >= imageData.length) return false;
        int bit = 7 - (x % 8);
        return ((imageData[byteOffset] >> bit) & 1) != 0;
    }

    private static int align4(int value) {
        return (value + 3) & ~3;
    }

    private static int fourCC(String value) {
        return value.charAt(0)
                | (value.charAt(1) << 8)
                | (value.charAt(2) << 16)
                | (value.charAt(3) << 24);
    }

    private static int getFrameDelay(ImageReader reader, int imageIndex) throws IOException {
        int delayTime = 100;
        IIOMetadata metadata = reader.getImageMetadata(imageIndex);
        String metaFormatName = metadata.getNativeMetadataFormatName();
        Node root = metadata.getAsTree(metaFormatName);
        NodeList children = root.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeName().equalsIgnoreCase("GraphicControlExtension")) {
                NamedNodeMap attributes = node.getAttributes();
                Node delayNode = attributes.getNamedItem("delayTime");
                if (delayNode != null) {
                    delayTime = Integer.parseInt(delayNode.getNodeValue()) * 10;
                }
            }
        }
        return Math.max(delayTime, 20);
    }

    private static TextureInfo uploadImage(String cacheKey, NativeImage image) {
        AuiRenderService render = AuiServices.render();
        AuiResourceService resources = AuiServices.resources();
        Object texture = render.createDynamicTexture(cacheKey, image, false);
        render.uploadTextureRegion(texture, image, 0, 0, image.getWidth(), image.getHeight(), false);
        TextureKey key = resources.locationOf(cacheKey);
        render.registerTexture(texture, resources.textureLocation(key));
        return new TextureInfo(texture, cacheKey, image.getWidth(), image.getHeight());
    }

    public interface ITexture {
        String getKey();

        int getWidth();

        int getHeight();

        default int getHotspotX() {
            return 0;
        }

        default int getHotspotY() {
            return 0;
        }

        void destroy();
    }

    private record TextureInfo(Object texture, String key, int width, int height) {
    }

    public static class StaticTexture implements ITexture {
        private final Object texture;
        private final String key;
        private final int width;
        private final int height;
        private final int hotspotX;
        private final int hotspotY;

        public StaticTexture(Object texture, String key, int width, int height, int hotspotX, int hotspotY) {
            this.texture = texture;
            this.key = key;
            this.width = width;
            this.height = height;
            this.hotspotX = hotspotX;
            this.hotspotY = hotspotY;
        }

        @Override
        public String getKey() {
            return key;
        }

        @Override
        public int getWidth() {
            return width;
        }

        @Override
        public int getHeight() {
            return height;
        }

        @Override
        public int getHotspotX() {
            return hotspotX;
        }

        @Override
        public int getHotspotY() {
            return hotspotY;
        }

        @Override
        public void destroy() {
            Object texture = this.texture;
            AuiServices.render().recordRenderCall(() ->
                    AuiServices.render().closeTexture(texture));
        }
    }

    public static class AnimatedTexture implements ITexture {
        private final List<Frame> frames;
        private final int width;
        private final int height;
        private final int totalDuration;
        private final int hotspotX;
        private final int hotspotY;
        public AnimatedTexture(List<Frame> frames, int width, int height, int hotspotX, int hotspotY) {
            this.frames = frames;
            this.width = width;
            this.height = height;
            this.totalDuration = frames.stream().mapToInt(Frame::durationMs).sum();
            this.hotspotX = hotspotX;
            this.hotspotY = hotspotY;
        }

        @Override
        public String getKey() {
            if (frames.isEmpty()) return null;
            if (totalDuration == 0) return frames.get(0).key;
            long now = System.currentTimeMillis();
            long cycleTime = now % totalDuration;
            int currentTimer = 0;
            for (Frame frame : frames) {
                currentTimer += frame.durationMs;
                if (cycleTime < currentTimer) return frame.key;
            }
            return frames.get(0).key;
        }

        @Override
        public int getWidth() {
            return width;
        }

        @Override
        public int getHeight() {
            return height;
        }

        @Override
        public int getHotspotX() {
            return hotspotX;
        }

        @Override
        public int getHotspotY() {
            return hotspotY;
        }

        @Override
        public void destroy() {
            for (Frame frame : frames) {
                Object texture = frame.texture();
                AuiServices.render().recordRenderCall(() ->
                        AuiServices.render().closeTexture(texture));
            }
        }

        public record Frame(String key, Object texture, int durationMs) {
        }
    }

    private record CursorDirEntry(int width, int height, int hotspotX, int hotspotY, int bytesInRes, int imageOffset) {
    }

    private record CursorFrame(NativeImage image, int hotspotX, int hotspotY) {
    }
}
