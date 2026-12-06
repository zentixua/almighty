package ua.zentix.almighty.rules;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Clock rules (gm-sessions WP4, tool description of rule: {@code clock:at}, {@code clock:every}, {@code clock:cron} in a
 * time zone, {@code missed: skip|once|all}): next fire times, zones and the times the server was down.
 */
class ScheduleTest {
    private static final ZoneId WARSAW = ZoneId.of("Europe/Warsaw");
    private static final ZoneId UTC = ZoneId.of("UTC");

    private static long at(String local, ZoneId zone) {
        return ZonedDateTime.of(java.time.LocalDateTime.parse(local), zone).toInstant().toEpochMilli();
    }

    private static String local(long ms, ZoneId zone) {
        return Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime().toString();
    }

    @Test
    void cronInAZone() throws Exception {
        // Saturdays at 20:00 in Warsaw: from Friday 2026-12-11 noon the next is Saturday 12th at 20:00 local (19:00 UTC).
        Cron c = Cron.parse("0 20 * * SAT Europe/Warsaw", UTC);
        long next = c.next(at("2026-12-11T12:00", WARSAW));
        assertEquals("2026-12-12T20:00", local(next, WARSAW));
        assertEquals("2026-12-12T19:00", local(next, UTC));
        assertEquals("2026-12-19T20:00", local(c.next(next), WARSAW), "strictly after: the next week");
        // Without a zone, the fallback zone.
        assertEquals("2026-12-12T20:00", local(Cron.parse("0 20 * * 6", UTC).next(at("2026-12-11T12:00", UTC)), UTC));
    }

    @Test
    void cronFields() throws Exception {
        long from = at("2026-12-06T10:07", UTC);
        assertEquals("2026-12-06T10:15", local(Cron.parse("*/15 * * * *", UTC).next(from), UTC), "steps");
        assertEquals("2026-12-07T09:00", local(Cron.parse("0 9-17 * * MON-FRI", UTC).next(from), UTC), "a Sunday skips to Monday");
        assertEquals("2026-12-06T12:30", local(Cron.parse("30 8,12 * * *", UTC).next(from), UTC), "lists");
        assertEquals("2026-12-13T00:00", local(Cron.parse("0 0 * * 7", UTC).next(from), UTC), "7 is Sunday");
        // Day of month and weekday both given: either matches (cron's OR).
        assertEquals("2026-12-07T00:00", local(Cron.parse("0 0 25 * MON", UTC).next(from), UTC));
        assertEquals("2027-01-01T00:00", local(Cron.parse("0 0 1 JAN *", UTC).next(from), UTC), "month names");
        assertEquals(-1, Cron.parse("0 0 31 FEB *", UTC).next(from), "never fires");
        assertThrows(RpcException.class, () -> Cron.parse("0 20 * *", UTC), "four fields");
        assertThrows(RpcException.class, () -> Cron.parse("61 * * * *", UTC), "minute out of range");
        assertThrows(RpcException.class, () -> Cron.parse("0 20 * * SAT Mars/Base", UTC), "no such zone");
    }

    @Test
    void cronAcrossDaylightSaving() throws Exception {
        // Warsaw moves its clocks on 2027-03-28 (02:00 → 03:00): a daily 09:00 stays 09:00 local, an hour apart in UTC.
        Cron c = Cron.parse("0 9 * * * Europe/Warsaw", UTC);
        long before = c.next(at("2027-03-27T10:00", WARSAW));
        assertEquals("2027-03-28T09:00", local(before, WARSAW));
        assertEquals("2027-03-28T07:00", local(before, UTC));
        assertEquals("2027-03-27T08:00", local(c.next(at("2027-03-26T10:00", WARSAW)), UTC));
    }

    @Test
    void atAndEvery() throws Exception {
        long now = at("2026-12-06T10:00", UTC);
        Schedule rel = Schedule.parse("at +5m", now, UTC);
        assertEquals(now + 300_000, rel.first(now));
        assertTrue(rel.spec().startsWith("at 2026-12-06T10:05"), "a relative time is kept as the time it named: " + rel.spec());
        assertTrue(rel.once());
        assertEquals(Schedule.Missed.ONCE, rel.defaultMissed());
        Schedule abs = Schedule.parse("at 2026-12-12T20:00 Europe/Warsaw", now, UTC);
        assertEquals(at("2026-12-12T20:00", WARSAW), abs.first(now));
        assertEquals(-1, abs.after(abs.first(now)), "at fires once");
        Schedule every = Schedule.parse("every 180s", now, UTC);
        assertEquals(now + 180_000, every.first(now));
        assertEquals(now + 360_000, every.after(now + 180_000));
        assertEquals(Schedule.Missed.SKIP, every.defaultMissed());
        assertThrows(RpcException.class, () -> Schedule.parse("every 0s", now, UTC));
        assertThrows(RpcException.class, () -> Schedule.parse("every 5 minutes", now, UTC));
        assertThrows(RpcException.class, () -> Schedule.parse("sometimes", now, UTC));
    }

    @Test
    void missedTimes() throws Exception {
        long now = at("2026-12-06T10:00", UTC);
        Schedule every = Schedule.parse("every 1h", now, UTC);
        // Six times fell while the server was down (5h2m ago to 2m ago), each older than the grace.
        long next = now - 5 * 3_600_000L - 120_000;
        Schedule.Due skip = every.due(next, now, Schedule.Missed.SKIP);
        Schedule.Due once = every.due(next, now, Schedule.Missed.ONCE);
        Schedule.Due all = every.due(next, now, Schedule.Missed.ALL);
        assertEquals(6, skip.missed(), "every time older than the grace is missed");
        assertEquals(0, skip.fires(), "skip: none of them fire");
        assertEquals(1, once.fires(), "once: one fire for all of them");
        assertEquals(6, all.fires(), "all: each of them");
        assertEquals(next + 6 * 3_600_000L, skip.next(), "the next time is ahead");
        assertTrue(skip.next() > now);
        // A time a few seconds late (a busy tick) is on time, whatever missed says.
        Schedule.Due late = every.due(now - 2000, now, Schedule.Missed.SKIP);
        assertEquals(1, late.fires());
        assertEquals(0, late.missed());
        // Not due yet.
        assertEquals(0, every.due(now + 1000, now, Schedule.Missed.ALL).fires());
        // A single at, past while down: once by default fires it; skip drops it; either way none is left.
        Schedule at = Schedule.parse("at 2026-12-06T08:00Z", now, UTC);
        assertEquals(1, at.due(at.first(now), now, Schedule.Missed.ONCE).fires());
        assertEquals(0, at.due(at.first(now), now, Schedule.Missed.SKIP).fires());
        assertEquals(-1, at.due(at.first(now), now, Schedule.Missed.ONCE).next());
        // all is capped; a very long downtime walks no further than needed and lands ahead.
        Schedule second = Schedule.parse("every 1s", now, UTC);
        Schedule.Due days = second.due(now - 3 * 86_400_000L, now, Schedule.Missed.ALL);
        assertEquals(Schedule.MAX_CATCH_UP, days.fires());
        assertTrue(days.next() > now && days.next() <= now + 1000, "next: " + (days.next() - now));
    }
}
