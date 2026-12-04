package ua.zentix.almighty.policy;

import java.util.ArrayList;
import java.util.List;

/**
 * Lines of a function ({@code function} calls, a pack's {@code .mcfunction} files) as the game reads them: continued
 * lines joined, blanks and comments running nothing, a macro line ({@code $...}) filled in when it runs. Vanilla's
 * reader ({@code CommandFunction.fromLines}) parses and links the whole function at once and needs a dispatcher and a
 * source; every check here reads one line at a time, before anything runs, so it follows the same rules.
 */
public final class FunctionLines {
    private FunctionLines() {}

    /** A function file's text as its logical lines ({@link #logical}). */
    public static List<String> of(String text) {
        return logical(List.of(text.split("\n", -1)));
    }

    /**
     * Function lines as the game reads them: a line ending in a backslash continues on the next (leading spaces of
     * both are dropped, as {@code CommandFunction.fromLines} trims), so {@code "sto\\"}, {@code "p"} is one command, {@code stop}. Every check reads these.
     */
    public static List<String> logical(List<String> lines) {
        List<String> out = new ArrayList<>();
        StringBuilder pending = null;
        for (String raw : lines) {
            String line = Forgery.trim(raw);
            if (pending != null) line = pending + line;
            if (line.endsWith("\\")) {
                pending = new StringBuilder(line.substring(0, line.length() - 1));
                continue;
            }
            pending = null;
            out.add(line);
        }
        if (pending != null) out.add(pending.toString());
        return out;
    }

    /** The command a line runs, stripped; null for a blank line or a comment ({@code #}), which run nothing. */
    public static String command(String line) {
        String t = line.strip();
        return t.isEmpty() || t.startsWith("#") ? null : t;
    }

    /** Whether a stripped line is a macro line, filled in from the function's arguments when it runs. */
    public static boolean macro(String command) {
        return command.startsWith("$");
    }
}
