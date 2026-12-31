package ua.zentix.almighty.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The result budget ({@link ResultBudget}, the tool descriptions' "a cut says how to read the rest"): results
 * are compact JSON; one over its tool's budget keeps its shape and fits, says what it cut and the call for the rest;
 * a cut page of events keeps a cursor that misses nothing; every budget stays under Claude Code's 25,000-token cut (which
 * the tools that declare their size do not have).
 */
class ResultBudgetTest {
    private static JsonObject page(int events, int textChars) {
        JsonArray list = new JsonArray();
        for (int i = 1; i <= events; i++) {
            JsonObject e = new JsonObject();
            e.addProperty("seq", 100 + i);
            e.addProperty("stream", "chat");
            e.addProperty("text", "x".repeat(textChars));
            list.add(e);
        }
        JsonObject p = new JsonObject();
        p.addProperty("next", 100 + events);
        p.addProperty("dropped", 0);
        p.add("events", list);
        return p;
    }

    @Test
    void aSmallResultIsCompactAndWhole() {
        ResultBudget.Fitted f = ResultBudget.fit("status", JsonParser.parseString("{\"a\": [1, 2], \"b\": {\"c\": \"d\"}}"));
        assertEquals("{\"a\":[1,2],\"b\":{\"c\":\"d\"}}", f.json(), "no indentation");
        assertNull(f.note());
    }

    @Test
    void aCutPageOfEventsKeepsItsCursor() {
        JsonObject big = page(400, 200);
        ResultBudget.Fitted f = ResultBudget.fit("events", big);
        assertTrue(f.json().length() <= ResultBudget.budget("events"), "within the budget: " + f.json().length());
        JsonObject cut = JsonParser.parseString(f.json()).getAsJsonObject();
        JsonArray kept = cut.getAsJsonArray("events");
        assertTrue(kept.size() > 10 && kept.size() < 400, "leading events kept: " + kept.size());
        assertEquals(kept.get(kept.size() - 1).getAsJsonObject().get("seq").getAsLong(), cut.get("next").getAsLong(),
                "next is the last kept event: reading on from it misses nothing");
        assertTrue(cut.getAsJsonObject("truncated").get("rest").getAsString().contains("events {after: next}"), cut.get("truncated").toString());
        assertTrue(f.note().startsWith("Truncated to 12000 of ") && f.note().contains("events: " + kept.size() + " of 400 items"), f.note());
    }

    /** A page of the latest events (no cursor asked) loses its oldest ones, counted, and its cursor stays the log's end. */
    @Test
    void aCutPageOfTheLatestEventsKeepsTheNewest() {
        JsonObject big = page(400, 200);
        big.addProperty("earlier", 7);
        for (int i : new int[] {20, 30}) big.getAsJsonArray("events").get(i).getAsJsonObject().addProperty("addressed", true);
        ResultBudget.Fitted f = ResultBudget.fit("events", big);
        JsonObject cut = JsonParser.parseString(f.json()).getAsJsonObject();
        JsonArray kept = cut.getAsJsonArray("events");
        assertEquals(500, kept.get(kept.size() - 1).getAsJsonObject().get("seq").getAsInt());
        assertEquals(500, cut.get("next").getAsInt());
        assertEquals(7 + 400 - kept.size(), cut.get("earlier").getAsInt());
        // A line to the game master among those left out is never lost in silence: the cursor just before the first.
        assertEquals(big.getAsJsonArray("events").get(20).getAsJsonObject().get("seq").getAsInt() - 1, cut.get("earlier_lines_after").getAsInt());
        assertTrue(Brief.of("events", cut).contains("LINES TO THE GAME MASTER AMONG THEM: events {after: 120}"), Brief.of("events", cut));
        assertTrue(f.json().length() <= ResultBudget.budget("events") && f.note().contains("events: the last " + kept.size() + " of 400 items"), f.note());
    }

    /** Who a player is stands on their first event of a type; one that says otherwise says it itself. */
    @Test
    void anEventSaysWhoItsPlayerIsOnce() {
        String line = "{\"type\":\"gm\",\"player\":\"%s\",\"source\":{\"kind\":\"player\"},\"uuid\":\"%s\",\"verified\":%s,\"text\":\"hi\"}";
        JsonObject page = JsonParser.parseString("{\"next\":4,\"events\":[" + String.join(",", line.formatted("Ann", "1", true), line.formatted("Bob", "2", true),
                line.formatted("Ann", "1", true), line.formatted("Ann", "1", false), line.formatted("Ann", "1", false)) + "]}").getAsJsonObject();
        JsonArray events = JsonParser.parseString(ResultBudget.fit("events", page).json()).getAsJsonObject().getAsJsonArray("events");
        assertEquals("2", events.get(1).getAsJsonObject().get("uuid").getAsString());
        assertEquals("{\"type\":\"gm\",\"player\":\"Ann\",\"text\":\"hi\"}", events.get(2).toString());
        assertEquals("false", events.get(3).getAsJsonObject().get("verified").getAsString(), "a change is said");
        assertFalse(events.get(4).getAsJsonObject().has("verified"), "and holds until the next one");
        assertTrue(Brief.of("events", ResultBudget.fit("events", page).result()).contains("has those of that player's last one"));
        assertTrue(page.getAsJsonArray("events").get(2).getAsJsonObject().has("uuid"), "the result itself, which scripts share, stays whole");
    }

    @Test
    void aTopLevelListAndALongStringAreCutInShape() {
        JsonArray jobs = new JsonArray();
        for (int i = 0; i < 2_000; i++) jobs.add(JsonParser.parseString("{\"id\": " + i + ", \"kind\": \"build\", \"state\": \"done\"}"));
        ResultBudget.Fitted list = ResultBudget.fit("jobs", jobs);
        assertTrue(JsonParser.parseString(list.json()).isJsonArray() && list.json().length() <= ResultBudget.DEFAULT, "still a list, within budget");
        assertTrue(list.note().contains("job {id} reads one job"), list.note());

        JsonObject file = new JsonObject();
        file.addProperty("path", "notes/long.md");
        file.addProperty("text", "y".repeat(200_000));
        ResultBudget.Fitted read = ResultBudget.fit("blocks", file);
        JsonObject cut = JsonParser.parseString(read.json()).getAsJsonObject();
        assertEquals("notes/long.md", cut.get("path").getAsString(), "the rest of the object stays");
        assertTrue(cut.get("text").getAsString().endsWith("…") && read.json().length() <= ResultBudget.budget("blocks"), "the text is cut, and says so");
        assertTrue(read.note().contains("a smaller box"), read.note());
    }

    @Test
    void everyBudgetIsUnderTheClientsCut() {
        assertTrue(ResultBudget.DEFAULT <= ResultBudget.MAX);
        ResultBudget.BUDGETS.forEach((method, chars) -> assertTrue(chars <= ResultBudget.MAX, method + ": " + chars));
        // About 4 characters a token: MAX is about 20,000 tokens, under Claude Code's 25,000.
        assertTrue(ResultBudget.MAX / 4 < 25_000);
    }

    /** The summary line is made from the kept result: after a cut it names the kept cursor, never the old one. */
    @Test
    void theSummaryNamesTheKeptCursor() {
        JsonObject r = McpProtocol.content("events", page(400, 200), true);
        JsonArray content = r.getAsJsonArray("content");
        String brief = content.get(0).getAsJsonObject().get("text").getAsString();
        long next = JsonParser.parseString(content.get(1).getAsJsonObject().get("text").getAsString()).getAsJsonObject().get("next").getAsLong();
        assertTrue(next < 500 && brief.contains("next after = " + next), brief + " / " + next);
        assertTrue(content.get(2).getAsJsonObject().get("text").getAsString().startsWith("Truncated"));
    }

    /** A program is told of a cut without reading the note: that it is one, and where the whole is, if anywhere. */
    @Test
    void aCutIsMarkedForPrograms() {
        assertFalse(McpProtocol.content("events", page(2, 10), true).has("_meta"));
        assertEquals("{\"almighty/cut\":{}}", McpProtocol.content("events", page(400, 200), true).get("_meta").toString());
        assertEquals("{\"almighty/cut\":{\"whole\":\"answers/cut-0a1b2c3d.json\"}}",
                McpProtocol.content("events", page(400, 200), true, json -> "answers/cut-0a1b2c3d.json").get("_meta").toString());
    }

    /** A list's summary counts all of it, whatever the cut left. */
    @Test
    void theSummaryOfAListCountsTheWholeList() {
        JsonArray jobs = new JsonArray();
        for (int i = 0; i < 200; i++) jobs.add(JsonParser.parseString("{\"id\": " + i + ", \"kind\": \"build\", \"state\": \"running\"}"));
        JsonArray content = McpProtocol.content("jobs", jobs, true).getAsJsonArray("content");
        assertEquals("200 jobs (200 running, the rest finished).", content.get(0).getAsJsonObject().get("text").getAsString());
        assertTrue(content.get(2).getAsJsonObject().get("text").getAsString().contains(" of 200 items"));
    }

    /** Who is there is known whole for more than 100 bots; past the budget the list itself says that some are missing (a script took the missing for gone). */
    @Test
    void aListOfBotsIsWholeOrSaysWhatIsMissing() {
        ResultBudget.Fitted crew = ResultBudget.fit("bots", bots(200));
        assertNull(crew.note());
        assertEquals(200, JsonParser.parseString(crew.json()).getAsJsonArray().size());

        JsonArray all = bots(600);
        ResultBudget.Fitted f = ResultBudget.fit("bots", all, json -> "answers/cut-0a1b2c3d.json");
        JsonArray cut = JsonParser.parseString(f.json()).getAsJsonArray();
        assertTrue(f.json().length() <= ResultBudget.budget("bots"), "within the budget: " + f.json().length());
        int kept = cut.size() - 1;
        assertTrue(kept > 200 && all.get(kept - 1).equals(cut.get(kept - 1)), "the first ones as they are: " + kept);
        JsonObject end = cut.get(kept).getAsJsonObject().getAsJsonObject("truncated");
        assertTrue(end.get("cut").getAsString().contains(kept + " of 600 items") && end.get("rest").getAsString().contains("answers/cut-0a1b2c3d.json"), end.toString());
        assertEquals(600, all.size(), "the result itself, which scripts share, stays whole");
    }

    /** As {@code Bot.brief} writes them. */
    private static JsonArray bots(int n) {
        JsonArray bots = new JsonArray();
        for (int i = 0; i < n; i++) bots.add(JsonParser.parseString("{\"name\":\"Brigade_" + i + "\",\"online\":true,\"dimension\":\"minecraft:overworld\",\"pos\":[-1234.56,102.0,-2345.67],"
                + "\"health\":20.0,\"marked\":true,\"scope\":\"gm/companion/builders\",\"keys\":[\"forward\"],\"running\":true,\"programs_queued\":2}"));
        return bots;
    }

    /** Each way to the rest that a cut names is a call the tools accept. */
    @Test
    void everyWayToTheRestIsACall() throws Exception {
        String[][] calls = {{"events", "{\"after\": 5}"}, {"view", "{\"kind\": \"blocks\", \"from\": [0, 0, 0], \"to\": [1, 1, 1]}"},
                {"view", "{\"kind\": \"history\", \"from\": [0, 0, 0], \"to\": [1, 1, 1], \"since\": 60}"},
                {"entities", "{\"type\": \"minecraft:cow\", \"radius\": 8, \"center\": [0, 64, 0]}"},
                {"file", "{\"action\": \"search\", \"path\": \"notes/\", \"query\": \"x\"}"}, {"job", "{\"id\": 3}"}, {"bot", "{\"action\": \"state\", \"name\": \"Guide\"}"}, {"bot", "{\"action\": \"list\"}"}, {"file", "{\"action\": \"read\", \"path\": \"packs/items\"}"}, {"file", "{\"action\": \"read\", \"path\": \"client/shop\"}"},
                {"file", "{\"action\": \"read\", \"path\": \"answers/cut-0a1b2c3d.json\"}"},
                {"file", "{\"action\": \"read\", \"path\": \"datapacks/arena/data/arena/function/load.mcfunction\", \"offset\": 64000}"},
                {"rule", "{\"action\": \"list\", \"query\": \"raid\"}"}, {"status", "{\"detail\": [\"rights\"]}"}};
        for (String[] c : calls) Tools.route(c[0], JsonParser.parseString(c[1]).getAsJsonObject());
        assertEquals(java.util.Set.of("events", "blocks", "bots", "client", "command", "entities", "file", "function", "history", "job", "jobs", "pack", "rules", "script", "status"), ResultBudget.REST.keySet(),
                "a new hint gets its call here");
    }

    /** What had effects is never told to run again for the rest of its answer. */
    @Test
    void workIsNotRunAgainForItsAnswer() {
        JsonObject r = new JsonObject();
        r.addProperty("id", 7);
        r.addProperty("output", "x".repeat(30_000));
        for (String method : List.of("script", "job", "command", "function", "bot.act", "undo", "client.run")) {
            String note = ResultBudget.fit(method, r).note();
            assertTrue(note.contains("do not r") && !note.contains("narrow the call"), method + ": " + note);
        }
    }

    /** Whatever the tool, a cut answer is kept whole once, and both the JSON and the line after it name where it is read; an uncut one is not kept. */
    @Test
    void aCutAnswerIsKeptWholeWhateverTheTool() {
        JsonObject r = new JsonObject();
        r.addProperty("output", "x".repeat(90_000));
        for (String method : List.of("script", "entities", "status", "bot.look", "pack")) {
            List<String> kept = new java.util.ArrayList<>();
            ResultBudget.Fitted f = ResultBudget.fit(method, r, json -> {
                kept.add(json);
                return "answers/cut-0a1b2c3d.json";
            });
            assertEquals(List.of(r.toString()), kept, method);
            String way = "file {action: \"read\", path: \"answers/cut-0a1b2c3d.json\"}";
            assertTrue(f.note().contains(way) && ((JsonObject) f.result()).getAsJsonObject("truncated").get("rest").getAsString().contains(way), f.note());
        }
        ResultBudget.fit("status", new JsonObject(), json -> {
            throw new AssertionError("kept, though whole");
        });
    }

    /** One item larger than the budget is cut inside: the JSON stays valid. */
    @Test
    void oneHugeItemIsCutInside() {
        ResultBudget.Fitted f = ResultBudget.fit("events", page(1, 50_000));
        JsonObject cut = JsonParser.parseString(f.json()).getAsJsonObject();
        assertEquals(1, cut.getAsJsonArray("events").size());
        assertTrue(f.json().length() <= ResultBudget.budget("events"), "within the budget: " + f.json().length());
    }

    /** A file read comes whole (written back with its version, a cut text would lose its end). */
    @Test
    void aFileReadComesWhole() {
        JsonObject file = new JsonObject();
        file.addProperty("path", "games/x/state.json");
        file.addProperty("version", 4);
        file.addProperty("text", "\"".repeat(60_000));
        ResultBudget.Fitted f = ResultBudget.fit("file", file);
        assertNull(f.note());
        assertEquals(file, JsonParser.parseString(f.json()));
    }

    /**
     * A file too long to send whole goes without its version, so that nobody writes back a part of it: a datapack as its
     * files with their sizes, each read by itself, another table as its start; both name the way to the rest.
     */
    @Test
    void aFileTooLongIsNeverSentAsIfWhole() {
        JsonObject inside = new JsonObject();
        inside.addProperty("data/arena/function/load.mcfunction", "say hi\n".repeat(30_000));
        inside.addProperty("data/arena/recipe/key.json", "{}");
        JsonObject document = new JsonObject();
        document.add("files", inside);
        JsonObject pack = new JsonObject();
        pack.addProperty("path", "datapacks/arena");
        pack.addProperty("version", "abc");
        pack.addProperty("text", document.toString());
        JsonObject listed = JsonParser.parseString(ResultBudget.fit("file", pack).json()).getAsJsonObject();
        assertTrue(!listed.has("version") && !listed.has("text"), listed.toString());
        assertEquals("[{\"path\":\"data/arena/function/load.mcfunction\",\"chars\":210000},{\"path\":\"data/arena/recipe/key.json\",\"chars\":2}]", listed.get("files").toString());
        assertTrue(listed.getAsJsonObject("truncated").get("rest").getAsString().contains("path: \"datapacks/arena/<path of a file>\""), listed.get("truncated").toString());

        pack.addProperty("path", "policy.toml");
        pack.addProperty("text", "x".repeat(200_000));
        ResultBudget.Fitted start = ResultBudget.fit("file", pack);
        JsonObject cut = JsonParser.parseString(start.json()).getAsJsonObject();
        assertTrue(!cut.has("version") && cut.get("text").getAsString().endsWith("…") && start.json().length() <= ResultBudget.budget("file"));
        assertTrue(start.note().contains("gm.call('file', [action: 'read', path: 'policy.toml'])"), start.note());
    }

    /**
     * A file of the game masters longer than one answer comes as its first part, which says how to read on: the calls it
     * names give the whole text, and no part has a version to write it back with. Also where JSON makes a part longer.
     */
    @Test
    void aLongFileIsReadInParts() throws Exception {
        for (String all : java.util.List.of("{\"who\": \"Alex\"}\n".repeat(20_000), "\u0001".repeat(150_000), "\ud83d\ude00".repeat(100_000))) {
            JsonObject whole = new JsonObject();
            whole.addProperty("path", "games/x/log.jsonl");
            whole.addProperty("version", "abc");
            whole.addProperty("text", all);
            StringBuilder read = new StringBuilder();
            JsonObject answer = whole;
            for (int i = 0; ; i++) {
                ResultBudget.Fitted f = ResultBudget.fit("file", answer);
                JsonObject got = JsonParser.parseString(f.json()).getAsJsonObject();
                assertTrue(f.json().length() <= ResultBudget.WHOLE_FILE && !got.has("version") && i < 100, "" + f.json().length());
                assertEquals(all.length(), got.get("chars").getAsInt());
                read.append(got.get("text").getAsString());
                if (!got.has("next_offset")) break;
                int next = got.get("next_offset").getAsInt();
                assertEquals(read.length(), next);
                if (f.note() != null) assertTrue(f.note().contains("file {action: \"read\", path: \"games/x/log.jsonl\", offset: " + next + "}"), f.note());
                answer = ua.zentix.almighty.documents.FileTree.part(whole.deepCopy(), next);
            }
            assertEquals(all, read.toString());
        }
        Tools.route("file", JsonParser.parseString("{\"action\": \"read\", \"path\": \"games/x/log.jsonl\", \"offset\": 5}").getAsJsonObject());
    }
}
