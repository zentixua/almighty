package ua.zentix.almighty.feed;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.RpcException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Requests as leased work (scaling X1): follow-ups join the open request and reach its holder, the oldest request is
 * taken first, a lapsed lease puts the request back at its place and refuses the old holder, handoffs change lane,
 * done never loses an unseen follow-up, and open requests survive a restart with tickets minted again and held.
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
                new int[] {1, 64, 2}), true, named);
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
    void anIdleQueuedRequestIsDroppedAndTold() {
        String r = say(rq, "Ann", "one");
        clock.addAndGet(Requests.IDLE_MS + 1);
        rq.tick(clock.get());
        assertEquals(0, rq.size());
        assertEquals(List.of(new Requests.Drop(id("Ann"), "Ann", r, "idle")), rq.drops(), "one told drop naming the player and reason");
        assertEquals(List.of(), rq.drops(), "told once");
        rq.tick(clock.get() + 1000);
        assertEquals(List.of(), rq.drops());
        assertEquals(1, rq.describe().getAsJsonObject("dropped").get("idle").getAsLong(), "counted in status");
    }

    /** G49: answered by ticket but never closed: the idle sweep closes it untold; an unanswered one is still told. */
    @Test
    void anAnsweredRequestNeverClosedIsClosedQuietly() {
        say(rq, "Ann", "one");
        say(rq, "Ann", "two");
        String bob = say(rq, "Bob", "hi");
        assertEquals(2, rq.answered("t-two", List.of()), "a say with the newest ticket answers both");
        clock.addAndGet(Requests.IDLE_MS + 1);
        rq.tick(clock.get());
        assertEquals(0, rq.size());
        assertEquals(List.of(new Requests.Drop(id("Bob"), "Bob", bob, "idle")), rq.drops(), "only Bob, unanswered, is told");
        JsonObject d = rq.describe();
        assertEquals(1, d.getAsJsonObject("dropped").get("idle").getAsLong(), "Ann's is no drop");
    }

    /** G49: at the cap an answered queued request makes room first, untold, before the oldest unanswered one. */
    @Test
    void anAnsweredRequestMakesRoomQuietlyAtTheCap() {
        say(rq, "p0", "first");
        for (int i = 1; i < Requests.MAX_OPEN; i++) say(rq, "p" + i, "x");
        assertEquals(1, rq.answered("t-first", List.of()));
        say(rq, "late", "x");
        assertEquals(List.of(), rq.drops(), "p0 was answered: closed, nobody told, no capacity drop");
        assertEquals(Requests.MAX_OPEN, rq.size());
        assertFalse(rq.describe().getAsJsonObject("dropped").has("capacity"));
        assertNull(rq.openFor(id("p0"), "gm"));
    }

    /**
     * VISION S4 (a worker that fails is continued "from what was already said"): a reply to the request's player joins its
     * notes, so the next holder's take carries it; a reply to someone else does not.
     */
    @Test
    void whatWasSaidComesWithTheNextTake() throws Exception {
        say(rq, "Ann", "build me a castle");
        String lease = take(null).get("lease").getAsString();
        rq.answered("t-build me a castle", List.of("Bob"), "not for Ann");
        rq.answered("t-build me a castle", List.of(), "On it, by the river");
        rq.handoff(lease, "gm", Requests.DEFAULT_LANE, null);
        JsonObject again = take(null);
        assertEquals("[\"you: On it, by the river\"]", again.get("notes").toString());
    }

    /** Review of G49: a request handed to the master was answered by the front ("on it"), yet its work is the note. */
    @Test
    void aHandedOffRequestIsNeverClosedAsAnswered() throws Exception {
        say(rq, "Ann", "build me a castle");
        String lease = take(null).get("lease").getAsString();
        assertEquals(1, rq.answered("t-build me a castle", List.of()), "the front said it is on it");
        rq.handoff(lease, "gm", "master", "castle by the river");
        clock.addAndGet(Requests.IDLE_MS + 1);
        rq.tick(clock.get());
        assertTrue(rq.drops().stream().anyMatch(d -> d.player().equals(id("Ann"))), "never closed untold: an idle master request is a told drop");
    }

    /** ADR-6: a leased request is never dropped by the idle sweep; only its lease ending puts it back. */
    @Test
    void aLeasedRequestSurvivesTheIdleSweep() throws Exception {
        say(rq, "Ann", "one");
        String lease = take(null).get("lease").getAsString();
        for (int i = 0; i < 70; i++) {
            clock.addAndGet(60_000);
            rq.heartbeat(lease, "gm");
            rq.tick(clock.get());
        }
        assertEquals(1, rq.size(), "70 minutes held, never dropped");
        assertEquals(List.of(), rq.drops());
    }

    /** The cap drops the oldest queued request, told; with every open request leased, the new message is the drop. */
    @Test
    void theCapDropIsTold() throws Exception {
        String first = say(rq, "p0", "x");
        for (int i = 1; i < Requests.MAX_OPEN; i++) say(rq, "p" + i, "x");
        assertEquals(List.of(), rq.drops());
        say(rq, "late", "x");
        assertEquals(List.of(new Requests.Drop(id("p0"), "p0", first, "capacity")), rq.drops(), "the oldest queued one, told once");
        assertEquals(Requests.MAX_OPEN, rq.size());
        for (int i = 0; i < Requests.MAX_OPEN; i++) take(null);
        assertNull(say(rq, "later", "x"), "all leased: the new message is not kept");
        assertEquals(List.of(new Requests.Drop(id("later"), "later", null, "capacity")), rq.drops());
        assertEquals(2, rq.describe().getAsJsonObject("dropped").get("capacity").getAsLong());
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

    /**
     * G129: a call with effects under a lease is kept with the request: a holder that hands it back (or a runner that
     * restarts) leaves the next take told it acted, so it checks before doing it again; a done that leaves follow-ups
     * open starts them fresh.
     */
    @Test
    void anActedRequestSaysSoAcrossARestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("requests.json");
        Requests one = new Requests(clock::get, file);
        say(one, "Ann", "a tower");
        JsonObject a = one.take("gm", null, null, 0, (x, p) -> true);
        assertFalse(a.has("acted"));
        one.acted(a.get("lease").getAsString());
        one.handoff(a.get("lease").getAsString(), "gm", "talk", null);
        one.save(true);
        Requests two = new Requests(clock::get, file);
        two.load((player, name, agent, created, verified, named) -> "t");
        JsonObject b = two.take("gm", null, null, 0, (x, p) -> true);
        assertTrue(b.get("acted").getAsBoolean(), "the restarted runner learns it acted: " + b);
        say(two, "Ann", "and a moat");
        two.done(b.get("lease").getAsString(), "gm", 1);
        JsonObject c = two.take("gm", null, null, 0, (x, p) -> true);
        assertFalse(c.has("acted"), "the follow-up is a new ask: " + c);
    }

    /** G131: an answer is written within moments, not at the tick's next save: a crash right after never answers twice. */
    @Test
    void anAnswerIsSavedAtOnce(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("requests.json");
        Requests one = new Requests(clock::get, file);
        say(one, "Ann", "a tower");
        JsonObject a = one.take("gm", null, null, 0, (x, p) -> true);
        assertTrue(one.answered(a.get("ticket").getAsString(), List.of()) >= 1);
        long until = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < until && !(Files.exists(file) && Files.readString(file).contains("\"answered\""))) Thread.sleep(20);
        assertTrue(Files.readString(file).contains("\"answered\""), "written without the tick's save");
        one.close();
    }

    /** G75: a drop kept for an offline player survives a restart and is told once. */
    @Test
    void anUntoldDropSurvivesARestart(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("requests.json");
        Requests one = new Requests(clock::get, file);
        java.util.UUID bob = java.util.UUID.randomUUID();
        one.untold(bob, "idle");
        one.save(true);
        Requests two = new Requests(clock::get, file);
        two.load((player, name, agent, created, verified, named) -> "t");
        assertEquals("almighty.request.dropped.idle", two.missed(bob).get(0).get("key").getAsString(), "kept across the restart");
        assertTrue(two.missed(bob).isEmpty(), "told once");
        // G87: a reply and a receipt for a player who left wait with it, the newest few per player.
        JsonObject reply = new JsonObject();
        reply.addProperty("text", "Your house is ready");
        for (int i = 0; i < 10; i++) two.untold(bob, reply);
        List<JsonObject> kept = two.missed(bob);
        assertEquals(8, kept.size(), "eight lines, the owner's feed.kept_lines");
        // G132: never cut silently: the first line counts what went (10 replies, 7 kept).
        assertEquals(Requests.CUT, kept.get(0).get("key").getAsString());
        assertEquals(3, kept.get(0).getAsJsonArray("args").get(0).getAsInt(), "three replies cut");
        assertEquals("Your house is ready", kept.get(1).get("text").getAsString());
    }

    /** G69: downtime never counts toward a restored request's idle hour; its clock starts again at the load. */
    @Test
    void aRestoredRequestsIdleHourStartsAtTheLoad(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("requests.json");
        Requests one = new Requests(clock::get, file);
        say(one, "Ann", "a tower");
        one.save(true);
        clock.addAndGet(2 * Requests.IDLE_MS);
        Requests two = new Requests(clock::get, file);
        assertEquals(1, two.load((player, name, agent, created, verified, named) -> "t"));
        two.tick(clock.get() + 1000);
        assertEquals(List.of(), two.drops(), "two hours down are not two hours idle");
        two.tick(clock.get() + Requests.IDLE_MS + 1000);
        assertEquals(1, two.drops().size(), "an hour after the load nobody took it: dropped and told");
    }

    /**
     * G40: opening a request or adding a message schedules the write (within {@link Requests#SAVE_COALESCE_MS}, off the
     * caller's thread), so a crash right after loses neither; a burst of messages shares the write.
     */
    @Test
    void aNewRequestIsWrittenWithoutWaitingForTheTick(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("requests.json");
        Requests rq = new Requests(clock::get, file);
        say(rq, "Ann", "a tower");
        say(rq, "Ann", "make it taller");
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!(Files.exists(file) && Files.readString(file).contains("make it taller")) && System.nanoTime() < deadline) Thread.sleep(20);
        String text = Files.readString(file);
        assertTrue(text.contains("a tower") && text.contains("make it taller"), "written with no tick and no stop: " + text);
        // What a crash leaves is what a restart reads.
        Requests after = new Requests(clock::get, file);
        assertEquals(1, after.load((player, name, agent, created, verified, named) -> "t-" + created));
        rq.close();
    }

    /** An act finishing after done (a build) still belongs to its request for 30 minutes. */
    @Test
    void aClosedRequestStillOwnsItsLateActs() throws Exception {
        String r = say(rq, "Ann", "a hidden chest");
        rq.done(take(null).get("lease").getAsString(), "gm");
        assertNull(rq.openFor(id("Ann")));
        assertEquals(r, rq.currentFor(id("Ann")));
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
        assertThrows(RpcException.class, () -> rq.limit("gm", null, null, "tired", true));
        JsonObject l = rq.limit("gm", null, null, "workers", true);
        assertEquals(2, l.get("waiting").getAsInt(), l.toString());
        assertEquals(1, rq.view(id("Ann")).position());
        assertEquals(2, rq.view(id("Bob")).position());
        assertEquals("workers", rq.view(id("Bob")).limit());
        // Another agent's limit holds back only its own requests.
        rq.limit("other", null, null, "budget", true);
        assertEquals("workers", rq.view(id("Ann")).limit());
        // A lane's limit covers that lane only.
        rq.limit("gm", null, null, null, false);
        rq.limit("gm", null, "master", "budget", true);
        assertEquals(0, rq.view(id("Ann")).position(), "Ann's request is in talk");
        // Not repeated: the word lapses.
        rq.limit("gm", null, null, "workers", true);
        clock.addAndGet(Limits.TTL_MS + 1);
        assertEquals(0, rq.view(id("Ann")).position(), "a dead dispatcher leaves nobody reading busy");
        rq.limit("gm", null, null, "workers", true);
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
     * ADR-6 (E0.5): lease A answers message 1 and dies; lease B gets the whole request with answered: 1, and only
     * message 2 is new; the count survives a restart; a holder that finds nothing new closes it.
     */
    @Test
    void aNewHolderNeverRepeatsAnAnswer(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("requests.json");
        Requests one = new Requests(clock::get, file);
        say(one, "Ann", "build me a tower");
        JsonObject a = one.take("gm", null, "a", 0, (x, p) -> true);
        assertEquals(1, one.answered("t-build me a tower", List.of()), "A answers message 1");
        say(one, "Ann", "make it taller");
        assertEquals(1, one.answered("t-make it taller", List.of()), "a follow-up A was never given is not answered");
        one.heartbeat(a.get("lease").getAsString(), "gm");
        assertEquals(1, one.answered("t-make it taller", List.of()),
                "nor one its heartbeat brought (the model may not have seen it): only done's seen counts it");
        one.tick(clock.get() + Requests.LEASE_MS + 1);
        clock.addAndGet(Requests.LEASE_MS + 1);
        JsonObject b = one.take("gm", null, "b", 0, (x, p) -> true);
        assertEquals(2, b.getAsJsonArray("messages").size(), "B gets the whole request");
        assertEquals(1, b.get("answered").getAsInt());
        assertTrue(b.getAsJsonArray("messages").get(0).getAsJsonObject().get("answered").getAsBoolean());
        assertFalse(b.getAsJsonArray("messages").get(1).getAsJsonObject().has("answered"), "only message 2 is new");
        one.save(true);
        Requests two = new Requests(clock::get, file);
        two.load((player, name, agent, created, verified, named) -> "new-" + created);
        JsonObject c = two.take("gm", null, "c", 0, (x, p) -> true);
        assertEquals(1, c.get("answered").getAsInt(), "survives a restart");
        assertEquals(2, two.answered(c.getAsJsonArray("messages").get(1).getAsJsonObject().get("ticket").getAsString(), List.of("ann")),
                "a reply naming the player answers message 2");
        two.tick(clock.get() + Requests.LEASE_MS + 1);
        clock.addAndGet(Requests.LEASE_MS + 1);
        JsonObject d = two.take("gm", null, "d", 0, (x, p) -> true);
        assertEquals(2, d.get("answered").getAsInt());
        assertTrue(two.done(d.get("lease").getAsString(), "gm", 0).get("closed").getAsBoolean(), "nothing new: done closes");
    }

    @Test
    void aReplyToSomeoneElseAnswersNothing() throws Exception {
        say(rq, "Ann", "hi");
        take(null);
        assertEquals(0, rq.answered("t-hi", List.of("Bob")));
        assertEquals(-1, rq.answered("unknown", List.of()));
    }

    /**
     * E8.4 (spike Q4.3: two runners overwrote one agent's limit): limits count per worker. With two live workers, one
     * at its limit is no queue (the other still takes); both at a limit: a place in line with the most binding reason.
     */
    @Test
    void limitsArePerWorker() throws Exception {
        say(rq, "Ann", "a tower");
        rq.alive("gm", "east");
        rq.alive("gm", "west");
        rq.limit("gm", "east", null, "workers", true);
        assertEquals(0, rq.view(id("Ann")).position(), "west still takes requests: nobody waits");
        rq.limit("gm", "west", null, "capacity", true);
        assertEquals(1, rq.view(id("Ann")).position(), "every live worker at a limit: in line");
        assertEquals("capacity", rq.view(id("Ann")).limit(), "the most binding reason of theirs");
        rq.limit("gm", "east", null, "budget", true);
        assertEquals("budget", rq.view(id("Ann")).limit());
        rq.limit("gm", "west", null, null, false);
        assertEquals(0, rq.view(id("Ann")).position(), "one worker free again: no queue");
        clock.addAndGet(Requests.SERVED_MS + 1);
        rq.limit("gm", "east", null, "model_limit", true);
        assertEquals("model_limit", rq.view(id("Ann")).limit(), "west fell silent: no longer a live worker");
        for (String reason : List.of("tps", "model_limit", "capacity")) rq.limit("gm", "east", null, reason, true);
        assertThrows(RpcException.class, () -> rq.limit("gm", "east", null, "tired", true));
    }

    /**
     * VISION S2 ("each conversation … its own worker … How many run at once is decided only by budget and hardware"):
     * a hundred players say one line each and a hundred workers take at once on their own threads; each gets its own
     * request under its own lease, none is taken twice, nobody is refused, and no player waits in line for a limit.
     */
    @Test
    void aHundredWorkersTakeAHundredRequestsAtOnce() throws Exception {
        int n = 100;
        for (int i = 0; i < n; i++) say(rq, "p" + i, "help me " + i);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(n);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        try {
            List<java.util.concurrent.Future<JsonObject>> taken = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                String worker = "w" + i;
                taken.add(pool.submit(() -> {
                    start.await();
                    return rq.take("gm", null, worker, 0, (a, p) -> true);
                }));
            }
            start.countDown();
            java.util.Set<String> requests = new java.util.HashSet<>(), leases = new java.util.HashSet<>(), players = new java.util.HashSet<>();
            for (var f : taken) {
                JsonObject r = f.get(30, TimeUnit.SECONDS);
                assertNotNull(r, "every worker gets a request");
                assertFalse(r.has("follow_up"));
                requests.add(r.get("request").getAsString());
                leases.add(r.get("lease").getAsString());
                players.add(r.get("player").getAsString());
            }
            assertEquals(n, requests.size(), "no request taken twice");
            assertEquals(n, leases.size(), "a lease each");
            assertEquals(n, players.size(), "every player's request is taken");
        } finally {
            pool.shutdownNow();
        }
        for (int i = 0; i < n; i++) {
            Requests.View v = rq.view(id("p" + i));
            assertTrue(v.leased(), "p" + i + " is being answered");
            assertEquals(0, v.position(), "nobody in line");
            assertNull(v.limit(), "no limit holds");
        }
        assertNull(take(null), "nothing left queued");
    }

    /** E8.5: the owner's ceilings replace the defaults (a lower one drops sooner, told as any drop). */
    @Test
    void theOwnersCeilings() {
        Requests small = new Requests(clock::get, null);
        small.ceilings(16, 5 * 60_000L, 8);
        String first = say(small, "q0", "x");
        for (int i = 1; i < 16; i++) say(small, "q" + i, "x");
        say(small, "q16", "x");
        assertEquals(16, small.size());
        assertEquals(List.of(new Requests.Drop(id("q0"), "q0", first, "capacity")), small.drops());
        clock.addAndGet(5 * 60_000L + 1);
        small.tick(clock.get() + 60_000);
        assertEquals(0, small.size(), "idle after the owner's 5 minutes");
        assertThrows(IllegalArgumentException.class, () -> small.ceilings(0, 60_000, 8));
    }

    /** G1 (#369): with every open request leased, a rule's wake is dropped at once (it ran on the server thread holding the lock). */
    @Test
    void aWakeWithEveryRequestLeasedReturnsAtOnce() throws Exception {
        Requests small = new Requests(clock::get, null);
        small.ceilings(16, 5 * 60_000L, 8);
        for (int i = 0; i < 16; i++) say(small, "p" + i, "x");
        for (int i = 0; i < 16; i++) assertNotNull(small.take("gm", null, null, 0, (a, p) -> true));
        String woke = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(2),
                () -> small.system("r", "gm", "gm", null, null, null, "note", "key", clock.get(), 1, 20));
        assertNull(woke, "no room: the wake is dropped");
        assertEquals(16, small.size());
    }

    /** G10 (#378): an unanswered line pushed out of a full request is a drop its player is told of, never silence. */
    @Test
    void aTrimmedUnansweredLineIsToldAsADrop() {
        String request = say(rq, "Ann", "line 0");
        for (int i = 1; i < Requests.MAX_MESSAGES; i++) say(rq, "Ann", "line " + i);
        assertTrue(rq.drops().isEmpty(), "50 lines fit");
        say(rq, "Ann", "line 50");
        assertEquals(List.of(new Requests.Drop(id("Ann"), "Ann", request, "trimmed")), rq.drops());
    }

    /** G9 (#377): what a heartbeat's seen counted stays answered when the lease is lost before done. */
    @Test
    void aFollowUpAnsweredBeforeALostLeaseIsNotAnsweredAgain() throws Exception {
        say(rq, "Ann", "build me a tower");
        String lease = rq.take("gm", null, "w1", 0, (a, p) -> true).get("lease").getAsString();
        say(rq, "Ann", "make it stone");
        assertEquals(List.of("make it stone"), texts(rq.heartbeat(lease, "gm")));
        rq.heartbeat(lease, "gm", 5);   // answered both; never beyond what it was given
        clock.addAndGet(Requests.LEASE_MS + 1);
        rq.tick(clock.get());
        JsonObject next = rq.take("gm", null, "w2", 0, (a, p) -> true);
        assertEquals(2, next.get("answered").getAsInt(), "both answered: the next holder repeats neither: " + next);
    }

    /** G9 review: after trimming, a holder's seen counts the request as it took it, never a follow-up still in its turn. */
    @Test
    void seenIsShiftedByWhatWasTrimmedSinceTheTake() throws Exception {
        for (int i = 0; i < Requests.MAX_MESSAGES; i++) say(rq, "Ann", "line " + i);
        String lease = rq.take("gm", null, "w1", 0, (a, p) -> true).get("lease").getAsString();
        rq.heartbeat(lease, "gm", 50);   // all 50 answered
        say(rq, "Ann", "line 50");        // trims line 0
        assertEquals(List.of("line 50"), texts(rq.heartbeat(lease, "gm", 50)));
        rq.heartbeat(lease, "gm", 50);    // still 50 answered while its turn on line 50 runs
        clock.addAndGet(Requests.LEASE_MS + 1);
        rq.tick(clock.get());
        JsonObject next = rq.take("gm", null, "w2", 0, (a, p) -> true);
        assertEquals(49, next.get("answered").getAsInt(), "line 50 is not answered: " + next.get("answered"));
    }

    /** G2 (#370): with the server's lag guard on, a waiting request reads that the server is catching up, with its place. */
    @Test
    void aWaitingRequestReadsTheLagGuard() throws Exception {
        say(rq, "Bob", "first");
        assertNotNull(take(null), "the agent serves requests");
        say(rq, "Ann", "a tower");
        assertNull(rq.view(id("Ann")).limit(), "no limit said");
        rq.lagging(true);
        Requests.View v = rq.view(id("Ann"));
        assertEquals("tps", v.limit());
        assertEquals(1, v.position());
        clock.addAndGet(Requests.LAG_LINE_MS);
        assertNull(rq.view(id("Ann")).limit(), "after its first minute the usual no-taker notice may come");
        rq.lagging(false);
        assertNull(rq.view(id("Ann")).limit());
    }

    /** G19: what each worker said it spent in the last hour is summed per agent in status, and forgotten when stale. */
    @org.junit.jupiter.api.Test
    void spendIsSummedPerAgentAndForgottenWhenStale() {
        rq.spend("gm", "w1", 0.40, 2.0);
        rq.spend("gm", "w2", 0.10, 0);
        com.google.gson.JsonObject gm = rq.describe().getAsJsonObject("spend").getAsJsonObject("gm");
        org.junit.jupiter.api.Assertions.assertEquals(0.5, gm.get("last_hour_usd").getAsDouble(), 1e-9);
        org.junit.jupiter.api.Assertions.assertEquals(2.0, gm.get("budget_per_hour_usd").getAsDouble(), 1e-9);
        org.junit.jupiter.api.Assertions.assertEquals(2, gm.get("workers").getAsInt());
        clock.addAndGet(Requests.SPEND_TTL_MS + 1);
        org.junit.jupiter.api.Assertions.assertFalse(rq.describe().has("spend"), "a stale word is no spend");
        rq.spend("gm", "w1", -1, 0);
        org.junit.jupiter.api.Assertions.assertFalse(rq.describe().has("spend"), "nonsense is ignored");
    }
}
