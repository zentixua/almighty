package ua.zentix.almighty;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** G79: {@code /almighty undo since} reaches every change the journal keeps, never only its newest part. */
class UndoSinceTest {
    @Test
    void undoSinceReachesEveryKeptChange() {
        assertTrue(ua.zentix.almighty.audit.Undo.UNDO_SINCE_MAX >= ua.zentix.almighty.audit.Journal.MAX_CHANGES);
    }
}
