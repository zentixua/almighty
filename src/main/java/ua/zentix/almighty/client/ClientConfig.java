package ua.zentix.almighty.client;

import ua.zentix.almighty.platform.Setting;

import java.util.List;

/**
 * The client part's settings, {@code config/almighty-client.toml} (NeoForge: a client config with its screen in the
 * mod list). Declared once here and bound by the loader's client entry point.
 */
public final class ClientConfig {
    public static final Setting<String> MICROPHONE;
    public static final Setting<String> LANGUAGE;
    public static final Setting<Boolean> SHOW_HINT;
    public static final Setting<Boolean> PROGRAMS;
    public static final Setting<Boolean> HOST_WINDOW;
    public static final Setting<Boolean> RECORD;
    public static final List<Setting<?>> ALL;
    /** Saves the file after {@link Setting#set} (set by a loader whose settings do not save themselves). */
    public static volatile Runnable save = () -> {};

    static {
        Setting.Declarer b = new Setting.Declarer();
        b.section("voice");
        MICROPHONE = b.string("microphone", "", "Part of the microphone's name; empty: the system default.");
        LANGUAGE = b.string("language", "auto", "Languages you speak, the main one first (ISO 639-1 codes: \"ru\" or \"ru, en, uk\"); no other is recognised.",
                "auto: those of your computer, its keyboard layouts and your game; detected where these are only English.");
        SHOW_HINT = b.bool("show_hint", true, "Show once where to set the voice key when a server offers voice.");
        b.section("programs");
        PROGRAMS = b.bool("from_servers", true, "A server's game master may run programs in your game: windows, effects, help with settings.", "They reach the game alone, not your computer, and end when you leave. The pause menu lists them.");
        b.section("host");
        HOST_WINDOW = b.bool("show_window", true, "Show a window when the game master of your world or server is not installed yet.");
        b.section("record");
        RECORD = b.bool("to_servers", true, "Tell a server that keeps a record how smoothly your game runs and what of the server's it does not show, so that its", "game master can say why the game lagged or why you did not see something. Numbers and names of the game's own things alone: nothing you type or read.");
        ALL = b.all();
    }

    private ClientConfig() {}
}
