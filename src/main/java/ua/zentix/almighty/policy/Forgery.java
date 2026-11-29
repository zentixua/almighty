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

    /** Why {@code command} may not run below owner, or null. */
    public static String refusal(String command) {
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
        String name = speakerKey(ua.zentix.almighty.GmConfig.name());
        if (speaker(flat, name) || speaker(shown(flat), name)) {
            return "Below owner, text may not write the game master's name as a speaker (" + ua.zentix.almighty.GmConfig.name()
                    + ": or " + ua.zentix.almighty.GmConfig.name() + " →): that is the shape of its own lines";
        }
        return null;
    }

    /**
     * Whether shown text (a say line) writes the game master's display name as a speaker: the name, then {@code :} or
     * an arrow ({@code →}, {@code ->}), folded as {@link #refusal} folds (case, accents, look-alike letters, colour
     * codes, anything between the parts but letters).
     */
    public static boolean speaker(String shown) {
        return speaker(fold(decode(shown)), speakerKey(ua.zentix.almighty.GmConfig.name()));
    }

    /** The display name as {@link #speaker} looks for it: folded, its words (letters of any script) one space apart. */
    static String speakerKey(String name) {
        return fold(name).replaceAll("[^\\p{L}]+", " ").strip();
    }

    /** {@code folded}: text already folded; {@code name}: from {@link #speakerKey}. */
    static boolean speaker(String folded, String name) {
        if (name.isEmpty()) return false;
        // Letters stay, the speech marks stay, everything else is one space: a name split by spaces inside it, quotes
        // or a colour part ("Mer", "lin") is out of reach, a name followed by a mark in another part is not.
        String s = folded.replaceAll("§.?", " ").replace("->", "→").replace("⇒", "→").replace("➜", "→")
                .replaceAll("[^\\p{L}:→]+", " ");
        for (int i = s.indexOf(name); i >= 0; i = s.indexOf(name, i + 1)) {
            if (i > 0 && Character.isLetter(s.charAt(i - 1))) continue;
            int j = i + name.length();
            if (j < s.length() && s.charAt(j) == ' ') j++;
            if (j < s.length() && (s.charAt(j) == ':' || s.charAt(j) == '→')) return true;
        }
        return false;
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
