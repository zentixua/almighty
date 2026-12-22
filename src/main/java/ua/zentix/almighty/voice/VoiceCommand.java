package ua.zentix.almighty.voice;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import ua.zentix.almighty.platform.Mc;

import java.util.Locale;

/**
 * {@code /almighty voice}: the owner's voice settings. {@code /almighty voice} (level 4) shows the provider, whether
 * voice is on and the minutes used; {@code /almighty voice key elevenlabs <key>} and {@code /almighty voice key clear}
 * are for the server console only (a key typed in chat would pass through the player's client and screen). The key
 * is never echoed back, logged or shown anywhere. Merged into {@code /almighty} as {@code SignInCommand} is.
 */
public final class VoiceCommand {
    private VoiceCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("almighty");
        root.then(Commands.literal("voice").requires(ua.zentix.almighty.platform.CommandTree.level(4)).executes(c -> show(c.getSource()))
                .then(Commands.literal("key").requires(ua.zentix.almighty.platform.CommandTree.asks(4, VoiceCommand::console))
                        .then(Commands.literal(ElevenLabs.ID).then(ua.zentix.almighty.platform.CommandTree.argument("key", StringArgumentType.greedyString())
                                .executes(c -> setKey(c.getSource(), StringArgumentType.getString(c, "key")))))
                        .then(Commands.literal("clear").executes(c -> clearKey(c.getSource())))));
        ua.zentix.almighty.platform.CommandTree.register(dispatcher, root);
    }

    /** The server console or RCON: no player, no entity, no command block. */
    static boolean console(CommandSourceStack s) {
        return Mc.has(s, 4) && Mc.typedBy(s) == null && s.getEntity() == null
                && (s.source == s.getServer() || s.source instanceof net.minecraft.server.rcon.RconConsoleSource);
    }

    private static Voice voice(CommandSourceStack source) {
        Voice v = Voice.of(source.getServer());
        if (v == null) source.sendFailure(Component.literal("Almighty is not running on this server"));
        return v;
    }

    private static int show(CommandSourceStack source) {
        Voice v = voice(source);
        if (v == null) return 0;
        var s = v.status();
        String state = !s.get("enabled").getAsBoolean() ? "off (voice.enabled = false)"
                : !s.get("key_set").getAsBoolean() ? "off: no key (console: /almighty voice key elevenlabs <key>)" : "on";
        String text = String.format(Locale.ROOT, "Voice: %s (model %s), %s. Used in the last 24 hours: %.1f of %d minutes; each player %d minutes an hour.",
                s.get("provider").getAsString(), s.get("model").getAsString(), state, s.get("minutes_used_today").getAsDouble(),
                s.get("server_minutes_per_day").getAsInt(), s.get("player_minutes_per_hour").getAsInt());
        source.sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int setKey(CommandSourceStack source, String key) {
        Voice v = voice(source);
        if (v == null) return 0;
        Secret secret = Secret.of(key);
        if (secret == null) {
            // Never repeat what was typed: it may be a key with a typo.
            source.sendFailure(Component.literal("That does not look like an API key (letters, digits, _ - . only, 16 to 256 characters)"));
            return 0;
        }
        try {
            v.key(ElevenLabs.ID, secret);
        } catch (java.io.IOException e) {
            source.sendFailure(Component.literal("Cannot write " + v.keyFile() + ": " + e.getClass().getSimpleName()));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Voice key set (" + ElevenLabs.ID + "), saved to " + v.keyFile()
                + " (owner-only). Players with the client part can talk to the game master now."), false);
        return 1;
    }

    private static int clearKey(CommandSourceStack source) {
        Voice v = voice(source);
        if (v == null) return 0;
        try {
            v.clearKey();
        } catch (java.io.IOException e) {
            source.sendFailure(Component.literal("Cannot remove " + v.keyFile() + ": " + e.getClass().getSimpleName()));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Voice key removed: voice is off"), false);
        return 1;
    }
}
