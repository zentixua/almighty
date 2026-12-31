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
    public static final Setting<String> HEARD;
    public static final Setting<Boolean> SHOW_HINT;
    public static final Setting<Boolean> PROGRAMS;
    public static final List<Setting<?>> ALL;
    /** Saves the file after {@link Setting#set} (set by a loader whose settings do not save themselves). */
    public static volatile Runnable save = () -> {};

    static {
        Setting.Declarer b = new Setting.Declarer();
        b.section("voice");
        MICROPHONE = b.string("microphone", "", "Part of the microphone's name; empty: the system default.");
        LANGUAGE = b.string("language", "auto", "Languages you speak, the main one first (ISO 639-1 codes: \"ru\" or \"ru, en, uk\"); no other is recognised. auto: detected.");
        HEARD = b.string("heard", "", "Languages your last lines came in, written by the game. With language = auto a short line in an unexpected one is checked against them; they are no limit.");
        SHOW_HINT = b.bool("show_hint", true, "Show once where to set the voice key when a server offers voice.");
        b.section("programs");
        PROGRAMS = b.bool("from_servers", true, "A server's game master may run programs in your game: windows, effects, help with settings.", "They reach the game alone, not your computer, and end when you leave. The pause menu lists them.");
        ALL = b.all();
    }

    private ClientConfig() {}
}
