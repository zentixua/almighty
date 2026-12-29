package ua.zentix.almighty.world;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Box holds (VISION V22): another request's running or recent work refuses a box; the same owner never blocks itself. */
class HoldsTest {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final Holds holds = new Holds(now::get, () -> 60_000);
    private final UUID alex = UUID.randomUUID(), bob = UUID.randomUUID();
    private final String a = Holds.owner(null, alex, "gm"), b = Holds.owner(null, bob, "gm");
    private static final String OW = "minecraft:overworld";

    private static int[] p(int x, int y, int z) {
        return new int[]{x, y, z};
    }

    @Test
    void anotherRequestsRunningAndRecentWorkHoldsItsBox() {
        holds.take(7, alex, "Alex", "gm", null, "build", OW, p(0, 0, 0), p(9, 5, 9));
        assertNull(holds.conflict(a, OW, p(5, 0, 5), p(14, 5, 14)), "the same requester never blocks itself");
        Holds.Hold h = holds.conflict(b, OW, p(9, 5, 9), p(20, 9, 20));
        assertNotNull(h, "a corner shared is a meeting");
        assertEquals("Alex", h.player);
        JsonObject d = h.describe(now.get(), 60_000);
        assertTrue(d.get("running").getAsBoolean());
        assertEquals("build", d.get("what").getAsString());
        assertNull(holds.conflict(b, OW, p(10, 0, 0), p(20, 5, 9)), "beside the box is free");
        assertNull(holds.conflict(b, "minecraft:the_nether", p(0, 0, 0), p(9, 5, 9)), "another dimension is free");
        holds.ended(7, alex, "Alex", "gm", null, "build", Map.of(OW, new int[][]{p(0, 0, 0), p(9, 5, 9)}));
        now.addAndGet(59_000);
        h = holds.conflict(b, OW, p(0, 0, 0), p(1, 1, 1));
        assertNotNull(h, "held a minute after it ended");
        assertFalse(h.describe(now.get(), 60_000).get("running").getAsBoolean());
        assertEquals(1, h.describe(now.get(), 60_000).get("free_in_seconds").getAsLong());
        now.addAndGet(1_000);
        assertNull(holds.conflict(b, OW, p(0, 0, 0), p(1, 1, 1)), "free after the hold");
    }

    @Test
    void unaskedWorkIsTheAgentsOwn() {
        holds.take(3, null, null, "gm", null, "build", OW, p(0, 0, 0), p(3, 3, 3));
        assertNull(holds.conflict(Holds.owner(null, null, "gm"), OW, p(0, 0, 0), p(3, 3, 3)), "the agent's own unasked work");
        assertNotNull(holds.conflict(Holds.owner(null, null, "other"), OW, p(0, 0, 0), p(3, 3, 3)), "another agent's");
        assertNotNull(holds.conflict(a, OW, p(0, 0, 0), p(3, 3, 3)), "a player's request against unasked work");
    }

    @Test
    void aMindsWorkIsItsOwnWhomeverItServes() {
        holds.take(3, alex, "Alex", "gm", "war", "build", OW, p(0, 0, 0), p(3, 3, 3));
        assertNull(holds.conflict(Holds.owner("war", bob, "gm"), OW, p(0, 0, 0), p(3, 3, 3)), "the same mind, now for Bob");
        Holds.Hold h = holds.conflict(Holds.owner("companion-alex", alex, "gm"), OW, p(0, 0, 0), p(3, 3, 3));
        assertNotNull(h, "another mind of the same player");
        assertEquals("Alex's request, mind war", h.who());
        assertEquals("war", h.describe(now.get(), 60_000).get("mind").getAsString());
        holds.ended(4, null, null, "gm", "war", "script", Map.of(OW, new int[][]{p(50, 0, 0), p(53, 3, 3)}));
        holds.take(5, bob, null, "gm", null, "build", OW, p(70, 0, 0), p(70, 0, 0));
        assertEquals("a player's request", holds.conflict(a, OW, p(70, 0, 0), p(70, 0, 0)).who(), "a name the server does not know");
        assertEquals("mind war (unasked)", holds.conflict(a, OW, p(50, 0, 0), p(50, 0, 0)).who());
    }

    @Test
    void undeclaredWorkIsHeldWhereItWroteAndEmptyWorkNotAtAll() {
        holds.ended(11, alex, "Alex", "gm", null, "script", Map.of(OW, new int[][]{p(100, 60, 100), p(104, 62, 101)}));
        assertNotNull(holds.conflict(b, OW, p(104, 62, 101), p(110, 70, 110)), "a script's writes hold their box once it ends");
        holds.ended(13, alex, "Alex", "gm", null, "command", Map.of(OW, new int[][]{p(0, 60, 0), p(400, 60, 0)}));
        assertNull(holds.conflict(b, OW, p(200, 60, 0), p(200, 60, 0)), "writes far apart do not lock the land between");
        holds.take(12, alex, "Alex", "gm", null, "build", OW, p(0, 0, 0), p(9, 9, 9));
        holds.ended(12, alex, "Alex", "gm", null, "build", Map.of());
        assertNull(holds.conflict(b, OW, p(0, 0, 0), p(9, 9, 9)), "a build that wrote nothing (refused, empty) holds nothing");
    }

    @Test
    void severalBoxesOfOneCallAreHeldApartNeverAsTheirHull() {
        holds.take(5, alex, "Alex", "gm", null, "command fill", OW, p(0, 0, 0), p(1, 1, 1));
        holds.take(5, alex, "Alex", "gm", null, "command fill", OW, p(10_000, 0, 10_000), p(10_001, 1, 10_001));
        holds.take(5, alex, "Alex", "gm", null, "command fill", OW, p(0, 0, 0), p(1, 1, 1));
        assertEquals(2, holds.describe().size(), "one hold per box, the same box once");
        assertNotNull(holds.conflict(b, OW, p(1, 1, 1), p(1, 1, 1)), "the first box");
        assertNotNull(holds.conflict(b, OW, p(10_000, 0, 10_000), p(10_000, 0, 10_000)), "the far box");
        assertNull(holds.conflict(b, OW, p(5_000, 0, 5_000), p(5_000, 0, 5_000)), "the land between stays free");
        for (int i = 0; i < Holds.MAX_BOXES_PER_CHANGE + 10; i++) holds.take(6, alex, "Alex", "gm", null, "command setblock", OW, p(i * 3, 0, 50), p(i * 3, 0, 50));
        assertEquals(2 + Holds.MAX_BOXES_PER_CHANGE, holds.describe().size(), "at most so many boxes per change");
    }

    @Test
    void aRunningChangeKeepsItsHoldPastAnHourWhileOpen() {
        java.util.Set<Long> openChanges = new java.util.HashSet<>(java.util.Set.of(8L));
        Holds h = new Holds(now::get, () -> 60_000, openChanges::contains);
        h.take(8, alex, "Alex", "gm", null, "build", OW, p(0, 0, 0), p(9, 9, 9));
        h.take(9, alex, "Alex", "gm", null, "build", OW, p(20, 0, 0), p(29, 9, 9));
        now.addAndGet(3 * 3_600_000L);
        assertNotNull(h.conflict(b, OW, p(0, 0, 0), p(1, 1, 1)), "a three-hour build still running keeps its place");
        assertNull(h.conflict(b, OW, p(20, 0, 0), p(21, 1, 1)), "a hold whose change is gone without ending is dropped");
    }

    @Test
    void offHoldsNothing() {
        Holds off = new Holds(now::get, () -> 0);
        assertNull(off.take(1, alex, "Alex", "gm", null, "build", OW, p(0, 0, 0), p(1, 1, 1)));
        assertNull(off.conflict(b, OW, p(0, 0, 0), p(1, 1, 1)));
    }
}
