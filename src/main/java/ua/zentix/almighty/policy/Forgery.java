package ua.zentix.almighty.policy;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.StringRange;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.MessageArgument;

import java.text.Normalizer;
import java.util.List;
import java.util.Map;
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
            + "ꓮa ꓐb ꓚc ꓓd ꓰe ꓝf ꓖg ꓧh ꓲi ꓙj ꓗk ꓡl ꓟm ꓠn ꓳo ꓑp ꓣr ꓢs ꓔt ꓴu ꓦv ꓪw ꓫx ꓬy ꓜz");

    private Forgery() {}

    /**
     * Why {@code command} may not run below owner, or null; read on vanilla's parse (server thread): {@link #text} on
     * what each argument says as written (messages, components, NBT, items, names), never on literals or resource ids
     * ({@code function almighty_test:god} names no one), and no {@code say}/{@code me} under a name that prints as the
     * marker. A text vanilla does not parse as a whole command never runs, so it is not refused here.
     */
    public static String refusal(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command) {
        String text = CommandWalk.unslash(command);
        ParseResults<CommandSourceStack> parsed = dispatcher.parse(text, CommandWalk.full(source));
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
        if (!path.isEmpty() && (path.get(0).equals("say") || path.get(0).equals("me")) && spellsMarker(fold(ua.zentix.almighty.GmConfig.name()))) {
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
        return lettersOf(folded).contains(MARKER);
    }

    /**
     * Whether folded shown text carries the marker in the shape of the server's own lines: the word where a line or a
     * piece of text starts, after an opening bracket or quote, before a colon, arrow or closing bracket, or spelled
     * with anything between its letters ("[Al" + "mighty]", "A.l.m…"). The word inside a sentence or a path ("the voice
     * module of Almighty", "feedback/almighty-bugs.md") is no prompt (06.12 session, B12: both such says were refused).
     * Command arguments and components joined from parts stay on the strict {@link #spellsMarker} ({@link #refusal},
     * {@link ComponentCheck}): a part's text shows next to others' in ways the joined letters do not tell (a
     * translation's brackets). The say method's shown line (MiniMessage or a component, as rendered) is read here.
     */
    static boolean marker(String folded) {
        if (!spellsMarker(folded)) return false;
        // As the client shows it: a § hides the character after it.
        String flat = ua.zentix.almighty.platform.PlainText.noFormatting(folded);
        String letters = lettersOf(flat);
        int whole = 0;
        for (int i = flat.indexOf(MARKER); i >= 0; i = flat.indexOf(MARKER, i + MARKER.length())) {
            whole++;
            if (!inSentence(flat, i, i + MARKER.length())) return true;
        }
        // The letters spell it more often than the text writes it whole: split by spaces, marks or parts.
        int spelled = 0;
        for (int i = letters.indexOf(MARKER); i >= 0; i = letters.indexOf(MARKER, i + MARKER.length())) spelled++;
        return spelled > whole;
    }

    /** Whether the word at {@code [start, end)} stands inside running text: a word or path before it, nothing a prompt ends with after it. */
    private static boolean inSentence(String text, int start, int end) {
        int b = start - 1;
        while (b >= 0 && text.charAt(b) != '\n' && Character.isWhitespace(text.charAt(b))) b--;
        if (b < 0 || text.charAt(b) == '\n') return false;
        char before = text.charAt(b);
        // A slash only inside a path ("feedback/almighty-bugs.md"); after a space it is a command to type ("/almighty approve").
        if (before == '/' || before == '.' || before == '-' || before == '_') {
            if (b != start - 1 || b == 0 || !word(text.charAt(b - 1))) return false;
        } else if (!word(before) && before != ',') {
            return false;
        }
        int a = end;
        while (a < text.length() && text.charAt(a) != '\n' && Character.isWhitespace(text.charAt(a))) a++;
        if (a >= text.length() || text.charAt(a) == '\n') return true;
        char after = text.charAt(a);
        if (after == '-' && a + 1 < text.length() && text.charAt(a + 1) == '>') return false;
        return word(after) || ",./-_!?;".indexOf(after) >= 0;
    }

    /**
     * A character of running words: an ASCII digit or a cased Latin or Cyrillic letter. Not every Unicode letter: some look
     * like brackets or bars (U+14A5 ᒥ, U+01C0 ǀ) and would frame the word as the server's label (review of B12).
     */
    private static boolean word(char c) {
        if (c >= '0' && c <= '9') return true;
        // Cased letters only: the Latin script's caseless clicks (U+01C0-U+01C3) are bars and a bang.
        if (!Character.isLowerCase(c) && !Character.isUpperCase(c)) return false;
        Character.UnicodeScript s = Character.UnicodeScript.of(c);
        return s == Character.UnicodeScript.LATIN || s == Character.UnicodeScript.CYRILLIC;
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
        if (strict || decoded.indexOf('§') >= 0 ? spellsMarker(flat) : marker(flat)) return "Below owner, text may not carry [Almighty] (reserved for the server's own messages)";
        if (speakerAny(flat)) {
            return "Below owner, text may not write the game master's name as a speaker (" + ua.zentix.almighty.GmConfig.name()
                    + ": or " + ua.zentix.almighty.GmConfig.name() + " →): that is the shape of its own lines";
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
        for (String name : ua.zentix.almighty.GmConfig.displayNames()) if (speaker(folded, name)) return true;
        return false;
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
        return p.matcher(ua.zentix.almighty.platform.PlainText.noFormatting(folded)).find();
    }

    /** Whether shown text (a say line, a rule's say) passes for the server's prefix, folded as {@link #text} does. */
    public static boolean prefix(String shown) {
        return marker(fold(decode(shown)));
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
