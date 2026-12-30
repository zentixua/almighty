package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.scope.ScopePaths;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What touches a person right now, carried on each of their lines a mind is handed ({@code touching}, gm-sessions
 * WP4): the live claiming rules on their lines (rule, the mind that made it, priority) and the live scopes that serve
 * them or hold a live grant from them (path, owner mind, paused or live). A mind sees in the line's envelope which
 * games are running for the person without asking (the live measurement found companions saying "no game is
 * running" unchecked). Bounded: at most {@link #MAX} entries, then {@code {"more": n}}; names cut to {@link #MAX_CHARS}.
 * Pure: the caller ({@code PersonLines.touching}) reads the rules, scopes and grants; unit-tested ({@code TouchingTest}).
 */
public final class Touching {
    private Touching() {}

    static final int MAX = 6;
    static final int MAX_CHARS = 64;

    /** A claiming rule on the person's lines: its name, the mind that made it (null: an agent or the owner), its priority. */
    public record Claim(String rule, String mind, int priority) {}

    /** A live scope touching the person, named as {@code Scopes#opened} does, and whether it (or a scope above it) is paused. */
    public record ScopeAt(String path, boolean paused) {}

    /**
     * The {@code touching} field for a line to {@code to} (that mind's own root scope is left out: it is the reader).
     * Empty when nothing touches the person. A scope another entry already says is left out ({@link #said}).
     */
    public static JsonArray of(List<Claim> claims, List<ScopeAt> scopes, String to) {
        JsonArray out = new JsonArray();
        int more = 0;
        Set<ScopeAt> named = new LinkedHashSet<>(scopes);
        named.removeIf(s -> s.path() == null || s.path().equals("mind:" + to));
        for (ScopeAt s : named) {
            if (named.stream().anyMatch(o -> said(s, o))) continue;
            if (out.size() >= MAX) {
                more++;
                continue;
            }
            JsonObject o = new JsonObject();
            o.addProperty("kind", "scope");
            o.addProperty("path", cut(s.path()));
            String root = ScopePaths.root(s.path());
            if (root.startsWith("mind:")) o.addProperty("mind", cut(root.substring(5)));
            o.addProperty("state", s.paused() ? "paused" : "live");
            out.add(o);
        }
        for (Claim c : claims) {
            if (out.size() >= MAX) {
                more++;
                continue;
            }
            JsonObject o = new JsonObject();
            o.addProperty("kind", "claim");
            o.addProperty("rule", cut(c.rule()));
            if (c.mind() != null) o.addProperty("mind", cut(c.mind()));
            o.addProperty("priority", c.priority());
            out.add(o);
        }
        if (more > 0) {
            JsonObject o = new JsonObject();
            o.addProperty("more", more);
            out.add(o);
        }
        return out;
    }

    /**
     * Whether {@code by} makes {@code s} needless: a scope below another in the same state goes with it (a pause or a stop of
     * the upper one covers both). A bare mind is the other way round: a game of that mind names it already, while the
     * mind alone would not say which game.
     */
    private static boolean said(ScopeAt s, ScopeAt by) {
        if (s.paused() != by.paused() || s.path().equals(by.path()) || ScopePaths.isRoot(by.path())) return false;
        return ScopePaths.isRoot(s.path()) ? ScopePaths.within(by.path(), s.path()) : ScopePaths.within(s.path(), by.path());
    }

    private static String cut(String s) {
        return s.length() <= MAX_CHARS ? s : s.substring(0, MAX_CHARS - 1) + "…";
    }
}
