package ua.zentix.almighty.act;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.PlainText;

import java.util.List;
import java.util.UUID;

/**
 * The shapes of the game master's words and the text inside them ({@link Deliveries} sends them). Text is a string
 * (MiniMessage, {@link Markup}) or a JSON text component (as in {@code /tellraw}).
 *
 * <p>Chat has two shapes (Artem, 29.11), the speaker's own speech, apart from the server's marked lines
 * ({@link ua.zentix.almighty.policy.Prompts}): to many "Almighty: text" (the name in a calm accent colour, not bold,
 * the text plain white), and to one player "Almighty → you: text", the same name and white text with a gray "→ you"
 * that marks it private. Neither shape is one a player's chat ({@code <Name> text}) or {@code /msg} produces. A
 * character's line ({@code as}) has the same shapes under its own name, in another colour.
 *
 * <p>Not vanilla's whisper style (all gray italic), Artem 08.12: a conversation with the game master is mostly private
 * lines, and whole paragraphs in gray italic read badly (low contrast on the chat background, the slanted pixel font)
 * and hide a new answer among the player's own lines. The answer is white like any chat text; the player's own echo
 * ({@link ua.zentix.almighty.feed.GmCommand#echo}) stays gray, so answers stand out. Only vanilla colours, no fonts:
 * any resource pack and every node read it the same.
 */
public final class Chat {
    private Chat() {}

    /** The colour of the game master's name in its public lines. */
    public static final ChatFormatting NAME_COLOR = ChatFormatting.DARK_AQUA;
    /** The colour of a character's name ({@code say as}): never the game master's. */
    public static final ChatFormatting CHARACTER_COLOR = ChatFormatting.GOLD;

    /**
     * A public line: "Almighty: text", the speaking agent's display name coloured (E7.3: each GM its own), the text as
     * the agent styled it (white by default).
     */
    public static Component speech(String name, Component text) {
        return speech(name, text, NAME_COLOR);
    }

    /** A public line under {@code name} in {@code color}. */
    public static Component speech(String name, Component text, ChatFormatting color) {
        return Component.empty().append(Component.literal(name).withStyle(color)).append(": ").append(text);
    }

    /** A private line: "Almighty → you: text", the name in its accent colour, "→ you" gray, the text as the agent styled it, in the reader's language. */
    public static Component whisper(Component text, String lang) {
        return whisper(text, lang, ua.zentix.almighty.GmConfig.name(), NAME_COLOR);
    }

    /** A character's private line: "Name → you: text", as {@link #whisper} reads. */
    public static Component whisper(Component text, String lang, String as) {
        return as == null ? whisper(text, lang) : whisper(text, lang, as, CHARACTER_COLOR);
    }

    private static Component whisper(Component text, String lang, String name, ChatFormatting color) {
        return Component.empty()
                .append(ua.zentix.almighty.feed.GmMessages.get("almighty.say.to_you", lang, Component.literal(name).withStyle(color))
                        .copy().withStyle(ChatFormatting.GRAY))
                .append(text);
    }

    /**
     * A delivery's text for {@code recipients}: a component as given (below owner, clicks that act as whoever clicks
     * stripped, G36), or MiniMessage text ({@link Markup#line}, its actions minted for the recipients). Below owner the
     * shown text never carries the server's marker or writes a game master's name as a speaker (#593). A string
     * longer than the game can send ({@link PlainText#MAX_UTF}): 400.
     */
    static Markup.Line text(MinecraftServer server, Caller caller, JsonObject raw, String text, JsonElement component,
                            List<UUID> recipients, boolean owner, boolean clicks, boolean rule) throws RpcException {
        // Past it the packet cannot be encoded and its readers are disconnected. Refused, not cut: the agent splits its
        // own words better.
        if (component != null ? !PlainText.fits(component) : !PlainText.fits(text)) {
            throw RpcException.badRequest((component != null ? "component" : "text") + ": at most " + PlainText.MAX_UTF
                    + " bytes of UTF-8 in one string (the game cannot send more); split it");
        }
        Markup.Line line;
        if (component != null) {
            JsonElement json = component.deepCopy();
            // Below owner (plan 4.8): no buttons that run or type commands as the clicker (on 1.21.1 a run_command
            // click runs without a prompt). Stripped in the JSON, so translation arguments are covered too.
            if (!clicks) strip(json);
            line = Markup.Line.plain(ComponentSerialization.CODEC.parse(server.registryAccess().createSerializationContext(JsonOps.INSTANCE), json)
                    .getOrThrow(error -> RpcException.badRequest("component: " + error)));
        } else {
            line = Markup.line(server, caller, text, recipients, owner, clicks, rule);
        }
        // The server's marker, or a GM's name as a speaker: the server writes the name before the agent's text, and
        // text that writes it again ("Almighty: …", "Almighty → you: …") would read as a second, separate line of the
        // game master's (a forged private answer). One check for every shown text (#593).
        // A component (or MiniMessage with translated parts) is read strictly: its shown form here is the server's
        // language, and another client's translation may put a part where the shape check would not see it (review of B12).
        boolean strict = component != null || text != null && (text.contains("<lang") || text.contains("<tr") || text.contains("<key"));
        String forged = owner ? null : ua.zentix.almighty.policy.Forgery.text(line.shown().getString(), strict);
        if (forged != null) throw new RpcException(403, "policy", forged);
        return line;
    }

    /** Whether this call speaks with owner rights (in-process calls do). */
    static boolean owner(GmServer gm, Caller caller, JsonObject raw) throws RpcException {
        return caller.agent() == null || gm.gate().rights(caller, raw).owner();
    }

    /** Whether a row of the rights table lifts {@code speak.clicks} for this call's speaker (G36). */
    static boolean clicksLifted(GmServer gm, Caller caller, JsonObject raw) throws RpcException {
        return gm.gate().contentLifted(gm.gate().rights(caller, raw)).test(ua.zentix.almighty.policy.ContentLimits.CLICKS);
    }

    /** Click actions that never act as whoever clicks: everything else (run_command, suggest_command, show_dialog, custom) goes. */
    static final java.util.Set<String> SAFE_CLICKS = java.util.Set.of("open_url", "copy_to_clipboard", "change_page");

    /** Remove click events that act as whoever clicks, at any depth of a JSON text component (plan 4.8). */
    static void strip(JsonElement e) {
        if (e instanceof com.google.gson.JsonArray a) {
            for (JsonElement x : a) strip(x);
        } else if (e instanceof JsonObject o) {
            for (String key : new String[]{"clickEvent", "click_event"}) {
                if (!o.has(key)) continue;
                String id = ua.zentix.almighty.platform.JsonFields.string(ua.zentix.almighty.platform.JsonFields.object(o, key), "action", "").toLowerCase(java.util.Locale.ROOT);
                if (id.startsWith("minecraft:")) id = id.substring("minecraft:".length());
                if (!SAFE_CLICKS.contains(id)) o.remove(key);
            }
            for (var entry : o.entrySet()) strip(entry.getValue());
        }
    }
}
