package ua.zentix.almighty.rules;

import ua.zentix.almighty.bridge.RpcException;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.BitSet;

/**
 * A five-field cron expression (minute, hour, day of month, month, day of week) in a time zone, as crontab(5) reads it:
 * {@code *}, numbers, ranges {@code a-b}, steps {@code * /n} and {@code a-b/n}, lists, month and day names
 * ({@code JAN}, {@code SAT}); day 0 or 7 is Sunday; when both day fields are restricted a day matching either fires.
 *
 * <p>Own code (AGENTS.md prior art): the game, the loaders and the libraries the jar bundles ship no cron parser, and
 * the maintained ones (cron-utils, Quartz) are each larger than this whole class and bring their own dependencies for
 * one feature; five fields with java.time zones is all {@code clock:cron} needs. Pure, unit-tested ({@code ScheduleTest}).
 */
public final class Cron {
    private static final String[] MONTHS = {"JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"};
    private static final String[] DAYS = {"SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT"};
    /** Searching further than this many years for a match means the expression never fires (31 FEB). */
    private static final int YEARS = 5;

    private final BitSet minutes, hours, days, months, weekdays;
    private final boolean anyDay, anyWeekday;
    private final ZoneId zone;
    private final String text;

    private Cron(String text, BitSet minutes, BitSet hours, BitSet days, BitSet months, BitSet weekdays, boolean anyDay,
                 boolean anyWeekday, ZoneId zone) {
        this.text = text;
        this.minutes = minutes;
        this.hours = hours;
        this.days = days;
        this.months = months;
        this.weekdays = weekdays;
        this.anyDay = anyDay;
        this.anyWeekday = anyWeekday;
        this.zone = zone;
    }

    /** Five fields, then an optional time zone ({@code Europe/Warsaw}, {@code UTC}; none: {@code fallback}). */
    public static Cron parse(String spec, ZoneId fallback) throws RpcException {
        String[] parts = spec.strip().split("\\s+");
        if (parts.length != 5 && parts.length != 6) {
            throw RpcException.badRequest("clock:cron: five fields (minute hour day month weekday), then a time zone, not \"" + spec + "\"");
        }
        ZoneId zone = parts.length == 6 ? Schedule.zone(parts[5]) : fallback;
        BitSet weekdays = field(parts[4], 0, 7, DAYS, "weekday");
        // 7 is Sunday too.
        if (weekdays.get(7)) {
            weekdays.set(0);
            weekdays.clear(7);
        }
        return new Cron(String.join(" ", java.util.Arrays.copyOf(parts, 5)), field(parts[0], 0, 59, null, "minute"),
                field(parts[1], 0, 23, null, "hour"), field(parts[2], 1, 31, null, "day"), field(parts[3], 1, 12, MONTHS, "month"),
                weekdays, parts[2].equals("*"), parts[4].equals("*"), zone);
    }

    private static BitSet field(String text, int min, int max, String[] names, String what) throws RpcException {
        BitSet out = new BitSet(max + 1);
        for (String item : text.split(",", -1)) {
            String range = item;
            int step = 1;
            int slash = item.indexOf('/');
            if (slash >= 0) {
                range = item.substring(0, slash);
                step = number(item.substring(slash + 1), 1, max, null, what);
            }
            int from, to;
            if (range.equals("*")) {
                from = min;
                to = max;
            } else if (range.indexOf('-') > 0) {
                int dash = range.indexOf('-');
                from = number(range.substring(0, dash), min, max, names, what);
                to = number(range.substring(dash + 1), min, max, names, what);
                if (to < from) throw RpcException.badRequest("clock:cron " + what + ": " + item + " runs backwards");
            } else {
                from = number(range, min, max, names, what);
                // "5/15" means from 5 to the end in steps of 15, as cron reads it.
                to = slash >= 0 ? max : from;
            }
            for (int v = from; v <= to; v += step) out.set(v);
        }
        return out;
    }

    private static int number(String s, int min, int max, String[] names, String what) throws RpcException {
        if (names != null) {
            for (int i = 0; i < names.length; i++) {
                if (names[i].equalsIgnoreCase(s)) return names == MONTHS ? i + 1 : i;
            }
        }
        if (!s.matches("\\d{1,2}")) throw RpcException.badRequest("clock:cron " + what + ": " + s + " is not a number" + (names != null ? " or a name" : ""));
        int v = Integer.parseInt(s);
        if (v < min || v > max) throw RpcException.badRequest("clock:cron " + what + ": " + v + " is outside " + min + "-" + max);
        return v;
    }

    public ZoneId zone() {
        return zone;
    }

    /** The first time after {@code after} (epoch ms) this expression fires, or -1 when it never does. */
    public long next(long after) {
        ZonedDateTime from = java.time.Instant.ofEpochMilli(after).atZone(zone);
        LocalDateTime t = from.toLocalDateTime().truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);
        LocalDateTime end = t.plusYears(YEARS);
        while (t.isBefore(end)) {
            if (!months.get(t.getMonthValue())) {
                t = t.withDayOfMonth(1).withHour(0).withMinute(0).plusMonths(1);
                continue;
            }
            if (!day(t)) {
                t = t.withHour(0).withMinute(0).plusDays(1);
                continue;
            }
            if (!hours.get(t.getHour())) {
                t = t.withMinute(0).plusHours(1);
                continue;
            }
            if (!minutes.get(t.getMinute())) {
                t = t.plusMinutes(1);
                continue;
            }
            // A local time in a daylight-saving gap moves forward (java.time); one already passed is not a match.
            long at = ZonedDateTime.of(t, zone).toInstant().toEpochMilli();
            if (at > after) return at;
            t = t.plusMinutes(1);
        }
        return -1;
    }

    private boolean day(LocalDateTime t) {
        boolean d = days.get(t.getDayOfMonth()), w = weekdays.get(t.getDayOfWeek().getValue() % 7);
        if (anyDay && anyWeekday) return true;
        if (anyDay) return w;
        if (anyWeekday) return d;
        return d || w;
    }

    @Override
    public String toString() {
        return text + " " + zone.getId();
    }
}
