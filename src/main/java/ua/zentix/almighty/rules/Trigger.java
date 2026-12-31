package ua.zentix.almighty.rules;

import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.GameEvents;

import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What a rule reacts to ({@code on}): a stream or a pattern of streams ({@code player/<p>}, {@code player/*},
 * {@code chat}, {@code game/<type>}, {@code out/<n>}, {@code file/<path>}, {@code system/<kind>}, {@code server},
 * {@code server/restart}, {@code client/<program>}, {@code seen/<p>}), a loader event class ({@code LivingDeathEvent}, a Fabric callback, or {@code tick} for the
 * end of each server tick), a time ({@code clock:...}, {@link Schedule}), {@code tick:<n>} (every n ticks), a question to the world
 * that turns true ({@code becomes:if …}, {@link Asks}) or the game's own time of day ({@code time:13000}).
 *
 * <p>A stream pattern is a glob ({@code *}); a whole segment written {@code {name}} matches one segment and binds it as
 * a field the actions can fill ({@code player/{p}} then {@code mind/companion-{p}}). The flat streams name their kind
 * as a sub-stream: {@code system/rule.off} is a {@code rule.off} event on {@code system}, {@code server/start} the
 * server's start, and {@code server/restart} the same start (it carries {@code down_since}).
 */
public sealed interface Trigger permits Trigger.Bus, Trigger.Stream, Trigger.Clock, Trigger.Ticks, Trigger.Becomes, Trigger.DayTime {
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

        /** This pattern's bindings on an event that goes by {@code names} ({@link #names}), or null when none of them matches. */
        Map<String, String> match(List<String> names) {
            for (String name : names) {
                Map<String, String> b = bind(pattern, name);
                if (b != null) return b;
            }
            return null;
        }

        /** The streams an event can be named by: its own and, on a flat one, its type below it. */
        static List<String> names(JsonObject event) {
            String stream = event.get("stream").getAsString().toLowerCase(Locale.ROOT);
            if (stream.indexOf('/') >= 0 || !(event.get("type") instanceof com.google.gson.JsonPrimitive t)) return List.of(stream);
            String typed = stream + "/" + t.getAsString().toLowerCase(Locale.ROOT);
            return typed.equals("server/start") ? List.of(stream, typed, "server/restart") : List.of(stream, typed);
        }
    }

    /** A time: when it fires and what to do with times the server was down. */
    record Clock(Schedule schedule, Schedule.Missed missed) implements Trigger {}

    /** Finds a loader event by its name ({@link GameEvents#resolve}). */
    interface Events {
        GameEvents.Found resolve(String name) throws RpcException;
    }

    /** Every {@code n} ticks. */
    record Ticks(int every) implements Trigger {}

    /**
     * The world comes to be as {@code question} says ({@link Asks}), asked each tick; one with {@code @s} is asked of each player,
     * and is about the one for whom it turned true.
     */
    record Becomes(String question) implements Trigger {
        /** Whether it is asked of each player, as its text tells (the parse decides, {@link Asks.One#self}). */
        boolean says() {
            return question.contains("@s");
        }
    }

    /** The world's time of day passes {@code at} (ticks, 0 to 23,999), by itself, by sleep or by a command that moves it on. */
    record DayTime(int at) implements Trigger {
        static final int DAY = 24_000;

        /**
         * Whether the time went past it on the way from {@code last} to {@code now} (ticks since the world began). A smaller number may
         * be no way back: {@code /time set night} on a later day counts anew from the first, and the night falls all the same. So it is
         * taken for the shorter way there, up to half a day on, or for a way to this very time; else it is a step back, which passes
         * nothing (a pack that holds the noon).
         */
        boolean passed(long last, long now) {
            if (now >= last) return Math.floorDiv(now - at, DAY) > Math.floorDiv(last - at, DAY);
            long gone = Math.floorMod(now - last, DAY), until = Math.floorMod(at - last, DAY);
            return until > 0 && until <= gone && (gone <= DAY / 2 || gone - until <= 20 && DAY - gone > 1000);
        }
    }

    /** The {@code on} text as kept (a relative {@code clock:at} is kept as the time it named). */
    static String text(Trigger t, String given) {
        if (t instanceof Clock c) return "clock:" + c.schedule().spec();
        if (t instanceof Stream s) return s.pattern();
        if (t instanceof Becomes b) return "becomes:" + b.question();
        if (t instanceof DayTime d) return "time:" + d.at();
        return given;
    }

    /**
     * Parse {@code on}. {@code missed} applies to clocks only; {@code now} resolves a relative time. A loader event is
     * looked up through {@code events} (only when {@code on} is none of the other forms).
     */
    static Trigger parse(String on, String missed, long now, Events events) throws RpcException {
        if (on == null || on.isBlank() || on.length() > (on.startsWith("becomes:") ? 1100 : 256)) {
            throw RpcException.badRequest("on: a stream, an event class, clock:..., time:<ticks>, tick:<n> or becomes:if … (at most 256 characters, becomes: 1000)");
        }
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
        if (lower.startsWith("becomes:")) {
            String q = s.substring(8).strip();
            if (Declarative.hasFields(q)) throw RpcException.badRequest("on: becomes: no fields, nothing has happened yet; @s asks each player");
            JsonObject asked = new JsonObject();
            asked.addProperty("command", q);
            String question = Asks.text(asked, "on");
            if (question == null) throw RpcException.badRequest("on: becomes:if … unless …, conditions of the game's execute, such as becomes:if entity @s[scores={wins=3..}]");
            return new Becomes(question);
        }
        if (lower.startsWith("time:")) {
            String at = lower.substring(5).strip();
            int t = switch (at) {
                case "day" -> 1000;
                case "noon" -> 6000;
                case "night" -> 13_000;
                case "midnight" -> 18_000;
                default -> at.matches("\\d{1,5}") ? Integer.parseInt(at) : -1;
            };
            if (t < 0 || t >= DayTime.DAY) throw RpcException.badRequest("time:<ticks>: the world's time of day, 0 to 23999, or day, noon, night, midnight (a real time is clock:...)");
            return new DayTime(t);
        }
        if (stream(lower)) {
            validPattern(lower);
            return new Stream(lower);
        }
        return new Bus(events.resolve(s));
    }

    private static boolean stream(String on) {
        if (on.equals("*")) return true;
        int slash = on.indexOf('/');
        String kind = slash < 0 ? on : on.substring(0, slash);
        return ua.zentix.almighty.stream.Streams.KINDS.contains(kind) && (slash > 0 || ua.zentix.almighty.stream.Streams.FLAT.contains(kind))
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
     * parts the pattern is a plain glob; with them it is matched part by part, each part a glob or a binding.
     */
    static Map<String, String> bind(String pattern, String stream) {
        if (pattern.indexOf('{') < 0 && pattern.indexOf('*') < 0) return pattern.equals(stream) ? Map.of() : null;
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
}
