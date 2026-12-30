package ua.zentix.almighty.stream;

import java.util.List;

/**
 * Stream names and patterns a reader asks for: a name reads that stream; {@code *} matches any run of characters
 * ({@code game/*}, {@code player/*}, {@code *} for all). Case does not matter (player names are case-insensitive in
 * the game). A plain glob, one wildcard character: no regular expression is built from a caller's text.
 */
record Patterns(List<String> globs) {
    static Patterns of(List<String> patterns) {
        return new Patterns(patterns.stream().map(Event::key).toList());
    }

    /** Whether a stream name (lowercase) matches any pattern. */
    boolean test(String stream) {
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
