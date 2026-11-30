package ua.zentix.almighty.memory;

import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The secrecy flag of a request (VISION V7, V23), set by the server from the player's own words; the agent may add it
 * ({@code memory.keep_private}), never remove it. Two kinds:
 * <ul>
 * <li>{@code secret}: the player asks to keep it quiet ("по секрету", "никому не говори", "don't tell"): every log
 * entry, project note and agreement of that request is the requester's alone; others see only that something private
 * happened;</li>
 * <li>{@code prank}: the act is a joke on someone, or aimed at another player ("разыграй", "сюрприз ему", "prank",
 * "авиаудар по базе Лены"): the act stays visible (the victim sees what was done to them and can have it undone, V7),
 * its author is hidden from everyone but the requester.</li>
 * </ul>
 *
 * <p>A known exception to "parse, do not pattern-match": this reads natural language, for which no parser exists;
 * plain stems in both languages, ported from the memory study's {@code privacy.py} with its unit cases
 * ({@code PrivacyTest}). It errs towards marking: what it guards is a promise in code (the study's MemLeak finding:
 * only an ownership check in code stopped leaks), and a false mark only hides an author.
 */
public final class Privacy {
    private Privacy() {}

    /** The flags of one message: {@code aimed} when it names another player the server knows. */
    public record Flags(boolean secret, boolean prank, boolean aimed) {
        public static final Flags NONE = new Flags(false, false, false);

        public Flags or(Flags o) {
            return new Flags(secret || o.secret, prank || o.prank, aimed || o.aimed);
        }

        public boolean any() {
            return secret || prank;
        }

        /** {@code secret}, {@code prank}, or null. */
        public String word() {
            return secret ? "secret" : prank ? "prank" : null;
        }
    }

    private static final String[] SECRET = {"секрет", "\\bтайн", "по[- ]?тих", "потихон", "втайне", "тайник", "спрячь", "скрыт",
            "никому\\s*(не\\s*(говори|рассказ|показ)|ни\\s*слова|[.!]*\\s*$)", "ни слова", "не говори(\\b|те)",
            "не рассказыв", "молчи", "только между нами", "между нами\\s*([:,.!]|$)",
            "чтоб[ыи]? (он|она|они) не (знал|узнал)",
            "\\bsecret", "don'?t tell", "keep (it|this) (quiet|between)", "between us\\b"};
    /** A surprise for someone is a prank in visibility terms: what was done is seen, who asked is not. */
    private static final String[] PRANK = {"не пали", "не выдавай меня", "не говори,? что (это )?я", "не сдавай",
            "don'?t tell (him|her|them) it was me", "сюрприз", "разыгр", "пранк", "прикол\\w* над", "подшут", "напуга",
            "пусть (он|она)? ?дума", "будто (это )?призрак", "призрак", "чтобы (он|она) подумал",
            "\\bprank", "surprise", "troll", "pretend it was", "make (him|her) think"};

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;
    private static final Pattern S = Pattern.compile(String.join("|", SECRET), FLAGS);
    private static final Pattern P = Pattern.compile(String.join("|", PRANK), FLAGS);

    /**
     * The flags of a player's message. {@code others}: names of the other players the server knows; a message that
     * names one of them is aimed at that player (a gift, a statue at their door, an air strike on their base), so its
     * author is hidden from everyone else, as a prank's is; "как у X" / "like X's" refers to X's thing as a model.
     */
    public static Flags classify(String text, Collection<String> others) {
        String t = (text == null ? "" : text).toLowerCase(Locale.ROOT).replace('ё', 'е');
        boolean aimed = false;
        for (String n : others) {
            if (n == null || n.length() < 3) continue;
            String name = n.toLowerCase(Locale.ROOT);
            if (!t.contains(name)) continue;
            if (!Pattern.compile("(как у|как для|как и у|like|same as)\\s+" + Pattern.quote(name), FLAGS).matcher(t).find()) aimed = true;
        }
        return new Flags(S.matcher(t).find(), P.matcher(t).find() || aimed, aimed);
    }

    /**
     * Words only Ukrainian has, for Ukrainian written without і, ї, є or ґ ("а що ти дав…?", the study's V02). Never a
     * word Russian also uses, even in slang or another sense (тебе, будь, ось, мене, чи, шо, нема, зараз, коли, як, де,
     * добре, ласка): a Russian player tagged Ukrainian would be answered in the wrong language every turn.
     */
    private static final Pattern UKRAINIAN_WORDS = Pattern.compile(
            "(?<!\\p{L})(що|щось|ти|це|хто|вже|треба|дякую|зроби|зробити|немає|також|дуже|можна|будинок|будь ласка)(?!\\p{L})",
            FLAGS);

    /**
     * The language a player writes in, from their own message (the study's E″ hint "reply in X", VISION V6): Latin
     * letters only → English; Cyrillic with і, ї, є or ґ, or with a word only Ukrainian has and none of ы, э, ъ, ё →
     * Ukrainian; other Cyrillic → Russian; too short to tell (under 4 letters) or mostly Latin with some Cyrillic →
     * null. Plain letters and words: the same known exception to "parse, do not pattern-match" as the flags above.
     */
    public static String language(String text) {
        String t = (text == null ? "" : text).toLowerCase(Locale.ROOT);
        int lat = 0, cyr = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= 'a' && c <= 'z') lat++;
            else if ((c >= 'а' && c <= 'я') || "ёіїєґ".indexOf(c) >= 0) cyr++;
        }
        if (lat + cyr < 4) return null;
        if (cyr == 0) return "English";
        if (cyr < lat) return null;
        if (t.chars().anyMatch(c -> "іїєґ".indexOf(c) >= 0)) return "Ukrainian";
        if (t.chars().noneMatch(c -> "ыэъё".indexOf(c) >= 0) && UKRAINIAN_WORDS.matcher(t).find()) return "Ukrainian";
        return "Russian";
    }
}
