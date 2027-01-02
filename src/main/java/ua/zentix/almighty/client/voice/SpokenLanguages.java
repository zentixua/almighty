package ua.zentix.almighty.client.voice;

import com.ibm.icu.util.ULocale;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The languages a player likely speaks, for a provider that guesses from a second of sound (#988): the computer's, those
 * of its keyboard layouts and the game's. Only their codes leave the computer.
 */
public final class SpokenLanguages {
    /** Nothing is known: the provider detects the language. */
    static final String DETECTED = "auto";

    /** The languages computers are set in, by the locale data the game ships. */
    private static final Set<String> KNOWN = Arrays.stream(ULocale.getAvailableLocales()).map(ULocale::getLanguage).collect(Collectors.toUnmodifiableSet());

    private static List<String> layouts = List.of();

    private SpokenLanguages() {}

    /**
     * Looks at the keyboard layouts, on the client thread ({@link KeyboardLayouts}): when a server offers voice, since the first
     * look takes up to a quarter of a second, which the start of a spoken line cannot wait for.
     */
    public static void look() {
        layouts = KeyboardLayouts.languages();
    }

    /** For a game in this language, as its language files are named. */
    public static String here(String game) {
        List<String> told = new ArrayList<>();
        told.add(Locale.getDefault(Locale.Category.DISPLAY).toLanguageTag());
        told.addAll(layouts);
        told.add(game);
        return list(told, net.minecraft.locale.Language.DEFAULT);
    }

    /**
     * The languages of these tags as {@code voice.language} writes them, each once, the first the main one. A named list shuts
     * every other language out, so a list of the game's default language alone says nothing: a computer and a game have
     * that one before anybody chose, whatever is spoken there.
     */
    static String list(Collection<String> tags, String untouched) {
        Set<String> languages = new LinkedHashSet<>();
        for (String tag : tags) {
            String code = code(tag);
            // The game also has joke languages, some under a real one's code.
            if (KNOWN.contains(code)) languages.add(code);
        }
        return languages.isEmpty() || languages.equals(Set.of(code(untouched))) ? DETECTED : String.join(",", languages);
    }

    /** {@code ru} of {@code ru_ru}, {@code ru-Cyrl-RU} and {@code rus}: two letters where the language has them. */
    private static String code(String tag) {
        return ULocale.createCanonical(tag).getLanguage();
    }
}
