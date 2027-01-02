package ua.zentix.almighty;

import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Bridge;
import ua.zentix.almighty.bridge.Lanes;
import ua.zentix.almighty.bridge.Tls;
import ua.zentix.almighty.mcp.Mcp;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Opens the bridge as the owner's {@code [bridge]} settings say. */
final class BridgeStart {
    private static final Logger LOG = LogUtils.getLogger();

    private BridgeStart() {}

    /** The bridge with MCP and sign-in on its port. */
    record Running(Bridge bridge, Mcp mcp) {}

    /**
     * The running bridge; null where there is none: switched off, single-player without {@code bridge.integrated}, a setting
     * that would be unsafe or a failure (both logged).
     */
    static Running start(GmServer gm, Path configDir) {
        MinecraftServer server = gm.server();
        boolean integrated = !server.isDedicatedServer();
        String host = GmConfig.BRIDGE_HOST.get();
        if (integrated && GmConfig.BRIDGE_INTEGRATED.get() && !Bridge.loopback(host)) {
            LOG.error("Almighty bridge: bridge.integrated works only on loopback; bridge.host is {}", host);
            return null;
        }
        if (integrated && !GmConfig.BRIDGE_INTEGRATED.get() || !GmConfig.BRIDGE_ENABLED.get()) return null;
        try {
            Agents agents = Agents.load(configDir);
            SSLContext tls = tls(server.getServerDirectory());
            String refusal = Tls.plainRefusal(host, tls != null, GmConfig.BRIDGE_PLAIN_OFF_LOOPBACK.get());
            if (refusal != null) {
                LOG.error("Almighty bridge not started: {}", refusal);
                return null;
            }
            if (tls == null && !Bridge.loopback(host)) {
                LOG.warn("Almighty bridge listens on {} without TLS (bridge.allow_plain_http_off_loopback): tokens and calls cross"
                        + " the network in plain text, so keep that address reachable only from this machine", host);
            }
            Set<String> origins = new HashSet<>(GmConfig.BRIDGE_ALLOWED_ORIGINS.get());
            Bridge bridge = open(GmConfig.BRIDGE_PORT.get(), GmConfig.BRIDGE_PORT.fallback(),
                    port -> new Bridge(new InetSocketAddress(host, port), agents, gm.dispatch(), lanes(), origins, tls));
            // A mind's token is the host agent acting as that mind.
            bridge.minds(new Bridge.MindTokens() {
                @Override
                public String mind(String authorization) {
                    return gm.minds().authenticate(authorization);
                }

                @Override
                public String hostAgent() {
                    return gm.minds().hostAgent();
                }
            });
            Mcp mcp = Mcp.mount(server, bridge, configDir, host, GmConfig.BRIDGE_PUBLIC_URL.get(), origins);
            bridge.start();
            LOG.info("Almighty bridge listening on {}; agents {} (token of {} in {})", bridge.address(), agents.names(),
                    Agents.DEFAULT, configDir.resolve("token").toAbsolutePath());
            return new Running(bridge, mcp);
        } catch (IOException | RuntimeException e) {
            LOG.error("Almighty bridge failed to start", e);
            return null;
        }
    }

    interface Opening<T> {
        T at(int port) throws IOException;
    }

    /** Opens at {@code port}, or, where the owner named none, at the next free one: another server of this machine has it. */
    static <T> T open(int port, int fallback, Opening<T> opening) throws IOException {
        for (int p = port; ; p++) {
            try {
                return opening.at(p);
            } catch (BindException e) {
                if (port != fallback || p == port + 99) throw e;
                LOG.info("Almighty bridge: port {} is taken, trying the next", p);
            }
        }
    }

    /** The owner's certificate when both TLS files are set; null for plain HTTP. A broken setting stops the bridge. */
    private static SSLContext tls(Path dir) throws IOException {
        String cert = GmConfig.BRIDGE_TLS_CERT.get().strip(), key = GmConfig.BRIDGE_TLS_KEY.get().strip();
        if (cert.isEmpty() && key.isEmpty()) return null;
        if (cert.isEmpty() || key.isEmpty()) throw new IOException("bridge.tls_cert and bridge.tls_key go together");
        try {
            return Tls.context(dir.resolve(cert), dir.resolve(key));
        } catch (GeneralSecurityException e) {
            throw new IOException("TLS: " + e.getMessage(), e);
        }
    }

    /** The bridge's lanes at the owner's sizes. */
    private static Lanes lanes() {
        return ua.zentix.almighty.policy.Methods.LANES.sized(Map.of(
                Lanes.Lane.CALL, new Lanes.Size(GmConfig.BRIDGE_CALL_THREADS.get(), GmConfig.BRIDGE_CALL_QUEUE.get()),
                Lanes.Lane.WAIT, new Lanes.Size(GmConfig.BRIDGE_WAIT_THREADS.get(), GmConfig.BRIDGE_WAIT_QUEUE.get()),
                Lanes.Lane.POLL, new Lanes.Size(GmConfig.BRIDGE_POLL_THREADS.get(), GmConfig.BRIDGE_POLL_QUEUE.get())));
    }
}
