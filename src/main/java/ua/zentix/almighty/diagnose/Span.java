package ua.zentix.almighty.diagnose;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * One short span of a player's game as a row of numbers: how its frames were spread, what held them and what was going on.
 * The client part measures it ({@code client/diagnose/Recorder}), the server keeps it ({@link Seen}). Plain Java.
 */
public final class Span {
    /** Short enough to tell a few slow seconds from the good ones beside them: over a minute they are gone in the average. */
    public static final int SECONDS = 5;
    /**
     * What stands where in a row: {@code card}: percent of a frame the graphics card worked (the game's own sampler; near 100: the card holds
     * the frames, not a mod's code); {@code gc_ms}: pauses of Java's garbage collection; {@code pace}: how many times longer
     * a fixed bit of work took than at its best (2 and more: the whole computer runs slower, whatever the game does); {@code blocks}, {@code chunks}:
     * what the server changed and sent; {@code programs_ms}: our programs' time; {@code moved}: blocks; {@code pitch}: where they looked, 90 straight down;
     * {@code seconds}: how long the span was, more than {@link #SECONDS} when the game stood still.
     */
    public static final List<String> NUMBERS = List.of("fps", "p50_ms", "p95_ms", "p99_ms", "longest_ms", "card", "gc_ms", "pace",
            "blocks", "chunks", "entities", "particles", "programs_ms", "moved", "pitch", "seconds");
    /** After the numbers: what stood before the world, one of {@link Doing}'s names, or null for nothing. */
    public static final String DOING = "doing";

    /** The kinds of thing that stand before the world; a client can say no other word. {@code BACKGROUND}: the player was in another window. */
    public enum Doing {
        BACKGROUND, CHAT, CONTAINER, PAUSE, PROGRAM, OTHER_SCREEN;

        public String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private Span() {}

    /** The first five numbers of a row out of the lengths of its frames, ms; at least one. Sorts them. */
    public static double[] frames(double[] ms) {
        double all = Arrays.stream(ms).sum();
        Arrays.sort(ms);
        return new double[]{1000 * ms.length / all, Profile.at(ms, 50), Profile.at(ms, 95), Profile.at(ms, 99), ms[ms.length - 1]};
    }

    /** A row to send: one decimal is enough; what is not known is NaN here and null there. */
    public static JsonArray row(double[] numbers, Doing doing) {
        JsonArray row = new JsonArray();
        for (double n : numbers) row.add(number(n));
        row.add(doing == null ? JsonNull.INSTANCE : new JsonPrimitive(doing.key()));
        return row;
    }

    private static JsonElement number(double n) {
        if (!Double.isFinite(n)) return JsonNull.INSTANCE;
        double r = Math.round(n * 10) / 10.0;
        return r == Math.rint(r) ? new JsonPrimitive((long) r) : new JsonPrimitive(r);
    }

    /** What a client sent as a row, read for numbers and one of our own words; null: no row. */
    static JsonArray read(JsonElement said) {
        if (!(said instanceof JsonArray a) || a.size() != NUMBERS.size() + 1) return null;
        double[] n = new double[NUMBERS.size()];
        for (int i = 0; i < n.length; i++) {
            JsonElement e = a.get(i);
            n[i] = e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? Math.clamp(e.getAsDouble(), -1e6, 1e6) : Double.NaN;
        }
        if (!(n[0] > 0)) return null;
        JsonElement d = a.get(n.length);
        return row(n, d.isJsonPrimitive() ? Arrays.stream(Doing.values()).filter(k -> k.key().equals(d.getAsString())).findFirst().orElse(null) : null);
    }
}
