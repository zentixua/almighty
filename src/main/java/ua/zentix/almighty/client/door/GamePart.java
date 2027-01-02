package ua.zentix.almighty.client.door;

import com.google.gson.JsonPrimitive;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.client.program.Box;
import ua.zentix.almighty.client.program.BoxPart;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The part {@code game} of a program: the running game by name ({@link Door}). It opens only behind the {@link Guard}. */
public final class GamePart implements BoxPart {
    static final Logger LOG = LoggerFactory.getLogger("Almighty client");
    private static final String JS = read();
    private static boolean ready;
    /** Where the launcher keeps the game's own sounds and languages ({@code IndexedAssetSourceMixin}): a program that loads the packs anew reads there. */
    public static volatile Path assets;

    /** Null when the guard does not stand: then every use of {@code game} says so, and the program's other parts work. */
    private final Door door;

    public GamePart(Box box) {
        if (!Rewriter.stands()) {
            door = null;
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        prepare(mc);
        door = new Door(new Values.Host() {
            @Override
            public boolean clientThread() {
                return mc.isSameThread();
            }

            @Override
            public void later(Runnable work) {
                mc.execute(work);
            }

            @Override
            public void say(String line) {
                box.say(line);
            }

            @Override
            public long waited() {
                return box.waited();
            }

            @Override
            public void cost(long nanos) {
                box.cost(nanos);
            }

            @Override
            public void end(String why) {
                box.stop(why.startsWith("stopped") ? why : "error: " + why);
            }
        }, Set.of(mc.getUser().getAccessToken()));
    }

    private static final String SHUT = "the game is closed to programs on this client: Almighty's guard for the player's computer is not in place, its log says why";

    /** What the guard has to know of this game, once. */
    private static void prepare(Minecraft mc) {
        if (ready) return;
        Path game = mc.gameDirectory.toPath().toAbsolutePath().normalize();
        List<Path> readable = new ArrayList<>();
        for (String folder : List.of("mods", "resourcepacks", "shaderpacks", "downloads")) readable.add(game.resolve(folder));
        if (assets != null) readable.add(assets.toAbsolutePath().normalize());
        Guard.readable = List.copyOf(readable);
        Guard.open = Reach::open;
        Guard.window = () -> ClientMc.screen(Minecraft.getInstance());
        Guard.fields = Windows::fields;
        Hooks.client = mc::isSameThread;
        // They share their pools of threads: in a single-player world a program is asked on the client thread alone.
        Hooks.deaf = () -> mc.getSingleplayerServer() != null && !mc.isSameThread();
        Guard.unsent = GamePart::unsent;
        ready = true;
        LOG.info("The guard for client programs stands: {}", Rewriter.cost());
    }

    private static WeakReference<Object> told = new WeakReference<>(null);

    /** Once for each window. A packet may be on its way from another thread. */
    private static void unsent() {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            Object window = ClientMc.screen(mc);
            if (mc.player == null || window != null && told.get() == window) return;
            told = new WeakReference<>(window);
            ClientMc.overlay(mc.player, Component.translatable("almighty.client.not_sent"));
        });
    }

    @Override
    public String name() {
        return "game";
    }

    @Override
    public String js() {
        return door != null ? JS : "const no = () => { throw new Error(" + new JsonPrimitive(SHUT) + "); }; return new Proxy(no, { get: no });";
    }

    @Override
    public Object call(String op, List<Object> args) {
        if (door == null) throw new IllegalStateException(SHUT);
        if (op.equals("keycode")) return keycode(((Number) args.getFirst()).intValue());
        if (!op.equals("words")) return door.call(op, args);
        if (!(boolean) args.getFirst()) return DrawnText.taken();
        DrawnText.ask();
        return null;
    }

    /** From 26.3 on a key goes to a screen with the letter it stands for on the player's keyboard as well, and only SDL knows it. */
    private static int keycode(int key) {
        //? if >=26.3 {
        /*return org.lwjgl.sdl.SDLKeyboard.SDL_GetKeyFromScancode(key, (short) 0, false);
        *///?} else
        return 0;
    }

    @Override
    public void close() {
        if (door != null) door.close();
    }

    private static String read() {
        try (InputStream in = GamePart.class.getResourceAsStream("/assets/almighty/client/game.js")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
