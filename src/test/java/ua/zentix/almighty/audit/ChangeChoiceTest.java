package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which changes a {@code select} means, by the journal's index: whose, on whom, by what, when and near where. */
class ChangeChoiceTest {
    private static final long NOW = 10_000_000;
    private static final UUID PETYA = new UUID(0, 1), OLYA = new UUID(0, 2), GONE = new UUID(0, 3);

    private static ChangeChoice choice(String select, String dim) throws RpcException {
        return ChangeChoice.of(new Args(JsonParser.parseString(select).getAsJsonObject()), dim, NOW, id -> id.equals(PETYA) ? "Petya" : id.equals(OLYA) ? "Olya" : null);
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
        assertTrue(choice("{\"where\":{\"for\":\"" + GONE + "\"}}", null).may(change("build", GONE, 1)), "one whose name is forgotten goes by id");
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
        given.add("spots", JsonParser.parseString("[{\"dim\":\"minecraft:overworld\",\"at\":[" + new BlockPos(5, 64, 5).asLong() + "]}]"));
        assertTrue(box.may(given));
        assertFalse(choice("{\"from\":[0,65,0],\"to\":[10,80,10]}", "minecraft:overworld").may(given), "below it, though in its chunk");
        assertTrue(choice("{\"dimension\":\"minecraft:overworld\"}", "minecraft:overworld").may(given), "anywhere in it");
        assertFalse(box.may(rule), "a file or a setting is at no place");
        rule.addProperty("open", true);
        assertTrue(box.may(rule));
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
