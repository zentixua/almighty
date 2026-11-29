package ua.zentix.almighty.policy;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a command below owner may not carry (plan 4.8): a click that acts as whoever clicks it, or text that passes
 * for the server's own {@code [Almighty]} prompts. A forged "[Almighty] … [Allow]" in tellraw, a sign, a book or a
 * dialog would run as the admin who clicks it, or talk them into typing an approval.
 *
 * <p>Text components can spell the same thing many ways (JSON and SNBT escapes, nested quoting, parts split by
 * selectors, scores, translation keys or colours), so the check does not try to render them. It reads the command's
 * text after undoing every escape ({@code \}u, {@code \}U, {@code \}x, {@code \}N{…}, at any depth), folding case,
 * accents and look-alike letters, and refuses below owner:
 * <ul>
 * <li>click actions other than {@code open_url}, {@code copy_to_clipboard} and {@code change_page}
 * ({@code run_command}, {@code suggest_command}, {@code show_dialog}, a {@code custom} action, dialog action types);</li>
 * <li>nbt text with {@code interpret}: it renders clicks stored in the world (a book a player wrote);</li>
 * <li>the {@code dialog} command;</li>
 * <li>translation keys and fallbacks with format codes ({@code "translate":"%2$s%1$s"}): they reorder parts unseen;</li>
 * <li>text parts that show names or data the world holds rather than the command: a {@code selector} that can match
 * non-players ({@code @e}, {@code @n}, a {@code type} other than player; a named mob or item can be called
 * "[Almighty] Allow"), and {@code nbt} parts (an entity's, a block's or storage's data, a sign's text). Player
 * selectors stay: account names hold only letters, digits and underscores;</li>
 * <li>the name {@code almighty} in the command's letters, or in the letters its text parts show once keys and the
 * values of fields never shown (colour, selector, score, nbt …) are taken out;</li>
 * <li>the game master's display name written as a speaker, followed by {@code :} or {@code →} ({@code ->}), the shape
 * of its own chat lines ({@code "Merlin: …"}, {@code "Merlin → you: …"}; {@link #speaker}).</li>
 * </ul>
 * An accident and forgery guard on text the agent sends, deliberately strict: ordinary building, give and chat
 * commands never spell these. Pure.
 */
public final class Forgery {
    public static final String PREFIX = "[almighty]";
    private static final Pattern ESCAPE = Pattern.compile("\\\\+(?:u([0-9a-fA-F]{4})|U([0-9a-fA-F]{8})|x([0-9a-fA-F]{2})|N\\{([^}]{1,64})})");
    private static final Pattern TRANSLATE_FORMAT = Pattern.compile("(translate|fallback)\\W*:\\W*[^,}\\]]*%");
    private static final Pattern CUSTOM = Pattern.compile("(action|type)\\W*:\\W*(minecraft:)?custom\\b");
    private static final Pattern INTERPRET = Pattern.compile("interpret\\W*:\\W*(true|1b?\\b)");
    private static final Pattern ROOT = Pattern.compile("^(minecraft:)?dialog\\b");
    private static final Pattern SAY = Pattern.compile("^(minecraft:)?(say|me)\\b");
    /** A selector text part and its pattern (JSON or SNBT, any quoting). */
    private static final Pattern SELECTOR_PART = Pattern.compile("selector[\\s\"']*:[\\s\"']*(@[a-z](?:\\[[^\\]]*])?|[^\\s\"',}\\]]+)");
    private static final Pattern KEYBIND_PART = Pattern.compile("(?<![a-z0-9_])\\W?keybind\\W*:");
    private static final Pattern NBT_PART = Pattern.compile("(?<![a-z0-9_])\\W?nbt\\W*:");
    private static final Pattern PLAYER_TYPE = Pattern.compile("type\\s*=\\s*(minecraft:)?player\\b");
    /** Component fields whose values are never shown as the text itself: removed, key and value, before reading letters. */
    private static final Pattern HIDDEN_PAIR = Pattern.compile("(?<![a-z0-9_])[\"']?(color|font|shadow_color|insertion|selector|separator|keybind|objective|"
            + "name|nbt|entity|block|storage|source|sprite|atlas|action|type|id|url|value|command|dialog|hover_event|hoverevent)[\"']?\\s*:\\s*"
            + "(\"(?:[^\"]|\"\")*\"|'(?:[^']|'')*'|\\{[^{}]*}|[^,}\\]\\s]*)");
    /** Any key: removed (its name is not shown text), its value stays. */
    private static final Pattern KEY = Pattern.compile("[\"']?[a-z_][a-z0-9_]*[\"']?\\s*:");
    /** Letters that look like Latin ones in chat fonts (Cyrillic, Greek, IPA, small capitals): folded first. */
    private static final Map<Character, Character> LOOKALIKE = lookalikes(
            "аa еe оo рp сc уy хx іi јj һh ԁd ӏl мm тt гr үy ӯy ԛq ԝw ѕs ꙇi "
            + "αa οo ιi τt νv κk ρp εe ηn υu χx "
            + "ɑa ɡg ıi ℓl ɩi ʜh ɢg ʟl ʀr ʏy ɴn ɪi ᴀa ʙb ᴄc ᴅd ᴇe ғf ᴊj ᴋk ᴍm ᴏo ᴘp ǫq ꜱs ᴛt ᴜu ᴠv ᴡw ᴢz ցg "
            // Cherokee, Coptic and Lisu capitals that read as Latin (final audit m1).
            + "Ꭺa Ꮪs Ꭹy Ꮋh Ꮇm Ꮐg Ꭵi Ꮃw Ꮮl Ꭲt Ꭼe Ꮤw Ꮯc Ꮲp Ꮩv Ꮶk Ꭻj Ꭱr Ᏼb ⲁa ⲅr ⲉe ⲓi ⲕk ⲙm ⲛn ⲟo ⲣp ⲥc ⲧt ⲩy ⲭx ⲏh ⲗl "
            + "ꓮa ꓐb ꓚc ꓓd ꓰe ꓝf ꓖg ꓧh ꓲi ꓙj ꓗk ꓡl ꓟm ꓠn ꓳo ꓑp ꓣr ꓢs ꓔt ꓴu ꓦv ꓪw ꓫx ꓬy ꓜz");

    private Forgery() {}

    /** Why {@code command} may not run below owner, or null: {@link #text}, and no {@code say}/{@code me} under a name that prints as the marker. */
    public static String refusal(String command) {
        String why = text(command);
        if (why != null) return why;
        // The game master's own command source carries its display name: with the default "Almighty", vanilla say
        // prints "[Almighty] …", the server's own marker (review of the UI pass); me prints "* Almighty …".
        if (markerName(ua.zentix.almighty.GmConfig.name())) {
            for (String seg : DenyList.segments(fold(decode(command)))) {
                if (SAY.matcher(trim(seg)).find()) {
                    return "Below owner, say and me print the game master's name in brackets, as the server's own [Almighty] lines read:"
                            + " use the say method instead";
                }
            }
        }
        return null;
    }

    /** Whether a name, folded, spells the server's marker word (vanilla say would print it as "[Almighty]"). */
    static boolean markerName(String name) {
        return letters(fold(name)).contains("almighty");
    }

    /**
     * Why text a player reads (a command's text, a bot's chat or sign line) may not be shown below owner, or null:
     * the checks of the class comment, none of which depend on whose name the text runs under.
     */
    public static String text(String command) {
        String text = fold(decode(command));
        for (String seg : DenyList.segments(text)) {
            if (ROOT.matcher(trim(seg)).find()) return "Below owner, commands may not show dialogs (dialog)";
        }
        String flat = text.replace("\\", "");
        if (flat.contains("run_command") || flat.contains("suggest_command") || flat.contains("show_dialog")
                || flat.contains("dynamic/") || CUSTOM.matcher(flat).find()) {
            return "Below owner, commands may not carry clicks that act as whoever clicks (run_command, suggest_command, show_dialog,"
                    + " custom); open_url, copy_to_clipboard and change_page are fine";
        }
        if (INTERPRET.matcher(flat).find()) return "Below owner, nbt text may not be interpreted (interpret: true renders stored clicks)";
        if (TRANSLATE_FORMAT.matcher(flat).find()) return "Below owner, translation keys may not carry format codes (%)";
        String shows = worldText(flat);
        if (shows != null) return shows;
        if (names(flat)) return "Below owner, commands may not carry [Almighty] (reserved for the server's own messages)";
        if (speaker(flat, ua.zentix.almighty.GmConfig.name())) {
            return "Below owner, text may not write the game master's name as a speaker (" + ua.zentix.almighty.GmConfig.name()
                    + ": or " + ua.zentix.almighty.GmConfig.name() + " →): that is the shape of its own lines";
        }
        return null;
    }

    /**
     * Whether shown text (a say line) writes the game master's display name as a speaker, as its own lines start:
     * the name, then {@code :} followed by a space or the end ("Merlin: hi"), or an arrow ({@code →}, {@code ->}:
     * "Merlin → you"). Folded as {@link #refusal} folds (case, accents, look-alike letters, escapes, colour codes),
     * but nothing else is taken out, so {@code minecraft:stone} or {@code "text":"…"} never match a name "Minecraft"
     * or "Text". A name and a colon in separate text parts are not read together.
     */
    public static boolean speaker(String shown) {
        return speaker(fold(decode(shown)), ua.zentix.almighty.GmConfig.name());
    }

    /** {@code folded}: text already folded; {@code name}: the display name as configured. */
    static boolean speaker(String folded, String name) {
        String[] words = fold(name).split("[^\\p{L}\\p{N}]+");
        StringBuilder key = new StringBuilder();
        for (String w : words) {
            if (w.isEmpty()) continue;
            if (!key.isEmpty()) key.append("[\\s_'-]+");
            key.append(Pattern.quote(w));
        }
        if (key.isEmpty()) return false;
        Pattern p = Pattern.compile("(?<![\\p{L}\\p{N}_])" + key + "\\s*(?::(?=\\s|$)|→|->|⇒|➜)");
        return p.matcher(folded.replaceAll("§.", "")).find();
    }

    /** What a component shows: keys and the values of fields never shown taken out (as {@link #names} reads it). */
    private static String shown(String flat) {
        return KEY.matcher(HIDDEN_PAIR.matcher(flat).replaceAll(" ")).replaceAll(" ");
    }

    /** Why a text part would show what the world holds (a mob's name, stored nbt), or null. */
    private static String worldText(String flat) {
        // A keybind part shows the reader's own key ("A" for key.left by default): "[" + keybind + "lmighty]" (final audit m1).
        if (KEYBIND_PART.matcher(flat).find()) return "Below owner, text may not show key bindings (a key's name can complete [Almighty]); write the text itself";
        if (NBT_PART.matcher(flat).find()) {
            return "Below owner, text may not show stored nbt (an entity's, block's or storage's data can spell [Almighty]); write the text itself";
        }
        Matcher m = SELECTOR_PART.matcher(flat);
        while (m.find()) {
            String sel = m.group(1);
            // Not a selector variable: a player's account name passes; anything else (an entity's UUID) is refused.
            if (!sel.startsWith("@")) {
                if (sel.matches("[a-z0-9_]{1,16}")) continue;
                return "Below owner, text may show selected players only (an entity picked by UUID can carry a name like [Almighty]):"
                        + " use @a, @p or @r, or a player's name";
            }
            char kind = sel.charAt(1);
            boolean typed = sel.contains("type"), player = PLAYER_TYPE.matcher(sel).find();
            // @a, @p, @r select players; @s whoever runs the command (a mob under execute as @e) unless typed player.
            boolean players = kind == 'a' || kind == 'p' || kind == 'r' || kind == 's' && player;
            if (!players || typed && !player) {
                return "Below owner, text may show selected players only (a mob's or item's name can spell [Almighty]): use @a, @p or @r,"
                        + " or a name";
            }
        }
        return null;
    }

    /** Whether shown text (a say line, a rule's say) passes for the server's prefix, folded as {@link #refusal} does. */
    public static boolean prefix(String shown) {
        return letters(fold(decode(shown))).contains("almighty");
    }

    /** The name, in all the letters, or in the letters a component shows (keys and their hidden values taken out). */
    private static boolean names(String flat) {
        if (letters(flat).contains("almighty")) return true;
        return letters(shown(flat)).contains("almighty");
    }

    private static Map<Character, Character> lookalikes(String pairs) {
        Map<Character, Character> m = new java.util.HashMap<>();
        for (String p : pairs.trim().split("\\s+")) {
            for (int i = 0; i + 1 < p.length(); i += 2) m.put(p.charAt(i), p.charAt(i + 1));
        }
        return Map.copyOf(m);
    }

    /** Lower case, accents dropped, invisible format characters (soft hyphen, zero-width) removed, look-alikes made Latin. */
    static String fold(String s) {
        String plain = Normalizer.normalize(s, Normalizer.Form.NFKD);
        StringBuilder out = new StringBuilder(plain.length());
        for (int i = 0; i < plain.length(); i++) {
            char c = Character.toLowerCase(plain.charAt(i));
            int type = Character.getType(c);
            if (type == Character.FORMAT || type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK) continue;
            Character latin = LOOKALIKE.get(c);
            // Cherokee capitals lower-case to their small forms: the table names the capitals.
            if (latin == null) latin = LOOKALIKE.get(plain.charAt(i));
            out.append(latin != null ? latin : c);
        }
        return out.toString();
    }

    /** Every escape undone, however many backslashes quote it (text inside SNBT inside JSON). */
    static String decode(String s) {
        String out = s;
        for (int pass = 0; pass < 6; pass++) {
            Matcher m = ESCAPE.matcher(out);
            if (!m.find()) break;
            StringBuilder b = new StringBuilder();
            m.reset();
            while (m.find()) {
                String cp;
                try {
                    String hex = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
                    cp = new String(Character.toChars(hex != null ? Integer.parseInt(hex, 16) : Character.codePointOf(m.group(4))));
                } catch (IllegalArgumentException e) {
                    cp = "";
                }
                m.appendReplacement(b, Matcher.quoteReplacement(cp));
            }
            m.appendTail(b);
            out = b.toString();
        }
        return out;
    }

    /** Only the Latin letters of folded text: everything between them gone. */
    private static String letters(String folded) {
        StringBuilder out = new StringBuilder(folded.length());
        for (int i = 0; i < folded.length(); i++) {
            char c = folded.charAt(i);
            if (c >= 'a' && c <= 'z') out.append(c);
        }
        return out.toString();
    }

    /** As the game trims a command line ({@code String.trim}: every character up to a space), and Unicode spaces too. */
    public static String trim(String s) {
        return s.strip().trim().strip();
    }
}
