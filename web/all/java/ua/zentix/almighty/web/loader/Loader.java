package ua.zentix.almighty.web.loader;

import ua.zentix.almighty.web.spi.AuiServices;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Base64;

/**
 * Where a page's pictures, fonts and styles come from. Written for Almighty in place of ApricityUI's loader, which also
 * read the game's folders and the network: here there are the resource packs (the game's and the mods' own among them)
 * by {@code namespace:path}, the engine's own files by plain name, and what the page itself carries in a {@code data:} address.
 */
public final class Loader {
    private static final int LONGEST = 8 << 20;

    private Loader() {}

    /** The bytes behind an address, or null: there is no such file, or it leads out of the game. */
    public static InputStream getResourceStream(String path) {
        if (path == null || path.isBlank()) return null;
        if (isData(path)) return data(path);
        if (path.contains("..") || path.contains("//")) return null;
        String name = path.startsWith("/") ? path.substring(1) : path;
        return AuiServices.resources().openResource(name.indexOf(':') >= 0 ? name : "page/" + name).orElse(null);
    }

    public static byte[] bytes(String path) throws IOException {
        try (InputStream in = getResourceStream(path)) {
            if (in == null) throw new IOException("a page reads the resource packs and data: addresses only, and there is no " + shown(path));
            byte[] all = in.readNBytes(LONGEST + 1);
            if (all.length > LONGEST) throw new IOException(shown(path) + " is over 8 MiB");
            return all;
        }
    }

    /** The same of a resource pack only. */
    public static byte[] pack(String path) throws IOException {
        if (path == null || isData(path)) throw new IOException("a font comes from a resource pack");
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
        if (isRemotePath(name)) return name;
        if (name.startsWith("/")) return name.substring(1);
        ArrayDeque<String> way = new ArrayDeque<>();
        String base = context == null || context.lastIndexOf('/') < 0 ? "" : context.substring(0, context.lastIndexOf('/') + 1);
        for (String part : (base + name).split("/")) {
            if (part.equals("..")) way.pollLast();
            else if (!part.isEmpty() && !part.equals(".")) way.addLast(part);
        }
        return String.join("/", way);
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
