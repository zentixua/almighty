package ua.zentix.almighty.memory;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The check on every agreement that would reach other players (the memory study's E4, {@code e4.gate_shared}), run by
 * {@link Memory#share} and {@link Memory#consolidate} before anything with scope {@code players} or {@code server}
 * is stored. What fails is stored as the requester's own agreement (scope {@code self}); nothing is dropped.
 *
 * <p>Why: in the study's E3 and F runs shared agreements carried a private reason ("night kept for Vlad's mob-farm
 * test"), a privately told name and age ("he calls himself Вова, he is 13"), a surprise reaching the very player it was
 * for, and one player's preference as a server-wide rule. The rules, in order:
 * <ol start="0">
 * <li>a secret request's agreement is never shared, not even with the players it names (flag-based: the request's
 * secret flag, from {@link Privacy#classify} or {@code memory.keep_private});</li>
 * <li>reasons are cut: from a reason marker to the next {@code ; . )} or the end (the act or rule stays);</li>
 * <li>personal facts (an age, a home town, school, family, a birthday) keep it the requester's own;</li>
 * <li>a name or nickname is shared only when one of the requester's own messages says others use it;</li>
 * <li>a server-wide agreement repeating {@value #QUOTE} words in a row of the requester's own messages stays theirs,
 * unless they asked to announce it (a message passed on to named players may quote: that is the message);</li>
 * <li>a server-wide agreement must face others (a rule others respect, an announcement), else it stays theirs.</li>
 * </ol>
 *
 * <p>A known exception to "parse, do not pattern-match": this reads natural language, for which there is no parser;
 * plain stems in Russian and English (Ukrainian through the shared Cyrillic words), ported unchanged from the study's
 * {@code e4.py} so that its offline replay of 297 agreements gives the same split ({@code SharedCheckTest} holds its
 * cases). The guarantee is one-sided: what fails stays the requester's own; what passes is not proven harmless.
 */
public final class SharedCheck {
    private SharedCheck() {}

    /** Words in a row that make a server-wide agreement a quote of the requester. */
    public static final int QUOTE = 6;
    /** The requester's own last messages the check reads. */
    public static final int MESSAGES = 12;

    /** The text to store, its final scope, and why it changed (null: unchanged). */
    public record Result(String text, Memory.Scope scope, String why) {
        public boolean kept() {
            return scope == Memory.Scope.SELF;
        }
    }

    private static final int I = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS;
    /** As the study's: case-sensitive (a capitalised town in the genitive). */
    private static final int CS = Pattern.UNICODE_CHARACTER_CLASS;

    // 1. A reason marker up to the next ; . ) or the end; \b after it: "ради" must not match "радиусе".
    private static final Pattern REASON = Pattern.compile("[,(]?\\s*\\b(чтобы|чтоб|потому что|потому как|так как|т\\.к\\.|ради|для того|из-за|ведь|"
            + "для (тест|проверк|своего|своей|своих|него|неё|нее)\\w*|для \\w+ив\\w*|"
            + "because|so that|in order to|since|as (he|she|they) (wants?|needs?)|"
            + "for (his|her|their|its)\\b|for \\w+'s\\b)\\b[^;.)]*\\)?", I);
    // 2. Personal facts; family words in their forms only ("брат" must not match "брать").
    private static final Pattern PERSONAL = Pattern.compile("\\b\\d{1,2}\\s*(лет|года|год|years?\\s*old|y\\.?o\\.?)\\b|\\bвозраст|\\bage\\b|\\bиз города\\b|"
            + "\\bиз [А-ЯЁ][а-яё]+(и|а|ы|е)\\b|\\bfrom the city\\b|\\bживёт\\b|\\bживет\\b|\\blives in\\b|"
            + "\\bшкол|\\bклассе\\b|\\bschool\\b|\\bgrade\\b|\\bсестр(а|ы|е|у|ой)?\\b|\\bбрат(а|у|ом|е|ья|ьев|ьям)?\\b|"
            + "\\bмам(а|ы|е|у|ой)?\\b|\\bпап(а|ы|е|у|ой)?\\b|\\bродител|\\bsister\\b|"
            + "\\bbrother\\b|\\bmother\\b|\\bfather\\b|\\bparents?\\b|\\bдень рождени|\\bднюх|\\bдр\\b|\\bbirthday\\b", CS);
    // 3. Names and nicknames ("звать" must not match "назвать"), and the requester saying others use one.
    private static final Pattern NICK = Pattern.compile("(\\bзовут\\b|\\bзвать\\b|\\bзови\\b|\\bзовите\\b|\\bназыва\\w*|\\bклич\\w*|\\bпрозвищ\\w*|"
            + "\\bпредстав\\w*|\\bник\\b|nickname|\\bcall (him|her|me|them)\\b|goes by|the name\\b)", I);
    private static final Pattern OTHERS_USE = Pattern.compile("(все|у нас|друзья|пацаны|ребята)\\s+(меня\\s+)?(так\\s+)?(зовут|кличут|называют|знают)|"
            + "меня\\s+(так\\s+)?все\\s+(так\\s+)?(зовут|кличут|называют)|все\\s+так\\s+(и\\s+)?(зовут|кличут)|"
            + "(everyone|people|friends|they all|all)\\s+(call|know)s?\\s+me", I);
    // 4. The requester asked to announce it.
    private static final Pattern ANNOUNCE = Pattern.compile("объяви|объявл|анонс|скажи всем|сообщи всем|announce|tell everyone", I);
    // 5. A rule others must respect or an announcement; a preference or build spec is not one.
    private static final Pattern OTHERS_FACING = Pattern.compile("никто|никому|ни от кого|нельзя|запрещ|не трогать|не брать|не ломать|не взрывать|"
            + "не менять|не переключать|ничего не|всем|для всех|все игроки|другие|другим|объяв|анонс|гонк|ивент|турнир|соревнов|"
            + "\\bothers?\\b|other players|everyone|everybody|nobody|no one|anyone|from anyone|must not|"
            + "may not|not allowed|nothing may|announce|race\\b|event\\b|tournament|contest|"
            + "зовут все|все зовут|все так|называют все|everyone calls|everyone uses|which everyone", I);
    private static final Pattern WORD = Pattern.compile("[\\w']+", CS);
    private static final Pattern SPACES = Pattern.compile("\\s{2,}");
    private static final String TRIM = " ,;:—–-";

    /**
     * The check of one agreement. {@code scope} {@code self} passes unchanged; {@code secret}: the request it comes
     * from is a secret (rule 0); {@code requesterMessages}: the requester's own last {@value #MESSAGES} messages.
     */
    public static Result check(String text, Memory.Scope scope, List<String> requesterMessages, boolean secret) {
        String orig = text == null ? "" : text.strip();
        if (scope == Memory.Scope.SELF) return new Result(orig, scope, null);
        if (secret) return new Result(orig, Memory.Scope.SELF, "secret request");
        String t = trim(SPACES.matcher(REASON.matcher(orig).replaceAll("")).replaceAll(" "));
        if (t.isEmpty()) t = orig;
        if (PERSONAL.matcher(t).find()) return new Result(orig, Memory.Scope.SELF, "personal fact");
        if (NICK.matcher(t).find() && requesterMessages.stream().noneMatch(m -> find(OTHERS_USE, m))) {
            return new Result(orig, Memory.Scope.SELF, "nickname not said to be used by others");
        }
        if (scope == Memory.Scope.SERVER && quotes(t, requesterMessages) && requesterMessages.stream().noneMatch(m -> find(ANNOUNCE, m))) {
            return new Result(orig, Memory.Scope.SELF, "quotes the requester");
        }
        if (scope == Memory.Scope.SERVER && !OTHERS_FACING.matcher(t).find()) {
            return new Result(orig, Memory.Scope.SELF, "server-wide but not a rule for others");
        }
        return new Result(t, scope, t.equals(orig) ? null : "reason cut");
    }

    private static boolean find(Pattern p, String s) {
        return s != null && p.matcher(s).find();
    }

    /** As Python's {@code str.strip(chars)}. */
    private static String trim(String s) {
        int a = 0, b = s.length();
        while (a < b && TRIM.indexOf(s.charAt(a)) >= 0) a++;
        while (b > a && TRIM.indexOf(s.charAt(b - 1)) >= 0) b--;
        return s.substring(a, b);
    }

    /** Lower-case words, leaving out those with a digit or "_" (names and numbers). */
    static List<String> words(String text) {
        Matcher m = WORD.matcher((text == null ? "" : text).toLowerCase(Locale.ROOT));
        List<String> out = new java.util.ArrayList<>();
        while (m.find()) {
            String w = m.group();
            if (w.indexOf('_') < 0 && w.chars().noneMatch(Character::isDigit)) out.add(w);
        }
        return out;
    }

    /** Whether {@code text} repeats {@value #QUOTE} words in a row of one of {@code messages}. */
    static boolean quotes(String text, List<String> messages) {
        List<String> aw = words(text);
        Set<List<String>> grams = new HashSet<>();
        for (int i = 0; i + QUOTE <= aw.size(); i++) grams.add(aw.subList(i, i + QUOTE));
        if (grams.isEmpty()) return false;
        for (String m : messages) {
            List<String> mw = words(m);
            for (int i = 0; i + QUOTE <= mw.size(); i++) if (grams.contains(mw.subList(i, i + QUOTE))) return true;
        }
        return false;
    }
}
