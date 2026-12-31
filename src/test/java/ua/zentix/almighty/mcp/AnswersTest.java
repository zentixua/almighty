package ua.zentix.almighty.mcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.FileAccess;
import ua.zentix.almighty.documents.FileTree;
import ua.zentix.almighty.policy.Gate.Actor;
import ua.zentix.almighty.policy.Policies;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A cut answer's own promise ("reads the whole answer, for 15 minutes"): whole, in parts, for whoever got it and only while
 * they act for the people it was made for; and it never fills the server's memory.
 */
class AnswersTest {
    private static final Agents AGENTS = Agents.of(Map.of("gm", "g".repeat(32), "other", "o".repeat(32)));
    private static final Actor ANN = new Actor(new UUID(0, 1), "Ann"), BOB = new Actor(new UUID(0, 2), "Bob");

    private final AtomicLong clock = new AtomicLong();
    private final Answers answers = new Answers(clock::get);

    private static Caller caller(String agent, String mind, Actor... acts) {
        return new Caller(AGENTS.get(agent), "test", null, mind, null, acts.length == 0 ? null : List.of(acts));
    }

    private String keep(Caller by, String json) {
        return answers.keep(by, Policies.CHANGES.get(), json);
    }

    private int refused(Caller by, String path) {
        return assertThrows(RpcException.class, () -> answers.read(by, path)).status();
    }

    @Test
    void onlyWhoGotItReadsItAndForAWhile() throws Exception {
        String path = keep(caller("gm", null), "{}");
        assertEquals("{}", answers.read(caller("gm", null), path));
        assertEquals(404, refused(caller("other", null), path), "as if there were none");
        assertEquals(404, refused(caller("gm", "raid"), path), "a mind is somebody else than its agent");
        clock.addAndGet(Answers.KEEP_MS);
        assertEquals(404, refused(caller("gm", null), path));
    }

    /** The answer was decided by the rights of the people the call acted for: it is read for all or some of them, never for others or nobody. */
    @Test
    void itIsReadForThePeopleItWasMadeFor() throws Exception {
        String anns = keep(caller("gm", "raid", ANN), "ann"), both = keep(caller("gm", "raid", ANN, BOB), "both");
        assertEquals("ann", answers.read(caller("gm", "raid", ANN), anns));
        assertEquals("both", answers.read(caller("gm", "raid", BOB), both));
        for (Caller by : List.of(caller("gm", "raid", BOB), caller("gm", "raid", ANN, BOB), caller("gm", "raid", Actor.FLOOR), caller("gm", "raid"),
                caller("gm", "raid", new Actor(new UUID(0, 1), "Ann", null, Set.of("web"))))) {
            assertEquals(403, refused(by, anns), by.toString());
        }
        String nobodys = keep(caller("gm", "raid"), "nobody");
        assertEquals(403, refused(caller("gm", "raid", BOB), nobodys));
    }

    /** What an agent got with a person's ticket its script reads for the same person, and the other way round. */
    @Test
    void anAgentAndItsScriptReadEachOthers() throws Exception {
        Caller ticket = new Caller(AGENTS.get("gm"), "test", ANN.person()), script = caller("gm", null, ANN);
        assertEquals("a", answers.read(script, keep(ticket, "a")));
        assertEquals("b", answers.read(ticket, keep(script, "b")));
        assertEquals(403, refused(new Caller(AGENTS.get("gm"), "test", BOB.person()), keep(ticket, "c")));
    }

    /** What a right once showed is not shown when the right may be gone: a changed policy or role lets every kept answer go. */
    @Test
    void anAnswerGoesWhenRightsChange() {
        String path = keep(caller("gm", "raid", ANN), "{}");
        long before = Policies.CHANGES.getAndIncrement();
        assertEquals(404, refused(caller("gm", "raid", ANN), path));
        assertNull(answers.keep(caller("gm", "raid", ANN), before, "{}"), "nor is one kept whose rights changed while the call ran");
    }

    @Test
    void theOldestGoFirstAndOneAgentNeverPushesOutMoreThanItsShare() throws Exception {
        String others = keep(caller("other", null), "small");
        String half = "x".repeat(Answers.MAX_OWN / 2);
        String first = keep(caller("gm", null), half), second = keep(caller("gm", null), half), third = keep(caller("gm", null), half);
        assertEquals(404, refused(caller("gm", null), first));
        assertEquals(half, answers.read(caller("gm", null), second));
        assertEquals(half, answers.read(caller("gm", null), third));
        assertEquals("small", answers.read(caller("other", null), others));
        assertNull(keep(caller("gm", null), half + half + "x"), "too long to keep");
        for (int i = 0; i < Answers.MAX_ALL / Answers.MAX_OWN; i++) keep(caller("gm", "m" + i), half + half);
        assertEquals(404, refused(caller("other", null), others), "all of them together are bounded too");
    }

    /** Read with the file tool, in parts as any long text; nothing else is done there, and it has no version to write back with. */
    @Test
    void itIsReadAsAFileInParts(@TempDir Path root) throws Exception {
        FileTree tree = new FileTree(root.resolve("config"), root, "world").maxFiles(() -> 10).answers(answers::read);
        String whole = "{\"a\":\"" + "\u044f".repeat(3 * FileTree.PART_CHARS) + "\"}", path = keep(caller("gm", null), whole);
        StringBuilder got = new StringBuilder();
        for (int offset = 0; offset >= 0; ) {
            JsonObject part = file(tree, "{\"action\":\"read\",\"path\":\"" + path + "\",\"offset\":" + offset + "}");
            assertFalse(part.has("version"));
            got.append(part.get("text").getAsString());
            offset = part.has("next_offset") ? part.get("next_offset").getAsInt() : -1;
        }
        assertEquals(whole, got.toString());
        ResultBudget.Fitted f = ResultBudget.fit("file", file(tree, "{\"action\":\"read\",\"path\":\"" + path + "\"}"), json -> {
            throw new AssertionError("a part of an answer is not kept again");
        });
        assertTrue(f.note().contains("offset: "), f.note());
        for (String action : List.of("write", "append", "history", "purge")) {
            assertThrows(RpcException.class, () -> file(tree, "{\"action\":\"" + action + "\",\"path\":\"" + path + "\",\"text\":\"x\"}"), action);
        }
        file(tree, "{\"action\":\"write\",\"path\":\"answers/quiz.md\",\"text\":\"x\"}");
        assertEquals("x", file(tree, "{\"action\":\"read\",\"path\":\"answers/quiz.md\"}").get("text").getAsString(), "the folder is anybody's");
    }

    private static JsonObject file(FileTree tree, String params) throws Exception {
        return tree.call(new Args(JsonParser.parseString(params).getAsJsonObject(), caller("gm", null)), new FileAccess.Who(false, null, "gm", null, false)).join().getAsJsonObject();
    }
}
