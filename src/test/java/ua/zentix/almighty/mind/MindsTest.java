package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.RpcException;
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
 * The minds registry and the host protocol (gm-sessions C1, C4, C5; the mind tool's description): one token per mind,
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

    private Minds minds(Path file) {
        Minds m = new Minds(file, streams, scopes, tickets, now::get);
        m.load();
        return m;
    }

    private static Minds.Opening opening(String name, List<String> drop, double budget) {
        return new Minds.Opening(name, "agent:gm", null, null, null, Set.of(), drop, Set.copyOf(drop), "You judge.", "sonnet", null,
                budget, 0, false, 60, null);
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
        String ticket = Tickets.newId();
        tickets.mint(ticket, alex, "Alex", "gm", 1, true);
        return m.line(mind, alex, "Alex", 1, ticket, text, null, null);
    }

    /** C1: a mind's token authenticates as that mind until it closes; a wrong token never does. */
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

    /** C4: for names a person; it resolves only to their line delivered to this mind, and only for ticket_minutes. */
    @Test
    void forResolvesOnlyToALineDeliveredToTheMind() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        m.open(opening("other", List.of(), 0));
        String d = line(m, "judge", "judge my build");
        Minds.Binding b = m.resolveFor("judge", "alex");
        assertEquals(alex, b.person());
        assertEquals(d, b.delivery());
        assertEquals(d, m.deliveryOf(b.ticket()), "the delivery is stamped on the call's audit and journal");
        assertTrue(m.serves("judge", alex));
        RpcException other = assertThrows(RpcException.class, () -> m.resolveFor("other", "Alex"), "not delivered to that mind");
        assertEquals(403, other.status());
        assertTrue(other.getMessage().contains("can allow"), "a refusal names who can allow it");
        assertThrows(RpcException.class, () -> m.resolveFor("judge", "Bob"));
        now.addAndGet(29 * 60_000);
        assertEquals(b.ticket(), m.resolveFor("judge", "Alex").ticket(), "past the ticket's own 10 minutes, under 30");
        now.addAndGet(2 * 60_000);
        assertThrows(RpcException.class, () -> m.resolveFor("judge", "Alex"), "past ticket_minutes");
        assertFalse(m.serves("judge", alex));
    }

    /**
     * 06.12 session B1: the persons whose live lines a mind holds, newest first: one person is the default for a call
     * that names nobody (the binder binds their newest ticket, the one naming them resolves to); several must be named.
     */
    @Test
    void servingListsThePersonsWithLiveLines() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 0));
        assertTrue(m.serving("judge").isEmpty(), "no line: nobody to act for");
        line(m, "judge", "judge my build");
        String d2 = line(m, "judge", "and the roof");
        List<Minds.Binding> one = m.serving("judge");
        assertEquals(1, one.size(), "one person, however many lines");
        assertEquals(d2, one.getFirst().delivery(), "their newest line");
        assertEquals(m.resolveFor("judge", "Alex").ticket(), one.getFirst().ticket(), "the ticket naming them would bind");
        UUID bob = UUID.randomUUID();
        String bobTicket = Tickets.newId();
        tickets.mint(bobTicket, bob, "Bob", "gm", 1, true);
        m.line("judge", bob, "Bob", 1, bobTicket, "me too", null, null);
        assertEquals(List.of("Bob", "Alex"), m.serving("judge").stream().map(Minds.Binding::name).toList(), "several: newest first");
        now.addAndGet(31 * 60_000);
        assertTrue(m.serving("judge").isEmpty(), "past ticket_minutes: nobody");
        assertTrue(m.serving("nobody").isEmpty());
    }

    /**
     * The default route's companion: a person's lines go to the companion the route opened, never to a mind someone else opened
     * under that name; a ticket for already resolved stays bound (a confirmed call runs again with it).
     */
    @Test
    void onlyTheRoutesCompanionTakesAPersonsLines() throws Exception {
        Minds m = minds(null);
        String name = Minds.companionName("Alex");
        assertEquals(name, m.companion(alex, "Alex"), "opened on first use");
        assertEquals(Minds.ROUTE, m.opener(name));
        String d = line(m, name, "hi");
        String ticket = m.resolveFor(name, "Alex").ticket();
        assertTrue(m.holdsTicket(name, ticket));
        assertFalse(m.holdsTicket(name, Tickets.newId()));
        assertEquals(d, m.deliveryOf(ticket));
        Minds other = minds(null);
        other.open(opening(Minds.companionName("Bob"), List.of(), 0));
        assertThrows(RpcException.class, () -> other.companion(UUID.randomUUID(), "Bob"), "a mind not opened by the route never takes Bob's lines");
    }

    /**
     * gm-sessions WP7 (guide "Its role"): the owner's role for the game master reaches each companion the route opens,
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

    /** C5: a line goes once; after host.minds (the host restarted) it goes again, marked, with what was done for it; ack ends it. */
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
        m.effect("judge", d, "build: a hut (change 7)");
        assertEquals(1, m.host().minds().size());
        JsonObject again = kind(poll(m, null), "line").getFirst();
        assertTrue(again.get("redelivered").getAsBoolean());
        assertEquals("build: a hut (change 7)", again.getAsJsonArray("effects").get(0).getAsJsonObject().get("summary").getAsString());
        m.host().ack("judge", List.of(d));
        m.host().minds();
        assertTrue(kind(poll(m, null), "line").isEmpty(), "acked: never again");
    }

    /** Budgets: past a mind's budget its lines wait, the system stream says so once, and the person reads why. */
    @Test
    void overBudgetHoldsDeliveriesAndIsTold() throws Exception {
        Minds m = minds(null);
        m.open(opening("judge", List.of(), 1.0));
        poll(m, null);
        m.host().report("judge", new JsonArray(), 1.5);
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

    /** C2/C5: a stop below a mind's root is a stop item for it; the fence holds until host.stopped, not for the stopper itself. */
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

    /** C1 at a restart: only hashes were kept; each live mind gets a new token (a set item) and its unacked lines go again. */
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
        assertEquals(alex, after.resolveFor("judge", "Alex").person(), "the line still lets it act for Alex");
    }

    /**
     * 06.12 P3: lines a person sends in quick succession reach the mind together (one poll, each its own item, text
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

    /** The mind tool offers exactly the models and efforts the mod accepts (tools.json and Minds agree). */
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
        assertEquals(Minds.MODELS, set(props.getAsJsonObject("model").getAsJsonArray("enum")));
        assertEquals(Minds.EFFORTS, set(props.getAsJsonObject("effort").getAsJsonArray("enum")));
    }

    private static Set<String> set(JsonArray a) {
        Set<String> out = new java.util.HashSet<>();
        for (var v : a) out.add(v.getAsString());
        return out;
    }
}
