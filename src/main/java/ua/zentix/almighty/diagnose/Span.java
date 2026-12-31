package ua.zentix.almighty.diagnose;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonPrimitive;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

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
     * what the server changed and sent; {@code programs_ms}: our programs' time; {@code moved}: blocks; {@code pitch}: where they looked, 90 straight down.
     */
    public static final List<String> NUMBERS = List.of("fps", "p50_ms", "p95_ms", "p99_ms", "longest_ms", "card", "gc_ms", "pace",
            "blocks", "chunks", "entities", "particles", "programs_ms", "moved", "pitch");
    /** After the numbers: the kind of screen that was open (its class, nothing of what is in it), or that the game was in the background. */
    public static final String DOING = "doing";
    public static final String BACKGROUND = "background";
    private static final Pattern SCREEN = Pattern.compile("[A-Za-z0-9_$]{1,48}");

    private Span() {}

    /** The first five numbers of a row out of the lengths of its frames, ms; at least one. Sorts them. */
    public static double[] frames(double[] ms) {
        double all = Arrays.stream(ms).sum();
        Arrays.sort(ms);
        return new double[]{1000 * ms.length / all, Profile.at(ms, 50), Profile.at(ms, 95), Profile.at(ms, 99), ms[ms.length - 1]};
    }

    /** A row to send: one decimal is enough; what is not known is NaN here and null there. */
    public static JsonArray row(double[] numbers, String doing) {
        JsonArray row = new JsonArray();
        for (double n : numbers) row.add(number(n));
        row.add(doing);
        return row;
    }

    private static JsonElement number(double n) {
        if (!Double.isFinite(n)) return JsonNull.INSTANCE;
        double r = Math.round(n * 10) / 10.0;
        return r == Math.rint(r) ? new JsonPrimitive((long) r) : new JsonPrimitive(r);
    }

    /** What a client sent as a row, read for numbers alone and a screen's name; null: no row. */
    static JsonArray read(JsonElement said) {
        if (!(said instanceof JsonArray a) || a.size() != NUMBERS.size() + 1) return null;
        double[] n = new double[NUMBERS.size()];
        for (int i = 0; i < n.length; i++) {
            JsonElement e = a.get(i);
            n[i] = e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? Math.clamp(e.getAsDouble(), -1e6, 1e6) : Double.NaN;
        }
        if (!(n[0] > 0)) return null;
        JsonElement d = a.get(n.length);
        String doing = d.isJsonPrimitive() && d.getAsJsonPrimitive().isString() && SCREEN.matcher(d.getAsString()).matches() ? d.getAsString() : null;
        return row(n, doing);
    }
}
