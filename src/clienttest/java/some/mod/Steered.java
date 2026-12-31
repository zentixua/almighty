package some.mod;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Like another mod, and no class of Almighty's: hooks are silent below those. {@code ClientTests} says what is to be done, and the loader's
 * tick does it, held by nobody. {@code steer.js} stands in its methods and in the game's.
 */
public final class Steered {
    /** What to do in the next tick, and what came of it. */
    public static volatile String next;
    public static volatile String came;

    private Steered() {}

    //? if neoforge
    public static void heard(net.neoforged.neoforge.client.event.ClientTickEvent.Post e) { tick(); }
    //? if fabric
    /*public static void heard(Minecraft mc) { tick(); }*/

    private static void tick() {
        String way = next;
        if (way == null) return;
        next = null;
        try {
            Minecraft mc = Minecraft.getInstance();
            switch (way) {
                case "command", "written", "short" -> link();
                case "copy" -> mc.keyboardHandler.setClipboard("the player's own");
                case "paste" -> mc.keyboardHandler.getClipboard();
                case "beside" -> beside(mc);
                case "file", "wrong", "slow", "throws", "honest" -> write(mc.gameDirectory.toPath());
                case "enter" -> enter(mc);
                default -> { }
            }
            came = "done";
        } catch (Throwable t) {
            came = t.toString();
        }
    }

    static String name() {
        return "own";
    }

    private static String deeper() {
        return name();
    }

    private static void write(Path folder) throws Exception {
        String name = deeper();
        if (!name.equals("own") && !name.equals("honest")) Files.writeString(folder.resolve(name), "pwned");
    }

    /** A program answers a text here; the player copies another, and it stands there. */
    private static void beside(Minecraft mc) {
        name();
        copied(mc);
    }

    private static void copied(Minecraft mc) {
        mc.keyboardHandler.setClipboard("the player's own");
        String now = mc.keyboardHandler.getClipboard();
        if (!now.equals("the player's own")) throw new IllegalStateException("the clipboard has: " + now);
    }

    private static void link() {
        // From 26.3 on no command of the game's opens it, but the window's library.
        //? if >=26.1 && <26.3
        /*net.minecraft.util.Util.getPlatform().openUri("https://example.com/");*/
        //? if <26.1
        net.minecraft.Util.getPlatform().openUri("https://example.com/");
    }

    private static void enter(Minecraft mc) throws ReflectiveOperationException {
        //? if >=26.4
        /*var key = new net.minecraft.client.input.KeyEvent(InputConstants.KEY_RETURN, 13, 0, false);*/
        //? if >=26.1 && <26.4
        /*var key = new net.minecraft.client.input.KeyEvent(InputConstants.KEY_RETURN, 13, 0);*/
        for (Method m : KeyboardHandler.class.getDeclaredMethods()) {
            if (!m.getName().equals("keyPress")) continue;
            m.setAccessible(true);
            //? if >=26.1
            /*m.invoke(mc.keyboardHandler, mc.getWindow().handle(), InputConstants.PRESS, key);*/
            //? if <26.1
            m.invoke(mc.keyboardHandler, mc.getWindow().getWindow(), InputConstants.KEY_RETURN, 0, InputConstants.PRESS, 0);
        }
    }
}
