package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a crash leaves in the journal's folder: a journal opened on it, without the old one having stopped. */
class JournalRecoveryTest {
    /** contributing/architecture/journal.md: a change still running is listed as interrupted, with what it had recorded. */
    @Test
    void aRunningChangeIsListedAsInterrupted(@TempDir Path dir) throws Exception {
        Journal j = new Journal(dir);
        Journal.Change c = j.begin("gm", "build", null, "agent:gm");
        c.global("time", "1", List.of("time set 0"));
        j.flush();
        c.global("time", "2", List.of("time set 1"));
        j.written();
        Journal after = new Journal(dir);
        JsonObject meta = after.describe(c.id);
        assertNotNull(meta, "the change was not listed");
        assertTrue(meta.has("interrupted") && !meta.has("open"), meta.toString());
        assertEquals("agent:gm", meta.get("scope").getAsString());
        assertTrue(after.pressure().get("bytes").getAsLong() > 0, "its file counts");
        assertEquals(1, after.read(c.id, t -> null).globals().size(), "what the last tick's end handed over");
        assertEquals(c.id + 1, after.begin("gm", "build", null).id, "its id is not given out again");
    }

    /** A line or a record the crash cut, and a file no change names: the rest is read, the file goes. */
    @Test
    void whatTheCrashCutIsLeftOut(@TempDir Path dir) throws Exception {
        Journal j = new Journal(dir);
        Journal.Change c = j.begin("gm", "command", null);
        c.global("time", "1", List.of("time set 0"));
        c.release();
        j.written();
        Files.write(dir.resolve(c.id + ".bin"), new byte[] {9, 0, 0}, StandardOpenOption.APPEND);
        Files.writeString(dir.resolve("index.jsonl"), "{\"id\":2,\"agent\":\"g", StandardOpenOption.APPEND);
        Files.writeString(dir.resolve("2.bin"), "x");
        Files.writeString(dir.resolve("2" + Journal.DOCUMENTS), "[]");
        for (int start = 0; start < 2; start++) {
            Journal after = new Journal(dir);
            assertEquals(1, after.list(10).size());
            assertEquals(1, after.read(c.id, t -> null).globals().size());
            assertFalse(Files.exists(dir.resolve("2.bin")) || Files.exists(dir.resolve("2" + Journal.DOCUMENTS)));
        }
    }

    /** A record cut inside its saved data, where vanilla's own reader throws: what stands before it is undoable. */
    @Test
    void aRecordCutInItsDataIsLeftOut(@TempDir Path dir) throws Exception {
        // Vanilla's error names the version.
        net.minecraft.SharedConstants.tryDetectVersion();
        Journal j = new Journal(dir);
        Journal.Change c = j.begin("gm", "command", null);
        c.global("time", "1", List.of("time set 0"));
        var tag = new net.minecraft.nbt.CompoundTag();
        tag.putString("a", "text");
        tag.putIntArray("b", new int[] {1, 2, 3});
        c.beforeEdit("minecraft:overworld", net.minecraft.core.BlockPos.ZERO, tag);
        c.release();
        j.written();
        byte[] whole = Files.readAllBytes(dir.resolve(c.id + ".bin"));
        for (int cut = 1; cut < 30; cut++) {
            Files.write(dir.resolve(c.id + ".bin"), java.util.Arrays.copyOf(whole, whole.length - cut));
            assertEquals(1, j.read(c.id, t -> null).globals().size(), "cut by " + cut);
        }
    }

    /** An edited block entity goes back to its data before the first edit, and only from what the last one left. */
    @Test
    void anEditedBlockEntityIsKeptAsTheLastEditLeftIt(@TempDir Path dir) throws IOException {
        var at = net.minecraft.core.BlockPos.ZERO;
        net.minecraft.nbt.CompoundTag[] tags = new net.minecraft.nbt.CompoundTag[3];
        for (int i = 0; i < 3; i++) (tags[i] = new net.minecraft.nbt.CompoundTag()).putInt("n", i);
        Journal j = new Journal(dir);
        Journal.Change c = j.begin("gm", "command", null);
        c.afterEdit("minecraft:overworld", at, tags[2]);
        c.beforeEdit("minecraft:overworld", at, tags[0]);
        c.afterEdit("minecraft:overworld", at, tags[1]);
        c.beforeEdit("minecraft:overworld", at, tags[1]);
        c.afterEdit("minecraft:overworld", at, tags[2]);
        c.release();
        var edits = j.read(c.id, t -> null).blockEntities();
        assertEquals(1, edits.size());
        assertEquals(tags[0], edits.get(0).before());
        assertEquals(tags[2], edits.get(0).after());
    }

    /** A disk that refuses the index for a while: nothing of it is lost once it takes writes again. */
    @Test
    void indexLinesTheDiskRefusedAreWrittenLater(@TempDir Path dir) throws IOException {
        Journal j = new Journal(dir);
        Files.createDirectories(dir.resolve("index.jsonl"));
        for (int i = 0; i < 2; i++) {
            Journal.Change c = j.begin("gm", "command", null);
            c.global("time", "1", List.of("time set 0"));
            c.release();
        }
        j.undone(1, 2);
        j.written();
        Files.delete(dir.resolve("index.jsonl"));
        j.written();
        Journal after = new Journal(dir);
        assertEquals(2, after.list(10).size());
        assertEquals(2, after.describe(1).get("undone_by").getAsLong());
        assertEquals(1, after.read(2, t -> null).globals().size());
    }

    /** The same while one long change records: its line is there before a crash, though nothing else was written to the index. */
    @Test
    void aRefusedLineComesBeforeTheNextRecords(@TempDir Path dir) throws IOException {
        Journal j = new Journal(dir);
        Files.createDirectories(dir.resolve("index.jsonl"));
        Journal.Change c = j.begin("gm", "build", null);
        c.global("time", "1", List.of("time set 0"));
        j.flush();
        j.written();
        Files.delete(dir.resolve("index.jsonl"));
        c.global("time", "2", List.of("time set 1"));
        j.flush();
        Journal after = new Journal(dir);
        assertNotNull(after.describe(c.id), "its file went with the crash");
        assertEquals(2, after.read(c.id, t -> null).globals().size());
    }

    /** A record a crash cut goes at the next start: what is written after it then is read, and all before it stays. */
    @Test
    void whatIsWrittenAfterACutIsRead(@TempDir Path dir) throws IOException {
        Journal j = new Journal(dir);
        Journal.Change c = j.begin("gm", "build", null);
        c.global("time", "1", List.of("time set 0"));
        j.flush();
        j.written();
        Path file = dir.resolve(c.id + ".bin");
        long whole = Files.size(file);
        c.global("time", "2", List.of("time set 1"));
        j.flush();
        j.written();
        byte[] all = Files.readAllBytes(file);
        // Inside the second record, its text half there.
        Files.write(file, java.util.Arrays.copyOf(all, all.length - 3));
        Journal after = new Journal(dir);
        assertEquals(whole, Files.size(file), "back to its last whole record");
        var more = new JournalFiles.Writer();
        more.global("weather", "rain", List.of("weather clear"));
        Files.write(file, more.take(), StandardOpenOption.APPEND);
        assertEquals(List.of("time", "weather"), after.read(c.id, t -> null).globals().stream().map(JournalFiles.Global::kind).toList());
    }

    /** A disk that is full at the start: the index is read all the same, and the next lines are whole. */
    @Test
    void anIndexThatCannotBeRewrittenIsRead(@TempDir Path dir) throws IOException {
        Journal j = new Journal(dir);
        for (int i = 0; i < 2; i++) {
            Journal.Change c = j.begin("gm", "file", null);
            c.keep();
            c.release();
        }
        j.undone(1, 2);
        j.written();
        Files.writeString(dir.resolve("index.jsonl"), "{\"id\":3,\"agent\":\"g", StandardOpenOption.APPEND);
        // A dropped change's file that could not be deleted: its id is not given out again, or the new change would hold it too.
        Files.writeString(dir.resolve("9.bin"), "x");
        java.io.File folder = dir.toFile();
        org.junit.jupiter.api.Assumptions.assumeTrue(folder.setWritable(false) && !Files.isWritable(dir), "root writes anywhere");
        Journal full;
        try {
            full = new Journal(dir);
            assertEquals(2, full.list(10).size());
        } finally {
            folder.setWritable(true);
        }
        Journal.Change c = full.begin("gm", "file", null);
        c.keep();
        c.release();
        full.written();
        assertEquals(10, c.id);
        assertEquals(3, new Journal(dir).list(10).size());
    }

    /** Lines that are no entries (a hand's edit) are left out; the server starts. */
    @Test
    void whatIsNoEntryIsLeftOut(@TempDir Path dir) throws IOException {
        Journal j = new Journal(dir);
        Journal.Change c = j.begin("gm", "file", null);
        c.keep();
        c.release();
        j.written();
        Files.writeString(dir.resolve("index.jsonl"), "{}\n{\"id\":7}\n[]\n{\"id\":8,\"time\":1,\"named\":{\"nobody\":1}}\n", StandardOpenOption.APPEND);
        Files.writeString(dir.resolve("index.json"), "[]");
        Journal after = new Journal(dir);
        assertEquals(1, after.list(10).size());
        after.written();
        assertFalse(Files.readString(dir.resolve("index.jsonl")).lines().reduce((a, b) -> b).orElseThrow().contains("named"), "and it is taken off the list");
        assertFalse(Files.exists(dir.resolve("index.json")), "the index of earlier versions goes");
    }

    /** The index is appended to; of a change written many times one line is left when it is opened, of a dropped one none. */
    @Test
    void theIndexKeepsOneLineForEachChange(@TempDir Path dir) throws IOException {
        Journal j = new Journal(dir);
        for (int i = 0; i < 3; i++) {
            Journal.Change c = j.begin("gm", "file", null);
            c.keep();
            c.release();
        }
        j.undone(1, 3);
        Journal.Change nothing = j.begin("gm", "command", null);
        nothing.release();
        j.written();
        assertEquals(4, Files.readAllLines(dir.resolve("index.jsonl")).size(), "three ends and one undo; a call that wrote nothing leaves nothing");
        Journal after = new Journal(dir);
        assertEquals(3, Files.readAllLines(dir.resolve("index.jsonl")).size());
        assertEquals(3, after.describe(1).get("undone_by").getAsLong());
        assertNull(after.describe(nothing.id));
        assertTrue(after.read(2, t -> null).empty(), "kept without a record: it has no file, and holds nothing");
        assertFalse(Files.exists(dir.resolve("2.bin")));
    }

    /** A disk that takes no records: said in the change's entry, though it had ended by then. */
    @Test
    void aFileThatCannotBeWrittenIsSaid(@TempDir Path dir) throws IOException {
        Journal j = new Journal(dir);
        Journal.Change c = j.begin("gm", "command", null);
        Files.createDirectories(dir.resolve(c.id + ".bin"));
        c.global("time", "1", List.of("time set 0"));
        c.release();
        j.written();
        assertEquals("failed", c.partial());
        JsonObject meta = j.describe(c.id);
        assertTrue(meta.has("failed") && meta.get("undo").getAsString().equals("partial"), meta.toString());
        assertEquals(1, j.pressure().get("partial").getAsLong());
        assertTrue(Files.readString(dir.resolve("index.jsonl")).stripTrailing().lines().reduce((a, b) -> b).orElseThrow().contains("failed"),
                "written() waits for that line too");
    }
}
