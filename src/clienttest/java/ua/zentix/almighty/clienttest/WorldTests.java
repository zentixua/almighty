package ua.zentix.almighty.clienttest;

import com.google.gson.Gson;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.client.ClientConfig;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.client.HostScreen;
import ua.zentix.almighty.mind.HostStatus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * The game master of single-player worlds on a real client ({@code ALMIGHTY_CLIENT_TESTS=worlds}, started at the title screen
 * with the saves A and B): the window while none is installed, and the host that comes and goes with each world.
 * {@code scripts/check_dev_runs.sh} lays the saves down, reads the verdict and looks for what is left after the game.
 */
final class WorldTests {
    static final boolean ON = "worlds".equals(System.getenv("ALMIGHTY_CLIENT_TESTS"));
    private static final Logger LOG = LoggerFactory.getLogger("client tests");
    private static final int STEP_MS = 90_000;
    /** Calls as the host does, notes each run of it, and ends when its input closes. */
    private static final String FAKE = """
            import java.net.URI;
            import java.net.http.*;
            import java.nio.file.*;
            public class Fake {
                public static void main(String[] a) throws Exception {
                    Files.writeString(Path.of("runs"), ProcessHandle.current().pid() + "\\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    HttpClient http = HttpClient.newHttpClient();
                    HttpRequest poll = HttpRequest.newBuilder(URI.create(System.getenv("ALMIGHTY_URL") + "/rpc"))
                            .header("Authorization", "Bearer " + Files.readString(Path.of(System.getenv("ALMIGHTY_TOKEN_FILE"))).strip())
                            .POST(HttpRequest.BodyPublishers.ofString("{\\"method\\":\\"host.minds\\",\\"params\\":{}}")).build();
                    System.out.println("the bridge answers " + http.send(poll, HttpResponse.BodyHandlers.ofString()).statusCode());
                    while (System.in.read() >= 0) { }
                }
            }
            """;

    /** Waited for, then what is done. */
    private record Step(String what, Callable<Boolean> when, Act act) {}

    private interface Act {
        void run() throws Exception;
    }

    private static final Deque<Step> STEPS = new ArrayDeque<>();
    private static boolean begun, done;
    private static long since;

    private WorldTests() {}

    static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (done) return;
        try {
            if (!begun) {
                begun = true;
                begin(mc);
                since = System.currentTimeMillis();
            }
            Step next = STEPS.peek();
            if (next == null) {
                end(mc, "PASSED");
            } else if (next.when.call()) {
                LOG.info("client tests: {}", next.what);
                STEPS.poll();
                next.act.run();
                since = System.currentTimeMillis();
            } else if (System.currentTimeMillis() - since > STEP_MS) {
                throw new AssertionError("not in time");
            }
        } catch (Exception | AssertionError e) {
            LOG.error("client tests: FAILED {}", STEPS.peek() == null ? "the last step" : STEPS.peek().what, e);
            end(mc, "FAILED");
        }
    }

    private static void begin(Minecraft mc) {
        Path host = mc.gameDirectory.toPath().resolve("almighty-host");
        open(mc, "A");
        step("with none installed the window says so", () -> shown(mc, "almighty.host.missing"), () -> press(mc, "almighty.host.never"));
        step("it is put away for good", () -> ClientMc.screen(mc) == null && !ClientConfig.HOST_WINDOW.get(), () -> {
            ClientConfig.HOST_WINDOW.set(true);
            ClientConfig.save.run();
            leave(mc);
        });
        open(mc, "B");
        step("another world shows it", () -> shown(mc, "almighty.host.missing") && settled(), () -> install(host));
        step("once installed it says by itself that the game master is connected", () -> shown(mc, "almighty.host.connected") && runs(host) == 1 && settled(), () -> {
            ClientMc.setScreen(mc, null);
            leave(mc);
        });
        for (int i = 2; i <= 3; i++) {
            int n = i;
            step("the host ended with the world", () -> title(mc) && !lives(host), () -> {});
            open(mc, n == 2 ? "A" : "B");
            step("a host of its own is connected, without a window", () -> ClientMc.screen(mc) == null && connected(mc) && runs(host) == n && lives(host),
                    // The last ends with the game: the script looks.
                    () -> { if (n == 2) leave(mc); });
        }
    }

    private static void step(String what, Callable<Boolean> when, Act act) {
        STEPS.add(new Step(what, when, act));
    }

    private static boolean settled() {
        return System.currentTimeMillis() - since > 3000;
    }

    private static void open(Minecraft mc, String world) {
        step("the title screen", () -> title(mc), () -> mc.createWorldOpenFlows().openWorld(world, () -> LOG.error("client tests: {} was not opened", world)));
        step("in world " + world, () -> mc.player != null && mc.getSingleplayerServer() != null, () -> {});
    }

    private static boolean title(Minecraft mc) {
        return mc.level == null && ClientMc.screen(mc) instanceof TitleScreen;
    }

    private static void leave(Minecraft mc) {
        //? if >=26.1 {
        /*mc.disconnectFromWorld(net.minecraft.client.multiplayer.ClientLevel.DEFAULT_QUIT_MESSAGE);
        *///?} else {
        mc.level.disconnect();
        mc.disconnect();
        mc.setScreen(new TitleScreen());
        //?}
    }

    /** Whether the window stands there with this text, whatever is filled into it. */
    private static boolean shown(Minecraft mc, String key) {
        Screen s = ClientMc.screen(mc);
        return s instanceof HostScreen && s.children().stream().anyMatch(w -> w instanceof AbstractWidget a && is(a.getMessage(), key));
    }

    private static boolean is(Component text, String key) {
        return text.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t && t.getKey().equals(key);
    }

    private static void press(Minecraft mc, String key) {
        for (var w : ClientMc.screen(mc).children()) {
            if (!(w instanceof Button b) || !is(b.getMessage(), key)) continue;
            //? if >=26.4 {
            /*b.onPress(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_RETURN, 13, 0, false));
            *///?} else if >=26.1 {
            /*b.onPress(new net.minecraft.client.input.KeyEvent(com.mojang.blaze3d.platform.InputConstants.KEY_RETURN, 13, 0));
            *///?} else
            b.onPress();
            return;
        }
        throw new AssertionError("no button " + key);
    }

    private static boolean connected(Minecraft mc) {
        GmServer gm = GmServer.of(mc.getSingleplayerServer());
        return gm != null && HostStatus.line(gm).getString().equals("game master connected");
    }

    private static void install(Path host) throws IOException {
        Files.createDirectories(host);
        Files.writeString(host.resolve("Fake.java"), FAKE);
        Files.writeString(host.resolve("host.json"), new Gson().toJson(Map.of("run", List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "Fake.java"))));
    }

    private static List<String> pids(Path host) throws IOException {
        return Files.exists(host.resolve("runs")) ? Files.readAllLines(host.resolve("runs")) : List.of();
    }

    private static int runs(Path host) throws IOException {
        return pids(host).size();
    }

    private static boolean lives(Path host) throws IOException {
        return pids(host).stream().anyMatch(p -> ProcessHandle.of(Long.parseLong(p)).map(ProcessHandle::isAlive).orElse(false));
    }

    private static void end(Minecraft mc, String verdict) {
        done = true;
        LOG.info("CLIENT TESTS {}: worlds", verdict);
        mc.stop();
    }
}
