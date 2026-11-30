package ua.zentix.almighty.memory;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Search words of the memory: words of three letters or more, cut to five letters (a crude stem for Russian endings),
 * except names with a digit or {@code _}, kept whole: "Kirill_u1261" and "Kirill_u1160" stemmed to the same "kiril"
 * made the study's search mix two players up (P01). Plain tokens, so a regular expression is the right tool here.
 */
public final class Tokens {
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}_]+");

    private Tokens() {}

    public static Set<String> of(String text) {
        Set<String> out = new HashSet<>();
        if (text == null) return out;
        Matcher m = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            String w = m.group();
            if (w.codePointCount(0, w.length()) < 3) continue;
            boolean whole = w.indexOf('_') >= 0 || w.chars().anyMatch(Character::isDigit);
            out.add(whole || w.codePointCount(0, w.length()) <= 5 ? w : w.substring(0, w.offsetByCodePoints(0, 5)));
        }
        return out;
    }

    /** How many search words of {@code q} the text holds. */
    public static int overlap(Set<String> q, String text) {
        if (q.isEmpty()) return 0;
        int n = 0;
        for (String w : of(text)) if (q.contains(w)) n++;
        return n;
    }
}
