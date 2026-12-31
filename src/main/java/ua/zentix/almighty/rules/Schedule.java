package ua.zentix.almighty.rules;

import ua.zentix.almighty.bridge.RpcException;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * When a {@code clock:} rule fires: {@code at +5m} (once, that long after it was added), {@code at <ISO date-time>
 * [zone]} (once), {@code every <n>s|m|h}, or {@code cron <5 fields> [zone]} ({@link Cron}); a missing zone is the
 * server's. The next fire time is kept across restarts ({@code Rules}' state file), so a time that fell while the server
 * was down is {@code missed}: {@code skip} (default for every and cron) fires nothing for it, {@code once} (default for
 * at) fires once for all of them, {@code all} fires once each (at most {@value #MAX_CATCH_UP}). A due time less than
 * {@value #GRACE_MS} ms old is on time, not missed (a slow tick). Pure, unit-tested ({@code ScheduleTest}).
 */
public final class Schedule {
    public enum Missed { SKIP, ONCE, ALL }

    /** A due time younger than this is on time (a tick late); older ones fell while the server was down. */
    static final long GRACE_MS = 60_000;
    /** At most this many missed times fire with {@code missed: all}. */
    static final int MAX_CATCH_UP = 100;
    /** Due times walked one by one before the rest are counted as many and skipped to the next one ahead. */
    private static final int MAX_WALK = 1000;

    private enum Kind { AT, EVERY, CRON }

    private final Kind kind;
    private final long at;
    private final long periodMs;
    private final Cron cron;
    /** The spec as it is kept: a relative {@code at} becomes the absolute time it named. */
    private final String spec;

    private Schedule(Kind kind, long at, long periodMs, Cron cron, String spec) {
        this.kind = kind;
        this.at = at;
        this.periodMs = periodMs;
        this.cron = cron;
        this.spec = spec;
    }

    /** {@code spec} after {@code clock:}; {@code now} resolves a relative {@code at}. */
    public static Schedule parse(String spec, long now, ZoneId fallback) throws RpcException {
        String s = spec.strip();
        int space = s.indexOf(' ');
        String word = (space < 0 ? s : s.substring(0, space)).toLowerCase(Locale.ROOT);
        String rest = space < 0 ? "" : s.substring(space + 1).strip();
        switch (word) {
            case "at" -> {
                long when;
                if (rest.startsWith("+")) when = now + duration(rest.substring(1), "clock:at +");
                else when = instant(rest, fallback);
                return new Schedule(Kind.AT, when, 0, null, "at " + Instant.ofEpochMilli(when));
            }
            case "every" -> {
                long period = duration(rest, "clock:every ");
                return new Schedule(Kind.EVERY, 0, period, null, "every " + rest);
            }
            case "cron" -> {
                Cron c = Cron.parse(rest, fallback);
                return new Schedule(Kind.CRON, 0, 0, c, "cron " + c);
            }
            default -> throw RpcException.badRequest("clock: at +5m, at 2026-12-12T20:00 Europe/Warsaw, every 180s or cron 0 20 * * SAT Europe/Warsaw, not \"" + spec + "\"");
        }
    }

    /** {@code 90s}, {@code 5m}, {@code 2h}, {@code 1d}: at least one second, at most a year. */
    static long duration(String s, String what) throws RpcException {
        String t = s.strip().toLowerCase(Locale.ROOT);
        if (!t.matches("\\d{1,9}[smhd]")) throw RpcException.badRequest(what + "<number><s|m|h|d>, such as 180s or 5m, not \"" + s + "\"");
        long n = Long.parseLong(t.substring(0, t.length() - 1));
        long unit = switch (t.charAt(t.length() - 1)) {
            case 's' -> 1000L;
            case 'm' -> 60_000L;
            case 'h' -> 3_600_000L;
            default -> 86_400_000L;
        };
        long ms = n * unit;
        if (ms < 1000 || ms > 366L * 86_400_000L) throw RpcException.badRequest(what + ": from 1s to 366d");
        return ms;
    }

    /** {@code 2026-12-12T20:00 Europe/Warsaw}, {@code 2026-12-12T20:00} (the server's zone) or an instant with an offset. */
    static long instant(String s, ZoneId fallback) throws RpcException {
        String[] parts = s.strip().split("\\s+");
        if (parts.length > 2 || parts[0].isEmpty()) throw RpcException.badRequest("clock:at: a date-time, then a time zone, such as 2026-12-12T20:00 Europe/Warsaw");
        try {
            return java.time.OffsetDateTime.parse(parts[0]).toInstant().toEpochMilli();
        } catch (DateTimeParseException ignored) {
            // A local date-time in a zone, below.
        }
        try {
            ZoneId zone = parts.length == 2 ? zone(parts[1]) : fallback;
            return ZonedDateTime.of(LocalDateTime.parse(parts[0]), zone).toInstant().toEpochMilli();
        } catch (DateTimeParseException e) {
            throw RpcException.badRequest("clock:at: " + parts[0] + " is not an ISO date-time (2026-12-12T20:00)");
        }
    }

    static ZoneId zone(String id) throws RpcException {
        try {
            return ZoneId.of(id);
        } catch (DateTimeException e) {
            throw RpcException.badRequest("clock: " + id + " is not a time zone (Europe/Warsaw, UTC, +02:00)");
        }
    }

    /** The default for times the server was down: once for a single {@code at}, skip for repeating times. */
    public Missed defaultMissed() {
        return kind == Kind.AT ? Missed.ONCE : Missed.SKIP;
    }

    /** Whether it fires only once (then the rule ends). */
    public boolean once() {
        return kind == Kind.AT;
    }

    /** The spec as kept in the rule ({@code clock:} + this). */
    public String spec() {
        return spec;
    }

    /** The first fire time for a rule added at {@code now}. */
    public long first(long now) {
        return switch (kind) {
            case AT -> at;
            case EVERY -> now + periodMs;
            case CRON -> cron.next(now);
        };
    }

    /** The fire time after {@code t}, or -1 for none. */
    public long after(long t) {
        return switch (kind) {
            case AT -> -1;
            case EVERY -> t + periodMs;
            case CRON -> cron.next(t);
        };
    }

    /** How many fires are due at {@code now}, how many due times were missed, and the next fire time (-1: none). */
    public record Due(int fires, int missed, long next) {}

    /** What is due at {@code now} when the next fire time was {@code next} (-1: none left). */
    public Due due(long next, long now, Missed missed) {
        return due(next, now, missed, GRACE_MS);
    }

    /** {@code grace}: how old a time may be and still be on time; 0 when nothing could fire until now, so all of them were missed. */
    Due due(long next, long now, Missed missed, long grace) {
        if (next < 0 || now < next) return new Due(0, 0, next);
        int onTime = 0, late = 0;
        long t = next;
        int walked = 0;
        while (t >= 0 && t <= now && walked < MAX_WALK) {
            if (now - t < grace) onTime++;
            else late++;
            t = after(t);
            walked++;
        }
        if (t >= 0 && t <= now) {
            // Past the walk: very many times fell (every 1s over days); the rest count as missed, the next is ahead.
            late += 1;
            t = kind == Kind.EVERY ? now + periodMs - (now - next) % periodMs : after(now);
        }
        int fires = onTime + switch (missed) {
            case SKIP -> 0;
            case ONCE -> late > 0 ? 1 : 0;
            case ALL -> Math.min(late, MAX_CATCH_UP);
        };
        return new Due(fires, late, t);
    }
}
