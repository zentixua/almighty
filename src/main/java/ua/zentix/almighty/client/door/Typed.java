package ua.zentix.almighty.client.door;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import ua.zentix.almighty.client.ClientMc;

import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the player types where passwords go: the chat line with what was typed there before ({@code /login <password>} of a login
 * mod), and password fields. A program neither reads nor hears it: not by the object, not from the drawn text, not key by key.
 */
final class Typed {
    private Typed() {}

    private static final String WHY = "what the player types into the chat or into a password field is closed to programs: passwords go there";

    /** Classes that hold the chat line or are told of it as it is sent. */
    private static final Pattern CLASSES = Pattern.compile("net\\.minecraft\\.client\\.(CommandHistory|gui\\.screens\\.(InBed)?ChatScreen|gui\\.components\\.(CommandSuggestions|ChatComponent\\$(Draft|State)))(\\$.*)?"
            + "|net\\.neoforged\\.neoforge\\.client\\.event\\.ClientChatEvent|net\\.fabricmc\\.fabric\\.api\\.client\\.message\\.v1\\.ClientSendMessageEvents.*");
    /** The same in the chat window's own class, whose other members show what was received. */
    private static final Pattern MEMBERS = Pattern.compile("net\\.minecraft\\.client\\.gui\\.components\\.ChatComponent\\.(recentChat|getRecentChat|commandHistory|latestDraft|storeState|restoreState|createScreen|openScreen|saveAsDraft)");
    private static final Pattern PASSWORD = Pattern.compile("(?iu)passw|парол");
    /** A login mod's commands: what follows is a password wherever else it stands, in a mod's own list of what was typed too. */
    private static final Pattern SIGN_IN = Pattern.compile("(?i)/?(login|log|l|register|reg|unregister|auth|changepass(word)?|changepw|cp|premium|account)\\s+(.+)");
    private static final int SHORTEST = 4;

    static boolean closed(Class<?> c) {
        return CLASSES.matcher(c.getName()).matches();
    }

    static boolean closed(Member m) {
        return closed(m.getDeclaringClass()) || MEMBERS.matcher(m.getDeclaringClass().getName() + "." + m.getName()).matches();
    }

    static SecurityException refusal() {
        return new SecurityException(WHY);
    }

    /** Before a program reads, calls or passes on an object. */
    static void check(Object o) {
        if (secret(o)) throw refusal();
    }

    static boolean secret(Object o) {
        return o instanceof ChatScreen || o instanceof EditBox box && password(box);
    }

    private static boolean password(EditBox box) {
        // Its own class in ChatScreen; a mod's window over it makes the same.
        if (box.getClass().getName().startsWith(ChatScreen.class.getName() + "$")) return true;
        if (PASSWORD.matcher(box.getMessage().getString()).find()) return true;
        try {
            return field(box, "hint") instanceof Component hint && PASSWORD.matcher(hint.getString()).find() || !shown(box, "aA1").equals("aA1");
        } catch (ReflectiveOperationException | RuntimeException e) {
            return true; // a field that cannot say how it shows its text
        }
    }

    /** How the field draws a text: stars, in a password field. */
    private static String shown(EditBox box, String text) throws ReflectiveOperationException {
        FormattedCharSequence drawn;
        //? if >=26.1 {
        /*Method format = EditBox.class.getDeclaredMethod("applyFormat", String.class, int.class);
        format.setAccessible(true);
        drawn = (FormattedCharSequence) format.invoke(box, text, 0);
        *///?} else {
        @SuppressWarnings("unchecked")
        var format = (java.util.function.BiFunction<String, Integer, FormattedCharSequence>) field(box, "formatter");
        drawn = format.apply(text, 0);
        //?}
        StringBuilder s = new StringBuilder();
        drawn.accept((at, style, code) -> {
            s.appendCodePoint(code);
            return true;
        });
        return s.toString();
    }

    private static Object field(EditBox box, String name) throws ReflectiveOperationException {
        Field f = EditBox.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(box);
    }

    /** Does what the player types right now go into such a place? */
    static boolean now() {
        Screen screen = ClientMc.screen(Minecraft.getInstance());
        if (screen instanceof ChatScreen) return true;
        GuiEventListener at = screen;
        while (at instanceof ContainerEventHandler in && in.getFocused() != null && in.getFocused() != at) at = in.getFocused();
        return at != null && secret(at);
    }

    private static final Pattern KEYS = Pattern.compile("(?i).*(key|char|preedit|textinput).*");

    /** Is this call of a program's function one that tells of keys, by its own name or by what it is given? */
    static boolean tells(Method m, Object[] args) {
        if (KEYS.matcher(m.getName()).matches()) return true;
        if (args != null) for (Object a : args) if (a != null && KEYS.matcher(a.getClass().getName().replaceFirst(".*\\.", "")).matches()) return true;
        return false;
    }

    /** Asking for each key in turn would hear them too. */
    static void check(Member called) {
        if (called.getDeclaringClass() == InputConstants.class && called.getName().equals("isKeyDown") && now()) throw refusal();
    }

    private static final Set<String> WORDS = new HashSet<>();
    private static String last;

    /** The passwords the player gave to a login mod's commands, this session's and those of the history the game keeps. */
    static Set<String> words() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.gui == null) return WORDS;
        //? if >=26.3 {
        /*Collection<String> lines = mc.gui.hud.getChat().getRecentChat();
        *///?} else
        Collection<String> lines = mc.gui.getChat().getRecentChat();
        String newest = null;
        for (String line : lines) newest = line;
        if (newest == null || newest.equals(last)) return WORDS;
        last = newest;
        for (String line : lines) {
            Matcher m = SIGN_IN.matcher(line.strip());
            if (!m.matches()) continue;
            for (String word : m.group(3).split("\\s+")) if (word.length() >= SHORTEST) WORDS.add(word);
        }
        return WORDS;
    }
}
