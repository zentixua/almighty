package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    /**
     * gm-sessions C4: a line delivered to a mind holds its ticket for [minds] ticket_minutes (30), past its own 10
     * minutes, so the mind can act for the person while it serves the line; after that it is refused.
     */
    @Test
    void aDeliveredTicketLivesUntilItsHold() throws Exception {
        String id = Tickets.newId();
        tickets.mint(id, alex, "Alex", "gm", 1, true);
        tickets.hold(id, now.get() + 30 * 60_000);
        now.addAndGet(29 * 60_000);
        assertEquals(alex, tickets.check(id, "gm").player(), "held: 29 minutes old still works");
        now.addAndGet(2 * 60_000);
        assertEquals(403, assertThrows(RpcException.class, () -> tickets.check(id, "gm")).status(), "past the hold it is refused");
    }

    /** After a restart a restored ticket works until its hold, whatever the line's age, then not. */
    @Test
    void aRestoredTicketWorksUntilItsHold() throws Exception {
        String id = tickets.restore(alex, "Alex", "gm", now.get() - 20 * 60_000, true, true, now.get() + 10 * 60_000);
        assertEquals(alex, tickets.check(id, "gm").player(), "20 minutes old, held for 10 more");
        now.addAndGet(11 * 60_000);
        assertThrows(RpcException.class, () -> tickets.check(id, "gm"));
    }

    /** A ticket no delivery holds (a chat button's) keeps its own short life. */
    @Test
    void aTicketNoRequestHoldsKeepsItsOwnLife() throws Exception {
        String id = Tickets.newId();
        tickets.mint(id, alex, "Alex", "gm", 0, true);
        tickets.hold(null, now.get() + 60 * 60_000);
        now.addAndGet(Tickets.TTL_MS + 1);
        assertThrows(RpcException.class, () -> tickets.check(id, "gm"));
    }

    /** A full table drops tickets no delivery holds first. */
    @Test
    void heldTicketsSurviveAFlood() throws Exception {
        String id = Tickets.newId();
        tickets.mint(id, alex, "Alex", "gm", 0, true);
        tickets.hold(id, now.get() + 30 * 60_000);
        for (int i = 0; i < Tickets.MAX + 50; i++) tickets.mint(Tickets.newId(), alex, "Alex", "gm", i, true);
        assertEquals(alex, tickets.check(id, "gm").player());
    }

    /**
     * A click's ticket is the person's own act only for the call they clicked (WP8: only their own click writes their
     * grant): the mind that sent the button, with exactly its parameters; another call or mind reusing the id is not.
     */
    @Test
    void aClickTicketIsOwnOnlyForTheCallClicked() {
        String id = Tickets.newId();
        tickets.mint(id, alex, "Alex", "gm", 0, true);
        com.google.gson.JsonObject call = com.google.gson.JsonParser.parseString("{\"action\":\"write\",\"path\":\"rights/grants/bb.json\",\"text\":\"x\"}").getAsJsonObject();
        tickets.own(id, "judge", call);
        com.google.gson.JsonObject withFor = call.deepCopy();
        withFor.addProperty("for", id);
        assertTrue(tickets.isOwn(id, withFor) && tickets.isOwnBy(id, "judge"), "the clicked call itself");
        com.google.gson.JsonObject other = call.deepCopy();
        other.addProperty("text", "wider");
        org.junit.jupiter.api.Assertions.assertFalse(tickets.isOwn(id, other), "another text under the same ticket");
        org.junit.jupiter.api.Assertions.assertFalse(tickets.isOwnBy(id, "thief"), "another mind");
        tickets.forget(id);
        org.junit.jupiter.api.Assertions.assertFalse(tickets.isOwn(id, withFor), "a spent ticket");
    }
}
