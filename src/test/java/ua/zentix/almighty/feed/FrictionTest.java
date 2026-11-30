package ua.zentix.almighty.feed;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F12: friction is counted per player, latencies once per request, and old entries leave the window. */
class FrictionTest {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final Friction f = new Friction(now::get);
    private final UUID alex = UUID.randomUUID(), bea = UUID.randomUUID();

    private JsonObject of(JsonObject snapshot, UUID player) {
        for (var e : snapshot.getAsJsonArray("players")) if (e.getAsJsonObject().get("uuid").getAsString().equals(player.toString())) return e.getAsJsonObject();
        return null;
    }

    @Test
    void countsPerPlayer() {
        f.asked(alex, "Alex", "t1");
        now.addAndGet(4_000);
        f.replied("t1");
        now.addAndGet(2_000);
        f.replied("t1");
        f.question(alex);
        now.addAndGet(20_000);
        f.done("t1");
        f.done("t1");
        f.asked(alex, "Alex", "t2");
        f.refused(alex);
        f.dropped(bea, "Bea", "limit");
        f.dropped(bea, "Bea", "limit");
        f.dropped(bea, "Bea", "not_heard");

        JsonObject s = f.snapshot(3_600_000L);
        JsonObject a = of(s, alex), b = of(s, bea);
        assertEquals("Alex", a.get("player").getAsString());
        assertEquals(2, a.get("messages").getAsInt());
        assertEquals(1, a.get("questions").getAsInt());
        assertEquals(1, a.get("refusals").getAsInt());
        assertEquals(0, a.get("drops").getAsInt());
        assertEquals(4_000, a.getAsJsonObject("first_reply_ms").get("median").getAsLong(), "the first reply only");
        assertEquals(1, a.getAsJsonObject("first_reply_ms").get("n").getAsInt());
        assertEquals(26_000, a.getAsJsonObject("done_ms").get("max").getAsLong(), "done once, from the message");
        assertEquals(3, b.get("drops").getAsInt());
        assertEquals(2, b.getAsJsonObject("drop_reasons").get("limit").getAsInt());
        assertEquals(1, b.getAsJsonObject("drop_reasons").get("not_heard").getAsInt());

        String line = String.join("\n", Friction.lines(s));
        assertTrue(line.contains("Alex: 2 messages, 1 questions, 1 refusals, 0 not passed on; first reply median 4.0 s"), line);
        assertTrue(line.contains("Bea: 0 messages, 0 questions, 0 refusals, 3 not passed on"), line);

        // Out of the window: the hour forgets, the day still counts.
        now.addAndGet(2 * 3_600_000L);
        assertTrue(f.snapshot(3_600_000L).getAsJsonArray("players").isEmpty());
        assertEquals(3, of(f.snapshot(24 * 3_600_000L), bea).get("drops").getAsInt());
        // A day later the players are forgotten altogether.
        now.addAndGet(23 * 3_600_000L);
        assertTrue(f.snapshot(24 * 3_600_000L).getAsJsonArray("players").isEmpty());
        // A reply to a ticket the counter never saw changes nothing.
        f.replied("unknown");
        f.done("unknown");
        assertFalse(f.snapshot(3_600_000L).toString().contains("first_reply"));
    }

    /**
     * Requirement "needless questions within rights ≤ 1 per 50 requests": a reply the agent marks {@code ask: true} is
     * counted per player beside the server's own questions, so the owner reads both against the messages.
     */
    @Test
    void askBacksAreCounted() {
        f.asked(alex, "Alex", "t1");
        f.askedBack(alex);
        f.asked(alex, "Alex", "t2");
        JsonObject a = of(f.snapshot(3_600_000L), alex);
        assertEquals(2, a.get("messages").getAsInt());
        assertEquals(1, a.get("ask_backs").getAsInt());
        assertEquals(0, a.get("questions").getAsInt(), "the agent's question is not the server's");
        assertTrue(String.join("\n", Friction.lines(f.snapshot(3_600_000L))).contains("1 asked back by the GM"));
    }
}
