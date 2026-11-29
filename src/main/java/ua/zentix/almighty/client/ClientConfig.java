package ua.zentix.almighty.client;

import ua.zentix.almighty.platform.Setting;

import java.util.List;

/**
 * The client part's settings, {@code config/almighty-client.toml} (NeoForge: a client config with its screen in the
 * mod list). Declared once here and bound by the loader's client entry point.
 */
public final class ClientConfig {
    public static final Setting<Boolean> HOLD_TO_TALK;
    public static final Setting<String> MICROPHONE;
    public static final Setting<String> LANGUAGE;
    public static final Setting<Boolean> SHOW_HINT;
    public static final List<Setting<?>> ALL;
    /** Saves the file after {@link Setting#set} (set by the loader). */
    public static volatile Runnable save = () -> {};

    static {
        Setting.Declarer b = new Setting.Declarer();
        b.section("voice");
        HOLD_TO_TALK = b.bool("hold_to_talk", false, "Hold the \"Talk to Almighty\" key while speaking; releasing it sends.",
                "Off: press once to start, press again to send.");
        MICROPHONE = b.string("microphone", "", "Part of the microphone's name; empty: the system default.");
        LANGUAGE = b.string("language", "auto", "Language you speak (ISO 639-1 code such as en, ru, uk); auto: detected.");
        SHOW_HINT = b.bool("show_hint", true, "Show once where to set the voice key when a server offers voice.");
        ALL = b.all();
    }

    private ClientConfig() {}
}
