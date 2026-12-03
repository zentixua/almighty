package ua.zentix.almighty.work;

import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.bridge.RpcException;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The stability wrapper on vanilla {@code stop} (E6.1, ADR-8; the vision plan's spike Q10): a countdown line to every
 * player, then vanilla's own stop ({@code halt(false)}: the tick loop ends and {@code stopServer} saves players, levels
 * and chunks and fires the stopping and stopped events, so {@code GmServer.stop} closes rules, requests and the journal
 * as at any stop), then, when the owner says a supervisor restarts the server ({@code [restart] supervised}), the JVM
 * exits with {@code [restart] exit_code} (75 by default) from a thread that first waits for the server thread: calling
 * {@code System.exit} on the server thread would deadlock against the server's own shutdown hook, which joins it.
 * Without a supervisor the server stops as vanilla's {@code stop} leaves it, and the result says it stays down until
 * someone starts it: who restarts a process cannot be seen from inside it (systemd's {@code Restart=}, a Docker policy,
 * a panel), so the lever never pretends a restart. In-JVM restart was rejected (mods keep static state). Only on a
 * dedicated server: a GameTest or single-player world is never stopped by an agent.
 */
public final class Restart {
    private static final Logger LOG = LoggerFactory.getLogger("Almighty");
    private static final AtomicBoolean SCHEDULED = new AtomicBoolean();
    /** The running countdown, so the owner's stop can call it off (G84). */
    private static final java.util.concurrent.atomic.AtomicReference<Thread> COUNTDOWN = new java.util.concurrent.atomic.AtomicReference<>();

    private Restart() {}

    /** What the owner set: whether a supervisor restarts the process, its exit code, and the countdown. */
    public record Plan(boolean supervised, int exitCode, int seconds) {
        /** What the agent is told: when it stops and whether it comes back by itself. */
        public JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("stopping_in_seconds", seconds);
            o.addProperty("supervised", supervised);
            if (supervised) o.addProperty("exit_code", exitCode);
            o.addProperty("plain", supervised
                    ? String.format(Locale.ROOT, "The server stops in %d s and its supervisor starts it again (exit code %d); the bridge"
                            + " answers again once it has booted.", seconds, exitCode)
                    : String.format(Locale.ROOT, "The server stops in %d s and stays down until someone starts it: the owner has not"
                            + " set a supervisor that restarts it ([restart] supervised in almighty-common.toml).", seconds));
            return o;
        }
    }

    /** Whether a stop is already counting down. */
    public static boolean scheduled() {
        return SCHEDULED.get();
    }

    /**
     * Start the countdown (any thread); 409 if one runs already or the server is not a dedicated one. {@code say} sends
     * each countdown line to every player in their language (seconds left; 0 = now), on the server thread.
     */
    public static Plan schedule(MinecraftServer server, Plan plan, java.util.function.IntConsumer say) throws RpcException {
        if (!server.isDedicatedServer() || server instanceof net.minecraft.gametest.framework.GameTestServer) {
            throw RpcException.conflict("Not stopped: only a dedicated server stops through the game master (this is "
                    + (server instanceof net.minecraft.gametest.framework.GameTestServer ? "a GameTest server" : "a single-player world") + ")");
        }
        if (!SCHEDULED.compareAndSet(false, true)) throw RpcException.conflict("Not stopped again: the server is already stopping");
        LOG.info("Almighty: stop in {} s ({})", plan.seconds(), plan.supervised() ? "supervised, exit code " + plan.exitCode() : "not supervised");
        countdown(plan.seconds(), server, say, () -> stopNow(server, plan, say));
        return plan;
    }

    /**
     * The countdown itself (package-visible for its test): each line through {@code onMain}, then {@code stop} there;
     * called off by {@link #cancel}, it says -1 (the stop is off) instead and never stops.
     */
    static void countdown(int seconds, java.util.concurrent.Executor onMain, java.util.function.IntConsumer say, Runnable stop) {
        Thread countdown = new Thread(() -> {
            try {
                for (int left = seconds; left > 0; left--) {
                    if (left <= 5 || left % 10 == 0) {
                        int l = left;
                        onMain.execute(() -> say.accept(l));
                    }
                    Thread.sleep(1000);
                }
            } catch (InterruptedException e) {
                onMain.execute(() -> say.accept(-1));
                return;
            }
            // Called off between the last line and here: the flag is down, nothing stops.
            onMain.execute(() -> {
                if (SCHEDULED.get()) stop.run();
            });
        }, "almighty-stop-countdown");
        countdown.setDaemon(true);
        COUNTDOWN.set(countdown);
        countdown.start();
    }

    /**
     * G84: the owner's {@code /almighty stop} calls off a stop still counting down (the countdown tells players it is
     * off). True when one was pending. Any thread.
     */
    public static boolean cancel() {
        if (!SCHEDULED.compareAndSet(true, false)) return false;
        Thread t = COUNTDOWN.getAndSet(null);
        if (t != null) t.interrupt();
        LOG.info("Almighty: the pending stop was called off by the owner");
        return true;
    }

    /** Test hook: mark a stop as scheduled, as {@link #schedule} does after its server checks. */
    static boolean arm() {
        return SCHEDULED.compareAndSet(false, true);
    }

    private static void stopNow(MinecraftServer server, Plan plan, java.util.function.IntConsumer say) {
        say.accept(0);
        if (plan.supervised()) {
            Thread serverThread = Thread.currentThread();
            long t0 = System.nanoTime();
            Thread exit = new Thread(() -> {
                try {
                    serverThread.join();
                } catch (InterruptedException e) {
                    return;
                }
                LOG.info("Almighty: the server stopped {} ms after the stop; exiting with {} for the supervisor",
                        (System.nanoTime() - t0) / 1_000_000, plan.exitCode());
                System.exit(plan.exitCode());
            }, "almighty-stop-exit");
            exit.setDaemon(false);
            exit.start();
        }
        server.halt(false);
    }
}
