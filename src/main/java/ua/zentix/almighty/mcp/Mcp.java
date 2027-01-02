package ua.zentix.almighty.mcp;

import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Bridge;
import ua.zentix.almighty.mcp.signin.SignIn;
import ua.zentix.almighty.mcp.signin.SignInEndpoints;
import ua.zentix.almighty.platform.Mc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * The agent side of the bridge port: {@code /mcp}, the sign-in endpoints, and what {@code /almighty connect} shows.
 * Mounted on the running bridge at server start.
 */
public final class Mcp {
    private static final Logger LOG = LogUtils.getLogger();

    private final SignIn signIn;
    private final String mcpUrl;
    private final String ownUrl;
    private final boolean publicHttps;

    private Mcp(SignIn signIn, String mcpUrl, boolean publicHttps, String ownUrl) {
        this.ownUrl = ownUrl;
        this.signIn = signIn;
        this.mcpUrl = mcpUrl;
        this.publicHttps = publicHttps;
    }

    public static Mcp mount(MinecraftServer server, Bridge bridge, Path configDir, String host, String publicUrl, java.util.Set<String> allowedOrigins) {
        Agents agents = bridge.agents();
        SignIn signIn = new SignIn(configDir.resolve("oauth"), new SignIn.Issuer() {
            @Override
            public String issue(String name) throws IOException {
                Path file = agents.get(name) != null ? agents.revoke(name) : agents.add(name);
                return Files.readString(file, StandardCharsets.UTF_8).strip();
            }

            @Override
            public boolean elevated(String name) {
                ua.zentix.almighty.GmServer gm = ua.zentix.almighty.GmServer.of(server);
                if (gm == null) return false;
                return gm.policies().current().ceiling(name).compareTo(ua.zentix.almighty.policy.Policy.defaultCeiling(name)) > 0;
            }

            @Override
            public String current(String name) throws IOException {
                var a = agents.get(name);
                return a == null || a.file() == null ? null : Files.readString(a.file(), StandardCharsets.UTF_8).strip();
            }
        }, System::currentTimeMillis);
        int port = bridge.address().getPort();
        SignInEndpoints endpoints = new SignInEndpoints(signIn, publicUrl, host, port, bridge.tls(), allowedOrigins, p -> notifyOwners(server, p));
        McpEndpoint endpoint = new McpEndpoint(bridge, Almighty.version(), endpoints::challenge);
        endpoint.defaults(new McpEndpoint.Defaults() {
            public String profile(String agent) {
                ua.zentix.almighty.GmServer gm = ua.zentix.almighty.GmServer.of(server);
                return gm == null ? null : gm.policies().current().profile(agent);
            }

            public Boolean images(String agent) {
                ua.zentix.almighty.GmServer gm = ua.zentix.almighty.GmServer.of(server);
                return gm == null ? null : gm.policies().current().images(agent);
            }

            public Answers answers() {
                ua.zentix.almighty.GmServer gm = ua.zentix.almighty.GmServer.of(server);
                return gm == null ? null : gm.answers();
            }

            public McpEndpoint.Facts facts() {
                ua.zentix.almighty.GmServer gm = ua.zentix.almighty.GmServer.of(server);
                if (gm == null) return null;
                var profile = gm.profile();
                return new McpEndpoint.Facts(profile.name(), profile.description(),
                        ua.zentix.almighty.policy.Profiles.styleJson(profile.style()).get("replies").getAsString(), gm.norms().text());
            }
        });
        bridge.context("/mcp", endpoint);
        bridge.context("/.well-known/", endpoints);
        bridge.context("/oauth/", endpoints);
        String own = (bridge.tls() ? "https://" : "http://") + (host.equals("0.0.0.0") || host.equals("::") ? "127.0.0.1" : host.contains(":") ? "[" + host + "]" : host) + ":" + port;
        String base = publicUrl != null && !publicUrl.isBlank() ? SignIn.stripSlash(publicUrl.strip()) : own;
        // A certificate is for the public name.
        Mcp mcp = new Mcp(signIn, base + "/mcp", base.startsWith("https://"), bridge.tls() ? base : own);
        LOG.info("Almighty ready - tell your AI agent: \"connect to my Minecraft server at {}\" (all ways: /almighty connect)", mcp.mcpUrl);
        return mcp;
    }

    public SignIn signIn() {
        return signIn;
    }

    /** The bridge for a program on this machine, as it really listens. */
    public String ownUrl() {
        return ownUrl;
    }

    public String mcpUrl() {
        return mcpUrl;
    }

    public List<Connect.Way> ways() {
        return Connect.ways(mcpUrl, publicHttps);
    }

    /**
     * Tells online operators and the console that a login waits, without its code: the approver must read the code
     * from the browser page, which is what proves the request is theirs.
     */
    private static final java.util.concurrent.atomic.AtomicLong lastNotice = new java.util.concurrent.atomic.AtomicLong();

    static void notifyOwners(MinecraftServer server, SignIn.Pending p) {
        String text = notice(p);
        LOG.info("Almighty sign-in: {}", text);
        long now = System.currentTimeMillis(), last = lastNotice.get();
        // At most one in-game notice every 30 s: a flood of sign-in attempts cannot flood the operators' chat.
        if (now - last < 30_000 || !lastNotice.compareAndSet(last, now)) return;
        server.execute(() -> {
            for (ServerPlayer player : ua.zentix.almighty.policy.Logins.players(server)) {
                if (Mc.opLevel(server, player.getGameProfile()) >= 4) {
                    // The server's own marked line, in the operator's language; the code is never in it.
                    player.sendSystemMessage(ua.zentix.almighty.policy.Prompts.line("almighty.signin.notice",
                            ua.zentix.almighty.feed.GmMessages.language(player), p.client().name(), p.address()));
                }
            }
        });
    }

    /** The owners' notice for a waiting sign-in: who and from where, never the code. */
    public static String notice(SignIn.Pending p) {
        return p.client().name() + " (from " + p.address() + ") asks to connect to this server as an agent. If you started it, "
                + "type the code shown on its sign-in page: /almighty approve <code>";
    }

}
