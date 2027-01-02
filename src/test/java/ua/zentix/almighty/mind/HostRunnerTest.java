package ua.zentix.almighty.mind;

import com.google.gson.Gson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.mind.HostRunner.Phase;
import ua.zentix.almighty.mind.HostRunner.State;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The mod's side of "The installed host and the mod that starts it" (contributing/architecture/harness.md), with a program of
 * the test's own as the host.
 */
class HostRunnerTest {
    /** Says where it is, starts a program of its own and ends when its input closes ({@code stubborn}: does not). */
    private static final String FAKE = """
            import java.nio.file.*;
            public class Fake {
                public static void main(String[] a) throws Exception {
                    if (a[0].equals("sleep")) { Thread.sleep(600_000); return; }
                    String me = ProcessHandle.current().pid() + "";
                    String java = ProcessHandle.current().info().command().orElseThrow();
                    Process kid = new ProcessBuilder(java, "Fake.java", "sleep").start();
                    Files.writeString(Path.of("kid"), kid.pid() + "");
                    System.out.println(System.getenv("ALMIGHTY_URL") + " " + System.getenv("ALMIGHTY_TOKEN_FILE") + " " + System.getenv("ALMIGHTY_SERVER"));
                    Files.writeString(Path.of("pid.part"), me);
                    Files.move(Path.of("pid.part"), Path.of("pid"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                    if (a[0].equals("stubborn")) Thread.sleep(600_000);
                    while (System.in.read() >= 0) { }
                    Files.writeString(Path.of("ended"), me);
                }
            }
            """;
    private static final String JAVA = ProcessHandle.current().info().command().orElseThrow();

    @TempDir
    Path dir;
    private final AtomicLong seen = new AtomicLong();
    private final List<State> told = new CopyOnWriteArrayList<>();
    private HostRunner runner;

    @AfterEach
    void ended() {
        if (runner != null) runner.stop();
    }

    private Path server() {
        return dir.resolve("server");
    }

    private Path home() {
        return dir.resolve("home");
    }

    private static Path install(Path folder, String... run) throws IOException {
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("Fake.java"), FAKE);
        Files.writeString(folder.resolve("host.json"), new Gson().toJson(Map.of("run", List.of(run))));
        return folder;
    }

    private HostRunner start(long serviceMs) {
        runner = new HostRunner(server(), home(), "http://127.0.0.1:25651", dir.resolve("token"), seen::get, told::add, serviceMs);
        runner.start();
        return runner;
    }

    private static void await(String what, BooleanSupplier is) throws InterruptedException {
        for (long end = System.currentTimeMillis() + 30_000; !is.getAsBoolean(); Thread.sleep(50)) {
            assertTrue(System.currentTimeMillis() < end, what);
        }
    }

    private static long number(Path file) {
        try {
            return Files.exists(file) ? Long.parseLong(Files.readString(file)) : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    private static boolean lives(long pid) {
        return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
    }

    @Test
    void theHostRunsWithTheServerAndEndsWithIt() throws Exception {
        Path at = install(server().resolve("almighty-host"), JAVA, "Fake.java", "run");
        install(home().resolve(".almighty-host"), JAVA, "Fake.java", "run");
        start(0);
        await("started", () -> number(at.resolve("pid")) != 0);
        assertEquals(Phase.STARTING, runner.state().phase());
        assertTrue(runner.coming(), "a line to it is kept");
        String knows = "http://127.0.0.1:25651 " + dir.resolve("token").toAbsolutePath() + " " + server().toAbsolutePath();
        await("where the bridge, the token and the server are; its words are heard", () -> runner.state().detail().equals(knows));
        seen.set(System.currentTimeMillis());
        await("connected", () -> runner.state().phase() == Phase.CONNECTED);
        long pid = number(at.resolve("pid")), kid = number(at.resolve("kid"));
        assertFalse(Files.exists(home().resolve(".almighty-host/pid")), "the server's own folder comes first, and one host runs");
        runner.end();
        runner.stop();
        assertEquals(pid, number(at.resolve("ended")), "it ended by itself, told by its closed input");
        await("nothing of it is left", () -> !lives(pid) && !lives(kid));
        long stopped = number(at.resolve("pid"));
        Thread.sleep(1500);
        assertEquals(stopped, number(at.resolve("pid")), "none starts after the end");
    }

    @Test
    void aHostThatDiesIsStartedAgainWithoutWhatItLeft() throws Exception {
        Path at = install(home().resolve(".almighty-host"), JAVA, "Fake.java", "run");
        start(0);
        await("started", () -> number(at.resolve("pid")) != 0);
        seen.set(System.currentTimeMillis());
        await("connected", () -> runner.state().phase() == Phase.CONNECTED);
        long pid = number(at.resolve("pid")), kid = number(at.resolve("kid"));
        ProcessHandle.of(pid).orElseThrow().destroyForcibly();
        await("said", () -> told.stream().anyMatch(s -> s.phase() == Phase.ENDED));
        await("what it left is ended", () -> !lives(kid));
        await("again", () -> number(at.resolve("pid")) != pid);
        assertEquals(Phase.STARTING, runner.state().phase(), "the calls of the one that died do not count");
    }

    @Test
    void aHostThatDoesNotEndIsEnded() throws Exception {
        Path at = install(server().resolve("almighty-host"), JAVA, "Fake.java", "stubborn");
        start(0);
        await("started", () -> number(at.resolve("pid")) != 0);
        runner.stop();
        await("gone with its own", () -> !lives(number(at.resolve("pid"))) && !lives(number(at.resolve("kid"))));
    }

    @Test
    void besideAServiceNoneIsStarted() throws Exception {
        Path at = install(server().resolve("almighty-host"), JAVA, "Fake.java", "run");
        start(2000);
        assertTrue(runner.coming(), "an installed one will come");
        seen.set(System.currentTimeMillis());
        await("the service", () -> runner.state().phase() == Phase.CONNECTED);
        Thread.sleep(2500);
        seen.set(System.currentTimeMillis() - Host.PRESENT_MS);
        await("it left", () -> runner.state().phase() == Phase.LEFT);
        Thread.sleep(1000);
        assertFalse(Files.exists(at.resolve("pid")), "whoever runs it starts it again");
    }

    @Test
    void oneInstalledLaterStartsByItself() throws Exception {
        start(0);
        await("absent", () -> runner.state().phase() == Phase.ABSENT);
        assertNull(runner.find());
        assertFalse(runner.coming());
        Path at = install(home().resolve(".almighty-host"), JAVA, "Fake.java", "run");
        await("started", () -> number(at.resolve("pid")) != 0);
    }

    @Test
    void aBrokenInstallationSaysWhy() throws Exception {
        Path at = Files.createDirectories(server().resolve("almighty-host"));
        Files.writeString(at.resolve("host.json"), "{\"run\": []}");
        start(0);
        await("said", () -> runner.state().phase() == Phase.ENDED);
        assertTrue(runner.state().detail().contains("host.json") && runner.state().detail().contains("no program"), runner.state().detail());
    }

    /** A panel's file manager may unpack without the right to run. */
    @Test
    void aProgramThatMayNotRunIsAllowedTo() throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        Path at = install(server().resolve("almighty-host"), "node");
        Files.writeString(at.resolve("node"), "#!/bin/sh\necho here > pid2\nread line\n");
        start(0);
        await("it ran", () -> Files.exists(at.resolve("pid2")));
    }
}
