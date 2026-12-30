package ua.zentix.almighty.feed;

import ua.zentix.almighty.policy.Methods;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One receipt per request, only once its jobs are done (P2, P11). */
class ReceiptsTest {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final Receipts receipts = new Receipts(now::get);
    private final Map<Long, Receipts.JobState> jobs = new HashMap<>();
    private final java.util.Set<Long> acted = new java.util.HashSet<>(List.of(1L, 2L, 5L));
    private final UUID alex = UUID.randomUUID();

    private List<Receipts.Done> due() {
        return receipts.due(id -> jobs.getOrDefault(id, Receipts.JobState.GONE), id -> false, acted::contains);
    }

    private static JsonObject job(long id, String state) {
        return JsonParser.parseString("{\"id\":" + id + ",\"kind\":\"build\",\"state\":\"" + state + "\"}").getAsJsonObject();
    }

    @Test
    void receiptOnlyAfterTheJobFinishes() {
        jobs.put(7L, Receipts.JobState.GOING);
        receipts.call("t", alex, "build", new JsonObject(), job(7, "running"), 42);
        receipts.replied("t");
        now.addAndGet(Receipts.QUIET_MS * 3);
        assertTrue(due().isEmpty(), "the build still runs: no Done");
        jobs.put(7L, Receipts.JobState.DONE);
        List<Receipts.Done> done = due();
        assertEquals(1, done.size());
        assertEquals(alex, done.getFirst().player());
        assertTrue(due().isEmpty(), "said once");
    }

    @Test
    void oneReceiptForEveryCallOfARequest() {
        receipts.call("t", alex, "build", new JsonObject(), job(1, "done"), 1);
        now.addAndGet(1000);
        receipts.call("t", alex, "command", new JsonObject(), null, 2);
        assertTrue(due().isEmpty(), "the request is not quiet yet");
        now.addAndGet(Receipts.QUIET_MS);
        List<Receipts.Done> done = due();
        assertEquals(1, done.size());
        assertEquals(2, done.getFirst().calls().size());
    }

    @Test
    void aReplyEndsTheWaitButAnOpenChangeHoldsIt() {
        receipts.call("t", alex, "build", new JsonObject(), job(1, "done"), 5);
        receipts.replied("t");
        assertTrue(receipts.due(id -> Receipts.JobState.DONE, id -> id == 5, acted::contains).isEmpty(), "its undo would be refused yet");
        assertEquals(1, receipts.due(id -> Receipts.JobState.DONE, id -> false, acted::contains).size());
    }

    /** #774: a command, function or script that turned out to only look is not told as done; the owner's script by its name is. */
    @Test
    void whatOnlyLookedGivesNoReceipt() {
        JsonObject code = JsonParser.parseString("{\"code\": \"1\"}").getAsJsonObject();
        List<String> dropped = new java.util.ArrayList<>();
        receipts.onDropped(dropped::add);
        receipts.call("looked", alex, "script", code, null, 90);
        receipts.call("looked", alex, "command", new JsonObject(), null, 91);
        receipts.call("looked", alex, "script", JsonParser.parseString("{\"path\": \"skills/look/look.groovy\"}").getAsJsonObject(), null, 98);
        receipts.call("built", alex, "script", code, null, 92);
        receipts.call("built", alex, "build", new JsonObject(), null, 93);
        receipts.call("named", alex, "script", JsonParser.parseString("{\"name\": \"arena\"}").getAsJsonObject(), null, 94);
        receipts.call("wrote", alex, "script", code, null, 2);
        for (String t : List.of("looked", "built", "named", "wrote")) receipts.replied(t);
        Map<String, Integer> calls = new HashMap<>();
        for (var d : due()) calls.put(d.ticket(), d.calls().size());
        assertEquals(Map.of("built", 1, "named", 1, "wrote", 1), calls);
        assertEquals(List.of("looked"), dropped, "told as ended without a receipt");
    }

    /** #774: a click is a request of one call nobody replies to: told as soon as its jobs are done, whatever it did. */
    @Test
    void aClickIsAlwaysAnswered() {
        jobs.put(8L, Receipts.JobState.GOING);
        receipts.clicked("undo", alex, "undo", new JsonObject(), JsonParser.parseString("{\"jobs\": [8]}"), 95);
        receipts.clicked("look", alex, "command", new JsonObject(), null, 96);
        assertEquals(List.of("look"), due().stream().map(Receipts.Done::ticket).toList(), "at once, though it only looked");
        jobs.put(8L, Receipts.JobState.DONE);
        List<Receipts.Done> done = due();
        assertEquals(1, done.size());
        assertTrue(done.getFirst().click());
        jobs.put(9L, Receipts.JobState.ENDED);
        receipts.clicked("broken", alex, "build", new JsonObject(), job(9, "failed"), 97);
        assertEquals(List.of(), due().getFirst().calls(), "failed work is told as such");
        assertTrue(due().isEmpty(), "once");
    }

    @Test
    void failedOrStoppedWorkIsNotDone() {
        jobs.put(3L, Receipts.JobState.ENDED);
        receipts.call("t", alex, "build", new JsonObject(), job(3, "running"), 3);
        receipts.replied("t");
        assertTrue(due().isEmpty(), "a cancelled build gives no Done");
        assertFalse(receipts.waiting("t"));
    }

    @Test
    void bookkeepingNeverMakesAReceipt() {
        for (String m : List.of("say", "area.prepare", "area.release", "file", "cancel", "client.run")) {
            assertTrue(Methods.is(m, Methods.Trait.NO_RECEIPT), m);
        }
        assertFalse(Methods.is("build", Methods.Trait.NO_RECEIPT));
        assertFalse(Methods.is("command", Methods.Trait.NO_RECEIPT));
    }

    @Test
    void jobsFromResults() {
        assertEquals(List.of(9L), Receipts.jobs(job(9, "running")));
        assertEquals(List.of(4L, 5L), Receipts.jobs(JsonParser.parseString("{\"jobs\":[4,5]}")));
        assertTrue(Receipts.jobs(JsonParser.parseString("[{\"ok\":true}]")).isEmpty());
    }

    /** A request that leaves without a receipt is named, so a setting it changed is told without one (VISION V22). */
    @Test
    void droppedRequestsAreNamed() {
        List<String> dropped = new java.util.ArrayList<>();
        receipts.onDropped(dropped::add);
        receipts.call("stopped", alex, "command", new JsonObject(), JsonParser.parseString("[{\"ok\":true}]"), 0);
        receipts.forget(alex);
        assertEquals(List.of("stopped"), dropped, "the player stopped their requests");
        jobs.put(3L, Receipts.JobState.ENDED);
        receipts.call("failed", alex, "build", new JsonObject(), job(3, "failed"), 0);
        now.addAndGet(Receipts.QUIET_MS);
        assertTrue(due().isEmpty());
        assertEquals(List.of("stopped", "failed"), dropped, "nothing left to receipt");
        receipts.call("old", alex, "command", new JsonObject(), JsonParser.parseString("[{\"ok\":true}]"), 0);
        jobs.put(4L, Receipts.JobState.GOING);
        receipts.call("old", alex, "build", new JsonObject(), job(4, "running"), 0);
        now.addAndGet(Receipts.MAX_MS);
        assertTrue(due().isEmpty());
        assertEquals(List.of("stopped", "failed", "old"), dropped, "expired");
    }
}
