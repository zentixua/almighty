package ua.zentix.almighty.policy;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ua.zentix.almighty.bridge.RpcException;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The forgery guard on parsed text components (plan 4.8, E2.10: "parse, do not pattern-match"). A command's text
 * reaches here only after vanilla parsed it (a {@code Component} argument, an item's components, NBT whose strings
 * hold component JSON), re-encoded by {@code ComponentSerialization} into its canonical form, so escapes, quoting,
 * SNBT and splits are already undone by the game's own reader. What is read, below the owner:
 * <ul>
 * <li>a click that acts as whoever clicks it ({@code run_command}, {@code suggest_command}, {@code show_dialog},
 * {@code custom}, anything but {@link #SAFE_CLICKS}): the content kind {@link ContentLimits#CLICKS}
 * ({@code speak.clicks}), refused by default and liftable by an owner's row;</li>
 * <li>hard (no row lifts them): parts that show what the world holds rather than the command ({@code nbt},
 * {@code keybind}, a {@code selector} that can match non-players: a named mob can be called "[Almighty] Allow"),
 * translation keys or fallbacks with format codes (they reorder parts unseen), and shown text whose letters spell the
 * server's marker or write the game master's name as a speaker.</li>
 * </ul>
 * Shown text is every {@code text}, {@code translate}, {@code fallback} and their arguments, in order, hover text
 * included; a string value that is itself component JSON (a sign's lines, a name stored as text) is read the same
 * way. Pure over JSON: unit-tested ({@code ComponentCheckTest}); {@code ContentLimits.command} feeds it.
 */
public final class ComponentCheck {
    /** Click actions that never act as whoever clicks. */
    public static final Set<String> SAFE_CLICKS = Set.of("open_url", "copy_to_clipboard", "change_page");
    private static final Set<String> CLICK_KEYS = Set.of("clickEvent", "click_event");
    private static final int MAX_DEPTH = 64;
    /** Keys whose string values are never shown as the text itself. */
    private static final Set<String> HIDDEN = Set.of("color", "shadow_color", "font", "insertion", "objective", "name", "selector",
            "nbt", "entity", "block", "storage", "source", "sprite", "atlas", "action", "type", "id", "url", "value", "command",
            "dialog", "path", "uuid", "keybind", "interpret", "page");

    private ComponentCheck() {}

    /** Check a canonical component (or anything holding components: an item, an NBT value as JSON). */
    public static void check(JsonElement e) throws RpcException {
        StringBuilder shown = new StringBuilder();
        walk(e, 0, shown);
        String folded = Forgery.fold(shown.toString());
        if (Forgery.lettersOf(folded).contains("almighty")) {
            throw new RpcException(403, "policy", "Below owner, commands may not carry [Almighty] (reserved for the server's own messages)");
        }
        if (Forgery.speaker(folded, ua.zentix.almighty.GmConfig.name())) {
            throw new RpcException(403, "policy", "Below owner, text may not write the game master's name as a speaker ("
                    + ua.zentix.almighty.GmConfig.name() + ": …): that is the shape of its own lines");
        }
    }

    private static void walk(JsonElement e, int depth, StringBuilder shown) throws RpcException {
        if (e == null || e.isJsonNull()) return;
        if (depth > MAX_DEPTH) throw new RpcException(403, "policy", "Below owner, text nested too deep to check: needs the owner");
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) walk(x, depth + 1, shown);
            return;
        }
        if (e.isJsonPrimitive()) {
            if (!e.getAsJsonPrimitive().isString()) return;
            // Component JSON stored as a string (1.21.1 names and sign lines, book pages): read as a component too, with
            // the same lenient reader the game uses (comments and a ")]}'" prefix before the JSON; review of E2.10).
            String s = e.getAsString().strip();
            if (!s.isEmpty()) {
                JsonElement inner = null;
                try {
                    inner = JsonParser.parseString(s);
                } catch (RuntimeException notJson) {
                    // Not JSON ("[Almi"): plain shown text, below.
                }
                if (inner != null && !(inner.isJsonPrimitive() && inner.getAsString().equals(s))) {
                    walk(inner, depth + 1, shown);
                    return;
                }
            }
            // Every other string counts as shown: a plain-text component, a translation argument, a hover line (stricter
            // than needed for colours and ids, which never spell the marker in practice).
            shown.append(e.getAsString()).append(' ');
            return;
        }
        JsonObject o = e.getAsJsonObject();
        for (String k : CLICK_KEYS) {
            if (o.get(k) instanceof JsonObject click) {
                String action = click.get("action") != null && click.get("action").isJsonPrimitive()
                        ? click.get("action").getAsString().toLowerCase(Locale.ROOT) : "";
                if (action.startsWith("minecraft:")) action = action.substring("minecraft:".length());
                if (!SAFE_CLICKS.contains(action)) {
                    ContentLimits.refuse(ContentLimits.CLICKS, "Below owner, commands may not carry clicks that act as whoever clicks ("
                            + (action.isEmpty() ? "an unnamed action" : action) + "); open_url, copy_to_clipboard and change_page are fine");
                }
            }
        }
        if (o.has("nbt")) {
            throw new RpcException(403, "policy", "Below owner, text may not show stored nbt (an entity's, block's or storage's data can spell [Almighty]); write the text itself");
        }
        if (o.has("keybind")) {
            throw new RpcException(403, "policy", "Below owner, text may not show key bindings (a key's name can complete [Almighty]); write the text itself");
        }
        if (o.get("selector") != null && o.get("selector").isJsonPrimitive() && !playersOnly(o.get("selector").getAsString())) {
            throw new RpcException(403, "policy", "Below owner, text may show selected players only (a mob's or item's name can spell [Almighty]):"
                    + " use @a, @p or @r, or a player's name");
        }
        for (String k : new String[] {"translate", "fallback"}) {
            if (o.get(k) != null && o.get(k).isJsonPrimitive()) {
                String v = o.get(k).getAsString();
                if (v.indexOf('%') >= 0) throw new RpcException(403, "policy", "Below owner, translation keys may not carry format codes (%)");
            }
        }
        for (Map.Entry<String, JsonElement> x : o.entrySet()) {
            // A string never shown (a colour, a score's objective and holder, a click's value, an id) is not read as
            // text, so it cannot split "[Alm" from "ighty]"; a component under any key is.
            if (HIDDEN.contains(x.getKey()) && x.getValue().isJsonPrimitive()) continue;
            walk(x.getValue(), depth + 1, shown);
        }
    }

    /**
     * Whether a selector part shows players only: {@code @a}, {@code @p}, {@code @r} (without a non-player type), {@code @s}
     * typed player, or a player's account name (letters, digits, underscore). Plain tokens, not syntax: the pattern was
     * already parsed by the game, and only its variable and {@code type} are read.
     */
    static boolean playersOnly(String sel) {
        String s = sel.strip().toLowerCase(Locale.ROOT);
        if (!s.startsWith("@")) return s.matches("[a-z0-9_]{1,16}");
        if (s.length() < 2) return false;
        char kind = s.charAt(1);
        String args = s.length() > 2 && s.charAt(2) == '[' ? s.substring(2) : "";
        boolean typedPlayer = args.matches(".*[\\[,]\\s*type\\s*=\\s*(minecraft:)?player\\s*[],].*");
        boolean typed = args.matches(".*[\\[,]\\s*type\\s*=.*");
        boolean players = kind == 'a' || kind == 'p' || kind == 'r' || kind == 's' && typedPlayer;
        return players && (!typed || typedPlayer);
    }
}
