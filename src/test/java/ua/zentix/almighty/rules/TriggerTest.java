package ua.zentix.almighty.rules;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.query.Condition;
import ua.zentix.almighty.stream.Streams;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A rule's {@code on} (the rule tool's description): streams and patterns with bindings, clocks and
 * ticks; {@code when} on a stream event's fields; and the claim order of the exactly-one-taker invariant (highest
 * priority first, ties to the newest).
 */
class TriggerTest {
    private static final long NOW = 1_796_000_000_000L;

    private static Trigger parse(String on) throws RpcException {
        return Trigger.parse(on, null, NOW, n -> {
            throw new IllegalStateException("not a stream: " + n);
        });
    }

    private static JsonObject event(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void streamsAndBindings() throws Exception {
        Trigger.Stream p = assertInstanceOf(Trigger.Stream.class, parse("player/{p}"));
        assertEquals(Map.of("p", "alex"), p.match(Trigger.Stream.names(event("{\"stream\":\"player/alex\",\"type\":\"line\"}"))));
        assertNull(p.match(Trigger.Stream.names(event("{\"stream\":\"chat\",\"type\":\"line\"}"))));
        assertNull(p.person(), "a pattern is no one person's");
        Trigger.Stream alex = assertInstanceOf(Trigger.Stream.class, parse("player/Alex"));
        assertEquals("alex", alex.person(), "streams are lowercase");
        assertEquals(Map.of(), alex.match(Trigger.Stream.names(event("{\"stream\":\"player/alex\",\"type\":\"line\"}"))));
        assertEquals(Map.of(), ((Trigger.Stream) parse("player/*")).match(Trigger.Stream.names(event("{\"stream\":\"player/bob\",\"type\":\"line\"}"))));
        assertEquals(Map.of("m", "judge"), ((Trigger.Stream) parse("out/{m}")).match(Trigger.Stream.names(event("{\"stream\":\"out/judge\",\"type\":\"x\"}"))));
        assertEquals(Map.of(), ((Trigger.Stream) parse("file/arena/*")).match(Trigger.Stream.names(event("{\"stream\":\"file/arena/score.json\",\"type\":\"changed\"}"))));
        assertThrows(RpcException.class, () -> parse("player/x{p}"), "a binding is a whole part");
        assertThrows(RpcException.class, () -> parse("player//x"), "an empty part");
    }

    @Test
    void flatStreamsMatchTheirTypes() throws Exception {
        // system/<kind> and game/<type>-like names on a flat stream match its event's type; server/restart is the server's start.
        assertEquals(Map.of(), ((Trigger.Stream) parse("system/rule.off")).match(Trigger.Stream.names(event("{\"stream\":\"system\",\"type\":\"rule.off\"}"))));
        assertNull(((Trigger.Stream) parse("system/rule.off")).match(Trigger.Stream.names(event("{\"stream\":\"system\",\"type\":\"pause\"}"))));
        assertEquals(Map.of(), ((Trigger.Stream) parse("system")).match(Trigger.Stream.names(event("{\"stream\":\"system\",\"type\":\"pause\"}"))));
        Trigger.Stream restart = (Trigger.Stream) parse("server/restart");
        assertEquals(Map.of(), restart.match(Trigger.Stream.names(event("{\"stream\":\"server\",\"type\":\"start\",\"down_since\":1}"))));
        assertNull(restart.match(Trigger.Stream.names(event("{\"stream\":\"server\",\"type\":\"stop\"}"))));
    }

    @Test
    void clocksAndTicks() throws Exception {
        Trigger.Clock c = assertInstanceOf(Trigger.Clock.class, parse("clock:every 90s"));
        assertEquals(Schedule.Missed.SKIP, c.missed());
        Trigger.Clock once = assertInstanceOf(Trigger.Clock.class, Trigger.parse("clock:cron 0 20 * * SAT UTC", "once", NOW, n -> null));
        assertEquals(Schedule.Missed.ONCE, once.missed());
        assertEquals("clock:at " + java.time.Instant.ofEpochMilli(NOW + 300_000), Trigger.text(parse("clock:at +5m"), "clock:at +5m"),
                "a relative time is kept as the time it named");
        assertEquals(20, assertInstanceOf(Trigger.Ticks.class, parse("tick:20")).every());
        assertThrows(RpcException.class, () -> parse("tick:0"));
        assertEquals("if entity @s[scores={Wins=3..}]", assertInstanceOf(Trigger.Becomes.class, parse("becomes: if entity @s[scores={Wins=3..}]")).question(), "names keep their case");
        assertEquals("becomes:if loaded 0 0 0", Trigger.text(parse("becomes:if loaded 0 0 0"), ""));
        assertEquals("time:18000", Trigger.text(parse("time:midnight"), ""));
        for (String bad : new String[] {"becomes:", "becomes:score a b matches 1", "becomes:execute if entity @s", "becomes:if entity {player}", "time:24000", "time:-1", "time:dusk"}) {
            assertThrows(RpcException.class, () -> parse(bad), bad);
        }
        assertThrows(RpcException.class, () -> Trigger.parse("player/{p}", "once", NOW, n -> null), "missed only for clocks");
        assertThrows(RpcException.class, () -> Trigger.parse("clock:every 1m", "sometimes", NOW, n -> null));
    }

    @Test
    void whenOnAStreamEvent() throws Exception {
        // The fields a rule on a stream sees: the event, its bindings, and from (the speaker) on a person's line.
        JsonObject line = event("{\"stream\":\"player/alex\",\"type\":\"line\",\"player\":\"Alex\",\"text\":\"let's play a duel\"}");
        JsonObject f = Rules.fields(line, Map.of("p", "alex"));
        assertTrue(Condition.parse(event("{\"p\":\"alex\",\"from\":\"Alex\",\"text\":{\"contains\":\"duel\"}}"), "when").holds(f));
        assertTrue(!Condition.parse(event("{\"text\":{\"contains\":\"trade\"}}"), "when").holds(f));
        assertTrue(!line.has("p"), "the event itself is not changed");
    }

    private static RuleSpec claim(String name, int priority, String mind, String when) throws RpcException {
        JsonObject p = event("{\"on\":\"player/{p}\",\"claim\":true,\"then\":[{\"deliver\":\"mind/" + mind + "\"}]}");
        p.addProperty("name", name);
        p.addProperty("priority", priority);
        p.addProperty("persist", false);
        if (when != null) p.add("when", event(when));
        return RuleSpec.parse(new Args(p));
    }

    /** Note: "the world's time of day passes it, by itself, by sleep or by a command that moves it on". */
    @Test
    void theTimeOfDayPasses() {
        Trigger.DayTime night = new Trigger.DayTime(13_000);
        assertTrue(night.passed(12_999, 13_000));
        assertFalse(night.passed(13_000, 13_001));
        assertTrue(night.passed(5_000, 13_000 + 24_000), "a day skipped is once");
        assertFalse(night.passed(14_000, 24_000), "sleep over the rest of the night");
        assertTrue(night.passed(5 * 24_000 + 6_000, 13_000), "time set night on a later day counts from the first");
        assertTrue(new Trigger.DayTime(1_000).passed(14_000, 1_000), "time set day at night");
        assertFalse(night.passed(37_500, 13_500), "the same time of an earlier day");
        assertFalse(night.passed(6_100, 6_000), "a pack that holds the noon");
        assertFalse(new Trigger.DayTime(6_000).passed(6_100, 6_000), "nor is it noon anew");
        assertTrue(night.passed(5 * 24_000 + 500, 13_000), "time set night just after sleep");
        assertTrue(night.passed(5 * 24_000 + 1_000, 13_001));
        assertFalse(night.passed(5 * 24_000 + 6_000, 1_000), "morning at noon");
        assertFalse(night.passed(13_500, 1_000), "from night to morning no night falls");
        assertTrue(new Trigger.DayTime(0).passed(23_999, 24_000));
    }

    @Test
    void claimOrder() throws Exception {
        Rules rules = new Rules(null, null, new Streams(), new java.util.HashMap<>(), null);
        try {
            JsonObject alex = event("{\"stream\":\"player/alex\",\"type\":\"line\",\"player\":\"Alex\",\"text\":\"hello\"}");
            UUID id = UUID.randomUUID();
            rules.add(claim("default", -1000, "companion-{p}", null));
            assertEquals("companion-alex", rules.claims().target("player/alex", alex, id), "the default route fills the person's companion");
            rules.add(claim("arena", 10, "arena", null));
            rules.add(claim("judge", 50, "judge", "{\"text\":{\"contains\":\"duel\"}}"));
            assertEquals("arena", rules.claims().target("player/alex", alex, id), "the highest whose when holds takes it");
            JsonObject duel = event("{\"stream\":\"player/alex\",\"type\":\"line\",\"player\":\"Alex\",\"text\":\"a duel!\"}");
            assertEquals("judge", rules.claims().target("player/alex", duel, id), "the highest priority first");
            rules.add(claim("arena2", 10, "arena2", null));
            assertEquals("arena2", rules.claims().target("player/alex", alex, id), "a tie goes to the newest");
            assertEquals(4, rules.claims().claiming(id, "alex").size());
            assertEquals("judge", rules.claims().claiming(id, "alex").get(0)[0], "claims are listed highest first");
            // The person takes their lines back from a claim: the next one takes them, others' lines stay claimed.
            assertTrue(rules.claims().release("arena2", id, "alex"));
            assertEquals("arena", rules.claims().target("player/alex", alex, id));
            assertEquals("arena2", rules.claims().target("player/bob", event("{\"stream\":\"player/bob\",\"type\":\"line\",\"player\":\"Bob\"}"), UUID.randomUUID()));
        } finally {
            rules.stop();
        }
    }

    /** /gm leave: leaving a game ends the claims its rules have on the leaver's lines, theirs only, twice harmlessly. */
    @Test
    void leavingAGameEndsItsClaims() throws Exception {
        Rules rules = new Rules(null, null, new Streams(), new java.util.HashMap<>(), null);
        try {
            JsonObject p = event("{\"on\":\"player/{p}\",\"name\":\"duel\",\"claim\":true,\"persist\":false,\"then\":[{\"deliver\":\"mind/judge\"}]}");
            Declarative.Creator judge = new Declarative.Creator("gm", null, null, "mind:judge/round");
            rules.add(RuleSpec.parse(new Args(p), judge, true, NOW));
            UUID alex = UUID.randomUUID(), bob = UUID.randomUUID();
            JsonObject line = event("{\"stream\":\"player/alex\",\"type\":\"line\",\"player\":\"Alex\"}");
            assertEquals(0, rules.claims().left(alex, "alex", "mind:arena"), "another game's leave changes nothing");
            assertEquals("judge", rules.claims().target("player/alex", line, alex));
            assertEquals(1, rules.claims().left(alex, "alex", "mind:judge"), "a rule made below the left scope lets go");
            assertNull(rules.claims().target("player/alex", line, alex));
            assertEquals(0, rules.claims().left(alex, "alex", "mind:judge"), "a second call finds nothing more");
            assertEquals("judge", rules.claims().target("player/bob", event("{\"stream\":\"player/bob\",\"type\":\"line\",\"player\":\"Bob\"}"), bob));
        } finally {
            rules.stop();
        }
    }

    /**
     * A person's join lets a game take their lines (the rule tool's description: a claim on one person's lines stands
     * on their live lines grant when its creator lacks observe.lines): the claim takes their lines only while the grant
     * lives, without turning off between; a leave lets go, and a new join takes them again. A claim on everyone's lines
     * still needs the right.
     */
    @Test
    void aClaimOnAJoinersLinesHoldsWhileTheirGrantLives() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean joined = new java.util.concurrent.atomic.AtomicBoolean(true);
        Guard builder = new Guard() {
            public String lacks(Declarative.Creator c, ua.zentix.almighty.policy.Node node) {
                return node == ua.zentix.almighty.policy.Node.OBSERVE_LINES ? "no observe.lines" : null;
            }

            public String cancel(Declarative.Creator c, Object event) {
                return null;
            }

            public void say(Declarative.Creator c, String rule, com.google.gson.JsonArray deliveries, com.google.gson.JsonObject fields) {}

            public boolean command(Declarative.Creator c, Object event, JsonObject fields, String command, String rule) {
                return true;
            }

            @Override
            public boolean linesGranted(Declarative.Creator c, String person) {
                return joined.get() && person.equals("alex") && "mind:host".equals(c.scope());
            }

            public boolean owner(Declarative.Creator c) {
                return false;
            }
        };
        Rules rules = new Rules(null, null, new Streams(), new java.util.HashMap<>(), null);
        rules.guard(builder, () -> NOW);
        try {
            Declarative.Creator host = new Declarative.Creator("gm", null, null, "mind:host");
            rules.add(RuleSpec.parse(new Args(event("{\"on\":\"player/alex\",\"name\":\"join-alex\",\"claim\":true,\"persist\":false,"
                    + "\"then\":[{\"deliver\":\"mind/host\"}]}")), host, false, NOW));
            UUID alex = UUID.randomUUID();
            JsonObject line = event("{\"stream\":\"player/alex\",\"type\":\"line\",\"player\":\"Alex\"}");
            assertEquals("host", rules.claims().target("player/alex", line, alex), "joined: the game takes Alex's lines");
            assertEquals(1, rules.claims().claiming(alex, "alex").size(), "and /gm who lists it");
            joined.set(false);
            assertNull(rules.claims().target("player/alex", line, alex), "the grant ended: the claim lets go at the next line");
            assertTrue(rules.claims().claiming(alex, "alex").isEmpty(), "and /gm who no longer lists it");
            assertTrue(rules.describe().toString().contains("join-alex") && !rules.describe().toString().contains("\"state\":\"off\""),
                    "the rule stays on for a join again: " + rules.describe());
            joined.set(true);
            assertEquals("host", rules.claims().target("player/alex", line, alex), "joined again");
            assertTrue(rules.claims().release("join-alex", alex, "alex"));
            assertNull(rules.claims().target("player/alex", line, alex), "taken back");
            assertEquals(0, rules.claims().joined(alex, "alex", c -> "mind:other".equals(c.scope())), "a join of another game undoes nothing here");
            assertNull(rules.claims().target("player/alex", line, alex), "still taken back");
            assertEquals(1, rules.claims().joined(alex, "alex", c -> "mind:host".equals(c.scope())), "a new join undoes the taking back of the claims it reaches");
            assertEquals("host", rules.claims().target("player/alex", line, alex));
        } finally {
            rules.stop();
        }
    }

    /** G78 with streams: a glob that reaches game/ or chat, or others' lines, carries players' places (observe.players). */
    @Test
    void whichTriggersCarryPlaces() throws Exception {
        Declarative.Creator alex = new Declarative.Creator("gm", UUID.randomUUID(), "Alex");
        assertTrue(RuleSpec.places(parse("g*"), alex), "a glob kind reaches game/...");
        assertTrue(RuleSpec.places(parse("*"), alex));
        assertTrue(RuleSpec.places(parse("chat"), alex));
        assertTrue(RuleSpec.places(parse("player/*"), alex), "others' lines carry where they stand");
        assertTrue(!RuleSpec.places(parse("player/alex"), alex), "one's own lines are one's own");
        assertTrue(!RuleSpec.places(parse("out/log"), alex));
        assertTrue(!RuleSpec.places(parse("clock:every 1m"), alex));
        assertThrows(RpcException.class, () -> RuleSpec.parse(new Args(event(
                "{\"on\":\"player/{p}\",\"claim\":true,\"then\":[{\"deliver\":\"mind/a\"},{\"deliver\":\"mind/b\"}]}"))),
                "a claimed line has one taker: one deliver");
    }

    @Test
    void claimsOnlyOnLines() {
        RpcException e = assertThrows(RpcException.class, () -> RuleSpec.parse(new Args(event(
                "{\"on\":\"chat\",\"claim\":true,\"then\":[{\"deliver\":\"mind/x\"}]}"))));
        assertEquals(400, e.status());
    }
}
