package ua.zentix.almighty.policy;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.StringRange;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.MessageArgument;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.platform.PlainText;

import java.text.Normalizer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The letters half of the forgery guard (plan 4.8): text that passes for the server's own {@code [Almighty]}
 * prompts, or writes the game master's name as a speaker. A forged "[Almighty] … [Allow]" in tellraw, a sign, a book
 * or a dialog would talk an admin into clicking or typing an approval. These stay hard and are read on the letters of
 * each piece of text (a command's arguments as vanilla parses them, {@link #refusal}; a bot's chat or sign
 * line, which is not a command) after undoing every escape ({@code \}u, {@code \}U, {@code \}x, {@code \}N{…}, at any depth), folding
 * case, accents and look-alike letters: no spelling, split or quoting inside a piece hides the name.
 * Everything that depends on a component's structure (clicks that act as whoever clicks, now the liftable kind
 * {@code speak.clicks}; parts that show the world's own text; translation format codes; what the parts show once
 * keys are taken out) is read on vanilla's parse of the command, {@link ComponentCheck} (E2.10). Pure but for
 * {@link #refusal}, which parses on the server thread.
 */
public final class Forgery {
    private static final Pattern ESCAPE = Pattern.compile("\\\\+(?:u([0-9a-fA-F]{4})|U([0-9a-fA-F]{8})|x([0-9a-fA-F]{2})|N\\{([^}]{1,64})})");
    /**
     * An argument written as a plain resource id or tag ({@code almighty_test:god}, {@code #minecraft:logs}): it shows
     * nothing to anyone, and no bracket or "name: " fits in one.
     */
    private static final Pattern ID = Pattern.compile("#?[a-z0-9_.-]+(:[a-z0-9_./-]+)?");
    /** Letters that look like Latin ones in chat fonts (Cyrillic, Greek, IPA, small capitals): folded first. */
    private static final Map<Character, Character> LOOKALIKE = lookalikes(
            "аa еe оo рp сc уy хx іi јj һh ԁd ӏl мm тt гr үy ӯy ԛq ԝw ѕs ꙇi "
            + "αa οo ιi τt νv κk ρp εe ηn υu χx "
            + "ɑa ɡg ıi ℓl ɩi ʜh ɢg ʟl ʀr ʏy ɴn ɪi ᴀa ʙb ᴄc ᴅd ᴇe ғf ᴊj ᴋk ᴍm ᴏo ᴘp ǫq ꜱs ᴛt ᴜu ᴠv ᴡw ᴢz ցg "
            // Cherokee, Coptic and Lisu capitals that read as Latin (final audit m1).
            + "Ꭺa Ꮪs Ꭹy Ꮋh Ꮇm Ꮐg Ꭵi Ꮃw Ꮮl Ꭲt Ꭼe Ꮤw Ꮯc Ꮲp Ꮩv Ꮶk Ꭻj Ꭱr Ᏼb ⲁa ⲅr ⲉe ⲓi ⲕk ⲙm ⲛn ⲟo ⲣp ⲥc ⲧt ⲩy ⲭx ⲏh ⲗl "
            // Review of B12: capitals that lower-case to unlisted or other-looking letters, and ħ (no decomposition).
            + "Нh нh Μm μm Ӏi ħh "
            + "ꓮa ꓐb ꓚc ꓓd ꓰe ꓝf ꓖg ꓧh ꓲi ꓙj ꓗk ꓡl ꓟm ꓠn ꓳo ꓑp ꓣr ꓢs ꓔt ꓴu ꓦv ꓪw ꓫx ꓬy ꓜz");

    /** Capitals read before lower-casing (review of B12): their small letters look like other Latin ones. */
    private static final Map<Character, Character> CAPITALS = Map.of('\u0397', 'h', '\u03a5', 'y');

    private Forgery() {}

    /**
     * Why a line ({@link CommandWalk#parse}) may not run below owner, or null; read on vanilla's parse (server thread): {@link #text} on
     * what each argument says as written (messages, components, NBT, items, names), never on literals or resource ids
     * ({@code function almighty_test:god} names no one), and no {@code say}/{@code me} under a name that prints as the
     * marker. A text vanilla does not parse as a whole command never runs, so it is not refused here.
     */
    public static String refusal(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed) {
        if (!CommandWalk.complete(parsed)) return null;
        String input = parsed.getReader().getString();
        String[] why = {null};
        CommandWalk.read(dispatcher, parsed, new CommandWalk.Reader() {
            @Override
            public void argument(String name, Object value, StringRange range, boolean inExecute) {
                String written = range.get(input);
                if (why[0] == null && !(ID.matcher(written).matches() && !(value instanceof MessageArgument.Message))) why[0] = text(written, true);
            }
        });
        if (why[0] != null) return why[0];
        // The game master's own command source carries its display name: with the default "Almighty", vanilla say
        // prints "[Almighty] …", the server's own marker (review of the UI pass); me prints "* Almighty …". Named here,
        // not in data: how these two vanilla commands print their source's name is the game's code, not a classification.
        List<String> path = CommandWalk.path(dispatcher, parsed);
        if (!path.isEmpty() && (path.get(0).equals("say") || path.get(0).equals("me")) && spellsMarker(fold(GmConfig.name()))) {
            return "Below owner, say and me print the game master's name in brackets, as the server's own [Almighty] lines read:"
                    + " use the say method instead";
        }
        return null;
    }

    /** The server's marker word, as its own lines start ("[Almighty]"), in the letters {@link #lettersOf} keeps. */
    static final String MARKER = "almighty";

    /**
     * Whether folded text ({@link #fold}) spells the marker word in its letters, whatever stands between them: the one
     * spelling check for names, shown text and components ({@link ComponentCheck}).
     */
    static boolean spellsMarker(String folded) {
        return loose(lettersOf(folded)).contains(LOOSE);
    }

    /**
     * Whether shown text carries the marker in the shape of the server's own lines, or spelled any way but plainly
     * inside running words. {@code raw}: the text as the client draws it (escapes undone, not folded); {@code folded}:
     * the same through {@link #fold}. Every spelling the folded letters find must be a plain "almighty" in the raw text
     * (any case), standing between whole words with a space, or inside a path ("feedback/almighty-bugs.md"): never
     * opening a line, after a bracket, quote, lone comma or one-letter word, glued to a look-alike letter, or before a
     * colon, arrow or closing bracket. Neighbours are read on the raw characters, ASCII and Cyrillic letters and digits
     * only, since folding turns bracket-shaped letters (Г, Ꞁ, Ӏ, Ⅰ) into words (06.12 session B12 and its review: the
     * word inside a sentence or a path is no prompt).
     */
    static boolean marker(String raw, String folded) {
        String letters = loose(lettersOf(folded));
        int spelled = 0;
        for (int i = letters.indexOf(LOOSE); i >= 0; i = letters.indexOf(LOOSE, i + LOOSE.length())) spelled++;
        if (spelled == 0) return false;
        int whole = 0;
        for (int i = 0; i + MARKER.length() <= raw.length(); i++) {
            if (!raw.regionMatches(true, i, MARKER, 0, MARKER.length())) continue;
            whole++;
            if (!inSentence(raw, i, i + MARKER.length())) return true;
            i += MARKER.length() - 1;
        }
        return spelled > whole;
    }

    /** The marker as {@link #loose} reads it. */
    private static final String LOOSE = "almlghty";

    /** Letters with i and l read as one (a bar draws as either: "ALMlGHTY", Cyrillic Ӏ). */
    private static String loose(String letters) {
        return letters.replace('i', 'l');
    }

    /** Whether the word at {@code [start, end)} of raw text stands inside running words. */
    private static boolean inSentence(String text, int start, int end) {
        // Before: a path's joiner glued to a word ("feedback/almighty"), or a space after a whole word (optionally its
        // comma or full stop). Nothing else: a line start, a bracket or quote, a letter glued to the word.
        int b = start - 1;
        if (b < 0) return false;
        char glued = text.charAt(b);
        if ("/._-".indexOf(glued) >= 0) {
            if (b == 0 || !word(text.charAt(b - 1))) return false;
        } else {
            if (!blank(glued)) return false;
            while (b >= 0 && blank(text.charAt(b))) b--;
            if (b < 0) return false;
            if (",.!?;".indexOf(text.charAt(b)) >= 0) b--;
            if (b < 1 || !word(text.charAt(b)) || !word(text.charAt(b - 1))) return false;
        }
        // After: the end, a line break, glued punctuation or a path's joiner, a word glued on, or a space and a whole word.
        if (end >= text.length() || text.charAt(end) == '\n') return true;
        char next = text.charAt(end);
        if (word(next)) return true;
        if (",.!?;".indexOf(next) >= 0) return true;
        if ("/._-".indexOf(next) >= 0) return end + 1 < text.length() && word(text.charAt(end + 1));
        if (!blank(next)) return false;
        int a = end;
        while (a < text.length() && blank(text.charAt(a))) a++;
        if (a >= text.length() || text.charAt(a) == '\n') return true;
        return a + 1 < text.length() && word(text.charAt(a)) && (word(text.charAt(a + 1)) || number(text, a));
    }

    /** A number with a point at {@code at}: a version ("Almighty 1.0.0"). A lone digit may be drawn as a bracket, this not. */
    private static boolean number(String text, int at) {
        return at + 2 < text.length() && digit(text.charAt(at)) && text.charAt(at + 1) == '.' && digit(text.charAt(at + 2));
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    /** A space or tab on the same line. */
    private static boolean blank(char c) {
        return c == ' ' || c == '\t';
    }

    /** A character of running words as drawn: an ASCII or Cyrillic letter (not Г, г, a bracket's shape) or a digit. */
    private static boolean word(char c) {
        if (c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z') return true;
        return (c >= '\u0410' && c <= '\u044f' || c == '\u0401' || c == '\u0451') && c != '\u0413' && c != '\u0433';
    }

    /**
     * Why text a player reads may not be shown below owner, or null: the one check for shown text (#593), whoever
     * shows it: a command's text, the GM's say, a rule's say, a pack prompt, a bot's chat or sign line. The checks of
     * the class comment, none of which depend on whose name the text runs under.
     */
    public static String text(String shown) {
        return text(shown, false);
    }

    /**
     * As {@link #text}; {@code strict}: the marker's letters anywhere refuse ({@link #spellsMarker}), for text that is
     * never running prose: a command's arguments (a tellraw, a sign, a book), a bot's marker label. Text with a {@code §}
     * is read strictly too: the client hides a {@code §} with the raw character after it, which folding has already
     * changed, so the neighbours the shape check reads are not the ones shown (review of B12).
     */
    public static String text(String shown, boolean strict) {
        String decoded = decode(shown);
        String text = fold(decoded);
        String flat = text.replace("\\", "");
        if (strict || decoded.indexOf('§') >= 0 ? spellsMarker(flat) : marker(decoded.replace("\\", ""), flat)) return "Below owner, text may not carry [Almighty] (reserved for the server's own messages)";
        if (speakerAny(flat)) {
            return "Below owner, text may not write the game master's name as a speaker (" + GmConfig.name()
                    + ": or " + GmConfig.name() + " →): that is the shape of its own lines";
        }
        return null;
    }

    /**
     * Whether shown text (a say line) writes the game master's display name as a speaker, as its own lines start:
     * the name, then {@code :} followed by a space or the end ("Merlin: hi"), or an arrow ({@code →}, {@code ->}:
     * "Merlin → you"). Folded as {@link #text} folds (case, accents, look-alike letters, escapes, colour codes),
     * but nothing else is taken out, so {@code minecraft:stone} or {@code "text":"…"} never match a name "Minecraft"
     * or "Text". A name and a colon in separate text parts are not read together.
     */
    public static boolean speaker(String shown) {
        return speakerAny(fold(decode(shown)));
    }

    /** Whether folded text writes any game master's display name as a speaker (E7.3: every agent's own name too). */
    static boolean speakerAny(String folded) {
        for (String name : GmConfig.displayNames()) if (speaker(folded, name)) return true;
        return false;
    }

    /** {@code folded}: text already folded; {@code name}: the display name as configured. */
    static boolean speaker(String folded, String name) {
        String text = PlainText.noFormatting(folded);
        // Its shape needs a colon or an arrow: most text has none.
        return NAMED.matcher(text).find() && SPEAKERS.computeIfAbsent(name, Forgery::speaks).map(p -> p.matcher(text).find()).orElse(false);
    }

    private static final Pattern NAMED = Pattern.compile("[:→⇒➜]|->");
    /** Each display name's pattern (one a configured name): empty for a name without a letter or digit. */
    private static final Map<String, Optional<Pattern>> SPEAKERS = new ConcurrentHashMap<>();

    private static Optional<Pattern> speaks(String name) {
        String[] words = fold(name).split("[^\\p{L}\\p{N}]+");
        StringBuilder key = new StringBuilder();
        for (String w : words) {
            if (w.isEmpty()) continue;
            if (!key.isEmpty()) key.append("[\\s_'-]+");
            key.append(Pattern.quote(w));
        }
        return key.isEmpty() ? Optional.empty() : Optional.of(Pattern.compile("(?<![\\p{L}\\p{N}_])" + key + "\\s*(?::(?=\\s|$)|→|->|⇒|➜)"));
    }

    /** Whether shown text (a say line, a rule's say) passes for the server's prefix, folded as {@link #text} does. */
    public static boolean prefix(String shown) {
        return spellsMarker(fold(decode(shown)));
    }

    private static Map<Character, Character> lookalikes(String pairs) {
        Map<Character, Character> m = new HashMap<>();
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
            // Every look-alike and every dropped character is beyond ASCII.
            if (plain.charAt(i) < 128) {
                out.append(c);
                continue;
            }
            int type = Character.getType(c);
            if (type == Character.FORMAT || type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK) continue;
            // Greek capitals whose small letters look like other Latin ones (Η is H, η is n; Υ is Y, υ is u).
            Character latin = CAPITALS.get(plain.charAt(i));
            if (latin == null) latin = LOOKALIKE.get(c);
            // Cherokee capitals lower-case to their small forms: the table names the capitals.
            if (latin == null) latin = LOOKALIKE.get(plain.charAt(i));
            out.append(latin != null ? latin : c);
        }
        return out.toString();
    }

    /** Every escape undone, however many backslashes quote it (text inside SNBT inside JSON). */
    static String decode(String s) {
        if (s.indexOf('\\') < 0) return s;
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
    static String lettersOf(String folded) {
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
