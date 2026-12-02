package ua.zentix.almighty.knowledge;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * The base (VISION layer 3, ADR-9): one instruction for every game master and every world, outranking the role, the
 * house norms, notes and players' words. A jar resource read from the mod's own class path, never from server data,
 * so no datapack or mod note can shadow it; byte-stable (no dates, people or template fields: it is the runner's cached
 * prefix) and hash-pinned by {@code NotesTest.basePinned}.
 * <p>
 * Its <b>core</b> is the text before the first {@code ## } heading: it fits the MCP instructions verbatim (the only
 * text every MCP harness loads; {@code McpEndpoint}), under 2,000 characters so the notes index fits beside it under
 * 3,000. The whole base, then the asking game master's role ({@link GmRoles}, E7.2), is the first note,
 * {@value #NOTE_ID}: what a harness without the runner reads first, framed as instructions. The base alone is
 * {@value #BASE_ID} (by id, not in the index): the runner's system prompt, one cached prefix for every GM, which takes
 * the role from {@code requests.take} instead (ADR-9). The plugin's {@code game_master} skill is the base and the
 * Companion.
 */
public final class Base {
    public static final String NOTE_ID = "almighty:game_master";
    /** The base alone, served by id only (the runner's system prompt). */
    public static final String BASE_ID = "almighty:base";
    static final String DESCRIPTION = "The base every game master follows, then your role: doing what is asked within the "
            + "server's rights, its answers and undo, a serious stop, honesty, who speaks, house norms, the loop, chat "
            + "buttons, memory, settings. Read first in every session.";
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

    /** The base alone ({@value #BASE_ID}): one byte-stable prefix whatever the GM. */
    static Notes.Note baseNote() {
        return new Notes.Note(BASE_ID, "mod:almighty", new Frontmatter(java.util.Map.of("name", "base",
                "description", "The base alone, without a role (the runner's system prompt)."), WHOLE.strip()), null);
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
