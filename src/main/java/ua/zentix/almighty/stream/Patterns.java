package ua.zentix.almighty.stream;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Stream names and patterns a reader asks for: a name reads that stream; {@code *} matches any run of characters
 * ({@code game/*}, {@code player/*}, {@code *} for all). Case does not matter (player names are case-insensitive in
 * the game). A plain glob, one wildcard character: no regular expression is built from a caller's text.
 */
record Patterns(List<String> globs, Set<String> exact) {
    static Patterns of(List<String> patterns) {
        List<String> globs = new ArrayList<>();
        Set<String> exact = new LinkedHashSet<>();
        for (String p : patterns) {
            String k = p.toLowerCase(Locale.ROOT);
            if (k.indexOf('*') >= 0) globs.add(k);
            else exact.add(k);
        }
        return new Patterns(List.copyOf(globs), Set.copyOf(exact));
    }

    /** Names only, no {@code *}: a read can use the streams' indexes instead of scanning every event. */
    boolean indexed() {
        return globs.isEmpty();
    }

    /** Whether a stream name (lowercase) matches any pattern. */
    boolean test(String stream) {
        if (exact.contains(stream)) return true;
        for (String g : globs) if (glob(g, stream)) return true;
        return false;
    }

    /** A pattern with {@code *} against a name: iterative, linear in practice (no backtracking blow-up). */
    static boolean glob(String pattern, String name) {
        int p = 0, n = 0, star = -1, mark = 0;
        while (n < name.length()) {
            if (p < pattern.length() && pattern.charAt(p) != '*' && pattern.charAt(p) == name.charAt(n)) {
                p++;
                n++;
            } else if (p < pattern.length() && pattern.charAt(p) == '*') {
                star = p++;
                mark = n;
            } else if (star >= 0) {
                p = star + 1;
                n = ++mark;
            } else {
                return false;
            }
        }
        while (p < pattern.length() && pattern.charAt(p) == '*') p++;
        return p == pattern.length();
    }
}
