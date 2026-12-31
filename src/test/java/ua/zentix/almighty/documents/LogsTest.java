package ua.zentix.almighty.documents;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** file: "logs/ the server's log and the audit (logs/almighty/), read-only: search it, read its parts". */
class LogsTest {
    @TempDir
    Path root;
    private Path dir;
    /** Which of {@code audit} and {@code logs} the caller holds. */
    private Set<String> held = Set.of("audit", "logs");
    private FileTree tree;

    private static final FileAccess.Who WHO = new FileAccess.Who(false, "host", "gm", null, false);

    @BeforeEach
    void logs() throws Exception {
        dir = Files.createDirectories(root.resolve("logs/almighty")).getParent();
        tree = new FileTree(root.resolve("config"), root, "world").maxFiles(() -> 100).logs(new Logs(dir, (a, audit) -> {
            String node = audit ? "audit" : "logs";
            if (!held.contains(node)) throw new RpcException(403, "policy", node);
        }));
        put("latest.log", "one Refused\ntwo\nthree refused raid\n", 3);
        put("almighty/audit-2026-12-31.jsonl", "{\"n\":1,\"outcome\":\"policy\"}\n", 2);
        Path old = dir.resolve("2026-12-30-1.log.gz");
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(old))) {
            out.write("old refused raid\nold end\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        Files.setLastModifiedTime(old, FileTime.fromMillis(1_000));
    }

    private void put(String name, String text, int age) throws Exception {
        Files.writeString(dir.resolve(name), text);
        Files.setLastModifiedTime(dir.resolve(name), FileTime.fromMillis(age * 1_000_000L));
    }

    private JsonObject call(String json) throws RpcException {
        try {
            return tree.call(new Args(JsonParser.parseString(json.replace('\'', '"')).getAsJsonObject(), Caller.INTERNAL), WHO).join().getAsJsonObject();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RpcException r) throw r;
            throw e;
        }
    }

    private int refused(String json) {
        return assertThrows(RpcException.class, () -> call(json)).status();
    }

    @Test
    void aLongLogIsReadFromItsEndAndInWholeLines() throws Exception {
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < 20_000; i++) all.append("строка ").append(i).append('\n');
        put("latest.log", all.toString(), 3);
        JsonObject end = call("{'action':'read','path':'logs/latest.log'}");
        assertTrue(end.get("text").getAsString().startsWith("строка ") && end.get("text").getAsString().endsWith("19999\n") && end.has("end"));
        // What was added since is read from where the last answer stopped.
        Files.writeString(dir.resolve("latest.log"), "new\n", java.nio.file.StandardOpenOption.APPEND);
        assertEquals("new\n", call("{'action':'read','path':'logs/latest.log','offset':" + end.get("next_offset") + "}").get("text").getAsString());
        StringBuilder read = new StringBuilder();
        for (JsonObject part = call("{'action':'read','path':'logs/latest.log','offset':0}"); ;
                part = call("{'action':'read','path':'logs/latest.log','offset':" + part.get("next_offset") + "}")) {
            assertTrue(part.get("text").getAsString().endsWith("\n"));
            read.append(part.get("text").getAsString());
            if (part.has("end")) break;
        }
        assertEquals(all + "new\n", read.toString());
        assertEquals(400, refused("{'action':'read','path':'logs/latest.log','offset':99999999}"));
    }

    /** One line longer than a part is cut between characters, whatever their length. */
    @Test
    void aLineLongerThanAPartLosesNoCharacter() throws Exception {
        String line = "x" + "\u0436\u20ac\ud83d\ude00".repeat(20_000);
        put("latest.log", line, 3);
        StringBuilder read = new StringBuilder();
        long at = 0;
        for (int i = 0; i < 40; i++) {
            JsonObject part = call("{'action':'read','path':'logs/latest.log','offset':" + at + "}");
            read.append(part.get("text").getAsString());
            at = part.get("next_offset").getAsLong();
            if (part.has("end")) break;
        }
        assertEquals(line, read.toString());
    }

    /** What a model's client gets of a part ({@code ResultBudget}) is all of it: the next offset passes over nothing. */
    @Test
    void aPartReachesTheModelWhole() throws Exception {
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < 5_000; i++) all.append("{\"n\":").append(i).append(",\"params\":\"a \\\"quoted\\\" word\"}\n");
        put("latest.log", all.toString(), 3);
        for (String offset : new String[] {"", ",'offset':0", ",'offset':1000"}) {
            JsonObject part = call("{'action':'read','path':'logs/latest.log'" + offset + "}");
            assertTrue(ua.zentix.almighty.bridge.Bridge.GSON.toJson(part).length() <= ua.zentix.almighty.mcp.ResultBudget.budget("file"), offset);
            assertEquals(part.get("next_offset").getAsLong() - part.get("offset").getAsLong(), part.get("text").getAsString().length());
        }
    }

    @Test
    void theEndOfOneLongLineIsNotEmpty() throws Exception {
        put("latest.log", "start\n" + "y".repeat(20_000) + "\n", 3);
        assertTrue(call("{'action':'read','path':'logs/latest.log'}").get("text").getAsString().startsWith("yyy"));
        put("latest.log", "xx" + "\u20ac".repeat(9_000), 3);
        assertTrue(call("{'action':'read','path':'logs/latest.log'}").get("text").getAsString().startsWith("\u20ac"));
    }

    /** A packed log cut short by a full disk is named; the others are searched. */
    @Test
    void aBrokenLogBreaksNoSearch() throws Exception {
        put("2026-12-29-1.log.gz", "", 2);
        JsonObject found = call("{'action':'search','path':'logs/','query':'refused raid'}");
        assertEquals(2, found.getAsJsonArray("files").size(), found.toString());
        assertTrue(found.get("unread").getAsString().contains("2026-12-29-1"), found.toString());
    }

    @Test
    void aSearchNamesTheLineItsFileAndWhereToReadOn() throws Exception {
        JsonObject found = call("{'action':'search','path':'logs/','query':'refused RAID'}");
        assertEquals(2, found.getAsJsonArray("files").size(), found.toString());
        JsonObject newest = found.getAsJsonArray("files").get(0).getAsJsonObject(), packed = found.getAsJsonArray("files").get(1).getAsJsonObject();
        assertEquals("three refused raid", newest.get("line").getAsString());
        assertEquals("three refused raid\n", call("{'action':'read','path':'logs/latest.log','offset':" + newest.get("offset") + "}").get("text").getAsString());
        assertEquals("logs/2026-12-30-1.log.gz", packed.get("path").getAsString());
        assertEquals("old refused raid\nold end\n", call("{'action':'read','path':'logs/2026-12-30-1.log.gz'}").get("text").getAsString());
        assertFalse(call("{'action':'search','query':'refused'}").toString().contains("logs/"), "a search of the whole tree does not read them");
    }

    @Test
    void theAuditAndTheServersLogAreTwoRights() throws Exception {
        held = Set.of("audit");
        String list = call("{'action':'list','path':'logs'}").toString();
        assertTrue(list.contains("audit-2026-12-31") && !list.contains("latest.log"), list);
        assertTrue(call("{'action':'read','path':'logs/almighty/audit-2026-12-31.jsonl'}").get("text").getAsString().contains("policy"));
        assertFalse(call("{'action':'search','path':'logs/','query':'refused'}").toString().contains("latest"));
        assertEquals(403, refused("{'action':'read','path':'logs/latest.log'}"));
        assertEquals(403, refused("{'action':'search','path':'logs/latest.log','query':'refused'}"));
        held = Set.of("logs");
        assertFalse(call("{'action':'list','path':'logs/'}").toString().contains("audit-"));
        assertEquals(403, refused("{'action':'read','path':'logs/almighty/audit-2026-12-31.jsonl'}"));
        assertEquals(403, refused("{'action':'list','path':'logs/almighty/'}"));
        held = Set.of();
        assertEquals(403, refused("{'action':'list','path':'logs/'}"));
    }

    @Test
    void nothingIsWrittenNorReadOutsideTheFolder() throws Exception {
        for (String action : new String[] {"write", "append", "undo", "purge", "history"}) {
            assertEquals(403, refused("{'action':'" + action + "','path':'logs/latest.log','text':'x'}"), action);
        }
        assertEquals(400, refused("{'action':'read','path':'logs/../config/token'}"));
        Files.writeString(root.resolve("token"), "secret");
        try {
            Files.createSymbolicLink(dir.resolve("link.log"), root.resolve("token"));
        } catch (java.io.IOException | UnsupportedOperationException e) {
            return;   // no links here
        }
        assertEquals(404, refused("{'action':'read','path':'logs/link.log'}"));
        tree.hide((who, path) -> path.equals("logs/latest.log"));
        assertEquals(404, refused("{'action':'read','path':'logs/latest.log'}"));
        assertFalse(call("{'action':'search','path':'logs/','query':'refused'}").toString().contains("latest"));
    }
}
