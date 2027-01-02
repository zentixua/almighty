package spike;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Spike: finds the installed GM host, runs it as a child of this JVM and keeps it running. Downloads nothing. Plain Java 21, no Minecraft.
 */
public final class HostRuntime {
    final Path server;
    final String version, url, tokenFile;
    final long born = ProcessHandle.current().info().startInstant().map(java.time.Instant::toEpochMilli).orElse(System.currentTimeMillis());
    volatile Process child;
    volatile boolean stopping;
    Thread keeper;

    public HostRuntime(Path server, String version, String url) {
        this.server = server.toAbsolutePath().normalize();
        this.version = version;
        this.url = url;
        this.tokenFile = server.resolve("config/almighty/token").toAbsolutePath().toString();
    }

    void say(String s) { System.out.printf(Locale.ROOT, "[spike %.1fs] %s%n", (System.currentTimeMillis() - born) / 1000.0, s); }

    public void start() {
        keeper = new Thread(this::keep, "almighty-host");
        keeper.setDaemon(true);
        keeper.start();
        Runtime.getRuntime().addShutdownHook(new Thread(this::stop));
    }

    /** Ends the host and everything it started; called again, does nothing. */
    public synchronized void stop() {
        if (stopping) return;
        stopping = true;
        long t = System.currentTimeMillis();
        Process p = child;
        keeper.interrupt();
        if (p == null) return;
        List<ProcessHandle> all = p.descendants().toList();
        try { p.getOutputStream().close(); } catch (IOException e) { /* gone */ }
        boolean clean = false;
        try { clean = p.waitFor(10, TimeUnit.SECONDS); } catch (InterruptedException e) { /* killed below */ }
        if (!clean) p.destroyForcibly();
        all.forEach(ProcessHandle::destroyForcibly);
        say("host stopped in " + (System.currentTimeMillis() - t) + " ms, " + (clean ? "exit " + p.exitValue() : "killed"));
    }

    void keep() {
        long wait = 1000;
        while (!stopping) {
            try {
                Path root = find();
                if (root == null) { say("no GM host here. Install it with one command: curl -fsSL ... | bash"); return; }
                long at = System.currentTimeMillis();
                child = launch(root);
                say("host started, pid " + child.pid());
                if (stopping) { child.destroy(); return; }
                // What it started is known before it dies: a host killed hard leaves its Claude Code running (macOS, Windows).
                var started = new HashSet<ProcessHandle>();
                while (!child.waitFor(500, TimeUnit.MILLISECONDS)) child.descendants().forEach(started::add);
                int code = child.exitValue();
                if (stopping) return;
                started.stream().filter(ProcessHandle::isAlive).forEach(h -> { say("ending what it left: " + h.pid()); h.destroyForcibly(); });
                if (System.currentTimeMillis() - at > 60_000) wait = 1000;
                say("host ended with " + code + ", again in " + wait + " ms");
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                say("host not started: " + e + ", again in " + wait + " ms");
            }
            try { Thread.sleep(wait); } catch (InterruptedException e) { return; }
            wait = Math.min(wait * 2, 300_000);
        }
    }

    /** Where a host may be: in the server's own folder (a hosting panel), then this user's own. */
    Path find() {
        for (Path p : new Path[] {server.resolve("almighty-host/runtime"), Path.of(System.getProperty("user.home"), ".almighty-gm-host", "runtime")})
            if (Files.exists(p.resolve("launch.mjs"))) return p;
        return null;
    }

    Process launch(Path root) throws IOException {
        Path node;
        try (var s = Files.list(root)) {
            node = s.filter(p -> p.getFileName().toString().startsWith("node-")).max(Comparator.comparingLong(p -> p.toFile().lastModified())).orElseThrow();
        }
        node = Files.exists(node.resolve("node.exe")) ? node.resolve("node.exe") : node.resolve("bin/node");
        // A file manager's unpacking may have dropped the right to run it.
        if (!Files.isExecutable(node)) {
            say("making the host's programs runnable");
            try (var s = Files.find(root, 8, (p, a) -> a.isRegularFile() && Set.of("node", "claude", "apply-seccomp").contains(p.getFileName().toString()))) {
                s.forEach(p -> p.toFile().setExecutable(true));
            }
        }
        var b = new ProcessBuilder(node.toString(), root.resolve("launch.mjs").toString());
        b.environment().put("ALMIGHTY_URL", url);
        b.environment().put("ALMIGHTY_TOKEN_FILE", tokenFile);
        b.environment().put("ALMIGHTY_SERVER", server.toString());
        b.environment().put("ALMIGHTY_VERSION", version);
        b.directory(root.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(root.resolve("host.log").toFile()));
        return b.start();
    }
}
