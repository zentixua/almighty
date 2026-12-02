package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * E3.7: the journal is bounded by age ({@code journal.max_days}) and bytes ({@code journal.max_mb}), not by a count of
 * changes: one busy rule's minute changes no longer push undo out within a day, and what the bounds drop is counted in
 * {@code status}, never silent.
 */
class JournalBoundsTest {
    private static final long DAY = 86_400_000L;

    /** Two thousand small rule-minute changes (twice the old cap of 1000) are all kept within the byte bound. */
    @Test
    void manySmallChangesAreKeptWithinBytes(@TempDir Path dir) {
        Journal j = new Journal(dir, 1L << 20, 30 * DAY);
        for (int i = 0; i < 2000; i++) {
            Journal.Change c = j.begin("gm", "rule farm", null);
            c.keep();
            c.release();
        }
        JsonObject p = j.pressure();
        assertEquals(2000, p.get("changes").getAsLong(), "all kept: " + p);
        assertTrue(p.get("bytes").getAsLong() > 0 && p.get("bytes").getAsLong() <= 1L << 20, "within the bound: " + p);
        assertFalse(p.has("dropped_by_size") || p.has("dropped_by_age"), "nothing dropped: " + p);
        assertNotNull(j.describe(1), "the first change is still undoable");
        long t = System.nanoTime();
        j.saveIndex();
        System.out.printf(java.util.Locale.ROOT, "Journal index of 2000 changes: %d bytes on disk, saved in %.1f ms%n",
                p.get("bytes").getAsLong(), (System.nanoTime() - t) / 1e6);

        // A smaller bound: the oldest go first, the newest stays, the total fits, and status says how many went.
        long bound = p.get("bytes").getAsLong() / 4;
        j.limits(bound, 30 * DAY);
        Journal.Change last = j.begin("gm", "rule farm", null);
        last.keep();
        last.release();
        JsonObject after = j.pressure();
        assertTrue(after.get("bytes").getAsLong() <= bound, "fits the new bound: " + after);
        assertNull(j.describe(1), "the oldest went first");
        assertNotNull(j.describe(last.id), "the newest stays");
        long dropped = after.get("dropped_by_size").getAsLong();
        assertEquals(2001 - dropped, after.get("changes").getAsLong(), "every dropped change counted: " + after);
        assertFalse(Files.exists(dir.resolve("1.bin")), "its file went with it");

        // Reopened, the bytes are measured again from the index and the files.
        j.saveIndex();
        assertEquals(after.get("bytes").getAsLong(), new Journal(dir, bound, 30 * DAY).pressure().get("bytes").getAsLong());
    }

    /** The age prune drops only changes older than the bound, also from an index written before bytes were kept. */
    @Test
    void agePruneDropsOnlyOlderChanges(@TempDir Path dir) throws Exception {
        long now = System.currentTimeMillis();
        long[] ages = {45 * DAY, 31 * DAY, 29 * DAY, DAY};
        JsonArray index = new JsonArray();
        for (int i = 0; i < ages.length; i++) {
            JsonObject head = new JsonObject();
            head.addProperty("id", i + 1);
            head.addProperty("agent", "gm");
            head.addProperty("method", "rule farm");
            head.addProperty("time", now - ages[i]);
            try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(dir.resolve((i + 1) + ".bin")))) {
                out.writeByte(4);
                out.writeUTF(head.toString());
            }
            head.addProperty("positions", 0);
            index.add(head);
        }
        Files.writeString(dir.resolve("index.json"), index.toString(), StandardCharsets.UTF_8);
        Journal j = new Journal(dir, 256L << 20, 30 * DAY);
        assertNull(j.describe(1), "45 days old: dropped");
        assertNull(j.describe(2), "31 days old: dropped");
        assertNotNull(j.describe(3), "29 days old: kept");
        assertNotNull(j.describe(4), "a day old: kept");
        assertFalse(Files.exists(dir.resolve("1.bin")) || Files.exists(dir.resolve("2.bin")));
        JsonObject p = j.pressure();
        assertEquals(2, p.get("dropped_by_age").getAsLong(), p.toString());
        assertEquals(2, p.get("changes").getAsLong());
        assertTrue(p.get("bytes").getAsLong() > 0 && p.has("oldest") && p.get("max_days").getAsDouble() == 30, "usage shown: " + p);

        // A shorter bound applies at the next prune, while the server runs (here: the next change ending).
        j.limits(256L << 20, 7 * DAY);
        Journal.Change c = j.begin("gm", "command", null);
        c.keep();
        c.release();
        assertNull(j.describe(3), "29 days old under a 7-day bound: dropped");
        assertNotNull(j.describe(4), "a day old: kept");
        assertEquals(3, j.pressure().get("dropped_by_age").getAsLong());
    }

    /** The count cap is a safety bound beside the others: beyond it the oldest go, counted apart. */
    @Test
    void theCountCapDropsTheOldestAndSaysSo(@TempDir Path dir) {
        Journal j = new Journal(dir, 1L << 30, 30 * DAY);
        for (int i = 0; i < Journal.MAX_CHANGES + 5; i++) {
            Journal.Change c = j.begin("gm", "rule farm", null);
            c.keep();
            c.release();
        }
        JsonObject p = j.pressure();
        assertEquals(Journal.MAX_CHANGES, p.get("changes").getAsInt(), p.toString());
        assertEquals(5, p.get("dropped_by_count").getAsLong(), p.toString());
        assertNull(j.describe(5));
        assertNotNull(j.describe(6));
    }

    /** The newest change is never dropped, even when it alone is older or larger than the bounds (E0.11). */
    @Test
    void theNewestChangeIsNeverDropped(@TempDir Path dir) {
        Journal j = new Journal(dir, 1, 30 * DAY);
        Journal.Change a = j.begin("gm", "command", null);
        a.keep();
        a.release();
        Journal.Change b = j.begin("gm", "command", null);
        b.keep();
        b.release();
        assertNull(j.describe(a.id), "older, beyond the bound");
        assertNotNull(j.describe(b.id), "the newest stays though it alone exceeds the bound");
    }
}
