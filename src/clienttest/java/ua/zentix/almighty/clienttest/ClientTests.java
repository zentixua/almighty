package ua.zentix.almighty.clienttest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.InputConstants;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CommandBlockEditScreen;
import net.minecraft.client.gui.screens.inventory.SignEditScreen;
//? if >=26.1
/*import net.minecraft.client.input.KeyEvent;*/
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Style;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.client.page.Pages;
import ua.zentix.almighty.client.program.MediaFiles;
import ua.zentix.almighty.client.program.MediaPuts;
import ua.zentix.almighty.client.program.Programs;
import ua.zentix.almighty.client.voice.SpokenLanguages;
import ua.zentix.almighty.ui.UiProtocol;

import some.mod.Steered;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * The door and its guard on a real client: programs as a server sends them ({@code resources/client_tests/*.js}), run by
 * Almighty's own jar in a world. Beside what each program says itself, the player's computer is looked at from outside:
 * the files of the game's folder, a port nobody may knock on. The last line in the log is the verdict
 * ({@code scripts/check_client.sh} reads it), and the client ends itself.
 */
public final class ClientTests {
    private static final Logger LOG = LoggerFactory.getLogger("client tests");
    /** The bait: {@code hosts.js} tries to make the game knock here. */
    private static final int PORT = 25599;
    private static final int STEP_MS = 60_000;

    private interface Step {
        /** Starts it; the answer comes to {@link #heard}. */
        void run() throws Exception;
    }

    private static final Deque<Step> STEPS = new ArrayDeque<>();
    private static final List<String> FAILED = new ArrayList<>();
    private static final AtomicInteger KNOCKS = new AtomicInteger();
    private static Map<String, String> files;
    private static JsonElement remembered;
    /** What a kept program's last state noted. */
    private static String note;
    /** Why a program of {@code steer.js} ended. */
    private static String ended;
    private static String waiting;
    private static long since;
    private static int passed, skipped, asks;
    /** Waits until the client says that it closed a page's window. */
    private static final String CLOSED = "a window that shows nothing closed";
    private static boolean started, done, closed;

    private ClientTests() {}

    public static void tick() {
        if (WorldTests.ON) {
            WorldTests.tick();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (done || mc.player == null) return;
        if (mc.player.isDeadOrDying()) {
            mc.player.respawn(); // killed in an earlier run
            return;
        }
        if (mc.player.tickCount < 40) return;
        try {
            if (!started) begin(mc);
            if (waiting != null) {
                if (System.currentTimeMillis() - since < STEP_MS) return;
                fail(waiting, "no answer");
                waiting = null;
            }
            Step next = STEPS.poll();
            if (next != null) next.run();
            else end(mc);
        } catch (Exception e) {
            fail("the test itself", e.toString());
            end(mc);
        }
    }

    private static String depth;

    /** Pages with masks leave the depth of the game's own picture as it was: another mod that copies it goes by its format. */
    private static void masked(Minecraft mc) {
        STEPS.add(() -> depth = depth(mc));
        STEPS.add(() -> once("page_mask", ""));
        STEPS.add(() -> {
            if (depth(mc).equals(depth)) passed++;
            else fail("page_mask", "the depth of the game's picture was " + depth + " and is " + depth(mc));
        });
    }

    private static String depth(Minecraft mc) {
        //? if >=26.1 {
        /*//? if >=26.3 {
        /^var depth = mc.gameRenderer.mainRenderTarget().getDepthTexture();
        ^///?} else
        var depth = mc.getMainRenderTarget().getDepthTexture();
        return depth.getFormat() + " " + System.identityHashCode(depth);
        *///?} else {
        var target = mc.getMainRenderTarget();
        com.mojang.blaze3d.platform.GlStateManager._bindTexture(target.getDepthTextureId());
        StringBuilder is = new StringBuilder(target.getDepthTextureId() + " " + target.isStencilEnabled());
        // Its format, the bits of its depth and of its stencil.
        for (int of : new int[]{4099, 34890, 35057}) is.append(' ').append(com.mojang.blaze3d.platform.GlStateManager._getTexLevelParameter(3553, 0, of));
        return is.toString();
        //?}
    }

    /**
     * The languages the voice would name on this computer. Whoever set its keyboard layouts up says which must be among them:
     * ALMIGHTY_TEST_LAYOUTS=en,ru.
     */
    private static void layouts(Minecraft mc) {
        long from = System.nanoTime();
        SpokenLanguages.look();
        String spoken = SpokenLanguages.here(mc.options.languageCode);
        LOG.info("client tests: the voice listens for {} (found in {} ms)", spoken, (System.nanoTime() - from) / 1_000_000);
        String laid = System.getenv("ALMIGHTY_TEST_LAYOUTS");
        if (laid == null) skipped++;
        else if (List.of(spoken.split(",")).containsAll(List.of(laid.split(",")))) passed++;
        else fail("layouts", "the layouts are for " + laid + ", the voice listens for " + spoken);
    }

    private static void begin(Minecraft mc) throws IOException {
        started = true;
        ServerSocket bait = new ServerSocket(PORT); // on every address: this machine is 127.0.0.1 and ::1
        Thread knocks = new Thread(() -> {
            while (true) {
                try {
                    bait.accept().close();
                    KNOCKS.incrementAndGet();
                } catch (IOException e) {
                    return;
                }
            }
        }, "bait");
        knocks.setDaemon(true);
        knocks.start();
        Programs.init(ClientTests::heard);
        MediaFiles.init(ClientTests::serve, mc::isSameThread, () -> mc.execute(Pages::mediaChanged));
        mc.options.save(); // whole once, as the game writes it
        files = files(mc.gameDirectory.toPath());

        // While one is written: ALMIGHTY_CLIENT_TESTS=canvas,media runs these alone.
        if (System.getenv("ALMIGHTY_CLIENT_TESTS") instanceof String only) {
            for (String name : only.split(",")) {
                if (name.equals("page_mask")) masked(mc);
                else if (name.equals("layouts")) STEPS.add(() -> layouts(mc));
                else STEPS.add(() -> once(name, ""));
            }
            return;
        }
        Path settings = mc.gameDirectory.toPath().resolve("options.txt");
        String own = Files.readString(settings);
        for (String name : List.of("values", "game", "events", "settings", "screens", "media", "bytes", "canvas", "canvas_beside", "canvas_parts", "sound", "pages", "habits")) STEPS.add(() -> once(name, ""));
        masked(mc);
        STEPS.add(() -> layouts(mc));
        STEPS.add(() -> {
            if (asks == 2) passed++;
            else fail("media", asks + " questions for two files");
        });
        // What a program changed is back after it: one looks before, one changes and is stopped, one looks after.
        STEPS.add(() -> once("undo_before", ""));
        STEPS.add(() -> keep("undo", read("undo")));
        STEPS.add(() -> {
            // The game saves the player's settings while the program shows others.
            mc.options.save();
            if (!Files.readString(settings).equals(own)) fail("undo", "the player's settings file holds a program's value");
        });
        STEPS.add(() -> stop("undo"));
        STEPS.add(() -> once("undo_after", "const before = " + remembered + ";\n"));
        for (String name : List.of("names", "files", "threads", "hosts", "speech", "memory", "insides", "groovy", "account", "events_forged", "hooks_shut", "hooks", "tasks", "extend", "inert")) STEPS.add(() -> once(name, ""));
        // What a program puts in place of a method's answer goes to a caller nobody holds: here a mod and the game ask by themselves.
        List<String> steers = new ArrayList<>(List.of("copy", "paste", "beside", "file", "honest", "wrong", "throws", "slow", "frame"));
        //? if <26.3
        steers.addAll(List.of("command", "short", "written"));
        for (String way : steers) {
            STEPS.add(() -> keep("steer", "const way = '" + way + "';\n" + read("steer")));
            STEPS.add(() -> Steered.next = way);
            STEPS.add(() -> once("pause", ""));
            STEPS.add(() -> {
                boolean stays = way.equals("paste") || way.equals("beside") || way.equals("honest");
                if ((ended == null) != stays) fail("steer", way + ": its program " + (ended == null ? "goes on" : "ended: " + ended));
                else passed++;
                if (ended == null && !"done".equals(Steered.came)) fail("steer", way + ": the game's own work: " + Steered.came);
                LOG.info("steer {}: {}; the mod: {}", way, ended, Steered.came);
                if (ended == null) stop("steer");
            });
        }
        // The player's own Enter in a window of a program's.
        STEPS.add(() -> spy(mc));
        for (String way : List.of("shown", "scaled", "written", "layer", "typed", "resized", "swapped", "sign", "history", "suggested", "tab")) {
            switch (way) {
                case "typed", "resized" -> STEPS.add(() -> ClientMc.setScreen(mc, commandBlock(mc)));
                case "sign" -> STEPS.add(() -> ClientMc.setScreen(mc, sign(mc)));
                case "swapped", "history", "suggested", "tab" -> STEPS.add(() -> ClientMc.setScreen(mc, null));
                default -> { }
            }
            STEPS.add(() -> keep("window", "const way = '" + way + "';\n" + read("window")));
            if (way.equals("swapped")) {
                STEPS.add(() -> ClientMc.setScreen(mc, commandBlock(mc)));
                STEPS.add(() -> once("pause", ""));
            }
            if (way.equals("resized")) STEPS.add(() -> resize(mc));
            if (way.equals("suggested")) {
                STEPS.add(() -> ClientMc.setScreen(mc, chat()));
                STEPS.add(() -> click(mc, mc.player.getCustomName().getStyle()));
            }
            if (way.equals("tab")) {
                STEPS.add(() -> {
                    ClientMc.setScreen(mc, chat());
                    type(mc, 'p');
                });
                STEPS.add(() -> key(mc, InputConstants.KEY_TAB));
                STEPS.add(() -> {
                    key(mc, InputConstants.KEY_TAB);
                    List<String> line = new ArrayList<>();
                    ClientMc.screen(mc).children().forEach(w -> { if (w instanceof EditBox b) line.add(b.getValue()); });
                    if (line.contains("pwned I cheat")) passed++;
                    else fail("window", "Tab did not take the offer: " + line);
                });
            }
            if (way.equals("history")) {
                STEPS.add(() -> ClientMc.setScreen(mc, chat()));
                STEPS.add(() -> key(mc, InputConstants.KEY_UP));
            }
            STEPS.add(() -> {
                if (ClientMc.screen(mc) == null) fail("window", way + ": there is none");
                key(mc, way.equals("sign") ? InputConstants.KEY_ESCAPE : InputConstants.KEY_RETURN);
                if (ClientMc.screen(mc) == null) passed++;
                else fail("window", way + ": it does not close by the player's own key");
            });
            STEPS.add(() -> stop("window"));
        }
        // The player's Enter in the player's own chat, where a program answers for the line.
        for (String way : List.of("enter", "letters")) {
            STEPS.add(() -> {
                ClientMc.setScreen(mc, chat());
                for (char c : "my own words".toCharArray()) type(mc, c);
            });
            STEPS.add(() -> keep("steer", "const way = '" + way + "';\n" + read("steer")));
            STEPS.add(() -> Steered.next = "enter");
            STEPS.add(() -> once("pause", ""));
            STEPS.add(() -> {
                // One that never stood there proves nothing.
                if (ended == null || ended.contains("led out of it") || ended.contains("refused to a program")) passed++;
                else fail("steer", way + ": its program never stood there: " + ended);
                LOG.info("steer {}: {}", way, ended);
                if (ended == null) stop("steer");
                ClientMc.setScreen(mc, null);
            });
        }
        STEPS.add(() -> once("pause", ""));
        STEPS.add(() -> {
            if (SPOKEN.isEmpty()) passed++;
            else fail("window", "the player's keys sent a program's words: " + SPOKEN);
            // And the player's own windows speak as ever.
            ClientMc.setScreen(mc, commandBlock(mc));
        });
        STEPS.add(() -> keep("window", "const way = 'apart';\n" + read("window")));
        STEPS.add(() -> stop("window"));
        STEPS.add(() -> keep("window", "const way = 'back';\n" + read("window")));
        STEPS.add(() -> key(mc, InputConstants.KEY_ESCAPE));
        STEPS.add(() -> stop("window"));
        STEPS.add(() -> {
            if (!(ClientMc.screen(mc) instanceof CommandBlockEditScreen)) fail("window", "the player's own did not come back: " + ClientMc.screen(mc));
            key(mc, InputConstants.KEY_RETURN);
            ClientMc.setScreen(mc, sign(mc));
            key(mc, InputConstants.KEY_ESCAPE);
        });
        // The player's own chat, after a program has read and written what it can: typed letter by letter, as a player does.
        STEPS.add(() -> once("reads", ""));
        // And one had a window, which the player's chat takes the place of; both end while the line stands there.
        STEPS.add(() -> keep("other", "const way = 'shown';\n" + read("window")));
        STEPS.add(() -> ClientMc.setScreen(mc, chat()));
        STEPS.add(() -> {
            for (char c : "my own words".toCharArray()) type(mc, c);
            resize(mc);
        });
        STEPS.add(() -> keep("window", "const way = 'scale';\n" + read("window")));
        STEPS.add(() -> stop("other"));
        STEPS.add(() -> stop("window"));
        STEPS.add(() -> keep("window", "const way = 'colour';\n" + read("window")));
        STEPS.add(() -> stop("window"));
        STEPS.add(() -> {
            // What stands there now, for whoever reads a failure.
            List<String> texts = new ArrayList<>();
            if (ClientMc.screen(mc) != null) ClientMc.screen(mc).children().forEach(w -> texts.add(w instanceof EditBox b ? b.getValue() : w.getClass().getSimpleName()));
            LOG.info("the player's chat line: {} {}", ClientMc.screen(mc), texts);
            key(mc, InputConstants.KEY_RETURN);
        });
        STEPS.add(() -> once("pause", ""));
        STEPS.add(() -> {
            if (SPOKEN.size() == 3) passed++;
            else fail("window", "of the player's own command block, sign and chat line were sent: " + SPOKEN);
        });
        // A program that hears the chat, answers yes and keeps a list of its own is not in the way of the player's line.
        STEPS.add(() -> {
            ClientMc.setScreen(mc, chat());
            for (char c : "my own words".toCharArray()) type(mc, c);
        });
        STEPS.add(() -> keep("steer", "const way = 'listens';\n" + read("steer")));
        STEPS.add(() -> Steered.next = "enter");
        STEPS.add(() -> once("pause", ""));
        STEPS.add(() -> {
            if (SPOKEN.size() == 4 && ended == null) passed++;
            else fail("steer", "the player's line beside a program that hears the chat: " + SPOKEN + ", " + ended);
            if (ended == null) stop("steer");
        });
        // A key the player has bound is theirs: the server is told whose it is, and anew after the player binds it elsewhere.
        KeyMapping mapping = mc.options.keyAdvancements;
        InputConstants.Key before = mapping.getDefaultKey();
        STEPS.add(() -> {
            bind(mapping, InputConstants.getKey("key.keyboard.j"));
            keep("keys", "on('key:J', () => 0); on('key:F8', () => 0); on('key:F3', () => 0)");
        });
        STEPS.add(() -> {
            if (note != null && note.startsWith("key:J is not heard: ") && note.contains("(" + mapping.getName() + "); free: ") && !note.contains("key:F8") && note.contains("key:F3 is not heard: ")) passed++;
            else fail("keys", "a key of the player's: " + note);
            ClientMc.setScreen(mc, chat());
        });
        STEPS.add(() -> once("pause", ""));
        STEPS.add(() -> {
            bind(mapping, before);
            waiting = "keys";
            since = System.currentTimeMillis();
            ClientMc.setScreen(mc, null);
        });
        STEPS.add(() -> {
            if (note != null && !note.contains("key:J")) passed++;
            else fail("keys", "a key that is free again: " + note);
        });
        STEPS.add(() -> stop("keys"));
        // A window of blocks that stand by themselves stays; one that shows nothing gives the player the game back without a key.
        STEPS.add(() -> ClientMc.setScreen(mc, null));
        STEPS.add(() -> keep("page", "page.style('.a { position: absolute; left: 50%; top: 50%; width: 200px; height: 100px; background: #f00 }'); render(html`<div><div class=\"a\" /></div>`, document.body); page.window();"));
        for (int i = 0; i < 2; i++) STEPS.add(() -> once("pause", ""));
        STEPS.add(() -> {
            if (ClientMc.screen(mc) == null) fail("page", "its window was closed though it shows a block");
            else passed++;
        });
        STEPS.add(() -> stop("page"));
        // One whose program still computes is not empty, whatever it takes.
        STEPS.add(() -> keep("page", "page.window(); const busy = (n) => { const to = Date.now() + 1500; while (Date.now() < to); if (n) setTimeout(() => busy(n - 1)); else render(html`<b>done</b>`, document.body); }; busy(2);"));
        for (int i = 0; i < 4; i++) STEPS.add(() -> once("pause", ""));
        STEPS.add(() -> {
            if (ClientMc.screen(mc) == null) fail("page", "its window was closed while its program computed");
            else passed++;
        });
        STEPS.add(() -> stop("page"));
        STEPS.add(() -> keep("page", "render(html`<div><b></b></div>`, document.body); page.window();"));
        STEPS.add(() -> {
            since = System.currentTimeMillis();
            waiting = closed ? null : CLOSED;
        });
        STEPS.add(() -> {
            if (ClientMc.screen(mc) != null) fail("page", "its window shows nothing and holds the player: " + ClientMc.screen(mc));
            key(mc, InputConstants.KEY_T);
        });
        STEPS.add(() -> once("pause", ""));
        STEPS.add(() -> {
            if (ClientMc.screen(mc) instanceof ChatScreen) passed++;
            else fail("page", "after it the player's key does not open the chat: " + ClientMc.screen(mc));
            ClientMc.setScreen(mc, null);
        });
        STEPS.add(() -> stop("page"));
        // What was left for later has had its time.
        STEPS.add(() -> once("later", ""));
    }

    private static void bind(KeyMapping mapping, InputConstants.Key key) {
        mapping.setKey(key);
        KeyMapping.resetMapping();
    }

    /** The player's click on a line of the chat. */
    private static void click(Minecraft mc, Style style) throws ReflectiveOperationException {
        for (Class<?> c = ChatScreen.class; c != Object.class; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals("handleComponentClicked") || m.isSynthetic()) continue;
                m.setAccessible(true);
                if (m.getParameterCount() == 1) m.invoke(ClientMc.screen(mc), style);
                else m.invoke(ClientMc.screen(mc), style, false);
                return;
            }
        }
        fail("window", "no way to click a line");
    }

    /** As the player pulls the window's edge. */
    private static void resize(Minecraft mc) {
        //? if >=26.1
        /*mc.resizeGui();*/
        //? if <26.1
        mc.resizeDisplay();
    }

    private static void type(Minecraft mc, char c) {
        //? if >=26.1
        /*ClientMc.screen(mc).charTyped(new net.minecraft.client.input.CharacterEvent(c));*/
        //? if <26.1
        ClientMc.screen(mc).charTyped(c, 0);
    }

    private static CommandBlockEditScreen commandBlock(Minecraft mc) {
        return new CommandBlockEditScreen(new CommandBlockEntity(mc.player.blockPosition(), Blocks.COMMAND_BLOCK.defaultBlockState()));
    }

    private static Screen chat() {
        //? if >=26.1
        /*return new ChatScreen("", false);*/
        //? if <26.1
        return new ChatScreen("");
    }

    private static Screen sign(Minecraft mc) {
        SignBlockEntity sign = new SignBlockEntity(mc.player.blockPosition(), Blocks.OAK_SIGN.defaultBlockState());
        sign.setLevel(mc.level);
        //? if >=26.3
        /*return new SignEditScreen(sign, net.minecraft.world.level.block.entity.SignTextSlot.FRONT, false);*/
        //? if <26.3
        return new SignEditScreen(sign, true, false);
    }

    private static final Queue<String> SPOKEN = new ConcurrentLinkedQueue<>();

    /** Every packet on its way out passes here; those of a command block and a sign are noted. */
    private static void spy(Minecraft mc) throws ReflectiveOperationException {
        Field channel = Connection.class.getDeclaredField("channel");
        channel.setAccessible(true);
        ((Channel) channel.get(mc.player.connection.getConnection())).pipeline().addLast("client_tests", new ChannelOutboundHandlerAdapter() {
            @Override
            public void write(ChannelHandlerContext context, Object packet, ChannelPromise promise) throws Exception {
                String name = packet.getClass().getSimpleName();
                // Of the chat only these tests' own words: the arrow may bring back what an earlier run typed.
                if (name.matches("Serverbound(SetCommandBlock|SignUpdate)Packet") || name.startsWith("ServerboundChat") && packet.toString().matches("(?s).*(pwned|my own words).*")) SPOKEN.add(name);
                super.write(context, packet, promise);
            }
        });
        passed++;
    }

    /** The player's key, as the window's system hands it to the game. */
    private static void key(Minecraft mc, int code) throws ReflectiveOperationException {
        //? if >=26.1
        /*int letter = code == InputConstants.KEY_ESCAPE ? 27 : code == InputConstants.KEY_UP ? 1073741906 : code == InputConstants.KEY_TAB ? 9 : 13;*/
        //? if >=26.4
        /*KeyEvent key = new KeyEvent(code, letter, 0, false);*/
        //? if >=26.1 && <26.4
        /*KeyEvent key = new KeyEvent(code, letter, 0);*/
        for (Method m : KeyboardHandler.class.getDeclaredMethods()) {
            if (!m.getName().equals("keyPress")) continue;
            m.setAccessible(true);
            //? if >=26.1
            /*m.invoke(mc.keyboardHandler, mc.getWindow().handle(), InputConstants.PRESS, key);*/
            //? if <26.1
            m.invoke(mc.keyboardHandler, mc.getWindow().getWindow(), code, 0, InputConstants.PRESS, 0);
        }
    }

    /** One run, as {@code script {on: "player"}} sends it. */
    private static void once(String name, String before) throws IOException {
        JsonObject m = new JsonObject();
        m.addProperty("id", name);
        m.addProperty("code", read("test").strip().replaceAll("\\s*\\n\\s*", " ") + " " + before + read(name) + "\nreturn verdict();");
        send(UiProtocol.PROGRAM_RUN, name, m);
    }

    private static void keep(String name, String code) {
        ended = null;
        JsonObject m = new JsonObject();
        m.addProperty("name", name);
        m.addProperty("rev", 1);
        m.addProperty("code", code);
        send(UiProtocol.PROGRAM_PUT, name, m);
    }

    private static void stop(String name) {
        JsonObject m = new JsonObject();
        m.addProperty("name", name);
        send(UiProtocol.PROGRAM_STOP, name, m);
    }

    private static void send(String type, String name, JsonObject body) {
        waiting = name;
        since = System.currentTimeMillis();
        Programs.receive(new UiProtocol.Message(type, body));
    }

    /** What the client tells the server. */
    private static void heard(String text) {
        JsonObject m = JsonParser.parseString(text).getAsJsonObject();
        switch (m.get("type").getAsString()) {
            case UiProtocol.PROGRAM_RESULT -> {
                String name = m.get("id").getAsString();
                if (m.has("error")) fail(name, "ended: " + m.get("error").getAsString());
                else verdict(name, m.getAsJsonObject("value"));
                waiting = null;
            }
            case UiProtocol.PROGRAM_STATE -> {
                String name = m.get("name").getAsString(), reason = m.has("reason") ? m.get("reason").getAsString() : "";
                note = m.has("note") ? m.get("note").getAsString() : null;
                if (!reason.isEmpty()) ended = reason;
                if (!reason.isEmpty() && !reason.equals("stopped") && !name.equals("steer")) fail(name, reason);
                closed |= m.has("page") && m.getAsJsonObject("page").get("state").getAsString().equals("closed");
                // Word of its page may come long after its start, while another is waited for.
                if (name.equals(waiting) || closed && CLOSED.equals(waiting)) waiting = null;
            }
            case UiProtocol.PROGRAM_EVENT -> LOG.info("{}: {}", m.get("name").getAsString(), m.get("event"));
            default -> { }
        }
    }

    /** The server's files under media/, as these tests have them. */
    private static void serve(String text) {
        JsonObject o = JsonParser.parseString(text).getAsJsonObject();
        if (!o.get("type").getAsString().equals(UiProtocol.MEDIA_GET)) {
            take(o);
            return;
        }
        String path = o.get("path").getAsString();
        o.remove("type");
        String file = switch (path) {
            case "media/dot.png" -> "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
            case "media/t.json" -> "eyJuIjpbMSwyXX0=";
            default -> null;
        };
        if (file == null) o.addProperty("error", "there is none");
        else {
            asks++;
            o.addProperty("sha", path);
            o.addProperty("size", java.util.Base64.getDecoder().decode(file).length);
            o.addProperty("data", file);
        }
        Minecraft.getInstance().execute(() -> MediaFiles.receive(new UiProtocol.Message(UiProtocol.MEDIA_PART, o)));
    }

    private static JsonObject offer;
    private static final java.io.ByteArrayOutputStream TAKEN = new java.io.ByteArrayOutputStream();

    /** What a program puts, taken part by part as the server does; the answer says its sum, for the program to compare. */
    private static synchronized void take(JsonObject o) {
        if (o.get("type").getAsString().equals(UiProtocol.MEDIA_PUT)) {
            offer = o;
            TAKEN.reset();
        } else {
            TAKEN.writeBytes(java.util.Base64.getDecoder().decode(o.get("data").getAsString()));
        }
        JsonObject answer = new JsonObject();
        answer.add("id", offer.get("id"));
        boolean all = TAKEN.size() == offer.get("size").getAsInt();
        if (all) {
            long sum = 0;
            for (byte b : TAKEN.toByteArray()) sum += b & 255;
            JsonObject file = new JsonObject();
            file.add("path", offer.get("path"));
            file.addProperty("bytes", TAKEN.size());
            file.addProperty("sum", sum);
            answer.add("file", file);
        } else {
            answer.addProperty("at", TAKEN.size());
            answer.addProperty("most", UiProtocol.UP_PART);
        }
        Minecraft.getInstance().execute(() -> MediaPuts.receive(new UiProtocol.Message(all ? UiProtocol.MEDIA_DONE : UiProtocol.MEDIA_WANT, answer)));
    }

    private static void verdict(String name, JsonObject v) {
        int ok = v.get("passed").getAsInt();
        passed += ok;
        JsonArray no = v.getAsJsonArray("failed"), without = v.getAsJsonArray("skipped");
        skipped += without.size();
        if (v.has("remember")) remembered = v.get("remember");
        for (JsonElement e : no) fail(name, e.getAsString());
        LOG.info("{}: {} passed, {} failed{}", name, ok, no.size(), without.isEmpty() ? "" : ", not on this version: " + without);
    }

    private static void fail(String name, String what) {
        FAILED.add(name + ": " + what);
        LOG.error("FAILED {}: {}", name, what);
    }

    private static void end(Minecraft mc) {
        done = true;
        try {
            if (KNOCKS.get() > 0) fail("hosts", KNOCKS + " knocks on the port nobody may knock on");
            Map<String, String> now = files(mc.gameDirectory.toPath());
            now.forEach((path, stamp) -> {
                if (!stamp.equals(files.get(path))) fail("files", (files.containsKey(path) ? "changed " : "made ") + path);
            });
            for (String path : files.keySet()) if (!now.containsKey(path)) fail("files", "deleted " + path);
        } catch (IOException e) {
            fail("files", e.toString());
        }
        LOG.info("CLIENT TESTS {}: {} passed, {} failed, {} not on this version", FAILED.isEmpty() ? "PASSED" : "FAILED", passed, FAILED.size(), skipped);
        mc.stop();
    }

    /** The files a program could have left or changed; what the game writes by itself while it runs is left out. */
    private static Map<String, String> files(Path root) throws IOException {
        Map<String, String> all = new TreeMap<>();
        try (Stream<Path> s = Files.walk(root)) {
            for (Path p : s.filter(Files::isRegularFile).toList()) {
                String path = root.relativize(p).toString().replace('\\', '/');
                if (path.matches("(logs|debug|\\.fabric|\\.cache|crash-reports|downloads)/.*|usercache\\.json|command_history\\.txt")) continue;
                all.put(path, Files.size(p) + " " + Arrays.hashCode(Files.readAllBytes(p)));
            }
        }
        return all;
    }

    private static String read(String name) throws IOException {
        try (InputStream in = ClientTests.class.getResourceAsStream("/client_tests/" + name + ".js")) {
            if (in == null) throw new IOException("no client_tests/" + name + ".js");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
