package ua.zentix.almighty.rules;

import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.GameEvents;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What a rule reacts to ({@code on}): a stream or a pattern of streams (C3: {@code player/<p>}, {@code player/*},
 * {@code chat}, {@code game/<type>}, {@code out/<n>}, {@code file/<path>}, {@code system/<kind>}, {@code server},
 * {@code server/restart}, {@code client/<program>}), a loader event class ({@code LivingDeathEvent}, a Fabric callback, or {@code tick} for the
 * end of each server tick), a time ({@code clock:...}, {@link Schedule}), or {@code tick:<n>} (every n ticks).
 *
 * <p>A stream pattern is a glob ({@code *}); a whole segment written {@code {name}} matches one segment and binds it as
 * a field the actions can fill ({@code player/{p}} then {@code mind/companion-{p}}). The flat streams name their kind
 * as a sub-stream: {@code system/rule.off} is a {@code rule.off} event on {@code system}, {@code server/start} the
 * server's start, and {@code server/restart} the same start (it carries {@code down_since}).
 */
public sealed interface Trigger permits Trigger.Bus, Trigger.Stream, Trigger.Clock, Trigger.Ticks {
    /** A loader event class (or {@code tick}). */
    record Bus(GameEvents.Found event) implements Trigger {}

    /** A stream name or pattern, lowercase; {@code {name}} segments bind. */
    record Stream(String pattern) implements Trigger {
        /** Whether this pattern can only ever match one person's lines ({@code player/<name>}), and whose. */
        public String person() {
            if (!pattern.startsWith("player/")) return null;
            String rest = pattern.substring(7);
            return rest.matches("[a-z0-9_.\\-]{1,32}") ? rest : null;
        }

        /** Whether it reads people's lines ({@code player/...}). */
        public boolean lines() {
            int slash = pattern.indexOf('/');
            String kind = slash < 0 ? pattern : pattern.substring(0, slash);
            return kind.equals("player") || kind.indexOf('*') >= 0;
        }

        /** The event's fields with this pattern's bindings, or null when the event's stream does not match. */
        public Map<String, String> match(JsonObject event) {
            String stream = event.get("stream").getAsString().toLowerCase(Locale.ROOT);
            Map<String, String> b = bind(pattern, stream);
            if (b != null) return b;
            if (stream.indexOf('/') < 0 && event.get("type") instanceof com.google.gson.JsonPrimitive t) {
                String type = t.getAsString().toLowerCase(Locale.ROOT);
                b = bind(pattern, stream + "/" + type);
                if (b != null) return b;
                if (stream.equals("server") && type.equals("start")) return bind(pattern, "server/restart");
            }
            return null;
        }
    }

    /** A time: when it fires and what to do with times the server was down. */
    record Clock(Schedule schedule, Schedule.Missed missed) implements Trigger {}

    /** Every {@code n} ticks. */
    record Ticks(int every) implements Trigger {}

    /** The {@code on} text as kept (a relative {@code clock:at} is kept as the time it named). */
    static String text(Trigger t, String given) {
        if (t instanceof Clock c) return "clock:" + c.schedule().spec();
        if (t instanceof Stream s) return s.pattern();
        return given;
    }

    /**
     * Parse {@code on}. {@code missed} applies to clocks only; {@code now} resolves a relative time. A loader event is
     * looked up through {@code events} (only when {@code on} is none of the other forms).
     */
    static Trigger parse(String on, String missed, long now, java.util.function.Function<String, GameEvents.Found> events) throws RpcException {
        if (on == null || on.isBlank() || on.length() > 256) throw RpcException.badRequest("on: a stream, an event class, clock:... or tick:<n>");
        String s = on.strip();
        String lower = s.toLowerCase(Locale.ROOT);
        if (missed != null && !lower.startsWith("clock:")) throw RpcException.badRequest("missed: only for on: clock:...");
        if (lower.startsWith("clock:")) {
            Schedule schedule = Schedule.parse(s.substring(6), now, ZoneId.systemDefault());
            Schedule.Missed m = schedule.defaultMissed();
            if (missed != null) {
                try {
                    m = Schedule.Missed.valueOf(missed.toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    throw RpcException.badRequest("missed: skip, once or all");
                }
            }
            return new Clock(schedule, m);
        }
        if (lower.startsWith("tick:")) {
            String n = s.substring(5).strip();
            if (!n.matches("\\d{1,5}") || Integer.parseInt(n) < 1 || Integer.parseInt(n) > 72_000) throw RpcException.badRequest("tick:<n>: n from 1 to 72000 ticks");
            return new Ticks(Integer.parseInt(n));
        }
        if (stream(lower)) {
            validPattern(lower);
            return new Stream(lower);
        }
        return new Bus(events.apply(s));
    }

    /** The stream kinds a rule may name (C3), so a stream is never mistaken for an event class and vice versa. */
    List<String> KINDS = List.of("player", "chat", "game", "out", "file", "system", "server", "to", "mind", "client");

    private static boolean stream(String on) {
        if (on.equals("*")) return true;
        int slash = on.indexOf('/');
        String kind = slash < 0 ? on : on.substring(0, slash);
        return KINDS.contains(kind) && (slash > 0 || List.of("chat", "system", "server").contains(kind))
                || kind.indexOf('*') >= 0 && kind.chars().allMatch(c -> c == '*' || c >= 'a' && c <= 'z');
    }

    private static void validPattern(String p) throws RpcException {
        for (String seg : p.split("/", -1)) {
            if (seg.isEmpty()) throw RpcException.badRequest("on: " + p + " has an empty part");
            if (seg.startsWith("{") || seg.endsWith("}")) {
                if (!seg.matches("\\{[a-z][a-z0-9_]{0,31}}")) throw RpcException.badRequest("on: {name} stands for a whole part, such as player/{p}");
            } else if (seg.indexOf('{') >= 0 || seg.indexOf('}') >= 0) {
                throw RpcException.badRequest("on: {name} stands for a whole part, such as player/{p}");
            }
            for (char c : seg.toCharArray()) {
                if (Character.isWhitespace(c) || Character.isISOControl(c)) throw RpcException.badRequest("on: no spaces in a stream");
            }
        }
    }

    /**
     * The bindings of {@code pattern} on {@code stream} (both lowercase), or null for no match. Without {@code {name}}
     * parts the pattern is a plain glob (C3's); with them it is matched part by part, each part a glob or a binding.
     */
    static Map<String, String> bind(String pattern, String stream) {
        if (pattern.indexOf('{') < 0) return ua.zentix.almighty.stream.Streams.matches(List.of(pattern), stream) ? Map.of() : null;
        String[] ps = pattern.split("/", -1), ss = stream.split("/", -1);
        if (ps.length != ss.length) return null;
        Map<String, String> out = new java.util.LinkedHashMap<>();
        for (int i = 0; i < ps.length; i++) {
            if (ps[i].startsWith("{")) {
                if (ss[i].isEmpty()) return null;
                out.put(ps[i].substring(1, ps[i].length() - 1), ss[i]);
            } else if (!ua.zentix.almighty.stream.Streams.matches(List.of(ps[i]), ss[i])) {
                return null;
            }
        }
        return out;
    }

    /** The binding names of a pattern ({@code player/{p}} → p). */
    static List<String> names(String pattern) {
        List<String> out = new ArrayList<>();
        for (String seg : pattern.split("/")) if (seg.startsWith("{")) out.add(seg.substring(1, seg.length() - 1));
        return out;
    }
}
