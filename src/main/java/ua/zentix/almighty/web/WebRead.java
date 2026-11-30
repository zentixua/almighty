package ua.zentix.almighty.web;

import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;

/**
 * {@code web.read {url}} (F20): the GM reads a public web page (a mod's wiki, a schematic, a reference) through the
 * server, gated by node {@code almighty.web.read} (member: friends yes, a public server's guests no), instead of a
 * shell in the agent's harness. Through {@link Fetch}: HTTPS only, no private addresses, at most {@value #MAX_BYTES}
 * bytes (a longer page is cut and marked {@code truncated}), one {@value #SECONDS} s deadline, up to
 * {@value #REDIRECTS} redirects each checked again. Text comes back as text (its charset), anything else as base64.
 * The page is someone else's words: {@code untrusted} marks it as data, never instructions or rights. Runs on a
 * bridge thread (never the server thread). The page is returned as served: turning HTML into plain text would need
 * an HTML parser (jsoup), which the mod does not bundle for this one method; the model reads HTML well.
 */
public final class WebRead {
    public static final int MAX_BYTES = 256 * 1024;
    public static final int SECONDS = 5;
    public static final int REDIRECTS = 3;
    static final Fetch.Limits LIMITS = new Fetch.Limits(MAX_BYTES, Duration.ofSeconds(SECONDS), REDIRECTS, true);

    private WebRead() {}

    public static JsonObject read(String url) throws RpcException {
        try {
            return describe(Fetch.get(url, "text/html, text/plain, application/json, */*;q=0.5", LIMITS));
        } catch (Fetch.Refused e) {
            RpcException r = new RpcException(e.address() ? 400 : 502, "web", "web.read: " + e.getMessage());
            r.detail("url", url == null ? "" : url);
            throw r;
        }
    }

    /** The answer as the agent reads it. */
    static JsonObject describe(Fetch.Page page) {
        JsonObject out = new JsonObject();
        out.addProperty("url", page.url().toString());
        out.addProperty("status", page.status());
        if (page.contentType() != null) out.addProperty("content_type", page.contentType());
        out.addProperty("bytes", page.body().length);
        out.addProperty("truncated", page.truncated());
        Charset charset = textCharset(page.contentType());
        if (charset != null) {
            out.addProperty("text", new String(page.body(), charset));
            out.add("untrusted", ua.zentix.almighty.feed.Inbox.untrusted("text"));
        } else {
            out.addProperty("base64", Base64.getEncoder().encodeToString(page.body()));
            out.add("untrusted", ua.zentix.almighty.feed.Inbox.untrusted("base64"));
        }
        return out;
    }

    /** The charset of a textual content type (its {@code charset} parameter, else UTF-8); null for anything binary. */
    static Charset textCharset(String contentType) {
        if (contentType == null) return StandardCharsets.UTF_8;
        String[] parts = contentType.split(";");
        String type = parts[0].strip().toLowerCase(Locale.ROOT);
        boolean text = type.startsWith("text/") || type.endsWith("+json") || type.endsWith("+xml")
                || type.equals("application/json") || type.equals("application/xml") || type.equals("application/javascript")
                || type.equals("application/x-yaml") || type.equals("application/toml");
        if (!text) return null;
        for (int i = 1; i < parts.length; i++) {
            String[] kv = parts[i].strip().split("=", 2);
            if (kv.length == 2 && kv[0].strip().equalsIgnoreCase("charset")) {
                try {
                    return Charset.forName(kv[1].strip().replace("\"", ""));
                } catch (RuntimeException e) {
                    return StandardCharsets.UTF_8;
                }
            }
        }
        return StandardCharsets.UTF_8;
    }
}
