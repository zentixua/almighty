package ua.zentix.almighty.mind;

import com.mojang.logging.LogUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import ua.zentix.almighty.Docs;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agent;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Bridge;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiProtocol;

import java.nio.file.Path;

/**
 * Whether the game master is connected, or why not and what to do: in the console, in {@code /almighty minds} and in the
 * window of an owner who has the client part (the host of a single-player world is its owner). It holds the {@link HostRunner}
 * of one server run.
 */
public final class HostStatus {
    private static final Logger LOG = LogUtils.getLogger();
    private final GmServer gm;
    private final Bridge bridge;
    private final HostRunner runner;
    private HostRunner.Phase told;

    private HostStatus(GmServer gm, Bridge bridge, String url, Path token) {
        this.gm = gm;
        this.bridge = bridge;
        this.runner = new HostRunner(gm.server().getServerDirectory(), Path.of(System.getProperty("user.home")), url, token,
                gm.minds().host()::seenAt, this::changed, HostRunner.SERVICE_MS);
    }

    /** The bridge listens at {@code url}: from now on the installed host runs. */
    public static HostStatus start(GmServer gm, Bridge bridge, String url, Path configDir) {
        Agent agent = bridge.agents().get(gm.minds().hostAgent());
        HostStatus s = new HostStatus(gm, bridge, url, agent == null ? configDir.resolve("token") : agent.file());
        s.runner.start();
        return s;
    }

    /** The server stops: the host is told to end; {@link #stop} waits for it. */
    public void end() {
        runner.end();
    }

    public void stop() {
        runner.stop();
    }

    /** Whether a host is about to connect, so a line to it is kept and not refused. */
    public boolean coming() {
        return runner.coming();
    }

    public boolean absent() {
        return runner.state().phase() == HostRunner.Phase.ABSENT;
    }

    /** An agent app plays the game master itself: one with a token of its own, or one that has called with the game master's. */
    static boolean appPlays(Agents agents, String hostAgent) {
        return agents.list().stream().anyMatch(a -> !a.name().equals(hostAgent) || a.lastSeenMillis() != 0);
    }

    private boolean appPlays() {
        return appPlays(bridge.agents(), gm.minds().hostAgent());
    }

    /** The runner's thread. */
    private void changed(HostRunner.State now) {
        if (now.phase() != told) {
            told = now.phase();
            if (told == HostRunner.Phase.CONNECTED) LOG.info("Almighty: game master connected");
            else if (told == HostRunner.Phase.LEFT || told == HostRunner.Phase.ABSENT && gm.server().isDedicatedServer() && !appPlays()) {
                LOG.info("Almighty: {}", line(now, true, false).getString());
            }
        }
        // Not at the tick: a single-player game with this window open is paused, and runs only what is handed to it.
        gm.server().execute(() -> Logins.players(gm.server()).forEach(this::show));
    }

    /** Tells an owner's client how it stands. Server thread. */
    public void show(ServerPlayer player) {
        if (Nodes.role(player.getUUID()) != Role.OWNER) return;
        String message = message(runner.state(), appPlays());
        if (message != null) UiChannel.send(player, message);
    }

    /** What the window is told; null: nothing for it. */
    static String message(HostRunner.State s, boolean app) {
        String state = switch (s.phase()) {
            case ABSENT -> app ? null : UiProtocol.HOST_MISSING;
            case STARTING -> UiProtocol.HOST_STARTING;
            case ENDED -> UiProtocol.HOST_ENDED;
            case CONNECTED -> UiProtocol.HOST_CONNECTED;
            case WAITING, LEFT -> null;
        };
        return state == null ? null : UiProtocol.host(state, s.detail());
    }

    /** How the game master of this server stands, for {@code /almighty minds}. */
    public static Component line(GmServer gm) {
        HostStatus h = gm.host();
        if (h != null) return line(h.runner.state(), gm.server().isDedicatedServer(), h.appPlays());
        return Component.literal(gm.server().isDedicatedServer()
                ? "game master not connected: the bridge is off or could not start (bridge.enabled in config/almighty-common.toml; the log says why)"
                : "game master not connected: the bridge is off in single player (bridge.integrated in config/almighty-common.toml)");
    }

    /**
     * @param dedicated a dedicated server, whose host goes into its folder
     * @param app       an agent app may play the game master; public for GameTest
     */
    public static Component line(HostRunner.State s, boolean dedicated, boolean app) {
        return switch (s.phase()) {
            case CONNECTED -> Component.literal("game master connected");
            case WAITING -> Component.literal("game master not connected yet: the server has just started");
            case STARTING -> Component.literal("game master not connected yet: it is starting" + (s.detail().isEmpty() ? "" : " (" + s.detail() + ")"));
            case ENDED -> Component.literal("game master not connected: it ended (" + s.detail() + "). It is started again by itself;"
                    + " what it says is in the log, marked [game master]");
            case LEFT -> Component.literal("game master not connected: the one that was runs apart from this server (a service); start it again there");
            case ABSENT -> app ? Component.literal("no game master is installed here; an agent app of yours can play it (/almighty agents)") : install(dedicated);
        };
    }

    private static MutableComponent install(boolean dedicated) {
        String command = Docs.installCommand(System.getProperty("os.name"));
        return Component.literal("no game master is installed here. One command installs it; run it " + (dedicated ? "in this server's folder" : "on this computer") + ":\n")
                .append(Component.literal(command).withStyle(st -> st.withClickEvent(Mc.copyToClipboard(command))))
                .append("\nWhat it is, and a server without a terminal: " + Docs.url(Docs.INSTALL, null));
    }
}
