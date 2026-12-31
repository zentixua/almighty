package ua.zentix.almighty.rules;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.query.Condition;
import ua.zentix.almighty.stream.Streams;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rule tool: "persist: true (this world), \"server\" (every map) or false (this run)", and what a rule sees of its files. */
class KeptRulesTest {
    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    /** The rules of one map, on the server whose folder is {@code server}. */
    private static Rules on(Path server, Path world) {
        Rules r = new Rules(null, null, new Streams(), new HashMap<>(), world.resolve("rules.json"), server.resolve("rules.json"));
        r.load();
        return r;
    }

    private static JsonObject add(Rules r, String name, String persist) throws RpcException {
        return r.add(RuleSpec.parse(new Args(json("{\"on\":\"player/{p}\",\"claim\":true,\"name\":\"" + name + "\",\"persist\":" + persist
                + ",\"then\":[{\"deliver\":\"mind/" + name + "\"}]}"))));
    }

    private static String states(Rules r) {
        StringBuilder out = new StringBuilder();
        for (JsonElement e : r.describe()) out.append(e.getAsJsonObject().get("name").getAsString()).append(':').append(e.getAsJsonObject().get("state").getAsString()).append(' ');
        return out.toString().strip();
    }

    private static void remove(Rules r, String name) throws RpcException {
        r.remove(new Args(json("{\"name\":\"" + name + "\"}")), c -> true);
    }

    /** A condition on a file the rule does not read never holds: a forgotten {@code files} makes no rule that always fires. */
    @Test
    void aConditionOnAFileNobodyReadsNeverHolds(@TempDir Path tmp) throws Exception {
        Rules r = on(tmp.resolve("config"), tmp.resolve("one"));
        try {
            add(r, "all", "true");
            assertEquals("all", r.claims().target("player/ann", json("{\"stream\":\"player/ann\"}"), null));
            r.add(RuleSpec.parse(new Args(json("{\"on\":\"player/{p}\",\"claim\":true,\"priority\":5,\"name\":\"war\",\"when\":{\"files.war.on\":true},"
                    + "\"then\":[{\"deliver\":\"mind/war\"}]}"))));
            assertEquals("all", r.claims().target("player/ann", json("{\"stream\":\"player/ann\"}"), null));
        } finally {
            r.stop();
        }
    }

    /** Docs: "What the server turned off stays off after a restart"; made anew, or its file changed, it is on. */
    @Test
    void whatWasTurnedOffStaysOff(@TempDir Path tmp) throws Exception {
        Path server = tmp.resolve("config"), one = tmp.resolve("one"), files = tmp.resolve("files");
        String owners = "{\"on\":\"chat\",\"every\":20,\"script\":\"%s\"}", route = "{\"on\":\"chat\",\"then\":[{\"command\":\"say x\"}]}";
        Files.createDirectories(files);
        Files.writeString(files.resolve("own.json"), owners.formatted("1"));
        Files.writeString(files.resolve("route.json"), route);
        Rules first = on(server, one);
        add(first, "here", "true");
        // As a script gives it: a number made in Java, a null that says "is not there".
        JsonObject made = json("{\"on\":\"chat\",\"name\":\"made\",\"when\":{\"winner\":null},\"then\":[{\"command\":\"say x\"}]}");
        made.addProperty("every", 20);
        first.add(RuleSpec.parse(new Args(made)));
        add(first, "always", "\"server\"");
        first.files(null, files, 0);
        for (Rule r : java.util.List.copyOf(first.ordered())) r.turnOff("ten errors");
        first.stop();
        Rules next = on(server, one);
        next.files(null, files, 0);
        assertEquals("always:off here:off made:off own:off route:on", sorted(next), "all but the owner's standing order");
        assertTrue(next.describe().toString().contains("\"winner\":null"), "what it was given: " + next.describe());
        assertTrue(next.describe().toString().contains("ten errors"), "why: " + next.describe());
        JsonObject taken = next.ordered().stream().filter(r -> r.label().equals("made")).findFirst().orElseThrow().spec.params().deepCopy();
        remove(next, "made");
        assertEquals(null, next.putBack(taken, 0, "ten errors", java.util.Set.of()), "an undo brings it back as it was: off");
        assertEquals("always:off here:off made:off own:off route:on", sorted(next));
        add(next, "here", "true");
        remove(next, "own");
        next.stop();
        Rules after = on(server, one);
        after.files(null, files, 0);
        assertEquals("always:off here:on made:off own:on route:on", sorted(after), "made anew, or removed and read again");
        for (Rule r : java.util.List.copyOf(after.ordered())) r.turnOff("again");
        after.stop();
        Files.writeString(files.resolve("own.json"), owners.formatted("2"));
        Rules last = on(server, one);
        try {
            last.files(null, files, 0);
            assertEquals("always:off here:off made:off own:on route:on", sorted(last), "a file that changed is another rule");
        } finally {
            last.stop();
        }
    }

    private static String sorted(Rules r) {
        return java.util.Arrays.stream(states(r).split(" ")).sorted().collect(java.util.stream.Collectors.joining(" "));
    }

    /** A rule saved in the form before: its script beside then runs last, its file step's set is the whole text. Given so today, both are refused with the way that works. */
    @Test
    void aRuleOfBeforeStillLoads() throws Exception {
        String old = "{\"on\":\"chat\",\"script\":\"1 + 1\",\"then\":[{\"if\":{\"a\":1},\"then\":[{\"file\":{\"path\":\"a.md\",\"set\":\"x\"}}]},{\"file\":{\"path\":\"client/p\",\"set\":{\"data\":{}}}}]}";
        RuleSpec s = RuleSpec.saved(json(old), 0);
        assertEquals("[{\"if\":{\"a\":1},\"then\":[{\"file\":{\"path\":\"a.md\",\"text\":\"x\"}}]},{\"file\":{\"path\":\"client/p\",\"text\":{\"data\":{}}}},{\"script\":\"1 + 1\"}]", s.params().get("then").toString());
        assertFalse(s.params().has("script"));
        Rules r = new Rules(null, null, new Streams(), new HashMap<>(), null);
        try {
            JsonObject before = json(old), after = json(old.replace("1 + 1", "2 + 2"));
            before.addProperty("name", "x");
            after.addProperty("name", "x");
            r.add(RuleSpec.saved(after, 0));
            assertEquals(Rules.Back.DONE, r.changeBack("x", after, before, null), "a change recorded in the old form is undone");
            assertTrue(r.ordered().getFirst().spec.params().toString().contains("1 + 1"));
            assertEquals(Rules.Back.DONE, r.takeBack(99, "x", before), "and an add");
        } finally {
            r.stop();
        }
        s.close();
        assertTrue(assertThrows(RpcException.class, () -> RuleSpec.parse(new Args(json(old)))).getMessage().contains("a step of then"));
        for (String[] c : new String[][] {{"\"set\":\"x\"", "text is the whole text"}, {"\"text\":\"x\",\"edit\":{\"a\":1}", "exactly one"}, {"\"edit\":{}", "file.edit"}, {"\"edit\":\"x\"", "file.edit"}}) {
            RpcException e = assertThrows(RpcException.class, () -> RuleSpec.parse(new Args(json("{\"on\":\"chat\",\"then\":[{\"file\":{\"path\":\"a.json\"," + c[0] + "}}]}"))), c[0]);
            assertTrue(e.getMessage().contains(c[1]), e.getMessage());
        }
        assertEquals("{\"teams.red\":5,\"by\":\"Ann says <hi>\"}", Declarative.fillEdit(json("{\"teams.{team}\":\"{n}\",\"by\":\"{who} says {what}\"}"),
                json("{\"team\":\"red\",\"n\":5,\"who\":\"Ann\",\"what\":\"<hi>\"}")).toString().replace("\\u003c", "<").replace("\\u003e", ">"));
        assertThrows(Declarative.Unsafe.class, () -> Declarative.fillEdit(json("{\"a\":\"{gone}\"}"), json("{}")), "a field that is not there takes nothing away");
        assertThrows(Declarative.Unsafe.class, () -> Declarative.fillEdit(json("{\"teams.{team}\":1}"), json("{\"team\":\"a b\"}")), "a field's name is plain");
    }

    /** Docs: "It is kept over a restart"; the mark of a rule that is off does not ask whether it rests. */
    @Test
    void aRuleAtRestStaysSo(@TempDir Path tmp) throws Exception {
        Path server = tmp.resolve("config"), one = tmp.resolve("one");
        Rules first = on(server, one);
        add(first, "here", "true");
        first.pause("here", true, c -> true);
        assertEquals("here:paused", states(first));
        first.stop();
        Rules next = on(server, one);
        assertEquals("here:paused", states(next));
        next.ordered().getFirst().turnOff("test");
        next.pause("here", false, c -> true);
        next.stop();
        Rules after = on(server, one);
        try {
            assertEquals("here:off", states(after));
            RuleSpec was = after.given("here", c -> true);
            after.change(was, RuleSpec.changed(was, new Args(json("{\"on\":\"player/{p}\",\"claim\":true,\"name\":\"here\",\"limit\":4,\"then\":[{\"deliver\":\"mind/here\"}]}")), true, 0, false, false));
            assertEquals("here:on", states(after), "mended");
            assertThrows(RpcException.class, () -> after.change(was, was), "changed meanwhile");
            RuleSpec now = after.given("here", c -> true);
            assertTrue(assertThrows(RpcException.class, () -> after.change(now, RuleSpec.changed(now, new Args(json("{\"on\":\"player/{p}\",\"claim\":true,\"name\":\"here\",\"persist\":\"server\","
                    + "\"then\":[{\"deliver\":\"mind/here\"}]}")), true, 0, false, false))).getMessage().contains("only as a new one"), "the server's own of the name is not written over");
            // Set to what it was, a rule that is off goes on; the undo of that is off again, not at rest.
            after.ordered().getFirst().turnOff("test");
            RuleSpec same = after.given("here", c -> true);
            after.change(same, RuleSpec.changed(same, new Args(json("{\"on\":\"player/{p}\",\"claim\":true,\"name\":\"here\",\"limit\":4,\"paused\":false,\"then\":[{\"deliver\":\"mind/here\"}]}")), true, 0, false, false));
            assertEquals("here:on", states(after));
            assertEquals(Rules.Back.DONE, after.changeBack("here", after.given("here", c -> true).params(), same.params(), "test"));
            assertEquals("here:off", states(after));
        } finally {
            after.stop();
        }
    }

    /** What can never come true is refused as the rule is made; a saved one goes on as it was. */
    @Test
    void whatNeverFiresIsRefused() throws Exception {
        String then = ",\"then\":[{\"command\":\"say x\"}]}";
        for (String[] c : new String[][] {
                {"{\"on\":\"tick:20\",\"when\":{\"player\":\"Ann\"}" + then, "tick:<n> has no field player; it has tick, type"},
                {"{\"on\":\"clock:every 60s\",\"when\":{\"any\":[{\"time\":{\"exists\":false},\"hour\":3},{\"hour\":3}]}" + then, "a clock has no field hour"},
                {"{\"on\":\"chat\",\"files\":{\"war\":\"war.json\"},\"when\":{\"files.wars.on\":true}" + then, "files names no files.wars.on; it has war"},
                {"{\"on\":\"chat\",\"files\":{\"war\":\"war.json\"},\"when\":{\"files.\":true}" + then, "files names no files.; it has war"},
                {"{\"on\":\"chat\",\"then\":[{\"say\":[{\"to\":\"to/{player}\",\"txt\":\"x\"}]}]}", "say: deliveries[0]"},
                {"{\"on\":\"chat\",\"then\":[{\"wait\":1},{\"say\":[{\"to\":\"to/@near({pos.0},{pos.1},{pos.2},9)\",\"text\":\"x\",\"style\":\"big\"}]}]}", "chat, title"}}) {
            RpcException e = assertThrows(RpcException.class, () -> RuleSpec.parse(new Args(json(c[0]))), c[0]);
            assertTrue(e.status() == 400 && e.getMessage().contains(c[1]), e.getMessage());
            RuleSpec.saved(json(c[0]), 0);
        }
        RuleSpec.parse(new Args(json("{\"on\":\"chat\",\"then\":[{\"say\":[{\"to\":\"to/{player}\",\"text\":\"x\",\"style\":\"title\"},{\"to\":\"{to}\",\"text\":\"x\"},"
                + "{\"to\":\"to/@a[gamemode={mode}]\",\"text\":\"x\"},{\"to\":\"to/@{who}\",\"text\":\"x\"}]}]}")));
        // One that holds without the field is told, not refused.
        RuleSpec holds = RuleSpec.parse(new Args(json("{\"on\":\"clock:every 60s\",\"when\":{\"any\":[{\"missed\":1},{\"hour\":3}]}" + then)));
        assertTrue(NeverFires.note(new Streams(), holds, Streams.ALL).contains("a clock has no field hour"));
    }

    /** A stream's events hold what whoever appends them says: what none has had is told, not refused. */
    @Test
    void aFieldNoEventHadIsTold() throws Exception {
        Streams s = new Streams();
        RuleSpec slip = RuleSpec.parse(new Args(json("{\"on\":\"game/duel\",\"when\":{\"winer\":\"Ann\",\"type\":\"duel\"},\"then\":[{\"command\":\"say x\"}]}")));
        assertEquals(null, NeverFires.note(s, slip, Streams.ALL), "nothing came yet");
        s.append("game/duel", Streams.Source.SERVER, json("{\"type\":\"duel\",\"winner\":\"Ann\"}"));
        s.append("chat", Streams.Source.SERVER, json("{\"winer\":\"Ann\"}"));
        String note = NeverFires.note(s, slip, Streams.ALL);
        assertTrue(note.contains("none of the 1 events on game/duel so far has winer:"), note);
        assertEquals(null, NeverFires.note(s, slip, e -> null), "nothing of what the caller may not read");
        s.append("game/duel", Streams.Source.SERVER, json("{\"type\":\"duel\",\"winer\":\"Bob\"}"));
        assertEquals(null, NeverFires.note(s, slip, Streams.ALL));
        RuleSpec without = RuleSpec.parse(new Args(json("{\"on\":\"game/duel\",\"when\":{\"draw\":{\"exists\":false}},\"then\":[{\"command\":\"say x\"}]}")));
        assertEquals(null, NeverFires.note(s, without, Streams.ALL), "it holds for what is not there");
        RuleSpec bound = RuleSpec.parse(new Args(json("{\"on\":\"player/{p}\",\"when\":{\"p\":\"ann\",\"from\":\"Ann\"},\"then\":[{\"command\":\"say x\"}]}")));
        s.append("player/ann", Streams.Source.SERVER, json("{\"player\":\"Ann\"}"));
        assertEquals(null, NeverFires.note(s, bound, Streams.ALL), "what the rule adds itself");
    }

    @Test
    void aServersRuleIsOnEveryMap(@TempDir Path tmp) throws Exception {
        Path server = tmp.resolve("config"), one = tmp.resolve("one"), two = tmp.resolve("two");
        UUID ann = UUID.randomUUID();
        Rules first = on(server, one);
        try {
            assertTrue(add(first, "run", "false").get("kept").getAsString().contains("until the server restarts"));
            assertTrue(add(first, "here", "true").get("kept").getAsString().contains("a new map starts without it"));
            assertFalse(Files.exists(server.resolve("rules.json")), "no file for a server that keeps none");
            JsonObject kept = add(first, "always", "\"server\"");
            assertTrue(kept.get("kept").getAsString().contains("every new one") && kept.get("persist").getAsString().equals("server"), kept.toString());
            assertTrue(first.claims().release("always", ann, "ann"));
        } finally {
            first.stop();
        }
        Rules next = on(server, two);
        try {
            assertEquals("always:on", states(next));
            assertFalse(next.claims().release("always", ann, "ann"), "who took their lines back stays heard on the next map");
        } finally {
            next.stop();
        }
        Rules back = on(server, one);
        try {
            assertEquals("always:on here:on", states(back));
            remove(back, "always");
        } finally {
            back.stop();
        }
        Rules after = on(server, two);
        try {
            assertEquals("", states(after), "removed on one map, gone on every one");
        } finally {
            after.stop();
        }
    }

    @Test
    void aWorldsOwnRuleOfTheNameLeavesTheServers(@TempDir Path tmp) throws Exception {
        Path server = tmp.resolve("config"), one = tmp.resolve("one"), two = tmp.resolve("two");
        Rules first = on(server, one);
        add(first, "greet", "true");
        first.stop();
        Rules next = on(server, two);
        add(next, "greet", "\"server\"");
        next.stop();
        Rules back = on(server, one);
        try {
            assertEquals("greet:on greet:unloaded", states(back));
            // Changing this world's own never deletes the one the other maps use.
            add(back, "greet", "true");
            assertEquals("greet:on greet:unloaded", states(back));
        } finally {
            back.stop();
        }
        Rules other = on(server, two);
        try {
            assertEquals("greet:on", states(other));
        } finally {
            other.stop();
        }
    }

    @Test
    void aTakeBackGoesWithARuleKeptLonger(@TempDir Path tmp) throws Exception {
        Rules r = on(tmp.resolve("config"), tmp.resolve("one"));
        UUID ann = UUID.randomUUID();
        try {
            add(r, "duel", "true");
            assertTrue(r.claims().release("duel", ann, "ann"));
            add(r, "duel", "\"server\"");
            assertFalse(r.claims().release("duel", ann, "ann"), "her lines stay hers");
            assertEquals("duel:on", states(r));
        } finally {
            r.stop();
        }
    }

    /** What the change of {@code id} did is put back as {@code RuleUndo} does it. */
    private static void undone(Rules r, JsonObject added, JsonObject replaced, JsonObject unloaded) {
        assertEquals(Rules.Back.DONE, r.takeBack(added.get("rule").getAsLong(), added.get("name").getAsString(), r.spec(added.get("rule").getAsLong())));
        if (replaced != null) assertEquals(null, r.putBack(replaced, 0, null, java.util.Set.of()));
        if (unloaded != null) assertEquals(null, r.putBackUnloaded(unloaded));
    }

    @Test
    void anUndoPutsBothHomesBack(@TempDir Path tmp) throws Exception {
        Path server = tmp.resolve("config"), one = tmp.resolve("one"), two = tmp.resolve("two");
        UUID ann = UUID.randomUUID();
        Rules first = on(server, one);
        add(first, "greet", "true");
        first.stop();
        Rules next = on(server, two);
        add(next, "greet", "\"server\"");
        // Never replaced by one that lasts less: it would be gone on every other map.
        for (String less : new String[] {"true", "false"}) assertEquals(409, assertThrows(RpcException.class, () -> add(next, "greet", less)).status());
        next.stop();
        Rules back = on(server, one);
        try {
            JsonObject own = back.spec(1);
            JsonObject waits = null;
            for (JsonElement e : back.describe()) if (e.getAsJsonObject().get("state").getAsString().equals("unloaded")) waits = e.getAsJsonObject();
            JsonObject entry = new JsonObject();
            entry.add("spec", waits.get("spec"));
            entry.add("error", waits.get("error"));
            undone(back, add(back, "greet", "true"), own, null);
            assertEquals("greet:on greet:unloaded", states(back), "an edit of the world's own");
            assertTrue(back.claims().release("greet", ann, "ann"));
            undone(back, add(back, "greet", "\"server\""), own, entry);
            assertEquals("greet:on greet:unloaded", states(back), "made the server's and undone");
            assertFalse(back.claims().release("greet", ann, "ann"), "Ann's lines stay hers through it");
            // Somebody who may not touch the owner's rules replaces none that only waits.
            assertThrows(RpcException.class, () -> back.add(RuleSpec.parse(new Args(json("{\"on\":\"chat\",\"name\":\"greet\",\"persist\":\"server\",\"then\":[{\"command\":\"list\"}]}")),
                    new Declarative.Creator("gm", ann, "ann"), true, 0), c -> c != Declarative.Creator.OWNER));
        } finally {
            back.stop();
        }
        Rules other = on(server, two);
        assertEquals("greet:on", states(other), "the other map's is untouched");
        other.stop();
    }

    /** An older world's rule without a name gets one, and the server's rules are there still. */
    @Test
    void aRuleWithoutANameCostsNoOther(@TempDir Path tmp) throws Exception {
        Path server = tmp.resolve("config"), one = tmp.resolve("one");
        Rules first = on(server, one);
        add(first, "always", "\"server\"");
        first.stop();
        Files.createDirectories(one);
        Files.writeString(one.resolve("rules.json"), "{\"rules\":[{\"on\":\"chat\",\"persist\":true,\"then\":[{\"command\":\"list\"}]}]}");
        Rules next = on(server, one);
        String had = states(next);
        next.stop();
        Rules again = on(server, one);
        try {
            assertTrue(had.contains("always:on") && had.contains("rule-"), had);
            assertEquals(had, states(again), "the same name again, and nothing lost");
        } finally {
            again.stop();
        }
    }

    @Test
    void persistSaysHowLong() {
        assertThrows(RpcException.class, () -> RuleSpec.parse(new Args(json("{\"on\":\"chat\",\"name\":\"x\",\"persist\":\"forever\",\"then\":[{\"command\":\"list\"}]}"))));
        assertThrows(RpcException.class, () -> RuleSpec.parse(new Args(json("{\"on\":\"chat\",\"persist\":\"server\",\"then\":[{\"command\":\"list\"}]}"))),
                "one without a name could not be removed on another map");
    }

    @Test
    void whatARuleSeesOfItsFiles() throws Exception {
        assertEquals("3", Declarative.fill("{files.s.red}", files("{\"red\":3}", "games/war/s.json"), true));
        assertEquals("a plan", Declarative.fill("{files.s}", files("a plan", "notes/plan.md"), false));
        assertTrue(Condition.parse(json("{\"files.s\":{\"exists\":false}}"), "when").holds(files(null, "games/none.json")), "none, or not theirs to read");
        assertThrows(IllegalStateException.class, () -> Declarative.content("games/war/s.json", "{red"));
        // Read, copied and written as text on the server thread: one that would overflow its stack is refused.
        assertThrows(IllegalStateException.class, () -> Declarative.content("games/war/s.json", "[".repeat(1000) + "]".repeat(1000)));
        // A mind reads a file itself, and sees who wrote it: its text never comes as the rule's own words.
        for (String then : new String[] {"{\"deliver\":\"mind/judge\",\"note\":\"{files.s}\"}", "{\"say\":[{\"to\":\"mind/judge\",\"text\":\"{files.s.red}\"}]}"}) {
            assertThrows(RpcException.class, () -> parse(then, "games/war/s.json"), then);
        }
        for (String path : new String[] {"policy.toml", "norms.md", "catalog/blocks", "../x.json"}) {
            assertThrows(RpcException.class, () -> parse("{\"command\":\"list\"}", path), path);
        }
        // What a file holds is no player's place: it needs no right to look at players; the event's own fields do.
        assertFalse(parse("{\"command\":\"say {files.s.pos}\"}", "games/war/s.json").fillsFields());
        assertTrue(parse("{\"command\":\"say {files.s.pos} {x}\"}", "games/war/s.json").fillsFields());
    }

    /** What a condition asks of the event is read from it, however deep it stands: its words' author goes along ({@code Json#fields}). */
    @Test
    void aConditionOnBothTheEventAndAFileIsAskedOnceBothAreThere() throws Exception {
        Declarative.Decl d = Declarative.parse(json("{\"player\":\"Ann\",\"files.s.on\":true,\"any\":[{\"entity.name\":\"Cow\"},{\"not\":{\"files.s.red\":3}}]}"),
                JsonParser.parseString("[\"cancel\"]"), json("{\"s\":\"games/war/s.json\"}"));
        assertEquals(java.util.Set.of("player", "entity"), d.asked());
        assertEquals(java.util.Set.of("player"), d.whenEvent().paths());
        assertEquals(java.util.Set.of("files.s.on"), d.whenFiles().paths());
        assertEquals(java.util.Set.of("entity.name", "files.s.red"), d.whenBoth().paths());
        assertEquals(java.util.Set.of("files", "player"), Declarative.parse(json("{\"any\":[{\"files.s\":1},{\"player\":1}]}"),
                JsonParser.parseString("[\"cancel\"]")).asked(), "without files of its own they are fields of the event");
    }

    private static Declarative.Decl parse(String then, String path) throws RpcException {
        return Declarative.parse(null, JsonParser.parseString("[" + then + "]"), json("{\"s\":\"" + path + "\"}"));
    }

    private static JsonObject files(String text, String path) {
        JsonObject read = new JsonObject(), f = new JsonObject();
        read.add("s", Declarative.content(path, text));
        f.add(Declarative.FILES, read);
        return f;
    }
}
