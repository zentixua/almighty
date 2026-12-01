package ua.zentix.almighty.spike;

import com.google.gson.JsonObject;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * SPIKE (vision plan Q10): a controlled restart. A countdown in chat, then vanilla's own stop ({@code halt(false)}:
 * the tick loop ends, {@code stopServer} saves players, levels and chunks and fires the stopping/stopped events, so
 * {@code GmServer.stop} closes rules, requests and the journal as at any stop), then the JVM exits with
 * {@code exitCode} from a thread that first waits for the server thread (calling {@code System.exit} on the server
 * thread would deadlock against the server's own shutdown hook, which joins the server thread).
 */
public final class Restart {
    private Restart() {}

    private static final Logger LOG = LoggerFactory.getLogger("almighty-spike");

    /** What can be told about who restarts the process: environment markers only (no supervisor answers questions). */
    public static JsonObject supervisor() {
        JsonObject o = new JsonObject();
        var env = System.getenv();
        if (env.containsKey("INVOCATION_ID")) o.addProperty("systemd", "INVOCATION_ID set (a systemd service; its Restart= is not visible from inside)");
        if (env.containsKey("NOTIFY_SOCKET")) o.addProperty("systemd_notify", env.get("NOTIFY_SOCKET"));
        if (env.containsKey("P_SERVER_UUID")) o.addProperty("pterodactyl", "P_SERVER_UUID set");
        if (Files.exists(Path.of("/.dockerenv")) || Files.exists(Path.of("/run/.containerenv"))) o.addProperty("container", true);
        if (env.containsKey("STY")) o.addProperty("screen", env.get("STY"));
        if (env.containsKey("TMUX")) o.addProperty("tmux", true);
        try {
            long ppid = ProcessHandle.current().parent().map(ProcessHandle::pid).orElse(-1L);
            o.addProperty("parent", ProcessHandle.current().parent().flatMap(p -> p.info().commandLine()).orElse("?"));
            o.addProperty("parent_pid", ppid);
        } catch (RuntimeException e) {
            o.addProperty("parent", "?");
        }
        o.addProperty("known", o.has("systemd") || o.has("pterodactyl"));
        return o;
    }

    /** Count down {@code seconds} (server thread), then stop and exit with {@code exitCode}. */
    public static void schedule(MinecraftServer server, int seconds, int exitCode) {
        LOG.info("SPIKE Q10 restart in {} s, exit code {}, supervisor {}", seconds, exitCode, supervisor());
        tick(server, seconds, exitCode);
    }

    private static void tick(MinecraftServer server, int left, int exitCode) {
        if (left > 0) {
            if (left <= 5 || left % 10 == 0) {
                server.getPlayerList().broadcastSystemMessage(Component.literal(String.format(Locale.ROOT, "Server restarts in %d s", left)), false);
            }
            Thread t = new Thread(() -> {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    return;
                }
                server.execute(() -> tick(server, left - 1, exitCode));
            }, "almighty-restart-countdown");
            t.setDaemon(true);
            t.start();
            return;
        }
        server.getPlayerList().broadcastSystemMessage(Component.literal("Server restarting now"), false);
        Thread serverThread = Thread.currentThread();
        long t0 = System.nanoTime();
        Thread exit = new Thread(() -> {
            try {
                serverThread.join();
            } catch (InterruptedException e) {
                return;
            }
            LOG.info("SPIKE Q10 server thread ended {} ms after halt; exiting with {}", (System.nanoTime() - t0) / 1_000_000, exitCode);
            System.exit(exitCode);
        }, "almighty-restart-exit");
        exit.setDaemon(false);
        exit.start();
        server.halt(false);
    }
}
