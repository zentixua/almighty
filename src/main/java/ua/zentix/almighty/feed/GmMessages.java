package ua.zentix.almighty.feed;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Server-selected fallbacks let unmodified clients read the mod's translations. */
public final class GmMessages {
    private static final JsonObject ENGLISH = load("en_us");
    private static final JsonObject RUSSIAN = load("ru_ru");

    private GmMessages() {}

    static Component unavailable(String language) {
        return get("almighty.gm.unavailable", language);
    }

    /** Where a line names the game master: replaced by its display name ({@link ua.zentix.almighty.GmConfig#name()}). */
    public static final String NAME = "{name}";

    /**
     * A translated line: the client's own translation if it has the mod, else English or Russian by its language. A
     * line that names the game master is the server's text with the display name filled in, under a key no client
     * translates ({@code <key>#}), so a renamed game master is never shown by its default name. A string argument (a
     * command, a name, an error) is cut to what a packet can carry ({@link ua.zentix.almighty.platform.PlainText#fit}).
     */
    public static Component get(String key, String language, Object... values) {
        Object[] args = java.util.Arrays.stream(values).map(v -> v instanceof String s ? ua.zentix.almighty.platform.PlainText.fit(s) : v).toArray();
        String text = text(key, language);
        if (text.contains(NAME)) return Component.translatableWithFallback(key + "#", text.replace(NAME, ua.zentix.almighty.GmConfig.name()), args);
        return Component.translatableWithFallback(key, text, args);
    }

    /** Whether the server's own tables have a line for {@code key} (the English one has every key). */
    public static boolean has(String key) {
        return ENGLISH.has(key);
    }

    /** The server's own text for a key (English or Russian by {@code language}), the display name filled in, arguments not. */
    public static String raw(String key, String language) {
        return text(key, language).replace(NAME, ua.zentix.almighty.GmConfig.name());
    }

    /**
     * Whether a reader's language (a Minecraft locale such as {@code ru_ru}; null: none) gets the Russian text. The one
     * rule for the lang file and for the docs twin ({@code Docs.url}), so a link's page and its anchor agree.
     */
    public static boolean russian(String language) {
        return language != null && language.toLowerCase(Locale.ROOT).startsWith("ru_");
    }

    private static String text(String key, String language) {
        JsonObject table = russian(language) ? RUSSIAN : ENGLISH;
        return table.has(key) ? table.get(key).getAsString() : ENGLISH.get(key).getAsString();
    }

    /**
     * The plural form of {@code base} for {@code n} in the language: {@code <base>.one}, {@code .few} (Russian 2–4)
     * or {@code .many} ("1 more command", "2 more commands"; "ещё 1 команда", "ещё 3 команды", "ещё 5 команд").
     */
    public static String plural(String base, String language, long n) {
        String form;
        if (language.toLowerCase(Locale.ROOT).startsWith("ru_")) {
            long ten = n % 10, hundred = n % 100;
            form = ten == 1 && hundred != 11 ? "one" : ten >= 2 && ten <= 4 && (hundred < 12 || hundred > 14) ? "few" : "many";
        } else {
            form = n == 1 ? "one" : "many";
        }
        JsonObject table = language.toLowerCase(Locale.ROOT).startsWith("ru_") ? RUSSIAN : ENGLISH;
        String key = base + "." + form;
        return table.has(key) || ENGLISH.has(key) ? key : base + ".many";
    }

    /** A player's client language ({@code en_us} when unknown). */
    public static String language(net.minecraft.server.level.ServerPlayer player) {
        return player == null ? "en_us" : player.clientInformation().language();
    }

    /**
     * The language of a player's game, in English ("Russian"), from the client's locale ({@code ru_ru}); null when
     * unknown or not a language code. The reply language is the model's to read from the player's own words; this is
     * the hint beside them.
     */
    public static String languageName(String locale) {
        if (locale == null || locale.isBlank()) return null;
        Locale l = Locale.forLanguageTag(locale.strip().replace('_', '-'));
        if (l.getLanguage().isEmpty()) return null;
        String name = l.getDisplayLanguage(Locale.ENGLISH);
        return name.isEmpty() || name.equalsIgnoreCase(l.getLanguage()) ? null : name;
    }

    private static JsonObject load(String language) {
        String path = "/assets/almighty/lang/" + language + ".json";
        var stream = GmMessages.class.getResourceAsStream(path);
        if (stream == null) throw new IllegalStateException("Missing language resource: " + path);
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read language resource: " + path, e);
        }
    }
}
