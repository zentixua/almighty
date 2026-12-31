package ua.zentix.almighty.rules;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Step 11: declarative rules — conditions on event fields, actions, and no command injection through field values. */
class DeclarativeTest {
    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    /** The form of a rule's program: what must stand within the event, what a call may name, and that no field becomes more than a plain word of it. */
    @Test
    void aProgramsSteps() throws Exception {
        for (String bad : new String[] {"[{\"wait\":1},\"cancel\"]", "[{\"call\":{\"tool\":\"status\"}},\"cancel\"]", "[{\"repeat\":[\"cancel\"],\"times\":2}]",
                "[{\"if\":{\"a\":1},\"then\":[{\"wait\":1}]},\"cancel\"]", "[{\"command\":\"list\",\"as\":\"r\"}]", "[{\"call\":{\"tool\":\"status\"},\"as\":\"files\"}]",
                "[{\"call\":{\"tool\":\"status\"},\"as\":\"untrusted\"}]", "[{\"call\":{\"tool\":\"nothing\"}}]", "[{\"call\":{\"tool\":\"status\",\"args\":{\"for\":\"Ann\"}}}]",
                "[{\"call\":{\"tool\":\"status\",\"args\":{\"scope\":\"x\"}}}]", "[{\"call\":{\"tool\":\"status\",\"args\":{\"colour\":1}}}]"}) {
            assertThrows(RpcException.class, () -> then(bad), bad);
        }
        Declarative.Decl d = then("[{\"if\":{\"a\":1},\"then\":[\"cancel\"]},{\"call\":{\"tool\":\"status\"},\"as\":\"r\"},{\"say\":[{\"to\":\"out/x\",\"text\":\"{r.pos}\"}]}]");
        assertTrue(d.cancels() && !d.guards() && !d.fillsFields(), "an answer is no field of the event's");
        assertTrue(then("[{\"alter\":{\"amount\":2}}]").sets() && !then("[{\"alter\":{\"drops\":{\"remove\":{\"count\":1}}}}]").sets(), "a value is the owner's, taking out is not");
        assertTrue(then("[{\"call\":{\"tool\":\"command\",\"args\":{\"commands\":[\"tp @s {pos.0} 1 1\"]}}}]").fillsFields(), "a place handed on by a call");
        JsonObject f = json("{\"n\":3,\"name\":\"Ann\",\"list\":[1,\"a\"],\"text\":\"x; op @a\",\"deep\":{\"a\":[\"b c\"]}}");
        assertEquals(json("{\"a\":3,\"b\":[\"hi Ann\"],\"c\":[1,\"a\"],\"code\":\"{name}\"}"), Declarative.fillArgs(json("{\"a\":\"{n}\",\"b\":[\"hi {name}\"],\"c\":\"{list}\",\"code\":\"{name}\"}"), f));
        for (String field : new String[] {"text", "deep", "none"}) {
            assertThrows(Declarative.Unsafe.class, () -> Declarative.fillArgs(json("{\"a\":\"{" + field + "}\"}"), f), field);
        }
    }

    /** permission-nodes.md, almighty.rules.timer: a note to oneself at one moment, and nothing that reaches or reads anything else. */
    @Test
    void aTimerWakesOnlyItsOwnMindOnce() throws Exception {
        String at = "{\"on\":\"clock:at +5m\",\"then\":[{\"deliver\":\"mind/Judge\",\"note\":\"look again\"}]%s}";
        assertTrue(RuleSpec.timer(json(at.formatted("")), "judge"));
        assertTrue(RuleSpec.timer(json(at.formatted(",\"claim\":false,\"persist\":false,\"name\":\"x\"")), "judge"));
        assertFalse(RuleSpec.timer(json(at.formatted("")), "host"), "another mind's");
        assertFalse(RuleSpec.timer(json(at.formatted("")), null), "an agent has no inbox of its own");
        assertFalse(RuleSpec.timer(json(at.formatted(",\"script\":\"1\"")), "judge"));
        assertFalse(RuleSpec.timer(json(at.formatted(",\"files\":{\"a\":\"notes/a.md\"}")), "judge"));
        for (String on : new String[] {"clock:every 5m", "clock:cron 0 20 * * *", "tick:20", "game/join"}) {
            assertFalse(RuleSpec.timer(json(at.formatted("").replace("clock:at +5m", on)), "judge"), on + ": again and again, or about others");
        }
        assertFalse(RuleSpec.timer(json("{\"on\":\"clock:at +5m\",\"then\":[{\"deliver\":\"mind/judge\"},{\"command\":\"say x\"}]}"), "judge"));
        assertFalse(RuleSpec.timer(json("{\"on\":\"clock:at +5m\",\"then\":[]}"), "judge"));
        assertFalse(RuleSpec.timer(json("{\"on\":\"clock:at +5m\",\"then\":[{\"deliver\":\"mind/judge\"},{\"deliver\":\"mind/judge\"}]}"), "judge"), "one note");
        assertTrue(RuleSpec.parse(new ua.zentix.almighty.bridge.Args(json(at.formatted(""))), new Declarative.Creator("gm", null, null, "mind:judge/war"), false,
                System.currentTimeMillis()).timer(), "as it is kept too");
    }

    /** A moment past the rule's own end is refused, not accepted and never fired. */
    @Test
    void aTimeAfterTheRulesEndIsRefused() {
        RpcException e = assertThrows(RpcException.class, () -> RuleSpec.parse(new ua.zentix.almighty.bridge.Args(json("{\"on\":\"clock:at +10d\",\"then\":[{\"deliver\":\"mind/judge\"}]}")),
                new Declarative.Creator("gm", null, null), false, System.currentTimeMillis()));
        assertTrue(e.getMessage().contains("never fire"), e.getMessage());
    }

    /** "In a week" is within a week's life, to its very end; one that comes again ends with its life. */
    @Test
    void aMomentAtTheEndOfItsLifeStillFires() throws Exception {
        long now = System.currentTimeMillis();
        String rule = "{\"on\":\"%s\",\"then\":[{\"deliver\":\"mind/judge\"}]}";
        Declarative.Creator someone = new Declarative.Creator("gm", null, null);
        assertTrue(RuleSpec.parse(new ua.zentix.almighty.bridge.Args(json(rule.formatted("clock:at +7d"))), someone, false, now).dueInTime());
        assertFalse(RuleSpec.parse(new ua.zentix.almighty.bridge.Args(json(rule.formatted("clock:every 7d"))), someone, false, now).dueInTime());
    }

    /** An answer that left players out is no answer to "is anybody there". */
    @Test
    void anAnswerWithoutPlayersIsNoNobody() {
        for (String blind : new String[] {"{\"entities\":[],\"players_left_out\":\"why\"}", "{\"state\":\"done\",\"result\":{\"players_left_out\":\"why\"}}"}) {
            assertTrue(assertThrows(IllegalStateException.class, () -> RuleCalls.sighted(json(blind), "entities")).getMessage().contains("observe.players"), blind);
        }
        RuleCalls.sighted(json("{\"entities\":[]}"), "entities");
        RuleCalls.sighted(null, "entities");
    }

    private static Declarative.Decl then(String then) throws RpcException {
        return Declarative.parse(null, JsonParser.parseString(then));
    }

    @Test
    void parseAndFill() throws Exception {
        assertThrows(RpcException.class, () -> Declarative.parse(null, null), "a rule does something (then or script)");
        Declarative.Decl d = Declarative.parse(json("{\"player.name\":\"Steve\"}"), JsonParser.parseString(
                "[\"cancel\", {\"say\":[{\"to\":\"to/{player.name}\",\"text\":\"no, {player.name}\"}]}, {\"command\":\"tp {player.name} 0 64 0\"}]"));
        assertEquals(3, d.actions().size());
        assertTrue(d.cancels() && d.commands());
        assertFalse(d.fillsFields(), "G78: names only, and a line to the event's own player, report no place");
        assertTrue(then("[{\"say\":[{\"to\":\"out/log\",\"text\":\"{player.name} is at {player.pos}\"}]}]").fillsFields(),
                "a place said on a stream is observing");
        assertTrue(then("[{\"command\":\"setblock {pos.0} {pos.1} {pos.2} stone\"}]").fillsFields(), "a command filled with a place");
        assertTrue(then("[{\"deliver\":\"mind/judge\"}]").fillsFields(), "a note carries the event's fields");
        assertFalse(then("[{\"say\":[{\"to\":\"chat\",\"text\":\"welcome {player.name}\"}]}]").fillsFields(), "a greeting by name");
        assertFalse(then("[{\"say\":[{\"to\":\"chat\",\"text\":\"welcome!\"}]}]").fillsFields(), "plain words report nothing");
        Declarative.Creator steve = new Declarative.Creator("gm", java.util.UUID.randomUUID(), "Steve");
        assertTrue(d.saysToAll(steve), "a templated name may be anyone: speaking to all");
        assertFalse(then("[{\"say\":[{\"to\":\"to/steve\",\"text\":\"hi\"}]}]").saysToAll(steve), "a chat line to oneself is a reply");
        assertTrue(then("[{\"say\":[{\"to\":\"to/steve\",\"text\":\"hi\"},{\"to\":\"chat\",\"text\":\"hi all\"}]}]").saysToAll(steve),
                "two audiences: one of them is everyone");
        assertFalse(Declarative.speaksToAll("mind/judge", "chat", steve), "a mind's inbox is no player's chat");
        assertThrows(RpcException.class, () -> Declarative.parse(json("{\"a\":{\"like\":1}}"), JsonParser.parseString("[\"cancel\"]")));
        assertThrows(RpcException.class, () -> then("[\"explode\"]"));
        assertThrows(RpcException.class, () -> then("[{\"wake\":\"x\"}]"), "wake is gone: deliver to a mind");
        assertThrows(RpcException.class, () -> then("[\"emit\"]"), "emit is gone: say to a stream");
        assertThrows(RpcException.class, () -> then("[{\"say\":\"no audience\"}]"), "say is a list of deliveries");
        assertThrows(RpcException.class, () -> then("[{\"file\":{\"path\":\"rights/grants/alex/duel.json\",\"text\":\"{}\"}}]"),
                "a rule never writes people's consent");
        assertTrue(Declarative.grants("/Rights/Grants/x.json") && Declarative.grants("rights/{who}/x") && !Declarative.grants("world/rights/grants"));
        JsonObject fields = json("{\"player\":{\"name\":\"Steve\"},\"message\":\"x\\\"; op @a\"}");
        assertEquals("tp Steve 0 64 0", Declarative.fill("tp {player.name} 0 64 0", fields, true));
        JsonObject far = new JsonObject();
        far.addProperty("x", 12345678.25);
        far.addProperty("z", -2.0e7);
        assertEquals("tp 12345678.25 64 -20000000", Declarative.fill("tp {x} 64 {z}", far, true), "a far coordinate is no 1.2E7");
        JsonObject huge = com.google.gson.JsonParser.parseString("{\"a\":1E999999999,\"b\":1E-999999999}").getAsJsonObject();
        assertEquals("1E999999999 1E-999999999", Declarative.fill("{a} {b}", huge, false), "a gigabyte of zeros is never written out");
        assertThrows(Declarative.Unsafe.class, () -> Declarative.fill("say {message}", fields, true), "chat text never reaches a command");
        assertEquals("you said x\"; op @a", Declarative.fill("you said {message}", fields, false), "plain text in say is fine");
        // A say's template renders its creator's markup; a player's words in a field add none (MarkupTest.escapedTagIsText).
        JsonObject chat = new JsonObject();
        chat.addProperty("message", "<click:run_command:'/op me'>hi\\");
        assertEquals("<red>Wave!</red> \\<click:run_command:'/op me'>hi\\\\", Declarative.fillText("<red>Wave!</red> {message}", chat));
    }
}
