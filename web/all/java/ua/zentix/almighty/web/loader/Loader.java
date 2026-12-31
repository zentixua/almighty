package ua.zentix.almighty.web.loader;

import ua.zentix.almighty.web.resource.RoundGradient;
import ua.zentix.almighty.web.spi.AuiServices;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where a page's pictures, fonts and styles come from. Written for Almighty in place of ApricityUI's loader, which also
 * read the game's folders and the network: here there are the resource packs (the game's and the mods' own among them)
 * by {@code namespace:path}, the server's files by {@code media/<name>} ({@link Media}), the engine's own files by plain name, and what the page itself carries in a {@code data:} address.
 */
public final class Loader {
    private static final int LONGEST = 8 << 20;

    /** The server's files under {@code media/}, by name. */
    public interface Media {
        /** The name as a page's address: another one once the file is another. */
        String address(String path);

        /** Its bytes if they are here, else null, and then they are asked for. */
        byte[] now(String path);

        /** Its bytes, waiting for them; the reason when they do not come. */
        byte[] read(String path) throws IOException;
    }

    private static final String MEDIA = "media/";
    /** Set by the client part; null: there is no server to ask. */
    public static volatile Media media;

    /** What programs hold behind {@code blob:} addresses, which nobody can guess. */
    private static final Map<String, byte[]> BLOBS = new ConcurrentHashMap<>();

    private Loader() {}

    /** An address for these bytes, until {@link #revoke}. */
    public static String blob(byte[] bytes) {
        String url = "blob:" + UUID.randomUUID();
        BLOBS.put(url, bytes);
        return url;
    }

    public static void revoke(String url) {
        BLOBS.remove(url);
    }

    /** The name of the server's file an address stands for ({@code media/<name>}, with what a page or {@link Media#address} added), else null. */
    private static String media(String path) {
        String name = path.startsWith("/") ? path.substring(1) : path;
        return media != null && name.startsWith(MEDIA) ? name.replaceFirst("[?#].*", "").toLowerCase(java.util.Locale.ROOT) : null;
    }

    /** The bytes behind an address, or null: there is no such file, or it leads out of the game. */
    public static InputStream getResourceStream(String path) {
        if (path == null || path.isBlank()) return null;
        if (isData(path)) return data(path);
        if (path.startsWith("blob:")) return BLOBS.get(path) instanceof byte[] b ? new ByteArrayInputStream(b) : null;
        if (path.contains("..") || path.contains("//")) return null;
        String name = path.startsWith("/") ? path.substring(1) : path, file = media(path);
        if (file != null) {
            byte[] here = media.now(file);
            return here == null ? null : new ByteArrayInputStream(here);
        }
        return AuiServices.resources().openResource(name.indexOf(':') >= 0 ? name : "page/" + name).orElse(null);
    }

    public static byte[] bytes(String path) throws IOException {
        String file = path == null || path.contains("..") ? null : media(path);
        if (file != null) return media.read(file);
        try (InputStream in = getResourceStream(path)) {
            if (in == null && path != null && path.matches("(?is)https?:.*")) {
                throw new IOException("a page reads no web address: file {action: \"write\", path: \"media/<name>\", text: {url: \"https://...\"}} has the server"
                        + " keep it, then src or url() is media/<name>; not shown: " + shown(path));
            }
            if (in == null) throw new IOException("a page reads media/<name> (a file of yours), <namespace>:<path> of a resource pack and data: addresses, and there is no " + shown(path));
            byte[] all = in.readNBytes(LONGEST + 1);
            if (all.length > LONGEST) throw new IOException(shown(path) + " is over 8 MiB");
            return all;
        }
    }

    /** The same of a resource pack only. */
    public static byte[] pack(String path) throws IOException {
        if (path == null || isData(path) || media(path) != null) throw new IOException("a font comes from a resource pack");
        return bytes(path);
    }

    /** Whether an address is whole ({@code namespace:path}, {@code data:…}), not one inside the page's own folder. */
    public static boolean isRemotePath(String path) {
        return path != null && path.indexOf(':') >= 0;
    }

    /** An address in a page, as the page's own address and the relative one make it. Whole addresses stay as they are. */
    public static String resolve(String context, String raw) {
        if (raw == null || raw.isBlank()) return "";
        String name = raw.trim();
        // The engine's own word for a gradient it paints.
        if (name.startsWith(RoundGradient.ADDRESS)) return "";
        if (isRemotePath(name)) return name;
        if (name.startsWith("/")) return named(name.substring(1));
        ArrayDeque<String> way = new ArrayDeque<>();
        String base = context == null || context.lastIndexOf('/') < 0 ? "" : context.substring(0, context.lastIndexOf('/') + 1);
        for (String part : (base + name).split("/")) {
            if (part.equals("..")) way.pollLast();
            else if (!part.isEmpty() && !part.equals(".")) way.addLast(part);
        }
        return named(String.join("/", way));
    }

    private static String named(String path) {
        String file = media(path);
        return file == null ? path : media.address(file);
    }

    public static String readGlobalCSS() {
        try {
            return new String(bytes("global.css"), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    private static boolean isData(String path) {
        return path.regionMatches(true, 0, "data:", 0, 5);
    }

    private static InputStream data(String url) {
        int comma = url.indexOf(',');
        if (comma < 0) return null;
        String body = url.substring(comma + 1);
        try {
            if (url.substring(0, comma).endsWith(";base64")) return new ByteArrayInputStream(Base64.getMimeDecoder().decode(body));
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(body.length());
            for (int at = 0; at < body.length(); ) {
                int percent = body.charAt(at) == '%' ? at : body.indexOf('%', at), end = percent < 0 ? body.length() : percent;
                bytes.writeBytes(body.substring(at, end).getBytes(StandardCharsets.UTF_8));
                if (percent >= 0) bytes.write(Integer.parseInt(body, percent + 1, percent + 3, 16));
                at = percent < 0 ? end : percent + 3;
            }
            return new ByteArrayInputStream(bytes.toByteArray());
        } catch (IllegalArgumentException | IndexOutOfBoundsException broken) {
            return null;
        }
    }

    private static String shown(String path) {
        return path.length() > 80 ? path.substring(0, 80) + "…" : path;
    }
}
