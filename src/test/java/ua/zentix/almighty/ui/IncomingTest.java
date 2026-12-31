package ua.zentix.almighty.ui;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What one client sends is counted before it is read: messages go whole or not at all, and events starve nothing else. */
class IncomingTest {
    private final long[] now = {0};
    private final Incoming in = new Incoming(() -> now[0]);

    private static String event(int chars) {
        JsonObject o = new JsonObject();
        o.addProperty("name", "p");
        o.addProperty("event", "x".repeat(chars));
        return UiProtocol.emit(UiProtocol.PROGRAM_EVENT, o);
    }

    /** The message these payloads make, or null when it was dropped. */
    private UiProtocol.Message send(String message) throws UiProtocol.Malformed {
        UiProtocol.Message m = null;
        for (String piece : UiProtocol.pieces(message)) {
            assertNull(m, "only the last piece completes it");
            m = in.add(piece);
        }
        return m;
    }

    /** Events of 30K, more than a second's share at once: each arrives whole or not at all, later ones too, and what was dropped is counted. */
    @Test
    void aMessageIsDroppedWhole() throws Exception {
        int read = 0;
        for (int i = 0; i < 20; i++) {
            UiProtocol.Message m = send(event(30_000));
            if (m == null) continue;
            assertEquals(30_000, m.string("event").length());
            read++;
        }
        assertTrue(read >= 4 && read <= 6, "read " + read);
        assertEquals(20 - read, in.droppedEvents());
        assertEquals(0, in.droppedEvents());
        now[0] += 2_000_000_000L;
        assertEquals(30_000, send(event(30_000)).string("event").length(), "after a pause the next long one is whole");
    }

    /** A part of a file is read when the server asked for one, once for each question, also while events are dropped; no other message grows with it. */
    @Test
    void aPartIsReadOnlyWhenAskedFor() throws Exception {
        JsonObject o = new JsonObject();
        o.addProperty("id", 1);
        o.addProperty("data", "y".repeat(UiProtocol.UP_PART * 4 / 3));
        String part = UiProtocol.emit(UiProtocol.MEDIA_DATA, o);
        assertNull(send(part));
        for (int i = 0; i < 1000; i++) send(event(8_000));
        in.want();
        assertNotNull(send(part));
        assertNull(send(part), "one for each question");
        in.want();
        assertNotNull(send(UiProtocol.voiceToken(1)));
        assertNotNull(send(part), "what comes between does not count");
        in.want();
        o.addProperty("data", "y".repeat(UiProtocol.MAX_PART_MESSAGE));
        org.junit.jupiter.api.Assertions.assertThrows(UiProtocol.Malformed.class, () -> send(UiProtocol.emit(UiProtocol.MEDIA_DATA, o)));
        now[0] += 9_000_000_000L;
        org.junit.jupiter.api.Assertions.assertThrows(UiProtocol.Malformed.class, () -> send(UiProtocol.emit(UiProtocol.PROGRAM_RESULT, o)));
    }

    /** While events are dropped, a state, a long answer and voice are read. */
    @Test
    void eventsStarveNothingElse() throws Exception {
        for (int i = 0; i < 1000; i++) send(event(8_000));
        assertNull(send(event(1)));
        JsonObject o = new JsonObject();
        o.addProperty("id", 1);
        o.addProperty("value", "y".repeat(40_000));
        assertEquals(40_000, send(UiProtocol.emit(UiProtocol.PROGRAM_RESULT, o)).string("value").length());
        assertNotNull(send(UiProtocol.emit(UiProtocol.PROGRAM_STATE, new JsonObject())));
        assertNotNull(send(UiProtocol.voiceToken(1)));
        assertNotNull(send(UiProtocol.ask("hello", UiProtocol.VIA_VOICE)));
    }

    /** Pieces without an end are kept to a message's longest, and whole messages between them are read. */
    @Test
    void piecesWithoutAnEndHoldNothingUp() throws Exception {
        for (int i = 0; i < 10_000; i++) assertNull(in.add("+" + "z".repeat(8_000)));
        now[0] += 3_000_000_000L;
        assertNotNull(send(UiProtocol.voiceToken(1)));
    }
}
