package ua.zentix.almighty.feed;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeedTest {
    private static JsonObject data(int i) {
        JsonObject d = new JsonObject();
        d.addProperty("i", i);
        return d;
    }

    @Test
    void readsAfterSequence() throws Exception {
        Feed feed = new Feed();
        for (int i = 0; i < 5; i++) feed.add("t", data(i));
        JsonObject page = feed.read(2, 100, 0);
        JsonArray events = page.getAsJsonArray("events");
        assertEquals(3, events.size());
        assertEquals(3, events.get(0).getAsJsonObject().get("seq").getAsLong());
        assertEquals(2, events.get(0).getAsJsonObject().get("i").getAsInt());
        assertEquals(5, page.get("next").getAsLong());
        assertEquals(0, page.get("dropped").getAsLong());
        assertEquals(feed.boot(), page.get("boot").getAsString());
        JsonObject limited = feed.read(0, 2, 0);
        assertEquals(2, limited.getAsJsonArray("events").size());
        assertEquals(2, limited.get("next").getAsLong(), "next page starts after the second event");
    }

    /** The call rate leaves out only polls that would park: the reader holds the newest event's number. */
    @Test
    void caughtUpOnlyAtTheNewestEvent() throws Exception {
        Feed feed = new Feed();
        assertTrue(feed.caughtUp(0), "an empty feed: nothing to read");
        for (int i = 0; i < 5; i++) feed.add("t", data(i));
        long next = feed.read(0, 100, 0).get("next").getAsLong();
        assertTrue(feed.caughtUp(next));
        assertFalse(feed.caughtUp(0), "no cursor: the read returns at once");
        assertFalse(feed.caughtUp(next - 1), "an old cursor returns at once");
        assertFalse(feed.caughtUp(next + 7), "a stale cursor starts over and returns at once");
    }

    @Test
    void ringDropsOldest() throws Exception {
        Feed feed = new Feed();
        for (int i = 0; i < Feed.CAPACITY + 10; i++) feed.add("t", data(i));
        JsonObject page = feed.read(0, 5, 0);
        assertEquals(10, page.get("dropped").getAsLong());
        assertEquals(11, page.getAsJsonArray("events").get(0).getAsJsonObject().get("seq").getAsLong());
    }

    @Test
    void afterFromAnotherBootStartsOver() throws Exception {
        Feed feed = new Feed();
        feed.add("t", data(0));
        JsonObject page = feed.read(500, 10, 0);
        assertEquals(1, page.getAsJsonArray("events").size());
    }

    @Test
    void longPollWakesOnEvent() throws Exception {
        Feed feed = new Feed();
        CompletableFuture<JsonObject> waiting = CompletableFuture.supplyAsync(() -> {
            try {
                return feed.read(0, 10, 20_000);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        Thread.sleep(100);
        feed.add("chat", data(7));
        JsonObject page = waiting.get(10, TimeUnit.SECONDS);
        assertEquals(1, page.getAsJsonArray("events").size());
        assertTrue(page.getAsJsonArray("events").get(0).getAsJsonObject().get("time").getAsLong() > 0);
    }

    @Test
    void emptyWaitReturnsNothing() throws Exception {
        Feed feed = new Feed();
        feed.add("t", data(0));
        JsonObject page = feed.read(1, 10, 50);
        assertEquals(0, page.getAsJsonArray("events").size());
        assertEquals(1, page.get("next").getAsLong(), "next request uses the same sequence number");
    }

    @Test
    void agentSeesOnlyItsOwnMessages() throws Exception {
        Feed feed = new Feed();
        JsonObject toBuilder = new JsonObject();
        toBuilder.addProperty("agent", "builder");
        JsonObject toGm = new JsonObject();
        toGm.addProperty("agent", "gm");
        feed.add("gm", toBuilder);
        feed.add("join", new JsonObject());
        long last = feed.add("gm", toGm);
        JsonObject page = feed.read(0, 100, 0, e -> !e.has("agent") || e.get("agent").getAsString().equals("gm"));
        assertEquals(2, page.getAsJsonArray("events").size(), "the builder's message is left out");
        assertEquals(last, page.get("next").getAsLong());
        // Waiting skips other agents' messages: only an own message ends the wait early.
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(100);
                feed.add("gm", toBuilder);
                Thread.sleep(100);
                feed.add("gm", toGm);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        });
        t.start();
        JsonObject waited = feed.read(last, 100, 5000, e -> !e.has("agent") || e.get("agent").getAsString().equals("gm"));
        t.join();
        assertEquals(1, waited.getAsJsonArray("events").size());
        assertEquals("gm", waited.getAsJsonArray("events").get(0).getAsJsonObject().get("agent").getAsString());
        assertEquals(last + 2, waited.get("next").getAsLong(), "next covers the skipped event");
    }
}
