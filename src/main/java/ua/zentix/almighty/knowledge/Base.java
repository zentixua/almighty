package ua.zentix.almighty.knowledge;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * The base (VISION layer 3, ADR-9): one instruction for every game master mind and every world, outranking its brief,
 * the house norms, notes and players' words. A jar resource read from the mod's own class path, never from server data,
 * so no datapack or mod note can shadow it; byte-stable (no dates, people or template fields: it is every mind's
 * system prompt, appended by the GM host) and hash-pinned by {@code NotesTest.basePinned}.
 * <p>
 * Its <b>core</b> is the text before the first {@code ## } heading: it fits the MCP instructions verbatim (the only
 * text every MCP harness loads; {@code McpEndpoint}), under 2,000 characters so the notes index fits beside it under
 * 3,000. The base alone is {@value #BASE_ID} ({@code notes/almighty/base.md}), which the GM host reads for its minds;
 * the base followed by the owner's role for an agent that is not a mind ({@link GmRoles}, E7.2) is the first note,
 * {@value #NOTE_ID}. The plugin's {@code game-master} skill is the base.
 */
public final class Base {
    public static final String NOTE_ID = "almighty:game_master";
    /** The base alone, served by id only (every mind's system prompt). */
    public static final String BASE_ID = "almighty:base";
    static final String DESCRIPTION = "The base every game master follows, then the owner's role for it: its situation, answering "
            + "with say, looking before answering, one owner for shared things, rights and words, stop and undo, what happens "
            + "without a model, honesty, secrets, the world levers. Read first in every session.";
    private static final String WHOLE = read("/data/almighty/almighty/gm/base.md");
    private static final String CORE = WHOLE.substring(0, WHOLE.indexOf("\n## "));

    private Base() {}

    /** The core: served verbatim at the top of the MCP instructions. */
    public static String core() {
        return CORE;
    }

    /** The whole base, byte for byte as shipped. */
    public static String whole() {
        return WHOLE;
    }

    /** The first note: the whole base, then {@code role} (the asking GM's; none: the base alone). */
    static Notes.Note note(String role) {
        return new Notes.Note(NOTE_ID, "mod:almighty", new Frontmatter(java.util.Map.of("name", "game_master",
                "description", DESCRIPTION), role == null ? WHOLE.strip() : WHOLE.strip() + "\n\n" + role.strip()), null);
    }

    /** The base alone ({@value #BASE_ID}): one byte-stable prefix whatever the mind. */
    static Notes.Note baseNote() {
        return new Notes.Note(BASE_ID, "mod:almighty", new Frontmatter(java.util.Map.of("name", "base",
                "description", "The base alone, without a role (every mind's system prompt)."), WHOLE.strip()), null);
    }

    private static String read(String path) {
        try (InputStream in = Base.class.getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("missing from the jar: " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
