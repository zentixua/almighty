package ua.zentix.almighty.pack;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/**
 * SPIKE (vision plan Q2b): resource packs served from the bridge's own HTTP server at {@code /pack/<sha1>.zip} from
 * {@code <world>/almighty/packs/<sha1>.zip}. No bearer token (a game client sends none); the name is the zip's SHA-1,
 * which the client checks anyway. GET only; nothing else is reachable through this path.
 */
public final class PackServer implements HttpHandler {
    private static final Pattern NAME = Pattern.compile("/pack/([0-9a-f]{40})\\.zip");
    private final Path dir;
    public static volatile long served;

    public PackServer(Path dir) {
        this.dir = dir;
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        try (ex) {
            var m = NAME.matcher(ex.getRequestURI().getPath());
            if (!ex.getRequestMethod().equals("GET") || !m.matches()) {
                ex.sendResponseHeaders(404, -1);
                return;
            }
            Path f = dir.resolve(m.group(1) + ".zip");
            if (!Files.isRegularFile(f)) {
                ex.sendResponseHeaders(404, -1);
                return;
            }
            ex.getResponseHeaders().set("Content-Type", "application/zip");
            ex.sendResponseHeaders(200, Files.size(f));
            try (OutputStream out = ex.getResponseBody()) {
                Files.copy(f, out);
            }
            served++;
        }
    }
}
