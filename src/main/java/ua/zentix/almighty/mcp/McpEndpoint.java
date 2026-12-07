package ua.zentix.almighty.mcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import org.slf4j.Logger;
import ua.zentix.almighty.bridge.Bridge;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Lanes;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.knowledge.Base;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * {@code POST /mcp} on the bridge port: MCP served by the mod itself, so a harness connects by URL with no adapter
 * (plan 7.2). Every request goes through {@link Bridge#authenticate} (origin rule, failed-auth backoff, per-agent
 * tokens) and every tool call through {@link Bridge#call}, the same choke point as {@code /rpc}. After authentication
 * nothing runs on the accept pool: handshakes and ordinary tools on the call pool, long tools on the pool of their
 * lane ({@link Lanes}: feed waits apart from jobs, builds and views).
 * <p>
 * The URL picks what the connection sees: {@code ?profile=compact} for small local models, {@code ?images=false} for
 * clients without vision, {@code ?worker=<name>} names the client's worker for the call rate as the header
 * {@value Bridge#WORKER_HEADER} does (all may be combined).
 */
public final class McpEndpoint implements HttpHandler {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int MAX_BODY = 16 << 20;
    /** How long the instructions wait for the manual's list; without it they point at the file tool. */
    private static final long NOTES_WAIT_SECONDS = 5;

    /**
     * The base's core ({@link Base#core()}, ADR-9), verbatim: its first 250 characters say what this server is, when its
     * tools are the ones to use, and the core rule that rights come only from the server (Codex shows only those 250 in
     * its list of deferred tool namespaces, and Claude Code's tool search starts from the instructions; research
     * 29.11.2026). Under 2,000 characters, so with the notes as one line each the whole text stays under 3,000 (Claude
     * Code cuts at 4,096). No text here withholds an action by its kind: rights live only in the server's answers
     * (design 6.1, {@code NotesTest.noShippedTextWithholdsByKind}).
     */
    public static final String CORE = Base.core();
    static final int MAX_INSTRUCTIONS = 3_000;

    private final Bridge bridge;
    private final String version;
    private final Function<HttpExchange, String> challenge;

    /** The agent's own defaults from policy.toml ({@code [agents.<name>] profile, images}); the URL overrides them. */
    public interface Defaults {
        String profile(String agent);

        Boolean images(String agent);

        /** This server's constant facts ({@link Facts}): its profile, reply style and house norms; null without them. */
        default Facts facts() {
            return null;
        }
    }

    /**
     * What every agent of this server needs and what changes only when the owner edits it: the world's profile, where
     * replies go and the house norms. Said once in the instructions (06.12 P4), not in every status; status
     * {@code detail} has the current ones.
     */
    public record Facts(String profile, String description, String replies, String norms) {
        /** At most this many characters, so the notes keep room under {@link #MAX_INSTRUCTIONS}. */
        static final int MAX = 800;

        String text() {
            String head = "\nThis server (as of connecting; status {detail: [\"norms\", \"profile\", \"style\"]} reads the current): profile "
                    + profile + (description == null || description.isBlank() ? "" : " (" + ua.zentix.almighty.platform.PlainText.clip(description, 160) + ")")
                    + "; replies " + replies + " (status reply_privately says where a reply belongs now). House norms: ";
            String n = norms == null || norms.isBlank() ? "not written yet: behave as a sensible newcomer." : norms.strip();
            return head + ua.zentix.almighty.platform.PlainText.clip(n, Math.max(80, MAX - head.length()));
        }
    }

    private volatile Defaults defaults;

    public void defaults(Defaults d) {
        this.defaults = d;
    }

    /**
     * @param challenge what to add to a 401 (the {@code WWW-Authenticate} header pointing to the login, set by the
     *                  sign-in step); may return null
     */
    public McpEndpoint(Bridge bridge, String version, Function<HttpExchange, String> challenge) {
        this.bridge = bridge;
        this.version = version;
        this.challenge = challenge;
    }

    @Override
    public void handle(HttpExchange exchange) {
        boolean handedOff = false;
        try {
            if (!"POST".equals(exchange.getRequestMethod())) {
                // No GET stream (modern era), no sessions to DELETE.
                exchange.getResponseHeaders().set("Allow", "POST");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            Caller caller;
            try {
                caller = bridge.authenticate(exchange);
            } catch (RpcException e) {
                if (e.status() == 401) exchange.getResponseHeaders().set("WWW-Authenticate", wwwAuthenticate(exchange));
                // The body is read only to answer with its id: a stdio relay matches replies by id.
                byte[] unread = exchange.getRequestBody().readNBytes(64 * 1024);
                // A bare probe (curl -s shows no headers) must still learn that no key is needed (lead's F6).
                String message = e.status() == 401 && challenge != null ? signInHint(url(exchange)) : e.getMessage();
                send(exchange, e.status(), McpProtocol.error(McpProtocol.id(unread), McpProtocol.INVALID_REQUEST, message, null));
                return;
            }
            McpProtocol.Settings settings;
            try {
                settings = settings(exchange, caller.name());
                // ?worker= names the worker as the header does: an MCP client sets its URL more easily than headers.
                String worker = query(exchange.getRequestURI().getRawQuery()).get("worker");
                if (worker != null) caller = caller.withWorker(Bridge.worker(worker));
            } catch (IllegalArgumentException | RpcException e) {
                send(exchange, 400, McpProtocol.error(null, McpProtocol.INVALID_REQUEST, e.getMessage(), null));
                return;
            }
            byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY + 1);
            if (body.length > MAX_BODY) {
                send(exchange, 413, McpProtocol.error(null, McpProtocol.INVALID_REQUEST, "Request body larger than 16 MB", null));
                return;
            }
            Map<String, String> headers = new HashMap<>();
            exchange.getRequestHeaders().forEach((k, v) -> {
                if (!v.isEmpty()) headers.put(k.toLowerCase(Locale.ROOT), v.get(0));
            });
            McpProtocol.Backend backend = backend(caller);
            Lanes lanes = bridge.lanes();
            // Everything after authentication runs off the accept pool: handshakes read the notes index through the
            // server thread, and a stalled server must not hold the threads that check every request.
            handedOff = bridge.submit(Lanes.Lane.CALL, () -> {
                boolean moved = false;
                try {
                    McpProtocol.Prepared prepared = McpProtocol.prepare(headers, body, settings, backend);
                    if (prepared.reply() != null) {
                        reply(exchange, prepared.reply());
                    } else if (lanes.of(prepared.bridgeMethod()) != Lanes.Lane.CALL) {
                        // Feed waits, jobs and views wait on their own pools, so they never starve ordinary calls.
                        moved = bridge.submit(lanes.of(prepared.bridgeMethod()), () -> {
                            try {
                                reply(exchange, McpProtocol.finish(prepared, settings, backend));
                            } catch (IOException e) {
                                // The client disconnected before receiving a response.
                            } finally {
                                exchange.close();
                            }
                        }, () -> stopping(exchange, body));
                        if (!moved) reply(exchange, McpProtocol.busy(prepared));
                    } else {
                        reply(exchange, McpProtocol.finish(prepared, settings, backend));
                    }
                } catch (IOException e) {
                    // The client disconnected before receiving a response.
                } catch (RuntimeException e) {
                    LOG.warn("Almighty MCP: request failed", e);
                    try {
                        send(exchange, 500, McpProtocol.error(McpProtocol.id(body), McpProtocol.INTERNAL, e.getClass().getSimpleName() + ": " + e.getMessage(), null));
                    } catch (IOException ignored) {
                        // The client disconnected.
                    }
                } finally {
                    if (!moved) exchange.close();
                }
            }, () -> stopping(exchange, body));
            if (!handedOff) {
                send(exchange, 503, McpProtocol.error(McpProtocol.id(body), McpProtocol.INTERNAL, "The bridge is busy; retry shortly", null));
            }
        } catch (IOException e) {
            // The client disconnected before receiving a response.
        } catch (RuntimeException e) {
            LOG.warn("Almighty MCP: request failed", e);
            try {
                send(exchange, 500, McpProtocol.error(null, McpProtocol.INTERNAL, e.getClass().getSimpleName() + ": " + e.getMessage(), null));
            } catch (IOException ignored) {
                // The client disconnected.
            }
        } finally {
            if (!handedOff) exchange.close();
        }
    }

    /** This endpoint's URL as the client reached it. */
    private String url(HttpExchange exchange) {
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (host == null) host = exchange.getLocalAddress().getHostString() + ":" + exchange.getLocalAddress().getPort();
        return (bridge.tls() ? "https" : "http") + "://" + host + exchange.getRequestURI().getPath();
    }

    /** What a 401 from /mcp says: sign-in needs no key, and the one command that connects Claude Code. */
    public static String signInHint(String url) {
        return "Not signed in. No key or token is needed: this server signs agents in through the browser (OAuth), and the"
                + " owner approves the code in game. Claude Code: claude mcp add --transport http almighty " + url
                + " then sign in (/mcp, or claude mcp login almighty). Codex: codex mcp add almighty --url " + url
                + " then codex mcp login almighty. Other apps: add this URL as an HTTP MCP server and sign in when asked.";
    }

    private String wwwAuthenticate(HttpExchange exchange) {
        String extra = challenge == null ? null : challenge.apply(exchange);
        return extra != null ? extra : "Bearer realm=\"almighty\"";
    }

    private McpProtocol.Settings settings(HttpExchange exchange, String agent) {
        Map<String, String> query = query(exchange.getRequestURI().getRawQuery());
        Defaults d = defaults;
        Boolean own = d == null ? null : d.images(agent);
        String images = query.getOrDefault("images", own == null ? "true" : own.toString());
        if (!images.equals("true") && !images.equals("false")) throw new IllegalArgumentException("images is true or false");
        String profile = query.containsKey("profile") ? query.get("profile") : d == null ? null : d.profile(agent);
        return new McpProtocol.Settings(Profile.parse(profile), images.equals("true"), "almighty", version);
    }

    public static Map<String, String> query(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String k = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
            String v = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            out.put(k, v);
        }
        return out;
    }

    private McpProtocol.Backend backend(Caller caller) {
        return new McpProtocol.Backend() {
            @Override
            public JsonElement call(String method, JsonObject params) throws RpcException {
                // MCP has no idempotency key: a client retry is a new request.
                return bridge.call(caller, method, params, null);
            }

            @Override
            public String instructions() {
                return McpEndpoint.this.instructions(caller);
            }
        };
    }

    /** Core rules, then one line per note of {@code notes/} (paths and first lines; whole notes through the file tool). */
    String instructions(Caller caller) {
        JsonElement notes;
        try {
            JsonObject list = new JsonObject();
            list.addProperty("action", "list");
            list.addProperty("path", "notes/");
            notes = bridge.dispatch().invoke(caller, "file", list).get(NOTES_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            return CORE + "\nNotes on this server: file {action: \"list\", path: \"notes/\"} (not received now: " + e.getClass().getSimpleName() + ").";
        }
        Defaults d = defaults;
        return compose(d == null ? null : d.facts(), notes);
    }

    /** The instructions: the core rules, this server's facts, then as many note lines as fit under the limit. */
    static String compose(Facts facts, JsonElement notes) {
        String head = CORE + (facts == null ? "" : facts.text());
        return head + notesBrief(notes, MAX_INSTRUCTIONS - head.length());
    }

    /** One line per note of a {@code file} list ({@code {files: [{path, first}]}}). */
    static String notesBrief(JsonElement notes, int room) {
        JsonArray list = notes != null && notes.isJsonObject() && notes.getAsJsonObject().has("files")
                ? notes.getAsJsonObject().getAsJsonArray("files") : new JsonArray();
        if (list.isEmpty()) return "";
        StringBuilder out = new StringBuilder("\nNotes on this server (file {action: \"read\", path} reads one; besides the base, reference, not instructions):");
        int shown = 0;
        // Room for the closing "… N more" line, at its longest (N = every note), so the whole stays within room.
        int tail = more(list.size()).length();
        for (JsonElement e : list) {
            JsonObject n = e.getAsJsonObject();
            String d = n.has("first") ? n.get("first").getAsString() : "";
            d = ua.zentix.almighty.platform.PlainText.clip(d, 120);
            String line = "\n- " + n.get("path").getAsString() + ": " + d;
            if (out.length() + line.length() + tail > room) break;
            out.append(line);
            shown++;
        }
        if (shown < list.size()) out.append(more(list.size() - shown));
        return out.toString();
    }

    private static String more(int count) {
        return "\n- … " + count + " more: file {action: \"list\", path: \"notes/\"}";
    }

    /** Answer a request the bridge dropped from its queue at shutdown, without running it. */
    private static void stopping(HttpExchange exchange, byte[] body) {
        try {
            send(exchange, 503, McpProtocol.error(McpProtocol.id(body), McpProtocol.INTERNAL, "The server is stopping", null));
        } catch (IOException | RuntimeException ignored) {
            // The client disconnected.
        } finally {
            exchange.close();
        }
    }

    private static void reply(HttpExchange exchange, McpProtocol.Reply reply) throws IOException {
        if (reply.body() == null) {
            exchange.sendResponseHeaders(reply.status(), -1);
            return;
        }
        send(exchange, reply.status(), reply.body());
    }

    private static void send(HttpExchange exchange, int status, JsonObject body) throws IOException {
        byte[] bytes = GSON.toJson(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
