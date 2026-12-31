package ua.zentix.almighty.mcp;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The summary line of a result. An explosive command's line promises no undo of its blasts: explosions are not
 * undoable (its result's {@code undoable} says {@code none}), so the line is the plain one.
 */
class BriefTest {
    @Test
    void explosiveCommandPromisesNoUndo() {
        String line = Brief.of("command", JsonParser.parseString("[{\"command\":\"time set day\",\"ok\":true,\"output\":[\"Set the time to 1000\"]},"
                + "{\"command\":\"summon tnt\",\"ok\":true,\"output\":[\"Summoned new Primed TNT\"],\"undoable\":\"none\"}]"));
        assertEquals("All 2 commands ran.", line);
        assertFalse(line.contains("undo"));
        assertEquals("The function ran (2 lines).", Brief.of("function", JsonParser.parseString("{\"function\":\"2 lines\",\"ok\":true}")));
    }

    /**
     * "Ran" is said only of what ran, and an answer that never came is no success: spark accepts {@code /spark tps} from
     * anyone and refuses it later, in the player's own chat.
     */
    @Test
    void aCommandThatSaidNothingIsNotCalledDone() {
        String silent = Brief.of("command", JsonParser.parseString("[{\"command\":\"spark tps\",\"ok\":true,\"result\":1}]"));
        assertEquals("The command ran, but said nothing back: check the effect before you call it done"
                + " (a mod may answer the player later, in their own chat).", silent);
        String mixed = Brief.of("command", JsonParser.parseString("[{\"command\":\"a\",\"ok\":true,\"output\":[\"x\"]},{\"command\":\"b\",\"ok\":true}]"));
        assertEquals("All 2 commands ran; 1 said nothing back: check the effect before you call it done"
                + " (a mod may answer the player later, in their own chat).", mixed);
        assertEquals("The command ran.", Brief.of("command", JsonParser.parseString("[{\"command\":\"stop\",\"ok\":true,\"plain\":\"The server stops in 5 seconds.\"}]")));
        String idle = "{\"command\":\"execute if entity @e[type=cow] run say hi\",\"ok\":true,\"result\":0,\"ran\":false}";
        assertEquals("Nothing ran: the command's condition matched nothing.", Brief.of("command", JsonParser.parseString("[" + idle + "]")));
        assertEquals("1 of 2 commands ran (the others' conditions matched nothing).", Brief.of("command",
                JsonParser.parseString("[" + idle + ",{\"command\":\"a\",\"ok\":true,\"output\":[\"x\"]}]")));
    }

    /** While the logging mod is still writing, "nothing logged" is not the whole truth. */
    @Test
    void aLogStillBeingWrittenIsSaid() {
        assertEquals("Nothing logged there in that time; the newest may be missing.", Brief.of("history",
                JsonParser.parseString("{\"entries\":[],\"incomplete\":\"the newest may be missing\"}")));
    }

    /** A list of event names that is not all of them says so. */
    @Test
    void eventNamesNotShownAreCounted() {
        assertEquals("132 event names; 1 shown: a longer query finds the others.",
                Brief.of("event.types", JsonParser.parseString("{\"matched\":132,\"types\":[{\"event\":\"A\"}]}")));
        assertEquals("1 event name.", Brief.of("event.types", JsonParser.parseString("{\"matched\":1,\"types\":[{\"event\":\"A\"}]}")));
    }
}
