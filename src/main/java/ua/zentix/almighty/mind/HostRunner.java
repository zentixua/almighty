package ua.zentix.almighty.mind;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Finds the installed GM host, runs it as a child of this process and starts it again when it dies. It downloads nothing and
 * hands on no secret: the contract with the host is in contributing/architecture/harness.md, "The installed host and the mod
 * that starts it". Plain Java, a thread of its own; {@link HostStatus} says to people what it finds.
 */
public final class HostRunner {
    private static final Logger LOG = LogUtils.getLogger();
    /** The folder of an installed host, in the server's folder; with a dot before it, in the user's own. */
    static final String FOLDER = "almighty-host";
    /** How often everything here is looked at. */
    private static final long LOOK_MS = 500;
    /** How long a host that runs as a service has to connect before one is started. */
    static final long SERVICE_MS = 5_000;
    private static final long AGAIN_MS = 1_000, AGAIN_MAX_MS = 300_000, LIVED_MS = 60_000;
    /** How long the host has to end once its input is closed. */
    private static final long END_MS = 10_000;

    public enum Phase {
        /** The server has just started: a host that runs as a service may still connect. */
        WAITING,
        /** None is installed. */
        ABSENT,
        /** Ours runs and has not connected. */
        STARTING,
        CONNECTED,
        /** Ours ended, or could not be started; it is started again. */
        ENDED,
        /** One that is not ours was connected and is no more: whoever runs it starts it again, never this. */
        LEFT
    }

    /** {@code detail}: what the host wrote last, or why it did not start; empty when there is nothing to say. */
    public record State(Phase phase, String detail) {}

    /** What {@code host.json} says: the program and its arguments, relative to that file's folder. */
    private record Installed(List<String> run) {}

    private final Path server;
    private final Path home;
    private final String url;
    private final Path token;
    private final LongSupplier seen;
    private final Consumer<State> changed;
    private final long serviceMs;
    private final Thread keeper = new Thread(this::keep, "almighty host");

    private volatile State state = new State(Phase.WAITING, "");
    private volatile String last = "";
    private Process child;
    private Thread reader;
    /** What the child started: one that is killed leaves it running, and it can no longer be asked then. */
    private final Set<ProcessHandle> started = new HashSet<>();
    private long startedAt, endedAt, next, again = AGAIN_MS;
    private boolean foreign, stopping;

    /**
     * @param server the server's folder (the game's in single player)
     * @param home   the folder of the user this runs as
     * @param url    the bridge as it really listens
     * @param token  the host agent's token file
     * @param seen   when a host last called the bridge (epoch ms, 0: never)
     */
    HostRunner(Path server, Path home, String url, Path token, LongSupplier seen, Consumer<State> changed, long serviceMs) {
        this.server = server.toAbsolutePath().normalize();
        this.home = home.toAbsolutePath().normalize();
        this.url = url;
        this.token = token.toAbsolutePath().normalize();
        this.seen = seen;
        this.changed = changed;
        this.serviceMs = serviceMs;
        keeper.setDaemon(true);
    }

    void start() {
        next = System.currentTimeMillis() + serviceMs;
        keeper.start();
    }

    public State state() {
        return state;
    }

    /** Whether a host is about to connect: it starts, or will once a service has had its time. */
    boolean coming() {
        Phase p = state.phase();
        return p == Phase.STARTING || p == Phase.WAITING && find() != null;
    }

    /** The folder of the installed host, or null. */
    Path find() {
        for (Path p : List.of(server.resolve(FOLDER), home.resolve("." + FOLDER))) if (Files.exists(p.resolve("host.json"))) return p;
        return null;
    }

    private void keep() {
        try {
            while (true) {
                look();
                Thread.sleep(LOOK_MS);
            }
        } catch (InterruptedException e) {
            // The server stops.
        }
    }

    private synchronized void look() throws InterruptedException {
        if (stopping) return;
        long now = System.currentTimeMillis();
        if (child != null) {
            if (child.isAlive()) {
                child.descendants().forEach(started::add);
                if (connected(startedAt, now)) became(Phase.CONNECTED, "");
                else became(Phase.STARTING, last);
                return;
            }
            int code = child.exitValue();
            endLeftovers();
            reader.join(1000);
            child = null;
            if (now - startedAt >= LIVED_MS) again = AGAIN_MS;
            endedAt = System.currentTimeMillis();
            retry(last.isEmpty() ? "exit code " + code : last);
            return;
        }
        if (connected(endedAt, now)) {
            foreign = true;
            became(Phase.CONNECTED, "");
        } else if (foreign) {
            became(Phase.LEFT, "");
        } else if (now >= next) {
            Path at = find();
            if (at == null) {
                became(Phase.ABSENT, "");
                return;
            }
            try {
                launch(at);
                became(Phase.STARTING, "");
            } catch (IOException | RuntimeException e) {
                retry(e.getMessage() == null ? e.toString() : e.getMessage());
            }
        }
    }

    /** Whether a host called since {@code since}, and lately. */
    private boolean connected(long since, long now) {
        long at = seen.getAsLong();
        return at > since && now - at < Host.PRESENT_MS;
    }

    private void retry(String why) {
        LOG.warn("Almighty: the game master's host ended ({}); it is started again in {} s", why, again / 1000);
        next = System.currentTimeMillis() + again;
        again = Math.min(again * 2, AGAIN_MAX_MS);
        became(Phase.ENDED, why);
    }

    private void became(Phase phase, String detail) {
        State is = new State(phase, detail);
        if (is.equals(state)) return;
        state = is;
        changed.accept(is);
    }

    private void launch(Path at) throws IOException {
        Path file = at.resolve("host.json");
        Installed installed;
        try {
            installed = new Gson().fromJson(Files.readString(file), Installed.class);
        } catch (JsonParseException e) {
            throw new IOException(file + " cannot be read: " + e.getMessage(), e);
        }
        if (installed == null || installed.run() == null || installed.run().isEmpty() || installed.run().contains(null)) {
            throw new IOException(file + " names no program to run");
        }
        List<String> command = installed.run().stream().map(r -> at.resolve(r).toString()).toList();
        Path program = Path.of(command.getFirst());
        // Unpacking with a panel's file manager may have dropped the right to run it.
        if (Files.exists(program) && !Files.isExecutable(program)) program.toFile().setExecutable(true);
        ProcessBuilder b = new ProcessBuilder(command).directory(at.toFile()).redirectErrorStream(true);
        b.environment().put("ALMIGHTY_URL", url);
        b.environment().put("ALMIGHTY_TOKEN_FILE", token.toString());
        b.environment().put("ALMIGHTY_SERVER", server.toString());
        last = "";
        started.clear();
        startedAt = System.currentTimeMillis();
        Process p = child = b.start();
        LOG.info("Almighty: the game master's host started from {} (process {})", at, p.pid());
        reader = new Thread(() -> read(p), "almighty host output");
        reader.setDaemon(true);
        reader.start();
    }

    /** What the host writes is for the server's console and log. */
    private void read(Process p) {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                if (line.isBlank()) continue;
                last = line.strip();
                LOG.info("[game master] {}", line);
            }
        } catch (IOException e) {
            // It ended.
        }
    }

    private void endLeftovers() {
        started.forEach(ProcessHandle::destroyForcibly);
        started.clear();
    }

    /** Tells the host to end, by closing its input; {@link #stop} waits for it. */
    synchronized void end() {
        if (stopping) return;
        stopping = true;
        keeper.interrupt();
        if (child == null) return;
        child.descendants().forEach(started::add);
        try {
            child.getOutputStream().close();
        } catch (IOException e) {
            // It ended.
        }
    }

    /** Ends the host and whatever it started; returns once they are gone. */
    synchronized void stop() {
        end();
        if (child == null) return;
        try {
            if (!child.waitFor(END_MS, TimeUnit.MILLISECONDS)) LOG.warn("Almighty: the game master's host did not end by itself");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        child.destroyForcibly();
        endLeftovers();
        child = null;
    }
}
