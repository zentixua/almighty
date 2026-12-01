package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tickets: bound to the agent they were minted for; a request's live as long as it is open (ADR-6), others 10 minutes,
 * never extended; unguessable, bounded.
 */
class TicketsTest {
    private final AtomicLong now = new AtomicLong(1000);
    private final Tickets tickets = new Tickets(now::get);
    private final UUID alex = UUID.randomUUID();

    @Test
    void boundToAgentAndTime() throws Exception {
        String id = Tickets.newId();
        tickets.mint(id, alex, "Alex", "gm", 7, true);
        Tickets.Ticket t = tickets.check(id, "gm");
        assertEquals(alex, t.player());
        assertEquals(7, t.seq());
        assertEquals(403, assertThrows(RpcException.class, () -> tickets.check(id, "builder")).status(), "another agent's ticket");
        assertEquals(403, assertThrows(RpcException.class, () -> tickets.check(Tickets.newId(), "gm")).status(), "unknown");
        now.addAndGet(Tickets.TTL_MS - 1);
        tickets.check(id, "gm");
        now.addAndGet(2);
        assertThrows(RpcException.class, () -> tickets.check(id, "gm"), "expired: checking never extends it");
    }

    /** Lead's N6: a kept message routed by default follows the agent players are routed to; a named one never moves. */
    @Test
    void aKeptMessageFollowsTheRoutedAgent() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean away = new java.util.concurrent.atomic.AtomicBoolean(false);
        tickets.handover((t, agent) -> away.get() && agent.equals("claude-code"));
        String routed = Tickets.newId(), named = Tickets.newId();
        tickets.mint(routed, alex, "Alex", "gm", 7, true, false);
        tickets.mint(named, alex, "Alex", "gm", 8, true, true);
        assertThrows(RpcException.class, () -> tickets.check(routed, "claude-code"), "while gm may still answer");
        away.set(true);
        assertThrows(RpcException.class, () -> tickets.check(named, "claude-code"), "a message named for gm stays with gm");
        assertThrows(RpcException.class, () -> tickets.check(routed, "builder"), "only to the agent players are routed to");
        Tickets.Ticket moved = tickets.check(routed, "claude-code");
        assertEquals("claude-code", moved.agent());
        assertEquals(alex, moved.player());
        assertEquals("claude-code", tickets.peek(routed).agent(), "it is that agent's now");
        away.set(false);
        tickets.check(routed, "claude-code");
        assertThrows(RpcException.class, () -> tickets.check(routed, "gm"), "and no longer gm's");
        now.addAndGet(Tickets.TTL_MS + 1);
        assertThrows(RpcException.class, () -> tickets.check(routed, "claude-code"), "moving never extends it");
        assertTrue(tickets.peek(routed) == null);
    }

    @Test
    void unguessableAndBounded() {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < 1000; i++) assertTrue(ids.add(Tickets.newId()));
        assertEquals(32, Tickets.newId().length(), "128 bits");
        for (int i = 0; i < Tickets.MAX + 50; i++) tickets.mint(Tickets.newId(), alex, "Alex", "gm", i, true);
        assertTrue(tickets.size() <= Tickets.MAX);
    }

    @Test
    void aButtonsTicketRaisesOnlyItsOwnCommand() {
        String id = Tickets.newId();
        tickets.mint(id, alex, "Alex", "gm", 0, true);
        tickets.clickCommand(id, "tp @s 1 64 2");
        assertTrue(tickets.isClickCommand(id, java.util.List.of("tp @s 1 64 2")));
        assertFalse(tickets.isClickCommand(id, java.util.List.of("tp @s 1 64 3")), "another command under the ticket");
        assertFalse(tickets.isClickCommand(id, java.util.List.of("tp @s 1 64 2", "give @s diamond")), "an added command");
        tickets.forget(id);
        assertFalse(tickets.isClickCommand(id, java.util.List.of("tp @s 1 64 2")), "gone with its ticket");
    }

    private static ua.zentix.almighty.feed.Requests.Message message(String ticket, String text, long time) {
        return new ua.zentix.almighty.feed.Requests.Message(ticket, text, time, "gm", null, "minecraft:overworld", new int[] {0, 64, 0});
    }

    /** ADR-6: a ticket in an open request outlives its own 10 minutes; it ends when the request closes. */
    @Test
    void aRequestsTicketLivesAsLongAsTheRequest() throws Exception {
        ua.zentix.almighty.feed.Requests rq = new ua.zentix.almighty.feed.Requests(now::get, null);
        rq.tickets(tickets);
        String id = Tickets.newId();
        tickets.mint(id, alex, "Alex", "gm", 1, true);
        rq.message(alex, "Alex", "gm", message(id, "hi", now.get()), true, false, ua.zentix.almighty.memory.Privacy.Flags.NONE);
        now.addAndGet(59 * 60_000);
        assertEquals(alex, tickets.check(id, "gm").player(), "the request is open: its ticket lives");
        String lease = rq.take("gm", null, null, 0, (a, p) -> true).get("lease").getAsString();
        rq.done(lease, "gm");
        assertEquals(403, assertThrows(RpcException.class, () -> tickets.check(id, "gm")).status(), "a closed request's ticket is refused");
    }

    /**
     * A closed request's ticket falls back to its own 10 minutes: a confirmation asked during the request still runs
     * when the player allows it after done; after that it is refused.
     */
    @Test
    void aClosedRequestsTicketKeepsOnlyItsOwnLife() throws Exception {
        ua.zentix.almighty.feed.Requests rq = new ua.zentix.almighty.feed.Requests(now::get, null);
        rq.tickets(tickets);
        String id = Tickets.newId();
        tickets.mint(id, alex, "Alex", "gm", 1, true);
        rq.message(alex, "Alex", "gm", message(id, "hi", now.get()), true, false, ua.zentix.almighty.memory.Privacy.Flags.NONE);
        String lease = rq.take("gm", null, null, 0, (a, p) -> true).get("lease").getAsString();
        rq.done(lease, "gm");
        now.addAndGet(2 * 60_000);
        assertEquals(alex, tickets.check(id, "gm").player(), "a confirmation answered after done still runs");
        now.addAndGet(Tickets.TTL_MS);
        assertThrows(RpcException.class, () -> tickets.check(id, "gm"));
        assertTrue(tickets.peek(id) == null);
    }

    /** After a restart a restored request's ticket works until the request closes, whatever the message's age. */
    @Test
    void aRestoredRequestsTicketWorksUntilItCloses(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        ua.zentix.almighty.feed.Requests before = new ua.zentix.almighty.feed.Requests(now::get, dir.resolve("requests.json"));
        before.message(alex, "Alex", "gm", message("old", "hi", now.get()), true, false, ua.zentix.almighty.memory.Privacy.Flags.NONE);
        before.save(true);
        now.addAndGet(30 * 60_000);
        ua.zentix.almighty.feed.Requests after = new ua.zentix.almighty.feed.Requests(now::get, dir.resolve("requests.json"));
        after.tickets(tickets);
        assertEquals(1, after.load(tickets::restore));
        now.addAndGet(20 * 60_000);
        com.google.gson.JsonObject taken = after.take("gm", null, null, 0, (a, p) -> true);
        String id = taken.get("ticket").getAsString();
        assertEquals(alex, tickets.check(id, "gm").player(), "30 + 20 minutes old, the request still open");
        after.done(taken.get("lease").getAsString(), "gm");
        assertThrows(RpcException.class, () -> tickets.check(id, "gm"), "ends with its request");
    }

    /** A ticket no request holds (a chat button's) keeps its own short life. */
    @Test
    void aTicketNoRequestHoldsKeepsItsOwnLife() throws Exception {
        String id = Tickets.newId();
        tickets.mint(id, alex, "Alex", "gm", 0, true);
        tickets.hold(null);
        now.addAndGet(Tickets.TTL_MS + 1);
        assertThrows(RpcException.class, () -> tickets.check(id, "gm"));
    }

    /** A full table drops tickets no request holds first. */
    @Test
    void heldTicketsSurviveAFlood() throws Exception {
        String id = Tickets.newId();
        tickets.mint(id, alex, "Alex", "gm", 0, true);
        tickets.hold(id);
        for (int i = 0; i < Tickets.MAX + 50; i++) tickets.mint(Tickets.newId(), alex, "Alex", "gm", i, true);
        assertEquals(alex, tickets.check(id, "gm").player());
    }
}
