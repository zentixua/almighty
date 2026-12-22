package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the journal keeps of a rollback of a logging mod's rows ({@link HistoryUndo}) when the server stops in the middle. */
class HistoryJournalTest {
    @TempDir
    Path dir;

    private static JsonObject history(String state) {
        return JsonParser.parseString("{\"dimension\":\"minecraft:overworld\",\"box\":[0,0,0,1,1,1],\"since\":1,\"until\":2,\"state\":\"" + state + "\"}")
                .getAsJsonObject();
    }

    /** docs/features/building.md: a rollback cut off by a stop is listed as half done, with how to end it, though it wrote nothing yet. */
    @Test
    void aCrashInTheMiddleIsListedAsHalfDone() {
        Journal j = new Journal(dir);
        for (String state : new String[] {"taking", "taken", "done"}) {
            Journal.Change c = j.begin("gm", "undo", null);
            c.keepNow();
            j.history(c.id, history(state), true);
        }
        // Not stopped: the process died here.
        Journal after = new Journal(dir);
        for (long id : new long[] {1, 2}) {
            assertTrue(after.describe(id).getAsJsonObject("history").get("half_done").getAsString().contains("undo change " + id), "change " + id);
        }
        assertFalse(after.describe(3).getAsJsonObject("history").has("half_done"), "finished");
    }

    /** A rollback that gave its rows back leaves nothing: neither while its call runs nor after a late mark. */
    @Test
    void aRollbackThatWroteNothingIsNotKept() {
        Journal j = new Journal(dir);
        Journal.Change running = j.begin("gm", "undo", null), ended = j.begin("gm", "undo", null), other = j.begin("gm", "undo", null);
        for (Journal.Change c : new Journal.Change[] {running, ended, other}) {
            c.keepNow();
            j.history(c.id, history("taking"), true);
        }
        ended.release();
        assertNotNull(j.describe(ended.id), "kept while the logger may still mark");
        j.history(ended.id, null, false);
        j.history(running.id, null, false);
        running.release();
        other.release();
        j.saveIndex();
        Journal after = new Journal(dir);
        assertNull(after.describe(ended.id));
        assertNull(after.describe(running.id));
        assertFalse(Files.exists(dir.resolve(ended.id + ".bin")) || Files.exists(dir.resolve(running.id + ".bin")), "their files are gone");
        assertEquals("taking", after.describe(other.id).getAsJsonObject("history").get("state").getAsString());
    }
}
