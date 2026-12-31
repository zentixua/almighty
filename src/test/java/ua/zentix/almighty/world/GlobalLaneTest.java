package ua.zentix.almighty.world;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The global lane: an earlier request learns when a later one changed the same setting. */
class GlobalLaneTest {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final GlobalLane lane = new GlobalLane(now::get, () -> 60_000);
    private final UUID alex = UUID.randomUUID(), bob = UUID.randomUUID();
    private final String a = Holds.owner(null, alex, "gm"), b = Holds.owner(null, bob, "gm");

    @Test
    void dayThenNightByAnotherRequestOverridesTheDay() {
        GlobalLane.Entry day = lane.changed("time", "time set day", "time set day", a, alex, null, "Alex", "gm", null);
        now.addAndGet(50);
        List<GlobalLane.Entry> tell = new ArrayList<>();
        GlobalLane.Entry night = lane.changed("time", "time set midnight", "time set midnight", b, bob, null, "Bob", "gm", tell);
        assertSame(night, day.overriddenBy);
        assertNull(night.overriddenBy, "the latest holds");
        assertTrue(tell.isEmpty(), "Alex's receipt has not gone yet: the receipt tells it");
        assertEquals("Bob", day.describeLater().get("player").getAsString());
        assertEquals(50, day.describeLater().get("after_ms").getAsLong());
        assertEquals("time set midnight", day.describeLater().get("command").getAsString());
        assertTrue(night.seq > day.seq, "numbered in the order they ran");
    }

    @Test
    void aToldPlayerIsToldAgainAtOnce() {
        GlobalLane.Entry day = lane.changed("time", "time set day", "time set day", a, alex, null, "Alex", "gm", null);
        day.told = true;
        now.addAndGet(20_000);
        List<GlobalLane.Entry> tell = new ArrayList<>();
        lane.changed("time", "time set night", "time set night", b, bob, null, "Bob", "gm", tell);
        assertEquals(List.of(day), tell);
    }

    /**
     * A request whose only effect is a setting makes no receipt once its agent closes it: answering it tells an override
     * that already happened at once, and a later one as it lands; the later player is never told, nor twice.
     */
    @Test
    void anAnsweredRequestIsToldWithoutAReceipt() {
        GlobalLane.Entry day = lane.changed("time", "time set day", "time set day", a, alex, "t-alex", "Alex", "gm", null);
        GlobalLane.Entry night = lane.changed("time", "time set midnight", "time set midnight", b, bob, "t-bob", "Bob", "gm", new ArrayList<>());
        assertEquals(List.of(day), lane.answered("t-alex"), "overridden before it was answered: told now");
        assertTrue(lane.answered("t-alex").isEmpty(), "once");
        assertTrue(lane.answered("t-bob").isEmpty(), "the later change holds: nothing to tell its player");
        assertTrue(night.told);
        List<GlobalLane.Entry> tell = new ArrayList<>();
        lane.changed("time", "time set noon", "time set noon", Holds.owner(null, UUID.randomUUID(), "gm"), null, null, "Cleo", "gm", tell);
        assertEquals(List.of(day, night), tell, "both answered requests hear the later override as it lands");
        assertTrue(lane.answered(null).isEmpty());
    }

    /** A mind hears of an override once in the window, of its newest change; the mind that made the later one does not. */
    @Test
    void theMindsOfOverriddenChangesAreNotedOnce() {
        for (String command : List.of("time set day", "time set noon")) lane.changed("time", command, command, a, alex, null, "Alex", "gm", null).mind = "one";
        GlobalLane.Entry night = lane.changed("time", "time set night", "time set night", b, bob, null, "Bob", "gm", null);
        night.mind = "two";
        List<GlobalLane.Entry> note = lane.toNote(night);
        assertEquals(List.of("time set noon"), note.stream().map(e -> e.command).toList(), "its newest only");
        GlobalLane.Entry third = lane.changed("time", "time set 1", "time set 1", Holds.owner(null, UUID.randomUUID(), "gm"), null, null, "Cleo", "gm", null);
        third.mind = "two";
        assertTrue(lane.toNote(third).isEmpty(), "one was told, two did it itself");
        now.addAndGet(60_001);
        GlobalLane.Entry later = lane.changed("time", "time set day", "time set day", a, alex, null, "Alex", "gm", null);
        later.mind = "one";
        assertEquals(List.of(later), lane.toNote(lane.changed("time", "time set 2", "time set 2", b, bob, null, "Bob", "gm", null)), "in the next window it hears again");
    }

    @Test
    void otherSettingsSameValueSameOwnerAndOldChangesAreNotOverrides() {
        GlobalLane.Entry day = lane.changed("time", "time set day", "time set day", a, alex, null, "Alex", "gm", null);
        lane.changed("weather", "weather rain", "weather rain", b, bob, null, "Bob", "gm", null);
        assertNull(day.overriddenBy, "another setting");
        lane.changed("time", "/time  set day", "time set day", b, bob, null, "Bob", "gm", null);
        assertNull(day.overriddenBy, "the same value: nothing Alex heard became false");
        GlobalLane.Entry rule = lane.changed("gamerule keepInventory", "gamerule keepInventory true", "gamerule keepInventory true", a, alex, null, "Alex", "gm", null);
        lane.changed("gamerule keepInventory", "gamerule keepInventory false", "gamerule keepInventory false", a, alex, null, "Alex", "gm", null);
        assertNull(rule.overriddenBy, "the same requester's own later change");
        GlobalLane.Entry clear = lane.changed("weather", "weather clear", "weather clear", a, alex, null, "Alex", "gm", null);
        now.addAndGet(61_000);
        lane.changed("weather", "weather thunder", "weather thunder", b, bob, null, "Bob", "gm", null);
        assertNull(clear.overriddenBy, "outside the window");
    }

    @Test
    void settingBackRestoresTheEarlierPlayersWord() {
        GlobalLane.Entry day = lane.changed("time", "time set day", "time set day", a, alex, null, "Alex", "gm", null);
        lane.changed("time", "time set night", "time set night", b, bob, null, "Bob", "gm", null);
        GlobalLane.Entry again = lane.changed("time", "time set day", "time set day", Holds.owner(null, UUID.randomUUID(), "gm"), null, null, "Cleo", "gm", null);
        assertNull(day.overriddenBy, "day holds again, as Alex was told");
        assertEquals("time", again.kind);
        assertEquals(3, lane.describe(10).size());
        assertEquals("time", lane.describe(10).get(0).getAsJsonObject().get("global").getAsString());
    }
}
