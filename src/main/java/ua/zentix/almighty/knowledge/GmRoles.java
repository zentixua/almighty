package ua.zentix.almighty.knowledge;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Each game master's role (VISION layer 4, ADR-9): who it is on this server, from a template or the owner's own words,
 * below the base and the house norms. Templates ship in the jar ({@code data/almighty/almighty/roles/<name>.md}:
 * companion, chaos, helper, story, host); the owner's copy for one GM is {@code config/almighty/roles/<agent>.md}
 * (written by the owner through {@code file}, a document with history and undo, E4.2); a GM without one is the
 * Companion. In the runner the role is never in the system prompt (only the base is, {@code almighty:base}: one cached
 * prefix for every GM): {@code requests.take} returns it as {@code role}, sent first in a new session. A harness without
 * the runner reads it after the base in note {@code almighty:game_master}, resolved for the agent that asks.
 */
public final class GmRoles {
    public static final List<String> TEMPLATES = List.of("companion", "chaos", "helper", "story", "host");
    public static final String DEFAULT = "companion";
    /** An agent's copy: {@code roles/<agent>.md}, the agent's name in the plain token form. */
    private static final Pattern AGENT = Pattern.compile("[a-z0-9_-]{1,40}");
    private static final Map<String, String> SHIPPED = new LinkedHashMap<>();

    static {
        for (String t : TEMPLATES) SHIPPED.put(t, read("/data/almighty/almighty/roles/" + t + ".md"));
    }

    private GmRoles() {}

    /** A shipped template's text, or null. */
    public static String template(String name) {
        return SHIPPED.get(name);
    }

    /** The path of an agent's own copy under the config folder ({@code roles/<agent>.md}), or null for an odd name. */
    public static String path(String agent) {
        return agent != null && AGENT.matcher(agent).matches() ? "roles/" + agent + ".md" : null;
    }

    /** The role of {@code agent}: the owner's copy in {@code config} ({@code config/almighty}), else the Companion. */
    public static String text(Path config, String agent) {
        String p = path(agent);
        if (config != null && p != null) {
            try {
                Path f = config.resolve(p);
                if (Files.isRegularFile(f)) {
                    String own = Files.readString(f, StandardCharsets.UTF_8).strip();
                    if (!own.isEmpty()) return own;
                }
            } catch (IOException e) {
                // Unreadable: the default role.
            }
        }
        return SHIPPED.get(DEFAULT).strip();
    }

    /** The note serving every template (G8): the GM reads one and, when the owner picks it, writes it as the agent's copy. */
    public static final String NOTE_ID = "almighty:roles";

    /**
     * The shipped templates as one note (progressive disclosure: one line in the index). An owner's "be Chaos" is a
     * {@code file} write of that template's text (or the owner's own edit of it) to {@code roles/<agent>.md}.
     */
    static Notes.Note templatesNote() {
        StringBuilder body = new StringBuilder("# Role templates\n"
                + "Who a game master is on this server comes from its role: the owner's own copy `roles/<agent>.md` in the config folder"
                + " (`<agent>` is your own agent name, `status` gives it as `rights.agent`),"
                + " else the Companion. When the owner picks one of these (\"be Chaos\", \"be a calm helper\"), write that template's"
                + " text, or the owner's edit of it, with `call file {action: \"write\", path: \"roles/<agent>.md\", text}` and their `for`"
                + " (the owner's file: history, and `file {action: \"undo\"}` walks it back; an empty text returns to the Companion)."
                + " It applies from the next new session.\n");
        for (String t : TEMPLATES) body.append("\n<!-- template: ").append(t).append(" -->\n").append(SHIPPED.get(t).strip()).append('\n');
        return new Notes.Note(NOTE_ID, "mod:almighty", new Frontmatter(Map.of("name", "roles",
                "description", "Role templates and how the owner picks one."),
                body.toString()), null);
    }

    /** The role as the first block of a request's context. */
    public static String contextBlock(String role) {
        return "Your role on this server (who you are; the base and the house norms come first):\n" + role;
    }

    private static String read(String path) {
        try (InputStream in = GmRoles.class.getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing from the jar: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
