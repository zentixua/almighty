package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which changes a {@code select} means, by the journal's index: whose, on whom, by what, when and near where. */
class ChangeChoiceTest {
    private static final long NOW = 10_000_000;
    private static final UUID PETYA = new UUID(0, 1), OLYA = new UUID(0, 2), OLD_PETYA = new UUID(0, 3);
    private static final String OVERWORLD = "minecraft:overworld";

    /** Petya is the one who plays under that name now; another had it before. */
    private static ChangeChoice choice(String select, String dim) throws RpcException {
        return ChangeChoice.of(new Args(JsonParser.parseString(select).getAsJsonObject()), dim, NOW, text -> switch (text) {
            case "Petya" -> PETYA;
            case "Olya" -> OLYA;
            default -> {
                try {
                    yield UUID.fromString(text);
                } catch (IllegalArgumentException e) {
                    throw RpcException.notFound("No player " + text);
                }
            }
        });
    }

    private static JsonObject change(String method, UUID who, long secondsAgo) {
        JsonObject o = new JsonObject();
        o.addProperty("id", 7);
        o.addProperty("agent", "gm");
        o.addProperty("method", method);
        if (who != null) o.addProperty("requester", who.toString());
        o.addProperty("time", NOW - 1000 * secondsAgo);
        return o;
    }

    @Test
    void byWhomItWasMadeForAndWhomItChanged() throws RpcException {
        ChangeChoice petya = choice("{\"where\":{\"for\":\"Petya\"}}", null);
        assertTrue(petya.may(change("build", PETYA, 1)));
        assertFalse(petya.may(change("build", OLYA, 1)));
        assertFalse(petya.may(change("build", null, 1)), "nobody asked for it");
        assertTrue(choice("{\"where\":{\"for\":{\"exists\":false}}}", null).may(change("build", null, 1)));
        JsonObject given = change("command", PETYA, 1);
        given.add("players", JsonParser.parseString("[\"" + OLYA + "\"]"));
        assertTrue(choice("{\"where\":{\"players\":{\"contains\":\"Olya\"}}}", null).may(given));
        assertFalse(choice("{\"where\":{\"players\":{\"contains\":\"Petya\"}}}", null).may(given));
    }

    /** A rule's or pack's fires are of its kind, and of its name. */
    @Test
    void byWhatMadeIt() throws RpcException {
        assertTrue(choice("{\"where\":{\"kind\":\"rule\",\"name\":\"guard\"}}", null).may(change("rule guard", null, 1)));
        assertFalse(choice("{\"where\":{\"kind\":\"rule\",\"name\":\"other\"}}", null).may(change("rule guard", null, 1)));
        assertFalse(choice("{\"where\":{\"kind\":\"rule\"}}", null).may(change("build", null, 1)));
    }

    @Test
    void fromATimeToATime() throws RpcException {
        ChangeChoice c = choice("{\"since\":3600,\"until\":600}", null);
        assertTrue(c.may(change("build", null, 3600)));
        assertTrue(c.may(change("build", null, 601)));
        assertFalse(c.may(change("build", null, 600)), "until is not in it");
        assertFalse(c.may(change("build", null, 3601)));
        assertTrue(choice("{\"until\":600}", null).may(change("build", null, 99_000)), "whatever was before");
        assertThrows(RpcException.class, () -> choice("{\"since\":60,\"until\":60}", null));
    }

    /** The index tells chunks and places; one that has not said where it was stays in until its records are read. */
    @Test
    void nearAPlace() throws RpcException {
        ChangeChoice box = choice("{\"from\":[10,80,10],\"to\":[0,60,0]}", "minecraft:overworld");
        JsonObject built = change("build", null, 1), given = change("command", null, 1), rule = change("rule x", null, 1);
        built.add("area", JsonParser.parseString("[{\"dim\":\"minecraft:overworld\",\"chunks\":[" + Mc.chunkKey(0, 0) + "]}]"));
        assertTrue(box.may(built));
        assertFalse(choice("{\"from\":[10,80,10],\"to\":[0,60,0]}", "minecraft:the_nether").may(built), "another dimension");
        assertFalse(choice("{\"from\":[40,80,10],\"to\":[50,60,0]}", "minecraft:overworld").may(built), "another chunk");
        given.add("acted", JsonParser.parseString("[{\"dim\":\"minecraft:overworld\",\"chunks\":[" + Mc.chunkKey(0, 0) + "]}]"));
        assertTrue(box.may(given));
        assertFalse(box.is(given, () -> acted(new BlockPos(5, 90, 5))), "above it, though in its chunk");
        assertTrue(box.is(given, () -> acted(new BlockPos(5, 90, 5), new BlockPos(5, 64, 5))));
        assertTrue(choice("{\"dimension\":\"minecraft:overworld\"}", OVERWORLD).is(given, () -> {
            throw new java.io.IOException("the index is enough");
        }), "anywhere in it");
        assertFalse(box.may(rule), "a file or a setting is at no place");
        rule.addProperty("open", true);
        assertTrue(box.may(rule));
    }

    private static JournalFiles.Records records(List<CompoundTag> players, BlockPos... acted) {
        JournalFiles.Records none = JournalFiles.Records.NONE;
        return new JournalFiles.Records(none.dims(), none.dim(), none.pos(), none.before(), none.after(), none.tag(), 0, players, none.entities(), none.missing(),
                none.contents(), none.blockEntities(), none.globals(), none.rules(), java.util.Arrays.stream(acted).map(p -> new JournalFiles.At(OVERWORLD, p.asLong())).toList());
    }

    private static JournalFiles.Records acted(BlockPos... at) {
        return records(List.of(), at);
    }

    /** Two people who had one name, one after the other: what was done for or to one is never the other's. */
    @Test
    void twoOfOneNameAreTwo() throws RpcException {
        JsonObject to = change("command", null, 1);
        to.add("players", JsonParser.parseString("[\"" + OLD_PETYA + "\"]"));
        ChangeChoice petya = choice("{\"where\":{\"any\":[{\"for\":\"Petya\"},{\"players\":{\"contains\":\"Petya\"}}]}}", null);
        assertTrue(petya.may(change("build", PETYA, 1)));
        assertFalse(petya.may(change("build", OLD_PETYA, 1)), "made for the one before");
        assertFalse(petya.may(to), "done to the one before");
        ChangeChoice old = choice("{\"where\":{\"any\":[{\"for\":\"" + OLD_PETYA + "\"},{\"players\":{\"contains\":\"" + OLD_PETYA + "\"}}]}}", null);
        assertTrue(old.may(change("build", OLD_PETYA, 1)) && old.may(to), "who goes by a UUID");
        assertThrows(RpcException.class, () -> choice("{\"where\":{\"for\":\"Nobody\"}}", null), "nobody of the name is an error, not nothing found");
        assertThrows(RpcException.class, () -> choice("{\"where\":{\"players\":{\"ne\":\"Petya\"}}}", null), "a list is never one name: it would mean every change");
    }

    /** A change a crash cut names neither its place nor those it did something to in the index: its records say both. */
    @Test
    void aCrashCutsNoChangeOut(@TempDir Path dir) throws Exception {
        Journal before = new Journal(dir);
        Journal.Change here = before.begin("gm", "command", PETYA, "agent:gm"), there = before.begin("gm", "command", PETYA, "agent:gm");
        for (Journal.Change c : List.of(here, there)) {
            c.acted(OVERWORLD, new BlockPos(c == here ? 5 : 500, 64, 5));
            c.global("time", "1", List.of("time set 0"));
        }
        before.flush();
        before.written();
        Journal after = new Journal(dir);
        ChangeChoice.Chosen arena = choice("{\"from\":[0,60,0],\"to\":[10,80,10],\"where\":{\"for\":\"Petya\"}}", OVERWORLD).in(after, e -> true, t -> null);
        assertEquals(List.of(here.id), arena.changes().stream().map(e -> e.get("id").getAsLong()).toList());
        assertEquals(List.of(), arena.undecided());
        assertEquals(0, choice("{\"where\":{\"for\":\"Olya\"}}", null).in(after, e -> true, t -> null).changes().size(), "whom it was for the index says");

        JsonObject cut = change("command", null, 1);
        cut.addProperty("interrupted", true);
        CompoundTag petya = new CompoundTag();
        petya.putString("player", PETYA.toString());
        ChangeChoice toPetya = choice("{\"where\":{\"players\":{\"contains\":\"Petya\"}}}", null), toOlya = choice("{\"where\":{\"players\":{\"contains\":\"Olya\"}}}", null);
        assertTrue(toPetya.may(cut) && toOlya.may(cut), "the index cannot tell");
        assertTrue(toPetya.is(cut.deepCopy(), () -> records(List.of(petya))));
        assertFalse(toOlya.is(cut.deepCopy(), () -> records(List.of(petya))));
        assertNull(toPetya.is(cut.deepCopy(), () -> {
            throw new java.io.IOException("gone");
        }), "one nobody can read is said to be so");
        assertTrue(ChangeChoice.ALL.is(cut, () -> {
            throw new java.io.IOException("not asked");
        }), "all is all");
    }

    /** However many places a change did something at, each counts; between them, in a chunk of theirs, it did nothing. */
    @Test
    void theLastOfManyPlacesCounts(@TempDir Path dir) throws Exception {
        Journal journal = new Journal(dir);
        Journal.Change c = journal.begin("gm", "command", null, "agent:gm");
        for (int i = 0; i < 1000; i++) c.acted(OVERWORLD, new BlockPos(i * 16, 64, 0));
        c.global("time", "1", List.of("time set 0"));
        c.release();
        journal.written();
        for (int i : new int[] {0, 255, 256, 999}) {
            int x = i * 16;
            assertEquals(1, choice("{\"from\":[" + x + ",64,0],\"to\":[" + x + ",64,0]}", OVERWORLD).in(journal, e -> true, t -> null).changes().size(), "place " + i);
            assertEquals(0, choice("{\"from\":[" + (x + 1) + ",64,0],\"to\":[" + (x + 9) + ",64,9]}", OVERWORLD).in(journal, e -> true, t -> null).changes().size(), "beside " + i);
        }
    }

    /** Summoned before the journal kept where, or with records missing: named apart, neither taken nor passed over in silence. */
    @Test
    void whatNobodyCanTellIsNamed() throws RpcException {
        ChangeChoice box = choice("{\"from\":[0,60,0],\"to\":[10,80,10]}", OVERWORLD);
        JsonObject old = change("command", null, 1), full = change("build", null, 1);
        old.addProperty("entities", 1);
        full.addProperty("truncated", true);
        for (JsonObject e : List.of(old, full)) {
            assertTrue(box.may(e));
            assertNull(box.is(e, () -> acted()), e.toString());
        }
    }

    @Test
    void whatIsNoWordIsRefused() {
        for (String s : new String[] {"{\"kind\":\"build\"}", "{\"where\":{\"colour\":\"red\"}}", "{\"from\":[1,2,3]}", "{\"since\":0}"}) {
            assertThrows(RpcException.class, () -> choice(s, "minecraft:overworld"), s);
        }
    }

    /** A journal longer than one piece is read whole, newest first, each change once. */
    @Test
    void aLongJournalIsReadInPieces(@TempDir Path dir) {
        Journal journal = new Journal(dir, 1 << 20, 1 << 30);
        for (int i = 0; i < 2500; i++) journal.begin("gm", "build", null, "agent:gm");
        List<Long> ids = journal.search(e -> e.get("id").getAsLong() % 2 == 0).stream().map(e -> e.get("id").getAsLong()).toList();
        assertEquals(1250, ids.size());
        assertEquals(ids.stream().distinct().sorted(Comparator.reverseOrder()).toList(), ids);
        journal.stop();
    }
}
