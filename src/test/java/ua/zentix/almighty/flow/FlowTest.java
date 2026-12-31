package ua.zentix.almighty.flow;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a program of steps promises ({@link Flow}, {@link Run}). A leaf here is a word: it is written down, and {@code slow} takes three ticks. */
class FlowTest {
    private static Flow<String> flow(String steps) throws RpcException {
        return Flow.parse(JsonParser.parseString(steps), "then", (e, at) -> {
            if (e instanceof JsonPrimitive p && p.isString()) return p.getAsString();
            if (e instanceof JsonObject o && o.has("do")) return o.get("do").getAsString();
            throw RpcException.badRequest(at + ": a word");
        });
    }

    /** Its fields: {@code n} counts the leaves done. */
    private static class Host implements Run.Host<String> {
        final JsonObject fields = new JsonObject();
        final List<String> did = new ArrayList<>();
        Run<String> run;

        Host() {
            fields.addProperty("n", 0);
        }

        @Override
        public JsonObject fields() {
            return fields;
        }

        @Override
        public Run.Doing start(String leaf) {
            did.add(leaf);
            fields.addProperty("n", fields.get("n").getAsInt() + 1);
            if (leaf.equals("fail")) throw new IllegalStateException("failed");
            if (leaf.equals("stop")) run.stop();
            if (!leaf.startsWith("slow")) return Run.Doing.done(new JsonPrimitive(leaf + "!"));
            return new Run.Doing() {
                int left = 3;

                @Override
                public boolean ended() {
                    return left-- == 0;
                }

                @Override
                public JsonElement result() {
                    return new JsonPrimitive("late");
                }

                @Override
                public void cancel() {
                    did.add("let go");
                }
            };
        }
    }

    /** What was done by the end of each tick, until it is over (at most 30 ticks). */
    private static List<String> ticks(Host h, String steps) throws Exception {
        h.run = new Run<>(flow(steps), h);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            boolean over = h.run.tick();
            out.add(String.join(" ", h.did));
            h.did.clear();
            if (over) return out;
        }
        throw new AssertionError("still going: " + out);
    }

    @Test
    void withoutWaitsItIsDoneAtOnceInOrder() throws Exception {
        assertEquals(List.of("a b c"), ticks(new Host(), "[\"a\",{\"if\":{\"n\":1},\"then\":[\"b\"],\"else\":[\"x\"]},{\"if\":{\"n\":1},\"then\":[\"x\"]},\"c\"]"));
        assertEquals(List.of("a"), ticks(new Host(), "\"a\""), "one alone is a list of one");
    }

    @Test
    void aWaitTakesItsTicksOrEndsEarly() throws Exception {
        assertEquals(List.of("a", "", "b"), ticks(new Host(), "[\"a\",{\"wait\":2},\"b\"]"));
        assertEquals(List.of("a b"), ticks(new Host(), "[\"a\",{\"wait\":20,\"until\":{\"n\":1}},\"b\"]"), "what holds already is not waited for");
        assertEquals(List.of("a", "", "", "b"), ticks(new Host(), "[\"a\",{\"wait\":3,\"until\":{\"n\":9}},\"b\"]"), "what never holds is waited for no longer");
        Host h = new Host();
        Run<String> run = new Run<>(flow("[{\"wait\":20,\"until\":{\"go\":true}},\"b\"]"), h);
        assertFalse(run.tick() || run.tick());
        h.fields.addProperty("go", true);
        assertTrue(run.tick(), "the fields are asked as they are now");
    }

    @Test
    void aLoopEndsOneRoundATick() throws Exception {
        assertEquals(List.of("a", "a", "a b"), ticks(new Host(), "[{\"repeat\":[\"a\"],\"times\":3},\"b\"]"));
        assertEquals(List.of("a", "a b"), ticks(new Host(), "[{\"repeat\":[\"a\"],\"until\":{\"n\":{\"gte\":2}},\"times\":9},\"b\"]"));
        // The rounds of a loop within a loop are rounds too.
        assertEquals(List.of("a", "a", "a", "a"), ticks(new Host(), "[{\"repeat\":[{\"repeat\":[\"a\"],\"times\":2}],\"times\":2}]"));
        Run<String> forever = new Run<>(flow("[{\"repeat\":[{\"if\":{\"n\":-1},\"then\":[\"a\"]}],\"until\":{\"n\":-1}}]"), new Host());
        for (int i = 0; i < 1000; i++) assertFalse(forever.tick(), "a round that does nothing gives the tick back too");
    }

    @Test
    void aLeafMayTakeItsTimeAndItsResultIsAField() throws Exception {
        assertEquals(List.of("slow", "", "", "b"), ticks(new Host(), "[{\"do\":\"slow\",\"as\":\"r\"},{\"if\":{\"r\":\"late\"},\"then\":[\"b\"]}]"));
        assertEquals(List.of("a b"), ticks(new Host(), "[{\"do\":\"a\",\"as\":\"r\"},{\"if\":{\"r\":\"a!\"},\"then\":[\"b\"]}]"));
    }

    @Test
    void whatEndsItEarlyLetsGoOfWhatItHolds() throws Exception {
        Host h = new Host();
        h.run = new Run<>(flow("[{\"repeat\":[\"slow\"],\"times\":9},\"b\"]"), h);
        assertFalse(h.run.tick());
        h.run.stop();
        h.run.stop();
        assertTrue(h.run.over() && h.run.tick());
        assertEquals(List.of("slow", "let go"), h.did);
        assertEquals(List.of("a stop"), ticks(new Host(), "[\"a\",\"stop\",\"b\"]"), "a leaf may stop its own run");
        Host f = new Host();
        f.run = new Run<>(flow("[\"a\",\"fail\",\"b\"]"), f);
        assertThrows(IllegalStateException.class, f.run::tick);
        assertTrue(f.run.over() && f.did.equals(List.of("a", "fail")), "a failure ends it");
    }

    /** A host lets go of what a loop holds, however the loop ends: the inner one first. */
    @Test
    void aLoopThatIsOverIsSaidOnce() throws Exception {
        List<Integer> left = new ArrayList<>();
        class Told extends Host {
            @Override
            public void left(Flow.Repeat<String> loop) {
                left.add(loop.times());
            }
        }
        String nested = "[{\"repeat\":[{\"repeat\":[\"a\"],\"times\":2}],\"times\":1},\"b\"]";
        ticks(new Told(), nested);
        assertEquals(List.of(2, 1), left);
        left.clear();
        Told h = new Told();
        h.run = new Run<>(flow(nested), h);
        assertFalse(h.run.tick());
        h.run.stop();
        h.run.stop();
        assertEquals(List.of(2, 1), left, "stopped within both");
        left.clear();
        assertThrows(IllegalStateException.class, () -> ticks(new Told(), "[{\"repeat\":[\"fail\"],\"times\":3}]"));
        assertEquals(List.of(3), left, "failed within it");
    }

    @Test
    void howManyStepsIsTheHosts() throws Exception {
        JsonElement three = JsonParser.parseString("[\"a\",{\"wait\":0},\"a\"]");
        Flow.Leaves<String> words = (e, at) -> e.getAsString();
        assertEquals(3, Flow.parse(three, "x", words, 3, "").steps().size());
        assertThrows(RpcException.class, () -> Flow.parse(three, "x", words, 2, ""));
        assertEquals(List.of("a a"), ticks(new Host(), "[\"a\",{\"wait\":0},\"a\"]"), "no wait at all");
    }

    @Test
    void aProgramThatIsNoneIsRefusedWithItsPlace() throws Exception {
        for (String bad : new String[] {"[]", "[1]", "[{\"if\":{\"n\":1}}]", "[{\"if\":{},\"then\":[\"a\"]}]", "[{\"repeat\":[\"a\"]}]", "[{\"repeat\":[],\"times\":1}]",
                "[{\"repeat\":[\"a\"],\"times\":0}]", "[{\"wait\":-1}]", "[{\"wait\":1.5}]", "[{\"wait\":\"5\"}]", "[{\"wait\":72001}]", "[{\"wait\":1,\"as\":\"x\"}]",
                "[{\"do\":\"a\",\"as\":\"a.b\"}]", "[{\"if\":{\"n\":1},\"then\":[\"a\"],\"times\":3}]"}) {
            assertThrows(RpcException.class, () -> flow(bad), bad);
        }
        String said = assertThrows(RpcException.class, () -> flow("[\"a\",{\"if\":{\"n\":1},\"then\":[\"a\",{\"wait\":-1}]}]")).getMessage();
        assertTrue(said.contains("then.1.then.1.wait"), said);
        assertThrows(RpcException.class, () -> flow("[" + "\"a\",".repeat(64) + "\"a\"]"));
        assertThrows(RpcException.class, () -> flow("{\"repeat\":".repeat(10) + "[\"a\"]" + ",\"times\":1}".repeat(10)));
        Flow<String> f = flow("[{\"if\":{\"n\":1},\"then\":[\"a\"],\"else\":[{\"do\":\"b\",\"as\":\"r\"}]},{\"repeat\":[\"c\"],\"until\":{\"m\":1}},{\"wait\":1,\"until\":{\"k\":1}}]");
        assertEquals(List.of("a", "b", "c"), f.leaves());
        assertEquals(Set.of("r"), f.kept());
        assertEquals(3, f.conditions().size());
    }
}
