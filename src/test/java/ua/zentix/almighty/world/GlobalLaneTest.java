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

/** The global lane (VISION V22): an earlier request learns when a later one changed the same setting. */
class GlobalLaneTest {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final GlobalLane lane = new GlobalLane(now::get, () -> 60_000);
    private final UUID alex = UUID.randomUUID(), bob = UUID.randomUUID();
    private final String a = Holds.owner(alex, "gm"), b = Holds.owner(bob, "gm");

    @Test
    void dayThenNightByAnotherRequestOverridesTheDay() {
        GlobalLane.Entry day = lane.changed("time", "time set day", a, alex, "Alex", "gm", null);
        now.addAndGet(50);
        List<GlobalLane.Entry> tell = new ArrayList<>();
        GlobalLane.Entry night = lane.changed("time", "time set midnight", b, bob, "Bob", "gm", tell);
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
        GlobalLane.Entry day = lane.changed("time", "time set day", a, alex, "Alex", "gm", null);
        day.told = true;
        now.addAndGet(20_000);
        List<GlobalLane.Entry> tell = new ArrayList<>();
        lane.changed("time", "time set night", b, bob, "Bob", "gm", tell);
        assertEquals(List.of(day), tell);
    }

    @Test
    void otherSettingsSameValueSameOwnerAndOldChangesAreNotOverrides() {
        GlobalLane.Entry day = lane.changed("time", "time set day", a, alex, "Alex", "gm", null);
        lane.changed("weather", "weather rain", b, bob, "Bob", "gm", null);
        assertNull(day.overriddenBy, "another setting");
        lane.changed("time", "/minecraft:time  set DAY", b, bob, "Bob", "gm", null);
        assertNull(day.overriddenBy, "the same value: nothing Alex heard became false");
        GlobalLane.Entry rule = lane.changed("gamerule keepInventory", "gamerule keepInventory true", a, alex, "Alex", "gm", null);
        lane.changed("gamerule keepInventory", "gamerule keepInventory false", a, alex, "Alex", "gm", null);
        assertNull(rule.overriddenBy, "the same requester's own later change");
        GlobalLane.Entry clear = lane.changed("weather", "weather clear", a, alex, "Alex", "gm", null);
        now.addAndGet(61_000);
        lane.changed("weather", "weather thunder", b, bob, "Bob", "gm", null);
        assertNull(clear.overriddenBy, "outside the window");
    }

    @Test
    void settingBackRestoresTheEarlierPlayersWord() {
        GlobalLane.Entry day = lane.changed("time", "time set day", a, alex, "Alex", "gm", null);
        lane.changed("time", "time set night", b, bob, "Bob", "gm", null);
        GlobalLane.Entry again = lane.changed("time", "time set day", Holds.owner(UUID.randomUUID(), "gm"), null, "Cleo", "gm", null);
        assertNull(day.overriddenBy, "day holds again, as Alex was told");
        assertEquals("time", again.kind);
        assertEquals(3, lane.describe(10).size());
        assertEquals("time", lane.describe(10).get(0).getAsJsonObject().get("global").getAsString());
    }
}
