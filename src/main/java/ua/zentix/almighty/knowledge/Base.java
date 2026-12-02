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
 * 3,000. The whole base is the first note, {@value #NOTE_ID}, and the plugin's {@code game_master} skill; each game
 * master's role follows it as note {@code almighty:role} and as the first block of a request's context ({@link GmRoles},
 * E7.2): the base alone is the cached prefix every GM shares.
 */
public final class Base {
    public static final String NOTE_ID = "almighty:game_master";
    static final String DESCRIPTION = "The base every game master follows (your role is note almighty:role): doing what is "
            + "asked within the server's rights, its answers and undo, a serious stop, honesty, who speaks, house norms, the "
            + "loop, chat buttons, memory, settings. Read first in every session.";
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

    /** The base as the first note, the whole base alone (the role is note {@code almighty:role}, ADR-9). */
    static Notes.Note note() {
        return new Notes.Note(NOTE_ID, "mod:almighty", new Frontmatter(java.util.Map.of("name", "game_master",
                "description", DESCRIPTION), WHOLE.strip()), null);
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
