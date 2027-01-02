package ua.zentix.almighty.client;

import com.google.gson.JsonObject;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import ua.zentix.almighty.client.diagnose.Recorder;
import ua.zentix.almighty.client.page.Pages;
import ua.zentix.almighty.client.program.MediaFiles;
import ua.zentix.almighty.client.program.MediaPuts;
import ua.zentix.almighty.client.program.Programs;
import ua.zentix.almighty.client.voice.SpokenLanguages;
import ua.zentix.almighty.client.voice.VoiceController;
import ua.zentix.almighty.client.voice.VoiceSession;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiProtocol;

import java.util.List;

/**
 * The optional client part (the same jar installed on a client): talk to the game master by voice, and write to it in
 * the long-text box that {@code /gm} alone opens on 1.21.1 ({@link ComposeScreen}). Loaded only by the
 * loader's client entry point, never on a dedicated server. On joining a server whose connection has the
 * {@code almighty:ui} channel it says {@code hello}; a {@code welcome} offering voice enables the "Talk to Almighty"
 * key (unbound by default). The server's programs are {@link Programs}'. Everything here runs on the client thread; server messages are moved onto it.
 */
public final class AlmightyClient {
    public static final String SOURCE = "voice";
    /**
     * Push-to-talk, V by default (Artem, #493): a letter vanilla leaves free. Vanilla's Controls screen marks a clash
     * with another mod's key, and players rebind there.
     */
    public static final KeyMapping TALK = ClientMc.keyMapping("key.almighty.talk", com.mojang.blaze3d.platform.InputConstants.KEY_V);

    static ClientHooks hooks;
    private static VoiceController voice;
    /** The server's voice feature (welcome), or null: no voice here. */
    private static JsonObject feature;
    /** The server's last welcome (null: none, a server without Almighty's channel); why voice is off. */
    private static UiProtocol.Message welcomed;
    /** The status line source of "voice is off" notices (the voice line itself is cleared while idle). */
    static final String NOTICE = "voice.notice";
    private static boolean wasDown;
    /** When the hello is still owed (the channel list may arrive just after joining); 0: said or given up. */
    private static long helloUntil;
    /** Whether the last hello offered programs; null: none said. */
    private static Boolean offered;
    private static UiProtocol.Pieces pieces = new UiProtocol.Pieces(UiProtocol.MAX_TO_CLIENT);

    private AlmightyClient() {}

    /** The loader's client entry point, once; the game may not be there yet. */
    public static void init(ClientHooks h) {
        hooks = h;
        voice = new VoiceController(m -> {
            if (hooks.connected()) hooks.send(m);
        }, System::currentTimeMillis, () -> SpokenLanguages.here(Minecraft.getInstance().options.languageCode));
        Programs.init(m -> {
            if (hooks.connected()) UiProtocol.pieces(m).forEach(hooks::send);
        });
        Recorder.init(m -> {
            if (hooks.connected()) hooks.send(m);
        });
        // The game is asked for when it is needed: on NeoForge 26.x mods are made before it.
        MediaFiles.init(m -> Minecraft.getInstance().execute(() -> {
            if (hooks.connected()) UiProtocol.pieces(m).forEach(hooks::send);
        }), () -> Minecraft.getInstance().isSameThread(), () -> Minecraft.getInstance().execute(Pages::mediaChanged));
        UiChannel.client = text -> Minecraft.getInstance().execute(() -> receive(text));
    }

    /** Joined a server (play phase): say hello where the server has the channel. */
    public static void joined() {
        feature = null;
        welcomed = null;
        wasDown = false;
        helloUntil = System.currentTimeMillis() + HELLO_WAIT_MS;
        pieces = new UiProtocol.Pieces(UiProtocol.MAX_TO_CLIENT);
        hello();
    }

    /** How long after joining the server's channel list may still arrive (Fabric registers play channels then). */
    static final long HELLO_WAIT_MS = 10_000;

    private static void hello() {
        if (helloUntil == 0 || hooks == null) return;
        if (hooks.connected()) {
            helloUntil = 0;
            Programs.warm();
            offer();
        } else if (System.currentTimeMillis() > helloUntil) {
            // A server without the mod (or without its channel): stay silent.
            helloUntil = 0;
        }
    }

    private static void offer() {
        offered = Programs.allowed();
        List<String> features = new java.util.ArrayList<>(List.of("voice", "status", UiProtocol.FEATURE_COMPOSE));
        if (offered) features.add(UiProtocol.FEATURE_PROGRAM);
        hooks.send(UiProtocol.hello(features));
    }

    /** The long-text box's message to the game master; false when this connection has no channel. */
    static boolean ask(String text) {
        if (hooks == null || !hooks.connected()) return false;
        hooks.send(UiProtocol.ask(text, UiProtocol.VIA_BOX));
        return true;
    }

    public static void left() {
        feature = null;
        welcomed = null;
        StatusLine.clear(NOTICE);
        helloUntil = 0;
        offered = null;
        Recorder.taken(false);
        Programs.left();
        MediaFiles.left();
        MediaPuts.left();
        ComposeScreen.forget();
        HostScreen.left();
        if (voice != null) voice.reset();
        StatusLine.clear(SOURCE);
    }

    static void receive(String text) {
        UiProtocol.Message m;
        try {
            m = pieces.add(text);
        } catch (UiProtocol.Malformed e) {
            return;
        }
        if (m == null) return;
        switch (m.type()) {
            case UiProtocol.WELCOME -> welcome(m);
            case UiProtocol.VOICE_TOKEN_RESULT -> voice.tokenResult(m);
            case UiProtocol.ASK_RESULT -> {
                if (UiProtocol.VIA_BOX.equals(m.string("via"))) ComposeScreen.result(m);
                else voice.askResult(m);
            }
            case UiProtocol.COMPOSE -> ComposeScreen.open((int) Math.max(1, Math.min(UiProtocol.MAX_ASK, m.number("max", UiProtocol.MAX_ASK))));
            case UiProtocol.HOST -> HostScreen.receive(m);
            case UiProtocol.PROGRAM_PUT, UiProtocol.PROGRAM_DATA, UiProtocol.PROGRAM_STOP, UiProtocol.PROGRAM_RUN -> Programs.receive(m);
            case UiProtocol.MEDIA_PART, UiProtocol.MEDIA_CHANGED -> MediaFiles.receive(m);
            case UiProtocol.MEDIA_WANT, UiProtocol.MEDIA_DONE -> MediaPuts.receive(m);
            default -> { }
        }
    }

    private static void welcome(UiProtocol.Message m) {
        welcomed = m;
        if (m.object("features") != null && m.object("features").get("voice") instanceof JsonObject) StatusLine.clear(NOTICE);
        JsonObject features = m.object("features");
        Recorder.taken(features != null && features.has(UiProtocol.SEEN));
        boolean had = feature != null;
        feature = features != null && features.get("voice") instanceof JsonObject v ? v : null;
        // The server turned voice off mid-utterance: the key is no longer read, so drop what runs now.
        if (had && feature == null && voice != null) voice.reset();
        if (!had && feature != null) SpokenLanguages.look();
        if (feature != null && ClientConfig.SHOW_HINT.get()) {
            // Once: which key talks (V unless the player changed it), or where to set one if they unbound it.
            ClientMc.toast(Component.translatable("almighty.voice.hint.title"), TALK.isUnbound()
                    ? Component.translatable("almighty.voice.hint.text")
                    : Component.translatable("almighty.voice.hint.key", TALK.getTranslatedKeyMessage()));
            ClientConfig.SHOW_HINT.set(false);
            ClientConfig.save.run();
        }
    }

    /** Client tick end: the key, then the session's events and clock, then the status line. */
    public static void tick() {
        if (voice == null) return;
        hello();
        // The player changed the setting, here or in the file: the server hears it, and programs end at once.
        if (offered != null && offered != Programs.allowed() && hooks.connected()) {
            if (offered) Programs.off();
            offer();
        }
        Programs.tick();
        Recorder.tick();
        MediaFiles.tick();
        MediaPuts.tick();
        Pages.tick();
        HostScreen.openOwed();
        Minecraft mc = Minecraft.getInstance();
        long now = System.currentTimeMillis();
        VoiceSession s = voice.session();
        // The key's state, not its clicks: 1.21.1 clicks a held key again on every keyboard auto-repeat.
        // Clicks are drained so they never pile up; one only counts as a tap shorter than a tick (up again already).
        boolean clicked = false;
        while (TALK.consumeClick()) clicked = true;
        boolean down = TALK.isDown() && mc.player != null;
        boolean tapped = clicked && !down && !wasDown && mc.player != null;
        if (feature == null) {
            // Not offered here: the key is only observed, so welcome arriving mid-hold starts nothing.
            s.observeKey(down);
            if (down && !wasDown || tapped) {
                // Never silent: why the key does nothing here, for a few seconds.
                StatusLine.show(NOTICE, Component.translatable(UiProtocol.offKey(welcomed)).withStyle(ChatFormatting.GRAY), 10, 4000);
            }
        } else {
            if (tapped) s.key(true, now);
            s.key(down, now);
        }
        wasDown = down;
        voice.tick();
        show(s, now);
    }

    /** Esc while an utterance runs: cancel it and keep the pause menu closed. */
    public static boolean escape() {
        return voice != null && voice.session().escape(System.currentTimeMillis());
    }

    private static void show(VoiceSession s, long now) {
        Minecraft mc = Minecraft.getInstance();
        switch (s.state()) {
            case IDLE -> StatusLine.clear(SOURCE);
            case RECORDING -> {
                Component dot = Component.literal((now / 500) % 2 == 0 ? "● " : "○ ").withStyle(ChatFormatting.RED);
                String text = s.text();
                Component body;
                if (text.isEmpty()) {
                    Component key = TALK.getTranslatedKeyMessage();
                    body = Component.translatable("almighty.voice.listening", key).withStyle(ChatFormatting.GRAY);
                } else {
                    int room = StatusLine.maxWidth(mc.getWindow().getGuiScaledWidth()) - mc.font.width("● ") - mc.font.width(" 60s");
                    body = Component.literal(StatusLine.tail(mc.font, text, room)).withStyle(ChatFormatting.WHITE);
                }
                Component left = Component.literal(" " + s.secondsLeft(now) + "s").withStyle(ChatFormatting.DARK_GRAY);
                StatusLine.show(SOURCE, Component.empty().append(dot).append(body).append(left), 10, 1000);
            }
            case FINISHING -> {
                int room = StatusLine.maxWidth(mc.getWindow().getGuiScaledWidth()) - mc.font.width("… ");
                StatusLine.show(SOURCE, Component.literal("… ").withStyle(ChatFormatting.GRAY)
                        .append(Component.literal(StatusLine.tail(mc.font, s.text(), room)).withStyle(ChatFormatting.GRAY)), 10, 1000);
            }
            case SENT -> StatusLine.show(SOURCE, Component.translatable("almighty.voice.sent").withStyle(ChatFormatting.GREEN), 10, 1000);
            case CANCELLED -> StatusLine.show(SOURCE, Component.translatable("almighty.voice.cancelled").withStyle(ChatFormatting.GRAY), 10, 1000);
            case ERROR -> StatusLine.show(SOURCE, Component.translatable("almighty.voice.error." + s.error()).withStyle(ChatFormatting.RED), 10, 1000);
        }
    }
}
