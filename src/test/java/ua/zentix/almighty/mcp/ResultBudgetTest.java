package ua.zentix.almighty.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 06.12 P4, the result budget ({@link ResultBudget}, the tool descriptions' "a cut says how to read the rest"): results
 * are compact JSON; one over its tool's budget keeps its shape and fits, says what it cut and the call for the rest;
 * a cut page of events keeps a cursor that misses nothing; every budget stays under Claude Code's 25,000-token cut.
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
        assertTrue(f.note().startsWith("Truncated to 30000 of ") && f.note().contains("events: " + kept.size() + " of 400 items"), f.note());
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
        ResultBudget.Fitted read = ResultBudget.fit("file", file);
        JsonObject cut = JsonParser.parseString(read.json()).getAsJsonObject();
        assertEquals("notes/long.md", cut.get("path").getAsString(), "the rest of the object stays");
        assertTrue(cut.get("text").getAsString().endsWith("…") && read.json().length() <= ResultBudget.budget("file"), "the text is cut, and says so");
        assertTrue(read.note().contains("file search {path, query}"), read.note());
    }

    @Test
    void everyBudgetIsUnderTheClientsCut() {
        assertTrue(ResultBudget.DEFAULT <= ResultBudget.MAX);
        ResultBudget.BUDGETS.forEach((method, chars) -> assertTrue(chars <= ResultBudget.MAX, method + ": " + chars));
        // About 4 characters a token: MAX is about 20,000 tokens, under Claude Code's 25,000.
        assertTrue(ResultBudget.MAX / 4 < 25_000);
    }
}
