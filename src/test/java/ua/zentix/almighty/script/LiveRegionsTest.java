package ua.zentix.almighty.script;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A script may not write the running world's region files, whatever way it takes; a copy of a world is a plain file. */
class LiveRegionsTest {
    private static final byte[] KEPT = {1, 2, 3};
    @TempDir
    Path dir;

    @BeforeEach
    void worlds() throws Exception {
        for (String world : new String[] {"live", "copy"}) {
            for (String folder : new String[] {"region", "DIM-1/region", "dimensions/a/b/entities"}) {
                Path file = dir.resolve(world).resolve(folder).resolve("r.0.0.mca");
                Files.createDirectories(file.getParent());
                Files.write(file, KEPT);
            }
        }
        LiveRegions.world(dir.resolve("live"));
    }

    private Scripts.Result run(String world, String code) throws Exception {
        try (Scripts.Compiled script = Scripts.compile("test", "import java.nio.file.*\nimport java.nio.channels.*\n" + code, 0, true)) {
            return Scripts.run(script, Map.of("w", dir.resolve(world), "dir", dir.toFile()), 0, new Scripts.Output());
        }
    }

    @Test
    void writingIsJudgedByThePlace() throws Exception {
        for (String code : new String[] {
                "new File(w.toFile(), 'region/r.0.0.mca').bytes = [9] as byte[]",
                "new File(w.toFile(), 'region/r.0.0.mca') << 'x'",
                "w.resolve('DIM-1/region/r.0.0.mca').toFile().text = 'x'",
                "w.resolve('region/r.0.0.mca').toFile().withOutputStream { it.write(9) }",
                "w.resolve('region/../region/r.0.0.mca').toFile().write('x')",
                "Files.write(w.resolve('dimensions/a/b/entities/r.0.0.mca'), [9] as byte[])",
                "Files.writeString(w.resolve('region/r.7.7.mca'), 'x')",
                "Files.copy(dir.toPath().resolve('copy/DIM-1/region/r.0.0.mca'), w.resolve('region/r.0.0.mca'), StandardCopyOption.REPLACE_EXISTING)",
                "new FileOutputStream(\"${w}/region/r.0.0.mca\").withCloseable { it.write(9) }",
                "new RandomAccessFile(w.resolve('region/r.0.0.mca').toFile(), 'rw').withCloseable { it.write(9) }",
                "FileChannel.open(w.resolve('region/r.0.0.mca'), StandardOpenOption.WRITE).close()",
                "new File(w.toFile(), 'region/r.0.0.mca').with { write('x') }",
                "new File(w.toFile(), 'region/r.0.0.mca').with { withOutputStream { it.write(9) } }",
                "new FileOutputStream(\"${w}/region/r.0.0.mca\" as String).withCloseable { it.write(9) }",
                "Files.newByteChannel(w.resolve('region/r.0.0.mca'), [StandardOpenOption.WRITE] as Set).close()",
                "org.apache.commons.io.FileUtils.copyFile(new File(dir, 'copy/DIM-1/region/r.0.0.mca'), new File(w.toFile(), 'region/r.0.0.mca'))",
                "org.apache.commons.io.FileUtils.copyDirectory(new File(dir, 'copy/DIM-1'), w.toFile())",
                "com.google.common.io.Files.write([9] as byte[], new File(w.toFile(), 'region/r.0.0.mca'))",
                "new File(w.toFile(), 'DIM-1').deleteDir()", "w.toFile().deleteDir()",
                "new File(w.toFile(), 'region/r.0.0.mca').delete()"}) {
            Scripts.Result refused = run("live", code);
            assertFalse(refused.ok(), code);
            assertTrue(refused.message().contains("running world") && refused.message().contains("build"), code + " → " + refused.message());
            assertArrayEquals(KEPT, Files.readAllBytes(dir.resolve("live/region/r.0.0.mca")), code);
            assertArrayEquals(KEPT, Files.readAllBytes(dir.resolve("live/DIM-1/region/r.0.0.mca")), code);
            Scripts.Result copy = run("copy", code);
            assertTrue(copy.ok(), code + " → " + copy.message());
            worlds();
        }
        assertFalse(Files.exists(dir.resolve("live/region/r.7.7.mca")));
    }

    /** Reading harms no save, in the running world either; nor does writing beside its regions or a text that names one. */
    @Test
    void theRestIsFree() throws Exception {
        for (String code : new String[] {
                "w.resolve('region/r.0.0.mca').toFile().bytes.length == 3", "new File(w.toFile(), 'region/r.0.0.mca').length() == 3",
                "Files.list(w.resolve('region')).withCloseable { it.count() } == 1", "Files.size(w.resolve('region/r.0.0.mca')) == 3",
                "new RandomAccessFile(w.resolve('region/r.0.0.mca').toFile(), 'r').withCloseable { it.length() } == 3",
                "FileChannel.open(w.resolve('region/r.0.0.mca'), StandardOpenOption.READ).withCloseable { it.size() } == 3",
                "Files.copy(w.resolve('region/r.0.0.mca'), dir.toPath().resolve('out.mca')); Files.delete(dir.toPath().resolve('out.mca')); true",
                "def t = new File(w.toFile(), 'datapacks/p/data/minecraft/loot_table/entities/zombie.json'); t.parentFile.mkdirs(); t.text = '{}'; t.delete()",
                "new File(w.toFile(), 'datapacks/p').deleteDir()", "Files.createDirectories(w.resolve('region')) != null",
                "org.apache.commons.io.FileUtils.copyDirectory(new File(w.toFile(), 'region'), new File(dir, 'kept')); new File(dir, 'kept').deleteDir()",
                "w.resolve('notes.txt').toFile().text = 'region/r.0.0.mca'; w.resolve('notes.txt').toFile().text.size() == 16"}) {
            for (String world : new String[] {"live", "copy"}) {
                Scripts.Result r = run(world, code);
                assertTrue(r.ok() && Boolean.TRUE.equals(r.value()), world + ": " + code + " → " + r.message());
            }
        }
    }

    /** The server's folder may be reached through a link: the place counts, not its spelling. */
    @Test
    void aLinkIsFollowed() throws Exception {
        Files.createSymbolicLink(dir.resolve("link"), dir.resolve("live"));
        assertFalse(run("link", "w.resolve('region/r.0.0.mca').toFile().text = 'x'").ok());
        assertFalse(run("link", "w.resolve('region/r.9.9.mca').toFile().text = 'x'").ok());
        LiveRegions.world(dir.resolve("link"));
        assertFalse(run("live", "w.resolve('region/r.0.0.mca').toFile().text = 'x'").ok());
    }
}
