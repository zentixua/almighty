package ua.zentix.almighty.mcp.signin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ua.zentix.almighty.web.Fetch;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Client ID Metadata Documents: a client whose id is an HTTPS URL (Claude Code
 * {@code https://claude.ai/oauth/claude-code-client-metadata}, ChatGPT, Codex) is described by the JSON document at
 * that URL. Fetched through the mod's outbound guard ({@link Fetch}: HTTPS only, no private, loopback or link-local
 * addresses), at most 16 KB, one 6 s deadline for the whole answer, no redirects; the URL also needs a path.
 */
public final class ClientMetadata {
    static final int MAX_BYTES = 16 * 1024;
    private static final Fetch.Limits LIMITS = new Fetch.Limits(MAX_BYTES, Duration.ofSeconds(6), 0, false);

    private ClientMetadata() {}

    /** Whether a client id is a metadata document URL (and not a registered id). */
    public static boolean isUrl(String clientId) {
        return clientId.startsWith("https://");
    }

    public static JsonObject fetch(String url) throws SignIn.OAuthError {
        URI uri;
        try {
            uri = Fetch.https(url);
        } catch (Fetch.Refused e) {
            throw new SignIn.OAuthError(400, "invalid_client", "A client id URL is https with a path and no fragment");
        }
        if (uri.getRawPath() == null || uri.getRawPath().isEmpty() || uri.getRawPath().equals("/")) {
            throw new SignIn.OAuthError(400, "invalid_client", "A client id URL is https with a path and no fragment");
        }
        Fetch.Page page;
        try {
            page = Fetch.get(url, "application/json", LIMITS);
        } catch (Fetch.Refused e) {
            throw new SignIn.OAuthError(400, "invalid_client", "Could not read the client metadata document: " + e.getMessage());
        }
        if (page.status() != 200) throw new SignIn.OAuthError(400, "invalid_client", "The client metadata document answered " + page.status());
        try {
            JsonElement doc = JsonParser.parseString(new String(page.body(), StandardCharsets.UTF_8));
            if (!doc.isJsonObject()) throw new SignIn.OAuthError(400, "invalid_client", "The client metadata document is not a JSON object");
            return doc.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new SignIn.OAuthError(400, "invalid_client", "Could not read the client metadata document");
        }
    }
}
