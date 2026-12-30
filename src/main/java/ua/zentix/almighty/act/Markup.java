package ua.zentix.almighty.act;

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

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import net.minecraft.network.chat.ComponentSerialization;
import ua.zentix.almighty.lib.adventure.text.event.ClickEvent;
import ua.zentix.almighty.lib.adventure.text.event.HoverEvent;
import ua.zentix.almighty.lib.adventure.text.format.NamedTextColor;
import ua.zentix.almighty.lib.adventure.text.format.TextDecoration;
import ua.zentix.almighty.lib.adventure.text.minimessage.Context;
import ua.zentix.almighty.lib.adventure.text.minimessage.MiniMessage;
import ua.zentix.almighty.lib.adventure.text.minimessage.tag.Tag;
import ua.zentix.almighty.lib.adventure.text.minimessage.tag.resolver.ArgumentQueue;
import ua.zentix.almighty.lib.adventure.text.minimessage.tag.resolver.TagResolver;
import ua.zentix.almighty.lib.adventure.text.minimessage.tag.standard.StandardTags;
import ua.zentix.almighty.lib.adventure.text.serializer.gson.GsonComponentSerializer;
import ua.zentix.almighty.lib.adventure.text.serializer.json.JSONOptions;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Chat markup for {@code say {text}}: the tag subset of Kyori Adventure's MiniMessage that a game master needs, so a
 * line can carry colours, hovers and buttons instead of text the player has to retype.
 *
 * <p>Parsed by Kyori Adventure's MiniMessage itself, bundled in the jar and relocated to
 * {@code ua.zentix.almighty.lib.adventure} ({@code gradle/adventure.gradle}: Fabric mods ship Adventure unrelocated, and
 * Kyori's adventure-platform-mod has no 1.21.1 build). Not strict, so a tag it does not know stays text; each line gets
 * a resolver set for the speaker's rights, in which a tag that is not allowed is simply not known. The result goes to
 * the game as vanilla components ({@link #toGame}).
 *
 * <p>Tags (MiniMessage spelling): colours ({@code <red>}, {@code <#ff8800>}, {@code <color:gray>}), {@code <b>},
 * {@code <i>}, {@code <u>}, {@code <newline>}/{@code <br>}, {@code <hover:show_text:'text'>},
 * {@code <click:open_url|copy_to_clipboard|suggest_command:'value'>}, {@code <reset>}, our
 * {@code <action:tp x y z [dimension]>label</action>}, {@code <action:undo>} and {@code <coords:x y z [dimension]>}.
 * Below owner suggest_command only suggests {@code /gm …} (run_command and any suggestion too where a row lifts
 * {@code speak.clicks} for the speaker, G36); the owner also gets run_command, any suggestion,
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
    /**
     * A line with more tags open at once, or more tags in all, is shown as literal text: MiniMessage has no such cap,
     * builds its tree recursively (a few thousand open tags overflow the stack) and costs milliseconds per deep line.
     */
    static final int MAX_OPEN = 32;
    static final int MAX_TAGS = 256;
    private static final Pattern NUMBER = Pattern.compile("-?\\d{1,9}(\\.\\d{1,4})?");
    private static final Pattern DIMENSION = Pattern.compile("[a-z0-9_.-]+(:[a-z0-9_./-]+)?");
    /** Adventure ↔ the game's text JSON, in the shape this node's game reads. */
    private static final GsonComponentSerializer JSON = GsonComponentSerializer.builder()
            .options(JSONOptions.byDataVersion().at(Mc.TEXT_DATA_VERSION)).build();

    /** What an action tag asks for: {@code kind} and its arguments, checked by the kind ({@link ChatActions.Kind}). */
    public record Spec(String kind, List<String> args) {}

    /**
     * The line as a component for the reader of {@code lang} (null: English); {@code idFor} names the minted action of
     * each action tag in order of appearance (null: the tag stays literal).
     */
    public static Component render(String text, boolean owner, String lang, Function<Spec, String> idFor) {
        return render(text, owner, owner, lang, idFor);
    }

    /**
     * As {@link #render(String, boolean, String, Function)}; {@code clicks}: the speaker may give clicks that act as
     * whoever clicks (run or suggest any command): the owner, or a speaker for whom a row lifts {@code speak.clicks} (G36).
     */
    public static Component render(String text, boolean owner, boolean clicks, String lang, Function<Spec, String> idFor) {
        return new Parser(text, owner, clicks, lang == null ? "en_us" : lang, idFor).parse();
    }

    /** A rule line's escaped field values as written ({@code Declarative.fillText} reversed), for a line not parsed. */
    static String unescape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length() && (text.charAt(i + 1) == '<' || text.charAt(i + 1) == '\\')) c = text.charAt(++i);
            out.append(c);
        }
        return out.toString();
    }

    /** Whether the text has anything that looks like a tag (plain text skips the parser and stays exactly as written). */
    public static boolean hasTags(String text) {
        return text.indexOf('<') >= 0 && text.indexOf('>') > text.indexOf('<');
    }

    // The say path: mint once, render for each recipient.

    /**
     * One {@code say} line: rendered once ({@link #shown}), its actions minted once; each recipient reads it in their
     * language ({@link #forPlayer}, rendered once per language: a parse per recipient would cost the tick).
     * {@code text} null: plain text or a component, shown as it is.
     */
    public static final class Line {
        private final String text;
        private final boolean owner, clicks;
        private final List<String> ids;
        private final Component shown;
        private final java.util.Map<String, Component> byLang = new java.util.HashMap<>();

        private Line(String text, boolean owner, boolean clicks, List<String> ids, Component shown) {
            this.text = text;
            this.owner = owner;
            this.clicks = clicks;
            this.ids = ids;
            this.shown = shown;
        }

        /** A line shown exactly as given (plain text, a component, the server's own words). */
        public static Line plain(Component shown) {
            return new Line(null, false, false, List.of(), shown);
        }

        public Component shown() {
            return shown;
        }

        /**
         * {@code wrapper} (the line in its shape: "Almighty: …", a whisper) as {@code player} should read it: where it
         * holds {@link #shown}, that text rendered again in the player's language (same actions); else unchanged.
         */
        public Component forPlayer(Component wrapper, ServerPlayer player) {
            if (text == null || !contains(wrapper, shown)) return wrapper;
            Component again = byLang.computeIfAbsent(GmMessages.language(player), lang -> {
                java.util.Iterator<String> it = ids.iterator();
                return render(text, owner, clicks, lang, spec -> it.hasNext() ? it.next() : null);
            });
            return replace(wrapper, shown, again);
        }
    }

    /**
     * {@code say}'s text as a line: plain text unchanged; marked-up text parsed with the speaker's rights, its actions
     * minted for the line's {@code recipients} and the caller that spoke. An agent's own say and a rule's line
     * ({@code rule}) are parsed; any other in-process caller speaks as the owner, so markup there would turn a player's
     * text into the owner's buttons. A rule's line is parsed with its creator's rights because its event fields were
     * escaped when filled ({@code Declarative.fillText}), so only the creator's template carries markup; an untagged one
     * is shown unescaped; it mints no actions (a rule's action and coords tags stay literal).
     */
    public static Line line(MinecraftServer server, ua.zentix.almighty.bridge.Caller caller, String text, List<UUID> recipients,
                            boolean owner, boolean clicks, boolean rule) {
        if (rule && !hasTags(text)) return Line.plain(Component.literal(unescape(text)));
        if (!hasTags(text) || (caller.agent() == null && !rule)) return Line.plain(Component.literal(text));
        List<String> ids = new ArrayList<>();
        Function<Spec, String> mint = rule ? spec -> null : spec -> {
            String id = ChatActions.mint(server, caller, spec, recipients);
            if (id != null) ids.add(id);
            return id;
        };
        String lang = null;
        if (recipients.size() == 1 && ua.zentix.almighty.policy.Logins.player(server, recipients.get(0)) instanceof ServerPlayer only) {
            lang = GmMessages.language(only);
        }
        Component shown = new Parser(text, owner, clicks, lang == null ? "en_us" : lang, mint).parse();
        return new Line(text, owner, clicks, List.copyOf(ids), shown);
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

    // The parser: one MiniMessage per line, its resolvers bound to that line's rights, language and actions.

    /** Marks a labelled button's own part (a private-use character, removed before the line is shown). */
    private static final String BUTTON = "\uE000";

    private static final class Parser {
        private final String src;
        private final boolean owner;
        /** Clicks that act as whoever clicks (run or suggest any command): the owner, or a lifted speak.clicks (G36). */
        private final boolean clicks;
        private final String lang;
        private final Function<Spec, String> idFor;
        /** The clicks of the buttons this line made: inside a labelled button they win over the label's own tags. */
        private final List<ClickEvent<?>> buttons = new ArrayList<>();
        /** Each button's own label, shown when the agent gave none ({@code <action:undo/>} or an empty one). */
        private final java.util.Map<ClickEvent<?>, ua.zentix.almighty.lib.adventure.text.Component> labels = new java.util.HashMap<>();
        private int actions;

        Parser(String src, boolean owner, boolean clicks, String lang, Function<Spec, String> idFor) {
            this.src = src;
            this.owner = owner;
            this.clicks = clicks;
            this.lang = lang;
            this.idFor = idFor;
        }

        Component parse() {
            if (src.length() > MAX_TEXT || tooManyTags(src)) return Component.literal(src);
            var parsed = MiniMessage.builder().strict(false).tags(resolvers(false)).build().deserialize(src);
            return toGame(flatten(parsed));
        }

        /** The tags this line may use; {@code nested}: inside a hover (no clicks, hovers, insertions or buttons). */
        private TagResolver resolvers(boolean nested) {
            List<TagResolver> all = new ArrayList<>();
            all.add(StandardTags.color());
            all.add(StandardTags.decorations(TextDecoration.BOLD));
            all.add(StandardTags.decorations(TextDecoration.ITALIC));
            all.add(StandardTags.decorations(TextDecoration.UNDERLINED));
            all.add(StandardTags.newline());
            all.add(StandardTags.reset());
            if (owner) {
                // The owner's line: every standard tag (gradients, translations, fonts …) except the two below,
                // which are ours for everyone (hovers hold no buttons; clicks keep their URL colons).
                all.add(StandardTags.decorations());
                all.add(StandardTags.gradient());
                all.add(StandardTags.rainbow());
                all.add(StandardTags.transition());
                all.add(StandardTags.shadowColor());
                all.add(StandardTags.font());
                all.add(StandardTags.keybind());
                all.add(StandardTags.translatable());
                all.add(StandardTags.translatableFallback());
                all.add(StandardTags.selector());
                all.add(StandardTags.score());
                all.add(StandardTags.nbt());
                all.add(StandardTags.pride());
                all.add(StandardTags.sprite());
                all.add(StandardTags.sequentialHead());
                if (!nested) all.add(StandardTags.insertion());
            }
            List<TagResolver> bounded = new ArrayList<>();
            for (TagResolver r : all) bounded.add(bounded(r));
            if (!nested) {
                bounded.add(TagResolver.resolver("click", (args, ctx) -> click(args)));
                bounded.add(TagResolver.resolver("hover", (args, ctx) -> hover(args)));
                bounded.add(TagResolver.resolver("action", (args, ctx) -> action(args)));
                bounded.add(TagResolver.resolver("coords", (args, ctx) -> coords(args)));
            }
            return TagResolver.resolver(bounded);
        }

        /** A standard resolver whose tag stays text when it is over {@link #MAX_TAG} or its arguments are wrong. */
        private static TagResolver bounded(TagResolver inner) {
            return new TagResolver() {
                @Override
                public Tag resolve(String name, ArgumentQueue args, Context ctx) {
                    if (!inner.has(name) || length(args) > MAX_TAG) return null;
                    try {
                        return inner.resolve(name, args, ctx);
                    } catch (RuntimeException e) {
                        return null;
                    }
                }

                @Override
                public boolean has(String name) {
                    return inner.has(name);
                }
            };
        }

        /** The tag's arguments, each in turn, then put back for the resolver. */
        private static List<String> values(ArgumentQueue args) {
            List<String> out = new ArrayList<>();
            while (args.hasNext()) out.add(args.pop().value());
            args.reset();
            return out;
        }

        private static int length(ArgumentQueue args) {
            int n = 0;
            for (String v : values(args)) n += v.length() + 1;
            return n;
        }

        /** Each button tag's result, by where it starts in the line. */
        private final java.util.Map<Integer, java.util.Optional<Tag>> minted = new java.util.HashMap<>();

        /**
         * A button tag resolved once per line: MiniMessage asks a resolver for the same tag in its pre-process pass and
         * again while building the tree (5.2.0, {@code TokenParser.resolvePreProcessTags} then {@code buildTree}), both
         * over the same text when no tag pre-processes, so a tag is known by its first argument's position. Minting
         * on each ask would spend two buttons of the line's cap and of {@link ChatActions}' store per button.
         * The position comes from MiniMessage's internal {@code TagPart} (pinned version; {@code MarkupTest} and
         * {@code GmMarkupGameTests} count the mints).
         */
        private Tag once(ArgumentQueue args, java.util.function.Supplier<Tag> make) {
            if (!args.hasNext()) return null;
            Object first = args.peek();
            if (!(first instanceof ua.zentix.almighty.lib.adventure.text.minimessage.internal.parser.node.TagPart part)) return make.get();
            return minted.computeIfAbsent(part.token().startIndex(), k -> java.util.Optional.ofNullable(make.get())).orElse(null);
        }

        /** {@code <click:action:value>}: the value is the rest (a URL has colons of its own). */
        private Tag click(ArgumentQueue args) {
            List<String> v = values(args);
            if (v.size() < 2 || length(args) > MAX_TAG) return null;
            String action = v.get(0).toLowerCase(Locale.ROOT);
            String value = String.join(":", v.subList(1, v.size()));
            if (action.startsWith("minecraft:")) action = action.substring("minecraft:".length());
            ClickEvent<?> event = switch (action) {
                case "open_url" -> {
                    try {
                        URI u = new URI(value);
                        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
                        yield (scheme.equals("https") || scheme.equals("http")) && u.getHost() != null ? ClickEvent.openUrl(value) : null;
                    } catch (java.net.URISyntaxException e) {
                        yield null;
                    }
                }
                case "copy_to_clipboard", "copy" -> ClickEvent.copyToClipboard(value);
                // Below owner a suggestion only puts a message to the game master in the chat box.
                case "suggest_command" -> clicks || value.equals("/gm") || value.startsWith("/gm ") ? ClickEvent.suggestCommand(value) : null;
                case "run_command" -> clicks && value.startsWith("/") ? ClickEvent.runCommand(value) : null;
                default -> null;
            };
            return event == null ? null : Tag.styling(event);
        }

        /** {@code <hover:show_text:'text'>}: the text is markup without clicks, hovers or buttons. */
        private Tag hover(ArgumentQueue args) {
            List<String> v = values(args);
            if (v.size() < 2 || !v.get(0).equalsIgnoreCase("show_text") || length(args) > MAX_TAG) return null;
            String text = String.join(":", v.subList(1, v.size()));
            if (tooManyTags(text)) return null;
            var shown = MiniMessage.builder().strict(false).tags(resolvers(true)).build().deserialize(text);
            // The server's marker and a GM's name as a speaker are the server's own, in a hover too (Forgery.text).
            if (!owner && Forgery.text(toGame(shown).getString()) != null) return null;
            return Tag.styling(HoverEvent.showText(shown));
        }

        /** {@code <action:kind args>label</action>}: a button the server minted; without a label, the kind's own. */
        private Tag action(ArgumentQueue args) {
            return once(args, () -> mintAction(args));
        }

        private Tag mintAction(ArgumentQueue args) {
            if (actions >= MAX_ACTIONS || length(args) > MAX_TAG) return null;
            List<String> words = words(values(args));
            String kindName = words.get(0).toLowerCase(Locale.ROOT);
            ChatActions.Kind kind = ChatActions.KINDS.get(kindName);
            if (kind == null) return null;
            List<String> rest = List.copyOf(words.subList(1, words.size()));
            if (kindName.equals("run")) {
                // A command keeps its colons and spacing: MiniMessage splits arguments at ':' (quote it to keep one).
                String raw = String.join(":", values(args)).strip();
                int space = raw.indexOf(' '), colon = raw.indexOf(':');
                int cut = space < 0 ? colon : colon < 0 ? space : Math.min(space, colon);
                rest = cut < 0 ? List.of() : List.of(raw.substring(cut + 1).strip());
            }
            if (!kind.valid(rest)) return null;
            String id = idFor == null ? null : idFor.apply(new Spec(kindName, rest));
            if (id == null) return null;
            actions++;
            ClickEvent<?> click = ClickEvent.runCommand(ChatActions.COMMAND + id);
            buttons.add(click);
            var style = ua.zentix.almighty.lib.adventure.text.format.Style.style(NamedTextColor.GREEN, click,
                    HoverEvent.showText(fromGame(kind.hover(rest, lang))));
            var label = fromGame(kind.label(rest, lang));
            // Without a closing tag in the line the button shows the kind's own label, not the rest of the line.
            if (!src.toLowerCase(Locale.ROOT).contains("</action")) return Tag.selfClosingInserting(label.style(style));
            // The agent's label becomes its children; a self-closed tag has none and gets the kind's label (flatten).
            // MiniMessage drops empty parts, so the button's own part holds a marker that flatten removes.
            labels.put(click, label);
            return Tag.inserting(ua.zentix.almighty.lib.adventure.text.Component.text(BUTTON).style(style));
        }

        /** {@code <coords:x y z [dim]>}: "[x y z]" as a teleport button; shift-click puts the numbers in the chat box. */
        private Tag coords(ArgumentQueue args) {
            return once(args, () -> mintCoords(args));
        }

        private Tag mintCoords(ArgumentQueue args) {
            if (actions >= MAX_ACTIONS || length(args) > MAX_TAG) return null;
            List<String> rest = words(values(args));
            if (!ChatActions.KINDS.get("tp").valid(rest)) return null;
            String id = idFor == null ? null : idFor.apply(new Spec("tp", List.copyOf(rest)));
            if (id == null) return null;
            actions++;
            String xyz = String.join(" ", rest.subList(0, 3));
            ClickEvent<?> click = ClickEvent.runCommand(ChatActions.COMMAND + id);
            buttons.add(click);
            Component hover = GmMessages.get("almighty.markup.coords.hover", lang, ChatActions.place(rest, lang));
            return Tag.selfClosingInserting(ua.zentix.almighty.lib.adventure.text.Component.text("[" + xyz + "]", NamedTextColor.GREEN)
                    .clickEvent(click).hoverEvent(HoverEvent.showText(fromGame(hover))).insertion(xyz));
        }

        /**
         * The tree as one level of parts, each with its whole style: vanilla's codec and the client recurse per level,
         * and a line of thousands of unclosed tags would nest that deep. Inside a button its click and hover win over
         * tags in its label, so its hover says exactly what it does.
         */
        private ua.zentix.almighty.lib.adventure.text.Component flatten(ua.zentix.almighty.lib.adventure.text.Component root) {
            var out = ua.zentix.almighty.lib.adventure.text.Component.text();
            flatten(root, ua.zentix.almighty.lib.adventure.text.format.Style.empty(), null, out);
            return out.build();
        }

        private void flatten(ua.zentix.almighty.lib.adventure.text.Component c, ua.zentix.almighty.lib.adventure.text.format.Style parent,
                ua.zentix.almighty.lib.adventure.text.format.Style button, ua.zentix.almighty.lib.adventure.text.TextComponent.Builder out) {
            var style = c.style().merge(parent, ua.zentix.almighty.lib.adventure.text.format.Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
            if (button == null && style.clickEvent() != null && buttons.contains(style.clickEvent())) button = style;
            if (button != null) style = style.clickEvent(button.clickEvent()).hoverEvent(button.hoverEvent());
            var label = button == null ? null : labels.get(button.clickEvent());
            if (label != null && c instanceof ua.zentix.almighty.lib.adventure.text.TextComponent t && t.content().startsWith(BUTTON)) {
                String rest = t.content().substring(BUTTON.length());
                c = t.content(rest);
                if (rest.isEmpty() && c.children().isEmpty()) out.append(label.style(label.style().merge(style)));
            }
            boolean empty = c instanceof ua.zentix.almighty.lib.adventure.text.TextComponent t && t.content().isEmpty();
            if (!empty) out.append(c.children(List.of()).style(style));
            for (var child : c.children()) flatten(child, style, button, out);
        }
    }

    /**
     * Whether the text opens more than {@link #MAX_OPEN} tags at once or {@link #MAX_TAGS} in all: a cost bound over
     * its {@code <} characters before MiniMessage parses it (not a parse: a stray {@code <} counts as a tag too, which
     * only makes the bound stricter).
     */
    static boolean tooManyTags(String text) {
        int open = 0, all = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '<') {
                if (i + 1 < text.length() && text.charAt(i + 1) == '/') {
                    open = Math.max(0, open - 1);
                    continue;
                }
                int end = i + 1, last = Math.min(text.length(), i + 1 + MAX_TAG);
                while (end < last && text.charAt(end) != '>') end++;
                if (end < last && text.charAt(end - 1) == '/') continue;
                if (++open > MAX_OPEN || ++all > MAX_TAGS) return true;
            }
        }
        return false;
    }

    /**
     * Adventure's component as the game's. Text and translations are built directly, their styles through
     * {@link Mc}'s click and hover builders, which already carry the version differences: vanilla's text codec loads
     * the item registries when it initializes (its hover events can show items), which plain unit tests on 1.21.1
     * cannot bootstrap under NeoForge, and the parts the tags make are only these. Anything else (the owner's
     * keybind, selector, score and nbt tags) goes through Adventure's JSON for this node and vanilla's codec.
     * The owner's font and shadow colour tags are not carried over.
     */
    static Component toGame(ua.zentix.almighty.lib.adventure.text.Component c) {
        MutableComponent out;
        if (c instanceof ua.zentix.almighty.lib.adventure.text.TextComponent t) {
            out = Component.literal(t.content());
        } else if (c instanceof ua.zentix.almighty.lib.adventure.text.TranslatableComponent t) {
            Object[] args = t.arguments().stream().map(a -> (Object) toGame(a.asComponent())).toArray();
            out = Component.translatableWithFallback(t.key(), t.fallback(), args);
        } else {
            return ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, JSON.serializeToTree(c)).getOrThrow();
        }
        out.setStyle(style(c.style()));
        for (var child : c.children()) out.append(toGame(child));
        return out;
    }

    private static Style style(ua.zentix.almighty.lib.adventure.text.format.Style a) {
        Style s = Style.EMPTY;
        if (a.color() != null) s = s.withColor(TextColor.fromRgb(a.color().value()));
        s = s.withBold(state(a.decoration(TextDecoration.BOLD))).withItalic(state(a.decoration(TextDecoration.ITALIC)))
                .withUnderlined(state(a.decoration(TextDecoration.UNDERLINED)))
                .withStrikethrough(state(a.decoration(TextDecoration.STRIKETHROUGH)))
                .withObfuscated(state(a.decoration(TextDecoration.OBFUSCATED)));
        if (a.insertion() != null) s = s.withInsertion(a.insertion());
        ClickEvent<?> click = a.clickEvent();
        if (click != null && click.payload() instanceof ClickEvent.Payload.Text text) {
            String v = text.value();
            var action = click.action();
            if (action == ClickEvent.Action.OPEN_URL) s = s.withClickEvent(Mc.openUrl(v));
            else if (action == ClickEvent.Action.RUN_COMMAND) s = s.withClickEvent(Mc.runCommand(v));
            else if (action == ClickEvent.Action.SUGGEST_COMMAND) s = s.withClickEvent(Mc.suggestCommand(v));
            else if (action == ClickEvent.Action.COPY_TO_CLIPBOARD) s = s.withClickEvent(Mc.copyToClipboard(v));
        }
        HoverEvent<?> hover = a.hoverEvent();
        if (hover != null && hover.action() == HoverEvent.Action.SHOW_TEXT) {
            s = s.withHoverEvent(Mc.showText(toGame((ua.zentix.almighty.lib.adventure.text.Component) hover.value())));
        }
        return s;
    }

    private static Boolean state(TextDecoration.State state) {
        return state == TextDecoration.State.NOT_SET ? null : state == TextDecoration.State.TRUE;
    }

    /** The game's component (our translated labels and hovers) in Adventure's tree. */
    static ua.zentix.almighty.lib.adventure.text.Component fromGame(Component c) {
        JsonElement json = ComponentSerialization.CODEC.encodeStart(JsonOps.INSTANCE, c).getOrThrow();
        return JSON.deserializeFromTree(json);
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
