package ua.zentix.almighty.act;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Forgery;

import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Chat markup for {@code say {text}}: the tag subset of Kyori Adventure's MiniMessage that a game master needs, so a
 * line can carry colours, hovers and buttons instead of text the player has to retype.
 *
 * <p>Our own parser rather than bundled MiniMessage: Adventure would have to be relocated (Fabric mods bundle
 * adventure-platform, unrelocated classes would clash), which needs a shading plugin on both loaders and five nodes;
 * its JSON shape differs between 1.21.1 and 26.x; and the subset below is small. The tags build vanilla components
 * directly through {@link Mc}'s click and hover builders, which already differ by version.
 *
 * <p>Tags (MiniMessage spelling): colours ({@code <red>}, {@code <#ff8800>}, {@code <color:gray>}), {@code <b>},
 * {@code <i>}, {@code <u>}, {@code <newline>}/{@code <br>}, {@code <hover:show_text:'text'>},
 * {@code <click:open_url|copy_to_clipboard|suggest_command:'value'>}, {@code <reset>}, our
 * {@code <action:tp x y z [dimension]>label</action>}, {@code <action:undo>} and {@code <coords:x y z [dimension]>}.
 * Below owner suggest_command only suggests {@code /gm …}; the owner also gets run_command, any suggestion,
 * {@code <st>}, {@code <obf>} and {@code <insert:text>}. A tag that is unknown, not allowed or
 * malformed stays in the line as literal text: never run, never a 400 (a sloppy line still reads). {@code \<} is a
 * literal {@code <}. Text without any tag is shown exactly as written.
 *
 * <p>Rendering is a pure function of the text, the rights, the reader's language and the action ids
 * ({@link #render}); {@link #text} mints the actions once ({@link ChatActions}) and {@link #forPlayer} renders the
 * same line again in each recipient's language.
 */
public final class Markup {
    private Markup() {}

    /** Actions one line may carry; more stay literal. */
    static final int MAX_ACTIONS = 16;
    /**
     * Longer text is shown literally: the parse runs on the server thread, once per recipient, so its cost is bounded
     * by these three (text length × open tags, text length × tag length).
     */
    static final int MAX_TEXT = 8192;
    /** A tag longer than this (its body with quotes) stays literal text. */
    static final int MAX_TAG = 512;
    /** Tags open at once; a deeper one stays literal text. */
    static final int MAX_OPEN = 32;
    private static final Pattern NUMBER = Pattern.compile("-?\\d{1,9}(\\.\\d{1,4})?");
    private static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]+(:[a-z0-9_./-]+)?");
    private static final Pattern HEX = Pattern.compile("#[0-9a-fA-F]{6}");
    private static final Map<String, String> ALIASES = Map.of("grey", "gray", "dark_grey", "dark_gray");
    private static final Set<String> COLOUR_TAGS = Set.of("color", "colour", "c");
    private static final Set<String> COLOURS = Set.of("black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple",
            "gold", "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white");

    /** What an action tag asks for: {@code kind} and its arguments, checked by the kind ({@link ChatActions.Kind}). */
    public record Spec(String kind, List<String> args) {}

    /**
     * The line as a component for the reader of {@code lang} (null: English); {@code idFor} names the minted action of
     * each action tag in order of appearance (null: the tag stays literal).
     */
    public static Component render(String text, boolean owner, String lang, Function<Spec, String> idFor) {
        return new Parser(text, owner, lang == null ? "en_us" : lang, idFor, false).parse();
    }

    /** Whether the text has anything that looks like a tag (plain text skips the parser and stays exactly as written). */
    public static boolean hasTags(String text) {
        return text.indexOf('<') >= 0 && text.indexOf('>') > text.indexOf('<');
    }

    // The say path: mint once, render for each recipient.

    /** The line being sent on this thread (Chat.say renders and sends on the server thread without leaving it). */
    private static final ThreadLocal<Prepared> LAST = new ThreadLocal<>();

    private record Prepared(String text, boolean owner, List<String> ids, Component shown) {}

    /**
     * {@code say}'s text as a component: plain text unchanged; marked-up text parsed with the caller's rights, its
     * actions minted for the line's recipients ({@code to}, else everyone online) and the agent that spoke.
     */
    public static Component text(MinecraftServer server, Args args, boolean owner) throws RpcException {
        String text = args.string("text");
        LAST.remove();
        // Only an agent's own say: a rule's say line is filled from event fields (a player's chat), and an in-process
        // caller speaks as the owner, so markup there would turn a player's text into the owner's buttons.
        if (!hasTags(text) || args.caller().agent() == null) return Component.literal(text);
        List<UUID> recipients = new ArrayList<>();
        if (args.has("to")) {
            for (String name : args.strings("to")) {
                ServerPlayer p = server.getPlayerList().getPlayerByName(name);
                if (p != null) recipients.add(p.getUUID());
            }
        } else {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) recipients.add(p.getUUID());
        }
        List<String> ids = new ArrayList<>();
        Function<Spec, String> mint = spec -> {
            String id = ChatActions.mint(server, args.caller(), spec, recipients);
            if (id != null) ids.add(id);
            return id;
        };
        String lang = null;
        if (recipients.size() == 1 && server.getPlayerList().getPlayer(recipients.get(0)) instanceof ServerPlayer only) {
            lang = GmMessages.language(only);
        }
        Component shown = new Parser(text, owner, lang == null ? "en_us" : lang, mint, false).parse();
        LAST.set(new Prepared(text, owner, List.copyOf(ids), shown));
        return shown;
    }

    /**
     * The line {@code line} as {@code player} should read it: where it holds the text {@link #text} just made, that text
     * rendered again in the player's language (same actions); otherwise the line itself.
     */
    public static Component forPlayer(Component line, ServerPlayer player) {
        Prepared p = LAST.get();
        if (p == null || !contains(line, p.shown)) return line;
        java.util.Iterator<String> ids = p.ids.iterator();
        Component again = render(p.text, p.owner, GmMessages.language(player), spec -> ids.hasNext() ? ids.next() : null);
        return replace(line, p.shown, again);
    }

    private static boolean contains(Component c, Component target) {
        if (c == target) return true;
        for (Component s : c.getSiblings()) if (contains(s, target)) return true;
        return false;
    }

    private static Component replace(Component c, Component target, Component with) {
        if (c == target) return with;
        if (!contains(c, target)) return c;
        MutableComponent out = c.plainCopy().setStyle(c.getStyle());
        for (Component s : c.getSiblings()) out.append(replace(s, target, with));
        return out;
    }

    // The parser.

    /** One open tag: its name (colours share {@code color}) and the style it sets. */
    private record Frame(String name, Style style) {}

    private static final class Parser {
        private final String src;
        private final boolean owner;
        private final String lang;
        private final Function<Spec, String> idFor;
        /** Inside a hover: no clicks, hovers or actions. */
        private final boolean nested;
        private final MutableComponent out = Component.empty();
        private final Deque<Frame> open = new ArrayDeque<>();
        private final StringBuilder pending = new StringBuilder();
        private int actions;

        Parser(String src, boolean owner, String lang, Function<Spec, String> idFor, boolean nested) {
            this.src = src;
            this.owner = owner;
            this.lang = lang;
            this.idFor = idFor;
            this.nested = nested;
        }

        Component parse() {
            if (src.length() > MAX_TEXT) return Component.literal(src);
            int i = 0;
            while (i < src.length()) {
                char ch = src.charAt(i);
                if (ch == '\\' && i + 1 < src.length() && src.charAt(i + 1) == '<') {
                    pending.append('<');
                    i += 2;
                    continue;
                }
                if (ch == '<') {
                    int end = tagEnd(i);
                    if (end > 0 && tag(src.substring(i + 1, end))) {
                        i = end + 1;
                        continue;
                    }
                }
                pending.append(ch);
                i++;
            }
            flush();
            return out;
        }

        /** The index of the {@code >} that closes the tag opened at {@code start} (quotes may hold one), or -1. */
        private int tagEnd(int start) {
            char quote = 0;
            for (int i = start + 1, last = Math.min(src.length(), start + 1 + MAX_TAG); i < last; i++) {
                char c = src.charAt(i);
                if (c == '<' && quote == 0) return -1;
                if (c == '\\' && quote != 0 && i + 1 < src.length()) {
                    i++;
                } else if (quote != 0) {
                    if (c == quote) quote = 0;
                } else if (c == '\'' || c == '"') {
                    quote = c;
                } else if (c == '>') {
                    return i;
                }
            }
            return -1;
        }

        private Style style() {
            Style s = Style.EMPTY;
            Style button = null;
            for (var it = open.descendingIterator(); it.hasNext(); ) {
                Frame f = it.next();
                s = f.style().applyTo(s);
                if (f.name().equals("action")) button = f.style();
            }
            // A button's own click and hover win over tags inside its label: its hover says exactly what it does.
            return button == null ? s : s.withClickEvent(button.getClickEvent()).withHoverEvent(button.getHoverEvent());
        }

        private void flush() {
            if (pending.isEmpty()) return;
            out.append(Component.literal(pending.toString()).setStyle(style()));
            pending.setLength(0);
        }

        /** Apply one tag (without its brackets); false leaves it as literal text. */
        private boolean tag(String body) {
            if (body.isEmpty()) return false;
            if (body.charAt(0) == '/') return close(body.substring(1).trim());
            boolean selfClosing = body.endsWith("/");
            if (selfClosing) body = body.substring(0, body.length() - 1);
            List<String> parts = split(body);
            String name = parts.get(0).toLowerCase(Locale.ROOT);
            List<String> args = parts.subList(1, parts.size());
            switch (name) {
                case "newline", "br" -> {
                    pending.append('\n');
                    return true;
                }
                case "reset" -> {
                    flush();
                    open.clear();
                    return true;
                }
                case "action" -> {
                    return action(args, selfClosing);
                }
                case "coords" -> {
                    return coords(args);
                }
                default -> {
                }
            }
            Style s = simple(name, args);
            if (s == null || !selfClosing && open.size() >= MAX_OPEN) return false;
            flush();
            String key = COLOUR_TAGS.contains(name) || colour(name) != null || HEX.matcher(name).matches() ? "color" : canonical(name);
            if (!selfClosing) open.push(new Frame(key, s));
            return true;
        }

        /** The style of a tag that only styles what follows it; null if unknown or not allowed. */
        private Style simple(String name, List<String> args) {
            TextColor c = colour(name);
            if (c != null) return Style.EMPTY.withColor(c);
            if (HEX.matcher(name).matches()) return Style.EMPTY.withColor(TextColor.fromRgb(Integer.parseInt(name.substring(1), 16)));
            switch (canonical(name)) {
                case "color" -> {
                    if (args.size() != 1) return null;
                    String v = args.get(0).toLowerCase(Locale.ROOT);
                    TextColor named = colour(v);
                    if (named != null) return Style.EMPTY.withColor(named);
                    return HEX.matcher(v).matches() ? Style.EMPTY.withColor(TextColor.fromRgb(Integer.parseInt(v.substring(1), 16))) : null;
                }
                case "bold" -> {
                    return Style.EMPTY.withBold(true);
                }
                case "italic" -> {
                    return Style.EMPTY.withItalic(true);
                }
                case "underlined" -> {
                    return Style.EMPTY.withUnderlined(true);
                }
                case "strikethrough" -> {
                    return owner ? Style.EMPTY.withStrikethrough(true) : null;
                }
                case "obfuscated" -> {
                    return owner ? Style.EMPTY.withObfuscated(true) : null;
                }
                case "insert" -> {
                    return owner && args.size() == 1 ? Style.EMPTY.withInsertion(args.get(0)) : null;
                }
                case "hover" -> {
                    if (nested || args.size() != 2 || !args.get(0).equalsIgnoreCase("show_text")) return null;
                    Component shown = new Parser(args.get(1), owner, lang, idFor, true).parse();
                    // The server's marker is its own, in a hover too.
                    if (!owner && Forgery.prefix(shown.getString())) return null;
                    return Style.EMPTY.withHoverEvent(Mc.showText(shown));
                }
                case "click" -> {
                    return nested || args.size() != 2 ? null : click(args.get(0).toLowerCase(Locale.ROOT), args.get(1));
                }
                default -> {
                    return null;
                }
            }
        }

        private Style click(String action, String value) {
            if (action.startsWith("minecraft:")) action = action.substring("minecraft:".length());
            switch (action) {
                case "open_url" -> {
                    try {
                        URI u = new URI(value);
                        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
                        if (!scheme.equals("https") && !scheme.equals("http") || u.getHost() == null) return null;
                    } catch (java.net.URISyntaxException e) {
                        return null;
                    }
                    return Style.EMPTY.withClickEvent(Mc.openUrl(value));
                }
                case "copy_to_clipboard", "copy" -> {
                    return Style.EMPTY.withClickEvent(Mc.copyToClipboard(value));
                }
                case "suggest_command" -> {
                    // Below owner a suggestion only puts a message to the game master in the chat box.
                    if (!owner && !(value.equals("/gm") || value.startsWith("/gm "))) return null;
                    return Style.EMPTY.withClickEvent(Mc.suggestCommand(value));
                }
                case "run_command" -> {
                    return owner && value.startsWith("/") ? Style.EMPTY.withClickEvent(Mc.runCommand(value)) : null;
                }
                default -> {
                    return null;
                }
            }
        }

        /** {@code <action:kind args>label</action>}: a button the server minted; without a label, the kind's own. */
        private boolean action(List<String> args, boolean selfClosing) {
            if (nested || args.isEmpty() || actions >= MAX_ACTIONS) return false;
            List<String> words = words(args);
            String kindName = words.get(0).toLowerCase(Locale.ROOT);
            ChatActions.Kind kind = ChatActions.KINDS.get(kindName);
            if (kind == null) return false;
            List<String> rest = List.copyOf(words.subList(1, words.size()));
            if (!kind.valid(rest)) return false;
            Spec spec = new Spec(kindName, rest);
            String id = idFor == null ? null : idFor.apply(spec);
            if (id == null) return false;
            actions++;
            flush();
            Style s = Style.EMPTY.withColor(ChatFormatting.GREEN).withClickEvent(Mc.runCommand(ChatActions.COMMAND + id))
                    .withHoverEvent(Mc.showText(kind.hover(rest, lang)));
            if (selfClosing || !hasClose("action") || open.size() >= MAX_OPEN) {
                out.append(kind.label(rest, lang).copy().setStyle(s.applyTo(style())));
            } else {
                open.push(new Frame("action", s));
            }
            return true;
        }

        /** {@code <coords:x y z [dim]>}: "[x y z]" as a teleport button; shift-click puts the numbers in the chat box. */
        private boolean coords(List<String> args) {
            if (nested || args.isEmpty() || actions >= MAX_ACTIONS) return false;
            List<String> rest = words(args);
            ChatActions.Kind tp = ChatActions.KINDS.get("tp");
            if (!tp.valid(rest)) return false;
            String id = idFor == null ? null : idFor.apply(new Spec("tp", List.copyOf(rest)));
            if (id == null) return false;
            actions++;
            flush();
            String xyz = String.join(" ", rest.subList(0, 3));
            Component hover = GmMessages.get("almighty.markup.coords.hover", lang, ChatActions.place(rest, lang));
            Style s = Style.EMPTY.withColor(ChatFormatting.GREEN).withClickEvent(Mc.runCommand(ChatActions.COMMAND + id))
                    .withHoverEvent(Mc.showText(hover)).withInsertion(xyz);
            out.append(Component.literal("[" + xyz + "]").setStyle(s.applyTo(style())));
            return true;
        }

        private boolean hasClose(String name) {
            return src.toLowerCase(Locale.ROOT).contains("</" + name);
        }

        /** {@code </name>}: closes the newest open tag of that name and what opened after it; unknown: literal. */
        private boolean close(String name) {
            String n = name.toLowerCase(Locale.ROOT);
            int colon = n.indexOf(':');
            if (colon > 0) n = n.substring(0, colon);
            String key = COLOUR_TAGS.contains(n) || colour(n) != null || HEX.matcher(n).matches() ? "color" : canonical(n);
            boolean found = false;
            for (Frame f : open) {
                if (f.name.equals(key)) {
                    found = true;
                    break;
                }
            }
            if (!found) return false;
            flush();
            while (!open.isEmpty()) {
                if (open.pop().name.equals(key)) break;
            }
            return true;
        }
    }

    private static String canonical(String name) {
        return switch (name) {
            case "b" -> "bold";
            case "i", "em" -> "italic";
            case "u" -> "underlined";
            case "st" -> "strikethrough";
            case "obf" -> "obfuscated";
            case "colour", "c" -> "color";
            default -> name;
        };
    }

    /** A named chat colour (vanilla's sixteen; grey spellings too), else null. */
    private static TextColor colour(String name) {
        String n = ALIASES.getOrDefault(name, name);
        // By enum name: ChatFormatting's own lookups differ by version (26.3 has no getByName or isColor).
        return COLOURS.contains(n) ? TextColor.fromLegacyFormat(ChatFormatting.valueOf(n.toUpperCase(Locale.ROOT))) : null;
    }

    /** Tag arguments: split on {@code :} outside quotes; quotes removed, {@code \} escapes inside them. */
    static List<String> split(String body) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (quote != 0) {
                if (c == '\\' && i + 1 < body.length()) cur.append(body.charAt(++i));
                else if (c == quote) quote = 0;
                else cur.append(c);
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == ':' && !parts.isEmpty() && (parts.get(0).equalsIgnoreCase("click") || parts.get(0).equalsIgnoreCase("hover")) && parts.size() >= 2) {
                // The value of a click or hover is the rest: a URL has colons of its own.
                cur.append(c);
            } else if (c == ':') {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        parts.add(cur.toString());
        return parts;
    }

    /** Action arguments: {@code <action:tp 1 2 3>} and {@code <action:tp:1:2:3>} alike. */
    private static List<String> words(List<String> args) {
        List<String> out = new ArrayList<>();
        for (String a : args) for (String w : a.trim().split("\\s+")) if (!w.isEmpty()) out.add(w);
        if (out.isEmpty()) out.add("");
        return out;
    }

    static boolean number(String s) {
        return NUMBER.matcher(s).matches();
    }

    static boolean dimension(String s) {
        return DIMENSION.matcher(s).matches();
    }
}
