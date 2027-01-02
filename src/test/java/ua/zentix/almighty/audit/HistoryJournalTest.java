package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
            j.history(c.id, history("taking"), true);
        }
        ended.release();
        assertNotNull(j.describe(ended.id), "kept while the logger may still mark");
        j.history(ended.id, null, false);
        j.history(running.id, null, false);
        running.release();
        other.release();
        j.written();
        Journal after = new Journal(dir);
        assertNull(after.describe(ended.id));
        assertNull(after.describe(running.id));
        assertFalse(Files.exists(dir.resolve(ended.id + ".bin")) || Files.exists(dir.resolve(running.id + ".bin")), "their files are gone");
        assertEquals("taking", after.describe(other.id).getAsJsonObject("history").get("state").getAsString());
    }

    /** The end of an undo goes on writing in what it handed over, off the server thread, while others read every entry: the journal has a copy of its own. */
    @Test
    void whatWasHandedOverStaysTheCallers() {
        Journal j = new Journal(dir);
        Journal.Change c = j.begin("gm", "undo", null);
        JsonObject mine = history("giving");
        j.history(c.id, mine, false);
        mine.addProperty("state", "done");
        assertEquals("giving", j.describe(c.id).getAsJsonObject("history").get("state").getAsString());
        // Its line may still be on the way to the disk: the folder goes with the test.
        j.written();
    }

    /** Waiting until it is on disk is the caller's alone: the server thread, which takes the journal every tick, never waits with it. */
    @Test
    void aSlowDiskHoldsOnlyWhoWaits() throws Exception {
        Journal j = new Journal(dir);
        Journal.Change c = j.begin("gm", "undo", null);
        CountDownLatch disk = new CountDownLatch(1);
        var writer = JournalStore.class.getDeclaredField("WRITER");
        writer.setAccessible(true);
        ((java.util.concurrent.ExecutorService) writer.get(null)).execute(() -> {
            try {
                disk.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            CompletableFuture<Void> waits = CompletableFuture.runAsync(() -> j.history(c.id, history("taking"), true));
            // Its entry is there, so it has had the lock; a tick then gets it while the disk stands still.
            CompletableFuture<Void> tick = CompletableFuture.runAsync(() -> {
                while (!j.describe(c.id).has("history")) Thread.onSpinWait();
                j.flush();
            });
            tick.get(10, TimeUnit.SECONDS);
            assertFalse(waits.isDone(), "it still waits for the disk");
            disk.countDown();
            waits.get(10, TimeUnit.SECONDS);
        } finally {
            disk.countDown();
        }
        assertNotNull(new Journal(dir).describe(c.id).get("history"));
    }
}
