package ua.zentix.almighty.voice;

import ua.zentix.almighty.platform.Setting;

import java.util.ArrayList;
import java.util.List;

/**
 * The {@code [voice]} section of {@code config/almighty-common.toml}: declared here, beside the voice code, and bound
 * by each loader together with {@code GmConfig}'s settings ({@link #with}). The key itself is never here: it is in
 * {@code config/almighty/voice.key} ({@link VoiceKey}).
 */
public final class VoiceConfig {
    public static final Setting<Boolean> ENABLED;
    public static final Setting<Integer> PLAYER_MINUTES_PER_HOUR;
    public static final Setting<Integer> SERVER_MINUTES_PER_DAY;
    public static final Setting<String> MODEL;
    public static final List<Setting<?>> ALL;

    static {
        Setting.Declarer b = new Setting.Declarer();
        b.section("voice");
        ENABLED = b.bool("enabled", true, "Voice to the game master for players whose client has Almighty installed (optional client part).",
                "Needs the owner's speech-to-text key: /almighty voice key elevenlabs <key> in the console, or config/almighty/voice.key.",
                "Without a key, voice is off. Players need the permission almighty.voice (default: member).");
        PLAYER_MINUTES_PER_HOUR = b.integer("player_minutes_per_hour", 10, 0, 600,
                "Minutes of speech each player may send in any hour. Each utterance reserves up to 60 seconds until the client reports its length.");
        SERVER_MINUTES_PER_DAY = b.integer("server_minutes_per_day", 120, 0, 14400,
                "Minutes of speech the whole server may send in any 24 hours (the provider bills the owner per hour of audio).");
        MODEL = b.string("model", ScribeModels.AUTO, "ElevenLabs realtime speech-to-text model. auto: the newest known to this release ("
                + ScribeModels.NEWEST_KNOWN + "), or a newer realtime Scribe model if ElevenLabs ever lists one; or a model id to pin it.");
        ALL = b.all();
    }

    private VoiceConfig() {}

    /** The loader's settings for {@code almighty-common.toml}: {@code first} (GmConfig's), then these. */
    public static List<Setting<?>> with(List<Setting<?>> first) {
        List<Setting<?>> all = new ArrayList<>(first);
        all.addAll(ALL);
        return List.copyOf(all);
    }
}
