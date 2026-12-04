package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link FunctionLines}: every check reads a function's lines as the game runs them. */
class FunctionLinesTest {
    @Test
    void linesAsTheGameRunsThem() {
        assertEquals(List.of("# note", "say hi", "", "stop"), FunctionLines.of("# note\n  say hi\n\nsto\\\n  p"));
        assertNull(FunctionLines.command("   "), "a blank line runs nothing");
        assertNull(FunctionLines.command("  # say hi"), "a comment runs nothing");
        assertEquals("say hi", FunctionLines.command("  say hi "));
        assertTrue(FunctionLines.macro(FunctionLines.command(" $say $(text)")));
        assertFalse(FunctionLines.macro("say $"));
    }
}
