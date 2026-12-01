package ua.zentix.almighty.feed;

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
    private final UUID alex = UUID.randomUUID();

    private List<Receipts.Done> due() {
        return receipts.due(id -> jobs.getOrDefault(id, Receipts.JobState.GONE), id -> false);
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
        assertTrue(receipts.due(id -> Receipts.JobState.DONE, id -> id == 5).isEmpty(), "its undo would be refused yet");
        assertEquals(1, receipts.due(id -> Receipts.JobState.DONE, id -> false).size());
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
        for (String m : List.of("say", "area.prepare", "area.release", "notes", "pending", "events", "cancel")) {
            assertTrue(Receipts.bookkeeping(m), m);
        }
        assertFalse(Receipts.bookkeeping("build"));
        assertFalse(Receipts.bookkeeping("command"));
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

    /**
     * Design 4.3: the agent's closing line ({@code say {done}}) is the receipt only once the work is done; while a job
     * runs the server's receipt stays, and a request closed by the reply gives no second receipt.
     */
    @Test
    void closeByReplyOnlyWhenTheWorkIsDone() {
        List<Receipts.Done> closed = new java.util.ArrayList<>();
        java.util.function.LongFunction<Receipts.JobState> state = id -> jobs.getOrDefault(id, Receipts.JobState.GONE);
        assertEquals(Receipts.Close.NONE, receipts.closeByReply("none", state, id -> false, closed::add));
        jobs.put(9L, Receipts.JobState.GOING);
        receipts.call("t", alex, "build", new JsonObject(), job(9, "running"), 3);
        assertEquals(Receipts.Close.WORKING, receipts.closeByReply("t", state, id -> false, closed::add));
        assertTrue(closed.isEmpty() && receipts.waiting("t"), "still waiting for its work");
        jobs.put(9L, Receipts.JobState.DONE);
        assertEquals(Receipts.Close.CLOSED, receipts.closeByReply("t", state, id -> false, closed::add));
        assertEquals(1, closed.size());
        assertEquals(3, closed.getFirst().calls().getFirst().change());
        assertFalse(receipts.waiting("t"));
        now.addAndGet(Receipts.QUIET_MS * 3);
        assertTrue(due().isEmpty(), "no second receipt from the server");
        // A change still collecting writes holds it too.
        receipts.call("u", alex, "command", new JsonObject(), null, 4);
        assertEquals(Receipts.Close.WORKING, receipts.closeByReply("u", state, id -> id == 4, closed::add));
    }
}
