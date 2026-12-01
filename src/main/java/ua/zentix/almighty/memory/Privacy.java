package ua.zentix.almighty.memory;

import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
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
     * Ukrainian words, for Ukrainian written without і, ї, є or ґ ("а що ти дав…?", the study's V02 and E4). The
     * study's E4 list, less the words Russian also writes, even in slang or another sense (як, де, чи, будь, ласка,
     * коли, нема, добре, твоя): those would outvote a Russian line with no Russian word of the list ("де моя кирка?")
     * and answer a Russian player in the wrong language; "будь ласка" counts as one Ukrainian word.
     */
    private static final Set<String> UKRAINIAN_WORDS = Set.of("що", "щось", "ти", "хто", "мені", "тобі", "йому", "їй", "дякую",
            "привіт", "зроби", "зробити", "зробив", "чому", "немає", "ще", "вже", "також", "дуже", "хочеш", "цей", "ця", "це",
            "мій", "твій", "його", "потрібно", "треба", "можна", "будинок");
    /** Russian words (the study's E4 list). */
    private static final Set<String> RUSSIAN_WORDS = Set.of("что", "как", "где", "мне", "тебе", "спасибо", "пожалуйста", "привет",
            "сделай", "когда", "почему", "нет", "ещё", "еще", "уже", "тоже", "очень", "хорошо", "это", "мой", "твой");
    private static final Pattern CYRILLIC_WORD = Pattern.compile("[а-яёіїєґ']+");
    private static final Pattern PLEASE_UK = Pattern.compile("(?<!\\p{L})будь\\s+ласка(?!\\p{L})", FLAGS);

    /** As {@link #language(String, String)} with no language seen before. */
    public static String language(String text) {
        return language(text, null);
    }

    /**
     * The language a player writes in, from their own message and {@code prev}, the one their earlier messages showed
     * (the study's E4 {@code e4.language}, VISION V6): under 3 letters → {@code prev}; Latin only → English; more than
     * twice as much Latin as Cyrillic → {@code prev}, else English; any of і, ї, є, ґ → Ukrainian; any of ы, э, ъ, ё →
     * Russian; else the more distinct Ukrainian or Russian words win, and a tie keeps {@code prev} if it is Ukrainian or
     * Russian, else Russian. Plain letters and words: the same known exception to "parse, do not pattern-match" as
     * the flags above.
     */
    public static String language(String text, String prev) {
        String t = (text == null ? "" : text).toLowerCase(Locale.ROOT);
        int lat = 0, cyr = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c >= 'a' && c <= 'z') lat++;
            else if ((c >= 'а' && c <= 'я') || "ёіїєґ".indexOf(c) >= 0) cyr++;
        }
        if (lat + cyr < 3) return prev;
        if (cyr == 0) return "English";
        if (lat > cyr * 2) return prev != null ? prev : "English";
        if (t.chars().anyMatch(c -> "іїєґ".indexOf(c) >= 0)) return "Ukrainian";
        if (t.chars().anyMatch(c -> "ыэъё".indexOf(c) >= 0)) return "Russian";
        Set<String> words = new HashSet<>();
        Matcher m = CYRILLIC_WORD.matcher(t);
        while (m.find()) words.add(m.group());
        long ua = words.stream().filter(UKRAINIAN_WORDS::contains).count() + (PLEASE_UK.matcher(t).find() ? 1 : 0);
        long ru = words.stream().filter(RUSSIAN_WORDS::contains).count();
        if (ua > ru) return "Ukrainian";
        if (ru > ua) return "Russian";
        return "Ukrainian".equals(prev) || "Russian".equals(prev) ? prev : "Russian";
    }
}
