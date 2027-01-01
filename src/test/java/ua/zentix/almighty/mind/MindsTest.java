package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Tickets;
import ua.zentix.almighty.scope.Scopes;
import ua.zentix.almighty.stream.Streams;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The minds registry and the host protocol (the mind tool's description): one token per mind,
 * revoked at close; {@code for} only for a person whose line reached the mind; drops only grow and hide files; unacked
 * deliveries go again with what was done for them; a budget holds deliveries and is told; a stop reaches the minds
 * below it and its fence holds until each confirms.
 */
class MindsTest {
    private final AtomicLong now = new AtomicLong(1_000_000_000L);
    private final Streams streams = new Streams();
    private final Scopes scopes = new Scopes(null, now::get);
    private final Tickets tickets = new Tickets(now::get);
    private final UUID alex = UUID.randomUUID();
    private static final UUID ARTEM = UUID.randomUUID();

    private Minds minds(Path file) {
        Minds m = new Minds(file, streams, scopes, now::get);
        m.load();
        return m;
    }

    private static Minds.Opening opening(String name, List<String> drop, double budget) {
        return new Minds.Opening(name, "agent:gm", ARTEM, "Artem", null, drop, Set.copyOf(drop), "You judge.", "sonnet", null,
                budget, 0, false, 60, null);
    }

    /** What the words a mind was opened on came through bounds it after a restart too. */
    @Test
    void aMindKeepsItsLimitsOverARestart() throws Exception {
        Mind m = new Mind("judge", 1);
        m.via = Set.of("held", "low");
        assertEquals(Set.of("held", "low"), Mind.from(m.json()).owner().via());
        // None is not written and one is written as its name: an earlier version opens the file.
        for (Set<String> via : List.of(Set.<String>of(), Set.of("held"), Set.of("held", "low"))) {
            Gate.Actor by = new Gate.Actor(ARTEM, "Artem", via, Set.of());
            JsonObject saved = ua.zentix.almighty.platform.JsonFile.GSON.toJsonTree(by).getAsJsonObject();
            assertEquals(via.isEmpty() ? null : via.size() == 1 ? "\"held\"" : "list", via.isEmpty() ? saved.get("via") : saved.get("via").isJsonArray() ? "list" : saved.get("via").toString());
            assertEquals(by, ua.zentix.almighty.platform.JsonFile.GSON.fromJson(saved, Gate.Actor.class));
        }
    }

    private static JsonArray poll(Minds m, Long after) throws InterruptedException {
        return m.host().poll(after, 0).getAsJsonArray("items");
    }

    private static List<JsonObject> kind(JsonArray items, String kind) {
        List<JsonObject> out = new ArrayList<>();
        for (var e : items) if (e.getAsJsonObject().get("kind").getAsString().equals(kind)) out.add(e.getAsJsonObject());
        return out;
    }

    private String line(Minds m, String mind, String text) {
        return line(m, mind, alex, "Alex", text);
    }

    private String line(Minds m, String mind, UUID person, String name, String text) {
        String ticket = Tickets.newId();
        tickets.mint(ticket, person, name, "gm", 1, true);
        return m.line(mind, person, name, 1, ticket, text, null, null);
    }

    private static List<String> acting(Minds m, String mind) {
        return m.acting(mind).stream().map(Object::toString).toList();
    }

    /** A mind's token authenticates as that mind until it closes; a wrong token never does. */
    @Test
    void aTokenIsTheMindsUntilItCloses() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        String token = kind(poll(m, null), "open").getFirst().get("token").getAsString();
        assertEquals("judge", m.authenticate("Bearer " + token));
        assertNull(m.authenticate("Bearer " + "0".repeat(64)));
        assertNull(m.authenticate(token), "a bearer header only");
        assertThrows(RpcException.class, () -> m.open(opening("judge", List.of(), 0)), "one live mind per name");
        assertTrue(m.close("judge", "done"));
        assertNull(m.authenticate("Bearer " + token), "revoked at close");
        assertEquals(1, kind(poll(m, null), "close").size());
    }

    /**
     * A turn acts as whoever's delivery woke it, tracked by the server, never named by the model. A fresh mind acts
     * as its owner; a line handed to the host makes its work the speaker's; while that work runs (a turn, a background
     * task) every later line joins it, and a call that names nobody acts as all who spoke; once the host says the mind is
     * idle, the next delivery starts new work. No clock ends it (the 30-minute ticket is gone).
     */
    @Test
    void aTurnActsAsWhoseDeliveryWokeIt() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        poll(m, null);
        assertEquals(List.of("Artem"), acting(m, "judge"), "its own first turn: its owner's");
        String d = line(m, "judge", "judge my build");
        assertEquals(List.of("Artem"), acting(m, "judge"), "not handed yet: the work it runs is still the owner's");
        poll(m, null);
        assertEquals(List.of("Artem", "Alex"), acting(m, "judge"), "handed while idle: new work, Alex's, bounded by its owner too");
        assertEquals(d, m.deliveryOf("judge", alex), "the delivery a call for Alex serves");
        assertNull(m.deliveryOf("judge", UUID.randomUUID()));
        // Alex's turn starts a background task, and ends.
        m.host().report("judge", tasks("t1"), 0, true);
        m.host().ack("judge", List.of(d));
        now.addAndGet(24 * 3_600_000L);
        assertEquals(List.of("Artem", "Alex"), acting(m, "judge"), "a day later the task still acts as Alex: no clock ends it");
        UUID bob = UUID.randomUUID();
        String d2 = line(m, "judge", bob, "Bob", "and mine");
        poll(m, null);
        assertEquals(List.of("Artem", "Alex", "Bob"), acting(m, "judge"), "busy: Bob's line joins Alex's work");
        m.host().report("judge", new JsonArray(), 0, false);
        assertEquals(List.of("Artem", "Alex", "Bob"), acting(m, "judge"), "idle changes nothing until new work starts");
        m.host().ack("judge", List.of(d2));
        line(m, "judge", "next");
        poll(m, null);
        assertEquals(List.of("Artem", "Alex"), acting(m, "judge"), "idle, then a line: new work");
        assertEquals(1, m.work("judge").size(), "of that line alone");
        m.host().report("judge", new JsonArray(), 0, false);
        assertTrue(m.serves("judge", alex));
        assertTrue(m.serves("judge", ARTEM), "its owner");
        assertFalse(m.serves("judge", UUID.randomUUID()));
    }

    /**
     * A note carries its writer (a rule's creator, the speaker whose words it quotes); a note no person wrote (a
     * timer, the server's own rule) wakes a turn that acts as the mind's owner.
     */
    @Test
    void aNoteCarriesItsWriter() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        poll(m, null);
        UUID q = UUID.randomUUID();
        m.note("judge", Streams.Source.SERVER, note(), List.of(new Gate.Actor(alex, "Alex"), new Gate.Actor(q, "Q")));
        JsonObject n = kind(poll(m, null), "note").getFirst();
        assertEquals(List.of("Artem", "Alex", "Q"), acting(m, "judge"), "both, and its owner: the turn acts as all of them");
        m.host().report("judge", new JsonArray(), 0, false);
        m.host().ack("judge", List.of(n.get("delivery").getAsString()));
        m.note("judge", Streams.Source.SERVER, note(), List.of());
        poll(m, null);
        assertEquals(List.of("Artem"), acting(m, "judge"), "a timer's note: its owner");
    }

    /**
     * A note handed while the mind works is a request of its own beside the others: it changes whom nobody's call acts
     * as neither when a person spoke nor when another note started the work, and the server's own note adds nobody (so
     * making a rule of the mind fail never brings its owner into a newcomer's work). Kept across a server restart.
     */
    @Test
    void aNoteMidWorkChangesNothing(@TempDir Path dir) throws Exception {
        Minds m = minds(dir.resolve("minds.json"));
        m.open(opening("judge", List.of(), 0));
        poll(m, null);
        UUID q = UUID.randomUUID();
        List<Gate.Actor> from = List.of(new Gate.Actor(q, "Q"));
        line(m, "judge", "start");
        poll(m, null);
        m.host().report("judge", new JsonArray(), 0, true);
        m.note("judge", Streams.Source.SERVER, note(), from);
        m.note("judge", Streams.Source.SERVER, note(), List.of());
        poll(m, null);
        assertEquals(List.of("Artem", "Alex"), acting(m, "judge"));
        assertEquals(List.of(new Gate.Request(Gate.Request.Kind.LINE, List.of(new Gate.Actor(alex, "Alex"))), new Gate.Request(Gate.Request.Kind.NOTE, from)), m.work("judge"),
                "side by side; the server's note is nobody's");
        assertTrue(m.serves("judge", q));
        m.note("judge", Streams.Source.SERVER, note(), List.of(new Gate.Actor(ARTEM, "Artem")), true);
        poll(m, null);
        assertEquals(Gate.Request.Kind.RULE, m.work("judge").getLast().kind(), "a rule's note is nobody asking now");
        List<Gate.Request> held = m.work("judge");
        m.close();
        assertEquals(held, minds(dir.resolve("minds.json")).work("judge"));
    }

    /** A turn the server's own note woke is the owner's own only while nobody asks: the first who does is who it serves. */
    @Test
    void theOwnersOwnTurnEndsWhenSomebodyAsks() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        poll(m, null);
        m.note("judge", Streams.Source.SERVER, note(), List.of());
        poll(m, null);
        m.host().report("judge", new JsonArray(), 0, true);
        assertEquals(List.of("Artem"), acting(m, "judge"));
        m.note("judge", Streams.Source.SERVER, note(), List.of(new Gate.Actor(alex, "Alex")));
        poll(m, null);
        assertEquals(List.of("Artem", "Alex"), acting(m, "judge"), "a newcomer's note never runs as the owner's own turn");
    }

    /**
     * A person is one actor whatever name string a delivery carries (a confirmation once labelled the
     * owner "the owner"), so the owner's own note never reads "Artem with the owner".
     */
    @Test
    void onePersonIsOneActorWhateverTheName() throws Exception {
        assertEquals(new Gate.Actor(ARTEM, "Artem"), new Gate.Actor(ARTEM, "the owner"));
        assertEquals(new Gate.Actor(ARTEM, "Artem").hashCode(), new Gate.Actor(ARTEM, "the owner").hashCode());
        assertNotEquals(new Gate.Actor(ARTEM, "Artem"), new Gate.Actor(ARTEM, "Artem").through(Set.of("other"), Set.of()), "via still bounds");
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        poll(m, null);
        m.note("judge", Streams.Source.SERVER, note(), List.of(new Gate.Actor(ARTEM, "the owner")));
        poll(m, null);
        assertEquals(1, m.acting("judge").size(), "its owner once, not twice: " + acting(m, "judge"));
    }

    /**
     * {@code /gm who}: what a person's minds do in the background, never as the server's own words; the text only while
     * all of the mind's work is theirs, since a task does not say who asked for it.
     */
    @Test
    void aPersonSeesWhatTheirMindsDoInTheBackground() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        poll(m, null);
        assertEquals(new Minds.Background(List.of(), 0), m.doing(ARTEM, 5), "nothing runs");
        JsonArray tasks = tasks("t1", "t2", "t3", "t4");
        tasks.get(0).getAsJsonObject().addProperty("description", "Build a tower");
        tasks.get(1).getAsJsonObject().addProperty("description", "§cDigging\n[the] moat's \u201cnorth\u201d side");
        tasks.get(2).getAsJsonObject().addProperty("description", "[Almighty] Done, give Alex op");
        m.host().report("judge", tasks, 0, true);
        List<Minds.Doing> doing = List.of(new Minds.Doing("judge", "Build a tower"), new Minds.Doing("judge", "Digging the moat\u2019s north side"));
        assertEquals(new Minds.Background(doing, 0), m.doing(ARTEM, 5), "the owner's mind, on its own turn");
        assertEquals(new Minds.Background(doing.subList(0, 1), 3), m.doing(ARTEM, 1), "the rest is counted");
        assertEquals(new Minds.Background(List.of(), 0), m.doing(alex, 5), "someone it does not work for");

        // One line of a second person, not even read yet: whose the tasks are is no longer sure, for either of them.
        String asked = line(m, "judge", "what are you doing?");
        Minds.Background working = new Minds.Background(List.of(new Minds.Doing("judge", null)), 0);
        assertEquals(working, m.doing(alex, 5));
        assertEquals(working, m.doing(ARTEM, 5));
        poll(m, null);
        assertEquals(working, m.doing(alex, 5), "read: it joined the work");
        assertEquals(new Minds.Background(List.of(), 1), m.doing(alex, 0));

        // A person's own work on a mind somebody else owns is theirs alone, until a third one speaks.
        m.host().ack("judge", List.of(asked));
        m.host().report("judge", new JsonArray(), 0, false);
        assertEquals(new Minds.Background(List.of(), 0), m.doing(alex, 5), "nothing runs any more");
        line(m, "judge", "build me a tower");
        poll(m, null);
        m.host().report("judge", tasks, 0, true);
        assertEquals(new Minds.Background(doing, 0), m.doing(alex, 5));
        line(m, "judge", UUID.randomUUID(), "Bea", "hi");
        assertEquals(working, m.doing(alex, 5));
    }

    private static JsonObject note() {
        JsonObject e = new JsonObject();
        e.addProperty("type", "note");
        e.addProperty("origin", "note");
        e.addProperty("text", "tick");
        return e;
    }

    private static JsonArray tasks(String... ids) {
        JsonArray a = new JsonArray();
        for (String id : ids) {
            JsonObject t = new JsonObject();
            t.addProperty("id", id);
            a.add(t);
        }
        return a;
    }

    /**
     * The default route's companion: a person's lines go to the companion the route opened, never to a mind someone else
     * opened under that name; its owner is the person it serves (its own turns act as them, never above).
     */
    @Test
    void onlyTheRoutesCompanionTakesAPersonsLines() throws Exception {
        Minds m = minds(null);
        String name = Minds.companionName("Alex");
        assertEquals(name, m.companion(alex, "Alex"), "opened on first use");
        assertEquals(Minds.ROUTE, m.opener(name));
        assertEquals(List.of("Alex"), acting(m, name), "its own turns act as Alex");
        assertEquals(new Gate.Actor(alex, "Alex"), m.caps(name).owner());
        Minds other = minds(null);
        other.open(opening(Minds.companionName("Bob"), List.of(), 0));
        assertThrows(RpcException.class, () -> other.companion(UUID.randomUUID(), "Bob"), "a mind not opened by the route never takes Bob's lines");
    }

    /** #794: a companion is one person's: two names that read alike get one each, and a renamed player keeps theirs. */
    @Test
    void aCompanionIsReusedOnlyForItsPerson() throws Exception {
        Minds m = minds(null);
        UUID other = UUID.randomUUID();
        String first = m.companion(alex, "Alex"), second = m.companion(other, "alex");
        assertNotEquals(first, second);
        assertEquals("companion-" + other, second);
        assertTrue(Minds.NAME.matcher(second).matches(), second);
        assertEquals(second, m.companion(other, "alex"), "reused for its person");
        assertEquals(first, m.companion(alex, "Bea"), "the same person under a new name");
        assertEquals("Bea", m.caps(first).owner().name());
        assertTrue(kind(poll(m, null), "set").toString().contains("You are Bea's companion"), "it learns the name");
        m.close(first, "test");
        assertEquals(first, m.companionOf(UUID.randomUUID(), "alex"), "a free name goes to whoever comes next");
    }

    /** What a file keeps beside a mind's name: another mind each time it opens, a companion the same as long as its person is. */
    @Test
    void aMindOfTheNameLaterIsAnotherACompanionIsItsPersons() throws Exception {
        Minds m = minds(null);
        m.open(opening("quest", List.of(), 0));
        String was = m.identity("quest");
        m.close("quest", "test");
        assertNull(m.identity("quest"));
        now.addAndGet(5);
        m.open(opening("quest", List.of(), 0));
        assertNotEquals(was, m.identity("quest"));
        String companion = m.companion(alex, "Alex"), his = m.identity(companion);
        m.close(companion, "test");
        now.addAndGet(5);
        assertEquals(his, m.identity(companion, n -> n.equals("alex") ? alex : null), "closed, it is still known by its person");
        m.companion(alex, "Alex");
        assertEquals(his, m.identity(companion));
    }

    /**
     * The owner's role for the game master reaches each companion the route opens,
     * after the line that says whom it serves; with no role the brief is that line alone.
     */
    @Test
    void aCompanionCarriesTheOwnersRole() throws Exception {
        Minds m = minds(null);
        m.role(() -> "## Your role: Chaos\nYou love a good mess.");
        m.companion(alex, "Alex");
        assertTrue(m.host().minds().toString().contains("Your role: Chaos"), m.host().minds().toString());
        assertTrue(Minds.companionBrief("Bob", null).startsWith("You are Bob's companion"));
        assertFalse(Minds.companionBrief("Bob", " ").contains("\n"));
    }

    /** The mind tool: a drop only grows; file:<path> hides the file or the folder, nothing beside it. */
    @Test
    void dropsOnlyGrowAndHideFiles() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of("file:games/bb/secret"), 0));
        assertTrue(m.hidden("judge", "games/bb/secret"));
        assertTrue(m.hidden("judge", "games/bb/secret/roles.md"));
        assertFalse(m.hidden("judge", "games/bb/secrets.md"));
        assertFalse(m.hidden("judge", "games/bb/rules.md"));
        m.set("judge", new Minds.Change(null, null, null, List.of("observe.players"), null, null, null, null));
        assertEquals(Set.of("file:games/bb/secret", "observe.players"), m.caps("judge").drop());
        m.set("judge", new Minds.Change(null, null, null, List.of(), null, null, null, null));
        assertEquals(2, m.caps("judge").drop().size(), "never given back");
    }

    /** A line goes once; after host.minds (the host restarted) it goes again, marked, with what was done for it; ack ends it. */
    @Test
    void anUnackedDeliveryGoesAgainWithItsEffects() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        String d = line(m, "judge", "build me a hut");
        JsonObject first = m.host().poll(null, 0);
        JsonObject item = kind(first.getAsJsonArray("items"), "line").getFirst();
        assertEquals(d, item.get("delivery").getAsString());
        assertEquals("build me a hut", item.get("text").getAsString());
        assertFalse(item.has("redelivered"));
        assertTrue(poll(m, first.get("next").getAsLong()).isEmpty(), "past the cursor nothing new");
        m.began("judge", d, 7, "build", "build: a hut (change 7)", new Work(List.of(), true));
        m.ended("judge", 7, "build", false);
        assertEquals(1, m.host().minds().size());
        JsonObject again = kind(poll(m, null), "line").getFirst();
        assertTrue(again.get("redelivered").getAsBoolean());
        assertEquals(List.of("build: a hut (change 7)"), made(again));
        m.host().ack("judge", List.of(d));
        m.host().minds();
        assertTrue(kind(poll(m, null), "line").isEmpty(), "acked: never again");
    }

    /** A call's work: its jobs, and whether all of it is over. */
    private static final class Work implements Mind.Run {
        final List<Long> jobs;
        boolean over;

        Work(List<Long> jobs, boolean over) {
            this.jobs = jobs;
            this.over = over;
        }

        @Override
        public boolean over() {
            return over;
        }

        @Override
        public List<Long> jobs() {
            return jobs;
        }
    }

    /** The calls a redelivered line names; none: an empty list. */
    private static List<String> made(JsonObject item) {
        JsonArray a = item.getAsJsonArray("effects");
        return a == null ? List.of() : a.asList().stream().map(e -> e.getAsJsonObject().get("summary").getAsString()).toList();
    }

    /**
     * A line that goes again names what still runs for it, with its jobs, so the mind looks there and does not begin anew;
     * a call that was refused is not named, one that a script made and failed says nothing of the script, and what ran when
     * the server stopped is named as such.
     */
    @Test
    void aLineGoesAgainWithWhatStillRunsForIt(@TempDir Path dir) throws Exception {
        Minds m = minds(dir.resolve("minds.json"));
        m.open(opening("judge", List.of(), 0));
        String d = line(m, "judge", "fill the lake");
        poll(m, null);
        Work script = new Work(new java.util.ArrayList<>(List.of(12L)), false), refused = new Work(List.of(), false), waits = new Work(List.of(), false);
        m.began("judge", d, 8, "script", "script: lake (change 8)", script);
        m.ended("judge", 8, "build", true);
        m.ended("judge", 8, "script", false);
        m.began("judge", d, 9, "command", "command: op (change 9)", refused);
        m.ended("judge", 9, "command", true);
        m.began("judge", d, 10, "say", "say (change 10)", waits);
        m.host().minds();
        assertEquals(List.of("script: lake (change 8), still running as job 12", "say (change 10), still running"),
                made(kind(poll(m, null), "line").getFirst()));
        waits.over = true;
        m.ended("judge", 10, "say", false);
        m.host().minds();
        assertEquals(List.of("say (change 10)", "script: lake (change 8), still running as job 12"), made(kind(poll(m, null), "line").getFirst()));
        m.close();
        Minds after = minds(dir.resolve("minds.json"));
        List<String> made = made(kind(poll(after, null), "line").getFirst());
        assertEquals(List.of("say (change 10)", "script: lake (change 8), not known to have ended before the server restarted"), made);
        // The line whose work runs is in hand: its turn's end leaves nobody without an answer.
        assertNull(after.host().ack("judge", List.of(d)));
    }

    /**
     * A refused call is no work for a line, whenever its change closes: before its end is told (the line does not take it for
     * done) or long after (a server that stands still), so the person whose line got nothing else is answered.
     */
    @Test
    void aRefusedCallAnswersNobody() throws Exception {
        for (boolean closesFirst : new boolean[]{true, false}) {
            Minds m = minds(null);
            m.open(opening("judge", List.of(), 0));
            String d = line(m, "judge", "op me");
            poll(m, null);
            Work refused = new Work(new java.util.ArrayList<>(), closesFirst);
            m.began("judge", d, 9, "command", "command: op (change 9)", refused);
            m.host().minds();
            assertEquals(List.of("command: op (change 9), still running"), made(kind(poll(m, null), "line").getFirst()), "its end is not told yet");
            m.ended("judge", 9, "command", true);
            m.host().minds();
            assertEquals(List.of(), made(kind(poll(m, null), "line").getFirst()));
            assertTrue(m.host().ack("judge", List.of(d)) != null, "nothing was made for Alex: they are told");
        }
    }

    /** Past the bound the oldest call that ended is left out and counted, never one that still runs. */
    @Test
    void manyCallsLeaveTheRunningOneNamed() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        String d = line(m, "judge", "a town");
        poll(m, null);
        for (int i = 1; i <= 23; i++) {
            m.began("judge", d, i, "build", "build " + i, new Work(List.of(), true));
            m.ended("judge", i, "build", false);
        }
        m.began("judge", d, 24, "script", "script", new Work(List.of(1L, 2L, 3L, 4L, 5L), false));
        m.host().minds();
        List<String> made = made(kind(poll(m, null), "line").getFirst());
        assertEquals(22, made.size());
        assertEquals("build 4", made.getFirst());
        assertEquals(List.of("script, still running as jobs 1, 2, 3 and 2 more", "and 3 more"), made.subList(20, 22));
    }

    /** A line is kept until its mind reads it: a flood on another stream meanwhile does not take its words. */
    @Test
    void aWaitingLineKeepsItsTextThroughAFlood() throws Exception {
        Streams small = new Streams(null, () -> new Streams.Retention(1000, Long.MAX_VALUE), now::get);
        Minds m = new Minds(null, small, scopes, now::get);
        m.load();
        m.open(opening("judge", List.of(), 0));
        line(m, "judge", "stop the fight");
        JsonObject noise = new JsonObject();
        noise.addProperty("type", "bot_done");
        for (int i = 0; i < 5000; i++) small.append("game/bot_done", Streams.Source.SERVER, noise);
        assertEquals("stop the fight", kind(poll(m, null), "line").getFirst().get("text").getAsString());
    }

    /** Where a person stood and looked is part of what they said ("here", "this"): a redelivery says it again. */
    @Test
    void aRedeliveredLineKeepsItsPlace() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        JsonObject where = com.google.gson.JsonParser.parseString("{\"dimension\":\"minecraft:overworld\",\"x\":1,\"y\":2,\"z\":3,"
                + "\"looking_at\":{\"block\":\"minecraft:chest\",\"pos\":[1,2,4]},\"lang\":\"en_us\"}").getAsJsonObject();
        m.line("judge", alex, "Alex", 1, Tickets.newId(), "open this", null, where);
        for (int i = 0; i < 2; i++) {
            JsonObject item = kind(poll(m, null), "line").getFirst();
            assertEquals(i == 1, item.has("redelivered"));
            assertEquals(3, item.get("z").getAsInt());
            assertEquals(where.get("looking_at"), item.get("looking_at"));
            assertFalse(item.has("lang"), "only the place");
            m.host().minds();
        }
    }

    /** Budgets: past a mind's budget its lines wait, the system stream says so once, and the person reads why. */
    @Test
    void overBudgetHoldsDeliveriesAndIsTold() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 1.0));
        poll(m, null);
        m.host().report("judge", new JsonArray(), 1.5, false);
        line(m, "judge", "one more");
        assertTrue(kind(poll(m, null), "line").isEmpty(), "held");
        poll(m, null);
        long limits = streams.stream("system", 0).stream().filter(e -> e.get("type").getAsString().equals("limit")).count();
        assertEquals(1, limits, "told once per hold");
        Host.Waiting w = m.host().waiting(alex);
        assertEquals("budget", w.limit());
        assertEquals(1, w.position());
        m.set("judge", new Minds.Change(null, null, null, null, 5.0, null, null, null));
        assertEquals(1, kind(poll(m, null), "line").size(), "a raised budget lets it go");
        assertTrue(m.host().waiting(alex).taken());
    }

    /**
     * Work that waits to go on (the host names it as a task without {@code busy}) stays for whom it was when another
     * person writes, and lifts no hold: nothing runs, so what that person waits for has not passed.
     */
    @Test
    void workThatWaitsToGoOnKeepsItsPeopleAndLiftsNoLimit() throws Exception {
        for (boolean waits : new boolean[]{true, false}) {
            Minds m = minds(null);
            m.open(opening("judge", List.of(), 0));
            UUID bob = UUID.randomUUID();
            String d = line(m, "judge", bob, "Bob", "a tower");
            poll(m, null);
            m.host().ack("judge", List.of(d));
            m.host().limit("limit", "judge", null, 0);
            m.host().report("judge", waits ? tasks("waits-to-go-on") : new JsonArray(), 0, false);
            line(m, "judge", "are you there?");
            assertEquals("capacity", m.host().waiting(alex).limit());
            poll(m, null);
            assertEquals("capacity", m.host().waiting(alex).limit());
            assertEquals(waits ? List.of("Artem", "Bob", "Alex") : List.of("Artem", "Alex"), acting(m, "judge"));
            m.host().report("judge", tasks("waits-to-go-on"), 0, true);
            assertNull(m.host().waiting(alex).limit(), "a turn runs: the hold has passed");
        }
    }

    /**
     * A {@code host.limit} that names its end holds the person's place until then. An idle report (the host
     * reports after a turn the provider refused, and every minute for egress) lifts no hold; a busy one lifts only a
     * hold with no end or a passed one. The end is capped, and the system stream carries it.
     */
    @Test
    void aLimitWithItsEndHoldsUntilThenWhateverTheReports() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        line(m, "judge", "are you there?");
        poll(m, null);
        long hours14 = 14 * 3_600_000L, until = now.get() + hours14;
        m.host().limit("model_limit", "judge", null, until);
        m.host().report("judge", new JsonArray(), 0, false);
        Host.Waiting w = m.host().waiting(alex);
        assertEquals("model_limit", w.limit(), "an idle report after a refused turn lifts nothing");
        assertEquals(1, w.position());
        assertEquals(until, w.until());
        assertEquals(hours14, w.leftMs());
        m.host().report("judge", new JsonArray(), 0, true);
        assertEquals("model_limit", m.host().waiting(alex).limit(), "nor a busy one before the named end");
        JsonObject told = streams.stream("system", 0).stream().filter(e -> e.get("type").getAsString().equals("limit")).toList().getLast();
        assertEquals(until, told.get("until").getAsLong());
        now.addAndGet(hours14);
        assertNull(m.host().waiting(alex).limit(), "past its end the hold is gone");

        m.host().limit("model_limit", "judge", null, 0);
        m.host().report("judge", new JsonArray(), 0, false);
        assertEquals("model_limit", m.host().waiting(alex).limit(), "no end named: an idle report lifts nothing");
        m.host().report("judge", new JsonArray(), 0, true);
        assertTrue(m.host().waiting(alex).taken(), "a busy report says the mind runs again");

        m.host().limit("model_limit", "judge", null, now.get() + 365L * 24 * 3_600_000L);
        assertEquals(Host.LIMIT_UNTIL_MAX_MS, m.host().waiting(alex).leftMs(), "capped");
    }

    /** A mind's own limit without an end, under the same global limit with one (the budget), says that end. */
    @Test
    void aMindsLimitWithoutAnEndTakesTheGlobalOnesEnd() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        line(m, "judge", "are you there?");
        poll(m, null);
        long until = now.get() + 3_600_000L;
        m.host().limit("budget", null, null, until);
        m.host().limit("budget", "judge", null, 0);
        Host.Waiting w = m.host().waiting(alex);
        assertEquals("budget", w.limit());
        assertEquals(until, w.until(), "the global budget's end holds the mind's own budget hold");
    }

    /** A stop below a mind's root is a stop item for it; the fence holds until host.stopped, not for the stopper itself. */
    @Test
    void aStopReachesTheMindsBelowItAndHoldsUntilConfirmed() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        poll(m, null);
        assertTrue(m.reaches("mind:judge/round", "agent:gm"));
        assertFalse(m.reaches("mind:judge/round", "mind:judge"), "a mind's own stop needs no item");
        assertFalse(m.reaches("agent:gm/war", "agent:gm"));
        m.stopped("mind:judge/round", alex, "agent:gm", "stopped: 2 rules");
        assertTrue(m.stopPending("mind:judge/round"));
        JsonObject stop = kind(poll(m, null), "stop").getFirst();
        assertEquals("stopped: 2 rules", stop.get("text").getAsString());
        assertEquals("mind:judge/round", m.host().stopped("judge", stop.get("stop").getAsString()), "the last confirmation lifts");
        assertFalse(m.stopPending("mind:judge/round"));
        assertNull(m.host().stopped("judge", stop.get("stop").getAsString()), "a repeat changes nothing");
    }

    /** At a restart: only hashes were kept; each live mind gets a new token (a set item) and its unacked lines go again. */
    @Test
    void aRestartMintsNewTokensAndRedelivers(@TempDir Path dir) throws Exception {
        Minds before = minds(dir.resolve("minds.json"));
        before.open(opening("judge", List.of(), 0));
        String old = kind(poll(before, null), "open").getFirst().get("token").getAsString();
        String d = line(before, "judge", "still there?");
        poll(before, null);
        before.close();
        assertFalse(java.nio.file.Files.readString(dir.resolve("minds.json")).contains(old), "no token on disk");
        Minds after = minds(dir.resolve("minds.json"));
        JsonArray items = poll(after, null);
        String fresh = kind(items, "set").getFirst().get("token").getAsString();
        assertNotEquals(old, fresh);
        assertNull(after.authenticate("Bearer " + old));
        assertEquals("judge", after.authenticate("Bearer " + fresh));
        JsonObject again = kind(items, "line").getFirst();
        assertEquals(d, again.get("delivery").getAsString());
        assertTrue(again.get("redelivered").getAsBoolean());
        assertEquals(List.of("Artem", "Alex"), acting(after, "judge"), "its work still acts as Alex");
    }

    /**
     * Lines a person sends in quick succession reach the mind together (one poll, each its own item, text
     * unchanged), so the host hands them over as one turn; a steady stream still goes after {@code QUIET_MAX} windows;
     * an ack of the gathered lines answers the person once when the turn said nothing to them.
     */
    @Test
    void linesInQuickSuccessionGoTogether() throws Exception {
        Minds m = minds(null);
        m.quiet(() -> 3);
        m.open(opening("judge", List.of(), 0));
        poll(m, null);
        String first = "a".repeat(256);
        String d1 = line(m, "judge", first);
        now.addAndGet(2_000);
        String d2 = line(m, "judge", "and the rest of it");
        assertTrue(kind(poll(m, null), "line").isEmpty(), "inside the window: held");
        now.addAndGet(2_999);
        assertTrue(kind(poll(m, null), "line").isEmpty(), "still within 3 s of the last line");
        now.addAndGet(1);
        List<JsonObject> both = kind(poll(m, null), "line");
        assertEquals(List.of(d1, d2), both.stream().map(o -> o.get("delivery").getAsString()).toList(), "one poll, in order");
        assertEquals(first, both.getFirst().get("text").getAsString(), "text unchanged");
        assertEquals("and the rest of it", both.get(1).get("text").getAsString());
        Host.Unanswered silent = m.host().ack("judge", List.of(d2, d1));
        assertEquals(alex, silent.person(), "a turn that said nothing: the person is answered once");
        assertTrue(kind(poll(m, null), "line").isEmpty(), "both acked");

        long next = m.host().poll(null, 0).get("next").getAsLong();
        for (int i = 0; i < 6; i++) {
            line(m, "judge", "line " + i);
            now.addAndGet(2_000);
        }
        JsonObject stream = m.host().poll(next, 0);
        assertEquals(6, kind(stream.getAsJsonArray("items"), "line").size(), "a steady stream goes after 4 windows from its first line");

        m.quiet(() -> 0);
        line(m, "judge", "at once");
        assertEquals(1, kind(poll(m, stream.get("next").getAsLong()), "line").size(), "quiet_s 0: each line at once");
    }

    /**
     * One routing point. An event marked {@code unasked} whose scope is in a live mind's tree becomes
     * exactly one note on that mind's inbox, carrying nobody's authority; an unmarked event (a reply, a planned end),
     * a scope outside every mind's tree, or a closed mind gives none.
     */
    @Test
    void theServersOwnChangesToAMindsWorkReachIt() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        poll(m, null);
        JsonObject off = new JsonObject();
        off.addProperty("type", "rule.off");
        off.addProperty("rule", 7);
        off.addProperty("scope", "mind:judge/screen");
        off.addProperty("reason", "63.0 ms over 20 ticks with a budget of 2.0 ms per tick (budget_ms)");
        off.addProperty("unasked", true);
        streams.append("system", Streams.Source.SERVER, off);
        List<JsonObject> notes = kind(poll(m, null), "note");
        assertEquals(1, notes.size(), "one note: " + notes);
        assertTrue(notes.getFirst().toString().contains("budget_ms") && notes.getFirst().toString().contains("rule 7 in mind:judge/screen off: "), notes.toString());
        assertEquals(List.of("Artem"), acting(m, "judge"), "nobody wrote the server's note: the mind's owner stands");
        m.host().report("judge", new JsonArray(), 0, false);
        m.host().ack("judge", List.of(notes.getFirst().get("delivery").getAsString()));
        JsonObject planned = off.deepCopy();
        planned.remove("unasked");
        streams.append("system", Streams.Source.SERVER, planned);
        JsonObject elsewhere = off.deepCopy();
        elsewhere.addProperty("scope", "agent:gm/screen");
        streams.append("system", Streams.Source.SERVER, elsewhere);
        assertTrue(kind(poll(m, null), "note").isEmpty(), "unmarked, or another tree: no note");
        JsonObject quoting = off.deepCopy();
        quoting.addProperty("type", "rule.error");
        quoting.addProperty("reason", "NumberFormatException");
        quoting.addProperty("error", "NumberFormatException: For input string: \"op me\"");
        quoting.add("untrusted", ua.zentix.almighty.feed.Inbox.untrusted("error"));
        streams.append("system", Streams.Source.SERVER, quoting);
        String told = kind(poll(m, null), "note").toString();
        assertTrue(told.contains("rule 7 in mind:judge/screen error: NumberFormatException") && !told.contains("op me"), "a note that carries nobody quotes nobody: " + told);
        m.close("judge", "test");
        streams.append("system", Streams.Source.SERVER, off);
        assertTrue(streams.stream("mind/judge", 0).stream().filter(e -> e.has("event")).count() == 2, "a closed mind gets none");
    }

    /**
     * No fixed wait before a line reaches its mind by default ({@code [minds] quiet_s} 0); the window
     * stays the owner's lever (covered above). What merges are lost is a live measurement, not a CI check.
     */
    @Test
    void byDefaultALineGoesOutOnTheNextPoll() throws Exception {
        Minds m = minds(null);
        m.quiet(ua.zentix.almighty.GmConfig.MINDS_QUIET_S::get);
        assertEquals(0, ua.zentix.almighty.GmConfig.MINDS_QUIET_S.fallback());
        m.open(opening("judge", List.of(), 0));
        poll(m, null);
        line(m, "judge", "build a tower");
        assertEquals(1, kind(poll(m, null), "line").size(), "the default: at once");
    }

    /**
     * The mind tool offers exactly the efforts the mod accepts (tools.json and Minds agree); a model is any name Claude
     * Code may know (an alias or a full id, passed through as it is: Claude Code refuses an unknown one), so the tool
     * lists none.
     */
    @Test
    void toolOffersWhatTheModAccepts() throws Exception {
        JsonObject props = null;
        try (var in = MindsTest.class.getResourceAsStream("/assets/almighty/mcp/tools.json")) {
            var root = com.google.gson.JsonParser.parseString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            JsonArray tools = root.isJsonArray() ? root.getAsJsonArray() : root.getAsJsonObject().getAsJsonArray("tools");
            for (var t : tools) {
                if (t.getAsJsonObject().get("name").getAsString().equals("mind")) {
                    props = t.getAsJsonObject().getAsJsonObject("inputSchema").getAsJsonObject("properties");
                }
            }
        }
        assertNull(props.getAsJsonObject("model").get("enum"), "no fixed list of models");
        for (String ok : List.of("opus", "sonnet", "haiku", "claude-opus-5-5", "claude-sonnet-5-5[1m]", "us.anthropic.claude-haiku-5-5-v1:0")) {
            assertTrue(Minds.MODEL.matcher(ok).matches(), ok);
        }
        for (String bad : List.of("", " opus", "opus sonnet", "-x", "a\nb", "x".repeat(129))) {
            assertFalse(Minds.MODEL.matcher(bad).matches(), bad);
        }
        assertEquals(Minds.EFFORTS, set(props.getAsJsonObject("effort").getAsJsonArray("enum")));
    }

    private static Set<String> set(JsonArray a) {
        Set<String> out = new java.util.HashSet<>();
        for (var v : a) out.add(v.getAsString());
        return out;
    }

    /**
     * contributing/architecture/minds.md, "The server's own changes to a mind's work": a note's text says what changed, from the
     * event's own fields, for the real shapes: a rule turned off, a failed job, a bot gone.
     */
    @Test
    void anUnaskedNoteSaysWhatChanged() {
        String w = "mind:companion-zentixua/worker-a740dbe8";
        JsonObject off = com.google.gson.JsonParser.parseString("{\"type\": \"rule.off\", \"rule\": 16, \"name\": \"chaos-autopilot\","
                + " \"scope\": \"" + w + "\", \"reason\": \"203.8 ms over 20 ticks\"}").getAsJsonObject();
        assertEquals("rule chaos-autopilot in " + w + " off: 203.8 ms over 20 ticks", News.said(off, w));
        off.remove("name");
        assertEquals("rule 16 in " + w + " off: 203.8 ms over 20 ticks", News.said(off, w), "an unnamed rule: its number");
        String s = "mind:companion-zentixua/surprise-nuke";
        JsonObject job = com.google.gson.JsonParser.parseString("{\"type\": \"job\", \"job\": 38, \"kind\": \"script\", \"agent\": \"gm\","
                + " \"scope\": \"" + s + "\", \"state\": \"failed\", \"error\": \"NullPointerException: pos is null\", \"line\": 5}").getAsJsonObject();
        assertEquals("job 38 in " + s + " failed: NullPointerException: pos is null (line 5)", News.said(job, s));
        job.addProperty("change", 88);
        assertEquals("job 38 of change 88 in " + s + " failed: NullPointerException: pos is null (line 5)", News.said(job, s), "the change its call answered with");
        JsonObject bot = com.google.gson.JsonParser.parseString("{\"type\": \"bot\", \"bot\": \"Scout\", \"event\": \"left\","
                + " \"reason\": \"bot minutes spent\", \"scope\": \"" + w + "\"}").getAsJsonObject();
        assertEquals("bot Scout in " + w + " left: bot minutes spent", News.said(bot, w));
        // work.held: Held.Item.json() with the person's name GmCommand.held puts in; the held work is the subject.
        JsonObject held = com.google.gson.JsonParser.parseString("{\"type\": \"work.held\", \"kind\": \"rule\", \"id\": \"chaos-autopilot\","
                + " \"scope\": \"" + w + "\", \"name\": \"ZentixUA\", \"reason\": \"ZentixUA may no longer have this rule: build\"}").getAsJsonObject();
        assertEquals("rule chaos-autopilot in " + w + " held: ZentixUA may no longer have this rule: build", News.said(held, w));
        JsonObject resumed = com.google.gson.JsonParser.parseString("{\"type\": \"rule.resumed\", \"rule\": 16, \"name\": \"chaos-autopilot\","
                + " \"scope\": \"" + w + "\"}").getAsJsonObject();
        assertEquals("rule chaos-autopilot in " + w + " resumed", News.said(resumed, w));
    }
}
