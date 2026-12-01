package ua.zentix.almighty.feed;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.memory.Privacy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Requests as leased work (scaling X1): follow-ups join the open request and reach its holder, the oldest request is
 * taken first, a lapsed lease puts the request back at its place and refuses the old holder, handoffs change lane,
 * done never loses an unseen follow-up, and open requests survive a restart with tickets minted again, never extended.
 */
class RequestsTest {
    private final AtomicLong clock = new AtomicLong(1_000_000);
    private final Requests rq = new Requests(clock::get, null);

    static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    String say(Requests r, String player, String text) {
        return say(r, player, text, "gm", false);
    }

    String say(Requests r, String player, String text, String agent, boolean named) {
        clock.addAndGet(1000);
        return r.message(id(player), player, agent, new Requests.Message("t-" + text, text, clock.get(), "gm", null, "minecraft:overworld",
                new int[] {1, 64, 2}), true, named, Privacy.Flags.NONE);
    }

    JsonObject take(String lane) throws InterruptedException {
        return rq.take("gm", lane, null, 0, (a, p) -> true);
    }

    static List<String> texts(JsonObject r) {
        List<String> out = new ArrayList<>();
        r.getAsJsonArray("messages").forEach(m -> out.add(m.getAsJsonObject().get("text").getAsString()));
        return out;
    }

    @Test
    void aFollowUpJoinsTheOpenRequestAndReachesItsHolder() throws Exception {
        String first = say(rq, "Ann", "build me a tower");
        assertEquals(first, say(rq, "Ann", "make it stone"), "the same player's second message joins");
        assertNotEquals(first, say(rq, "Bob", "hi"), "another player opens their own");
        JsonObject r = rq.take("gm", null, "w1", 0, (a, p) -> true);
        assertEquals(List.of("build me a tower", "make it stone"), texts(r));
        assertEquals("t-make it stone", r.get("ticket").getAsString(), "the newest ticket");
        String lease = r.get("lease").getAsString();
        assertEquals(first, say(rq, "Ann", "and a flag on top"), "a follow-up while leased joins too");
        JsonObject beat = rq.heartbeat(lease, "gm");
        assertEquals(List.of("and a flag on top"), texts(beat), "the holder gets only what is new");
        assertEquals(List.of(), texts(rq.heartbeat(lease, "gm")), "once");
        say(rq, "Ann", "red flag");
        JsonObject other = rq.take("gm", null, "w2", 0, (a, p) -> true);
        assertEquals("Bob", other.get("player").getAsString(), "another worker gets the next queued request, never w1's lease");
        assertNull(take(null), "nor an unnamed take");
        JsonObject again = rq.take("gm", null, "w1", 0, (a, p) -> true);
        assertTrue(again.has("follow_up"), "a take by the holder brings the follow-up first: " + again);
        assertEquals(lease, again.get("lease").getAsString());
        assertEquals(List.of("red flag"), texts(again));
    }

    @Test
    void oldestFirstAndALapsedLeaseRequeuesAtItsPlace() throws Exception {
        say(rq, "Ann", "one");
        say(rq, "Bob", "two");
        JsonObject a = take(null);
        assertEquals("Ann", a.get("player").getAsString(), "oldest first");
        String dead = a.get("lease").getAsString();
        say(rq, "Cid", "three");
        clock.addAndGet(Requests.LEASE_MS + 1);
        // The worker died: its request is back ahead of Bob's and Cid's.
        JsonObject b = take(null);
        assertEquals("Ann", b.get("player").getAsString(), "back at its place: " + b);
        assertEquals(1, b.get("attempts").getAsInt());
        assertEquals(List.of("one"), texts(b), "the whole request again");
        RpcException e = assertThrows(RpcException.class, () -> rq.bound(dead, "gm"));
        assertEquals(409, e.status(), "the dead worker's late calls are refused");
        assertThrows(RpcException.class, () -> rq.heartbeat(dead, "gm"));
        assertThrows(RpcException.class, () -> rq.done(dead, "gm"));
        assertEquals("Bob", take(null).get("player").getAsString());
        assertEquals("Cid", take(null).get("player").getAsString());
        assertNull(take(null));
    }

    @Test
    void heartbeatsKeepTheLease() throws Exception {
        say(rq, "Ann", "one");
        String lease = take(null).get("lease").getAsString();
        for (int i = 0; i < 5; i++) {
            clock.addAndGet(Requests.LEASE_MS - 1000);
            rq.heartbeat(lease, "gm");
        }
        rq.tick(clock.get());
        assertEquals("Ann", rq.bound(lease, "gm").name());
        assertEquals("t-one", rq.bound(lease, "gm").ticket());
    }

    @Test
    void aLeaseIsItsAgentsAlone() throws Exception {
        say(rq, "Ann", "one");
        String lease = take(null).get("lease").getAsString();
        assertEquals(403, assertThrows(RpcException.class, () -> rq.bound(lease, "other")).status());
    }

    @Test
    void handoffMovesTheRequestToAnotherLaneWithItsNote() throws Exception {
        say(rq, "Ann", "a castle");
        String lease = take("talk").get("lease").getAsString();
        rq.handoff(lease, "gm", "master", "castle, 40x40, stone, by the river");
        assertNull(take("talk"), "not in talk any more");
        JsonObject m = take("master");
        assertEquals("castle, 40x40, stone, by the river", m.getAsJsonArray("notes").get(0).getAsString());
        assertEquals(List.of("a castle"), texts(m));
        assertThrows(RpcException.class, () -> rq.bound(lease, "gm"), "the old lease ended");
    }

    @Test
    void aFollowUpDeliveredButNotAnsweredStaysOpen() throws Exception {
        say(rq, "Ann", "a tower");
        String lease = take(null).get("lease").getAsString();
        say(rq, "Ann", "also a wall");
        assertEquals(1, rq.heartbeat(lease, "gm").getAsJsonArray("messages").size(), "delivered while the reply was in flight");
        JsonObject d = rq.done(lease, "gm", 1);
        assertFalse(d.get("closed").getAsBoolean(), "the holder answered one message of two");
        assertEquals(List.of("also a wall"), texts(take(null)));
    }

    @Test
    void doneNeverLosesAnUnseenFollowUp() throws Exception {
        say(rq, "Ann", "a tower");
        String lease = take(null).get("lease").getAsString();
        say(rq, "Ann", "also a wall");
        JsonObject d = rq.done(lease, "gm");
        assertFalse(d.get("closed").getAsBoolean());
        JsonObject next = take(null);
        assertEquals(List.of("also a wall"), texts(next), "only the unseen follow-up stays open");
        assertTrue(rq.done(next.get("lease").getAsString(), "gm").get("closed").getAsBoolean());
        assertEquals(0, rq.size());
        assertNotEquals(next.get("request").getAsString(), say(rq, "Ann", "new"), "a closed request is not joined");
    }

    @Test
    void aNamedRequestStaysWithItsAgent() throws Exception {
        say(rq, "Ann", "for the builder", "builder", true);
        assertNull(rq.take("gm", null, null, 0, (a, p) -> true));
        assertEquals("Ann", rq.take("builder", null, null, 0, (a, p) -> true).get("player").getAsString());
    }

    @Test
    void mayTakeFiltersPlayers() throws Exception {
        say(rq, "Ann", "one");
        assertNull(rq.take("gm", null, null, 0, (a, p) -> !p.equals(id("Ann"))), "a player the agent may not hear");
    }

    @Test
    void aWaitingTakeWakesOnAMessage() throws Exception {
        CompletableFuture<JsonObject> waiting = CompletableFuture.supplyAsync(() -> {
            try {
                return rq.take("gm", null, null, 5000, (a, p) -> true);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        Thread.sleep(100);
        say(rq, "Ann", "hello");
        assertEquals("Ann", waiting.get(5, TimeUnit.SECONDS).get("player").getAsString());
    }

    @Test
    void anIdleQueuedRequestIsDropped() {
        say(rq, "Ann", "one");
        clock.addAndGet(Requests.IDLE_MS + 1);
        rq.tick(clock.get());
        assertEquals(0, rq.size());
    }

    @Test
    void flagsOnlyRise() {
        String r = say(rq, "Ann", "one");
        rq.flag(r, new Privacy.Flags(true, false, false));
        rq.flag(r, Privacy.Flags.NONE);
        assertTrue(rq.flags(r).secret());
    }

    @Test
    void openRequestsSurviveARestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("requests.json");
        Requests one = new Requests(clock::get, file);
        say(one, "Ann", "a tower");
        say(one, "Bob", "a bridge");
        one.take("gm", null, null, 0, (a, p) -> true);
        one.save(true);
        List<Long> minted = new ArrayList<>();
        Requests two = new Requests(clock::get, file);
        assertEquals(2, two.load((player, name, agent, created, verified, named) -> {
            minted.add(created);
            return "new-" + name;
        }));
        assertEquals(List.of(1_001_000L, 1_002_000L), minted, "tickets minted again with their original time");
        JsonObject a = two.take("gm", null, null, 0, (x, p) -> true);
        assertEquals("Ann", a.get("player").getAsString(), "the leased one is queued again, at its place");
        assertEquals(1, a.get("attempts").getAsInt(), "its lost lease counted");
        assertEquals("new-Ann", a.get("ticket").getAsString());
        assertEquals("Bob", two.take("gm", null, null, 0, (x, p) -> true).get("player").getAsString());
        assertNotEquals(a.get("request").getAsString(), say(two, "Cid", "x"), "new ids after a restart do not collide");
    }

    /** An act finishing after done (a build) still belongs to its request, with its flags, for 30 minutes. */
    @Test
    void aClosedRequestStillOwnsItsLateActs() throws Exception {
        String r = say(rq, "Ann", "по секрету: тайник");
        rq.flag(r, new Privacy.Flags(true, false, false));
        rq.done(take(null).get("lease").getAsString(), "gm");
        assertNull(rq.openFor(id("Ann")));
        assertEquals(r, rq.currentFor(id("Ann")));
        assertTrue(rq.flags(r).secret());
        rq.flag(r, new Privacy.Flags(false, true, false));
        assertTrue(rq.flags(r).prank() && rq.flags(r).secret(), "raised after done too");
        clock.addAndGet(Requests.CLOSED_MS + 1);
        assertNull(rq.currentFor(id("Ann")));
    }

    /** Brief X5: a place in line only while the harness says its owner's limits hold requests back, and only after it. */
    @Test
    void aPlaceInLineOnlyWhileALimitHolds() throws Exception {
        say(rq, "Ann", "a tower");
        say(rq, "Bob", "a bridge");
        Requests.View ann = rq.view(id("Ann"));
        assertFalse(ann.served(), "no harness took anything yet: the agent does not work through requests");
        assertEquals(0, ann.position());
        assertNull(rq.view(id("Cid")), "no request, no view");
        assertNull(rq.take("gm", "other", null, 0, (a, p) -> true), "an empty poll in another lane");
        assertTrue(rq.view(id("Ann")).served(), "a take marks the agent as working through requests");
        assertEquals(0, rq.view(id("Ann")).position(), "no word from the harness: no queue");
        assertThrows(RpcException.class, () -> rq.limit("gm", null, "tired", true));
        JsonObject l = rq.limit("gm", null, "workers", true);
        assertEquals(2, l.get("waiting").getAsInt(), l.toString());
        assertEquals(1, rq.view(id("Ann")).position());
        assertEquals(2, rq.view(id("Bob")).position());
        assertEquals("workers", rq.view(id("Bob")).limit());
        // Another agent's limit holds back only its own requests.
        rq.limit("other", null, "budget", true);
        assertEquals("workers", rq.view(id("Ann")).limit());
        // A lane's limit covers that lane only.
        rq.limit("gm", null, null, false);
        rq.limit("gm", "master", "budget", true);
        assertEquals(0, rq.view(id("Ann")).position(), "Ann's request is in talk");
        // Not repeated: the word lapses.
        rq.limit("gm", null, "workers", true);
        clock.addAndGet(Limits.TTL_MS + 1);
        assertEquals(0, rq.view(id("Ann")).position(), "a dead dispatcher leaves nobody reading busy");
        rq.limit("gm", null, "workers", true);
        JsonObject taken = take(null);
        assertEquals("Ann", taken.get("player").getAsString());
        Requests.View held = rq.view(id("Ann"));
        assertTrue(held.leased() && held.position() == 0, "a held request is not in line");
        assertEquals(1, rq.view(id("Bob")).position(), "Bob moves up");
        clock.addAndGet(Requests.SERVED_MS + 1);
        assertFalse(rq.view(id("Bob")).served(), "a harness silent for two minutes no longer counts");
    }

    /** Brief X5: a lease lost without a heartbeat is marked until the request is taken again. */
    @Test
    void aLostLeaseIsMarkedUntilTakenAgain() throws Exception {
        say(rq, "Ann", "a tower");
        take(null);
        assertEquals(0, rq.view(id("Ann")).lostAt());
        clock.addAndGet(Requests.LEASE_MS + 1);
        Requests.View lost = rq.view(id("Ann"));
        assertFalse(lost.leased());
        assertEquals(clock.get(), lost.lostAt());
        take(null);
        assertEquals(0, rq.view(id("Ann")).lostAt(), "taken again: no longer lost");
    }

    /**
     * Spike Q3: a rule's wakes become one system request keyed by the rule. A burst of 100 events in one second is one
     * request with one message (the rest counted); later wakes while it is leased reach the holder as follow-ups; the
     * lease binds calls to the creator (a player's rule: the creator's ticket; the agent's own: unasked).
     */
    @Test
    void spikeQ3WakesMergeAndBindToTheCreator() throws Exception {
        for (int i = 0; i < 100; i++) {
            clock.addAndGet(5);
            rq.system("greet", "gm", null, null, null, "player joined: P" + i, clock.get());
        }
        assertEquals(100, rq.wakes("greet"));
        JsonObject r = rq.take("gm", null, "w1", 0, (a, p) -> false);   // mayTake would refuse any player: not asked for a wake
        assertEquals("rule:greet", r.get("player").getAsString());
        assertTrue(r.get("system").getAsBoolean());
        assertEquals(1, r.getAsJsonArray("messages").size(), "100 events in 0.5 s: one message");
        assertEquals(99, r.get("merged").getAsInt(), "the rest counted");
        String lease = r.get("lease").getAsString();
        Requests.Bound b = rq.bound(lease, "gm");
        assertTrue(b.system());
        assertNull(b.creator(), "the agent's own rule: no creator player, the agent acts unasked");
        clock.addAndGet(2000);
        rq.system("greet", "gm", null, null, null, "player joined: Q", clock.get());
        JsonObject beat = rq.heartbeat(lease, "gm");
        assertEquals(1, beat.getAsJsonArray("messages").size(), "a later wake is a follow-up of the held request");
        assertTrue(texts(beat).get(0).contains("99 more events"), texts(beat).toString());
        assertNull(rq.take("builder", null, "w9", 0, (a, p) -> true), "another agent never takes a rule's wake");
        // A player's rule: the wake carries the creator's ticket, so the lease acts with the creator's rights.
        UUID ann = id("Ann");
        rq.system("door", "gm", ann, "Ann", "t-ann-wake", "door opened by Bob", clock.get());
        JsonObject d = rq.take("gm", null, "w2", 0, (a, p) -> false);
        Requests.Bound db = rq.bound(d.get("lease").getAsString(), "gm");
        assertEquals(ann, db.creator());
        assertEquals("t-ann-wake", db.ticket(), "rights from the creator's ticket, not the event's player (Bob)");
    }
}
