package ua.zentix.almighty.client.program;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import ua.zentix.almighty.client.ClientMc;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/** The keys programs name ({@code on('key:G', ...)}) beside the player's own: a key the game or a mod has is not a program's. */
final class Keys {
    /** Where keys lie, for a free one near another. Left out: Esc, the game's F1 to F3 and launchers' F12. */
    private static final String[] BOARD = {
            "- - - F4 F5 F6 F7 F8 F9 F10",
            "1 2 3 4 5 6 7 8 9 0 - - KEYPAD_7 KEYPAD_8 KEYPAD_9",
            "Q W E R T Y U I O P - - KEYPAD_4 KEYPAD_5 KEYPAD_6",
            "A S D F G H J K L - - - KEYPAD_1 KEYPAD_2 KEYPAD_3",
            "Z X C V B N M"};
    private static final int FREE = 3;
    //? if <26.1 {
    /** The game reads these past its mappings: they hide the interface, show the debug screen and switch a mob's sight off. */
    private static final java.util.Set<String> UNMAPPED = java.util.Set.of("key.keyboard.f1", "key.keyboard.f3", "key.keyboard.f4");
    //?}

    private Keys() {}

    /** The key of this name: {@code G}, {@code F6}, {@code SPACE}, {@code LEFT_SHIFT}, {@code KEYPAD_1}, as the game names its keys. */
    static InputConstants.Key named(String name) {
        if (name.equals("ESCAPE")) throw new IllegalArgumentException("Esc is the player's: it closes your window; on('close') tells you");
        // A name, never a number: the game takes any number for a key, there or not.
        if (name.matches("[A-Z0-9]|[A-Z][A-Z0-9_]{1,30}")) {
            try {
                InputConstants.Key key = InputConstants.getKey("key.keyboard." + name.toLowerCase(Locale.ROOT).replace('_', '.'));
                if (key.getValue() > 0) return key;
            } catch (IllegalArgumentException e) {
                // Said below.
            }
        }
        throw new IllegalArgumentException("no key " + name + ": name it as G, F6, SPACE, LEFT_SHIFT or KEYPAD_1");
    }

    /** What of the game or a mod has this key in the world, or null. {@code now}: with what is held beside it ({@link ClientMc#takes}). */
    static String owner(InputConstants.Key key, boolean now) {
        for (KeyMapping m : Minecraft.getInstance().options.keyMappings) {
            if (ClientMc.takes(m, key, now)) return Component.translatable(m.getName()).getString() + " (" + m.getName() + ")";
        }
        //? if <26.1
        if (UNMAPPED.contains(key.getName())) return "the game's own";
        return null;
    }

    /** Which of these events ({@code key:G}) the program does not hear, whose the keys are and which are free; or null. */
    static String note(Collection<String> events, Predicate<String> heard) {
        List<String> out = new ArrayList<>();
        for (String event : events) {
            String name = event.substring(4);
            String owner = owner(named(name), false);
            if (owner != null) out.add(event + " is not heard: on this client the key is " + owner + "; free: " + String.join(", ", free(name, heard)));
        }
        return out.isEmpty() ? null : String.join(". ", out);
    }

    /** The nearest keys that neither the player nor a program has. */
    private static List<String> free(String name, Predicate<String> heard) {
        record Place(String name, int row, int column) {}
        List<Place> all = new ArrayList<>();
        for (int row = 0; row < BOARD.length; row++) {
            String[] keys = BOARD[row].split(" ");
            for (int i = 0; i < keys.length; i++) if (!keys[i].equals("-")) all.add(new Place(keys[i], row, i));
        }
        Place at = all.stream().filter(p -> p.name.equals(name)).findFirst().orElse(new Place(name, 3, 5));
        return all.stream().sorted(Comparator.comparingInt(p -> Math.abs(p.row - at.row) + Math.abs(p.column - at.column))).map(Place::name)
                .filter(k -> !heard.test("key:" + k) && owner(named(k), false) == null).limit(FREE).toList();
    }
}
