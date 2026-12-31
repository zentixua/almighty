package ua.zentix.almighty.client.page;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.client.sounds.AudioStream;
import org.jetbrains.annotations.Nullable;

import javax.sound.sampled.AudioFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * One voice of a program's {@code AudioContext}: a wave, or samples it holds, with how high and how loud it is at each moment
 * (the standard's {@code AudioParam}). Reckoned as it plays, so one without an end takes no memory. Written here because neither the game nor Java
 * makes a tone.
 */
final class Tone implements AudioStream {
    static final int RATE = 44_100;
    private static final AudioFormat MONO = new AudioFormat(RATE, 16, 1, true, false), STEREO = new AudioFormat(RATE, 16, 2, true, false);

    /** Samples a program holds: 16 bits, all channels of a moment together; {@code again}: the program has them itself and can bring them again. */
    record Samples(short[] pcm, int channels, float rate, boolean again) {}

    /** A value over time: what {@code setValueAtTime} and its like left behind, in order. */
    private static final class Param {
        private final double[] at, value, tau;
        private final String[] how;
        private int i;
        private double from, since;

        Param(JsonObject o) {
            JsonArray e = o.getAsJsonArray("events");
            at = new double[e.size()];
            value = new double[e.size()];
            tau = new double[e.size()];
            how = new String[e.size()];
            for (int k = 0; k < at.length; k++) {
                JsonArray one = e.get(k).getAsJsonArray();
                how[k] = one.get(0).getAsString();
                at[k] = one.get(1).getAsDouble();
                value[k] = one.get(2).getAsDouble();
                if (one.size() > 3) tau[k] = Math.max(1e-6, one.get(3).getAsDouble());
            }
            from = o.get("value").getAsDouble();
        }

        /** At this moment; asked in order of time. */
        double at(double t) {
            for (; i < at.length && at[i] <= t; i++) {
                from = settled(at[i]);
                since = at[i];
                if (!how[i].equals("target")) from = value[i];
            }
            if (i < at.length && (how[i].equals("linear") || how[i].equals("exponential"))) {
                double part = at[i] <= since ? 1 : (t - since) / (at[i] - since), begin = settled(since);
                return how[i].equals("linear") || begin * value[i] <= 0 ? begin + (value[i] - begin) * part : begin * Math.pow(value[i] / begin, part);
            }
            return settled(t);
        }

        /** Where the last event leads by itself. */
        private double settled(double t) {
            return i > 0 && how[i - 1].equals("target") ? value[i - 1] + (from - value[i - 1]) * Math.exp(-(t - since) / tau[i - 1]) : from;
        }
    }

    private static final int STEP = 16;
    /** Given to the engine at once: it takes four such pieces ahead, and a change is heard after them, a fifth of a second. */
    private static final int PIECE = RATE / 20 * 2;

    private final String wave;
    private final @Nullable Samples samples;
    private final boolean loop;
    private final JsonObject told;
    private Param high, detune;
    private List<Param> loud = new ArrayList<>();
    private final double start, offset;
    private double stop;
    private final int channels;
    private long moment;
    private final double begun;
    private double phase;
    /** The engine let it go. */
    volatile boolean closed;

    /** {@code now}: the moment of the program's clock its first sample is. */
    Tone(JsonObject o, @Nullable Samples samples, double now) {
        this.samples = samples;
        told = o;
        wave = o.get("wave").getAsString();
        high = new Param(o.getAsJsonObject("high"));
        detune = new Param(o.getAsJsonObject("detune"));
        if (o.getAsJsonArray("loud").size() > 20) throw new IllegalArgumentException("a sound goes through at most 20 gains");
        for (JsonElement g : o.getAsJsonArray("loud")) loud.add(new Param(g.getAsJsonObject()));
        loop = o.has("loop") && o.get("loop").getAsBoolean();
        start = o.get("start").getAsDouble();
        stop = o.has("stop") ? o.get("stop").getAsDouble() : Double.POSITIVE_INFINITY;
        offset = o.has("offset") ? Math.max(0, o.get("offset").getAsDouble()) : 0;
        channels = samples == null ? 1 : samples.channels;
        begun = now;
        // One that is told anew in the middle goes on where it is.
        double done = Math.max(0, now - start);
        phase = samples == null ? done * high.at(now) % 1 : (offset + done * high.at(now)) * samples.rate;
    }

    @Nullable Samples samples() {
        return samples;
    }

    double start() {
        return start;
    }

    synchronized double stop() {
        return stop;
    }

    /** The same voice from this moment on, for the engine to play. */
    Tone from(double now) {
        return new Tone(told, samples, now);
    }

    /** Another height, loudness or end from now on, without a break. */
    synchronized void tell(Tone now) {
        high = now.high;
        detune = now.detune;
        loud = now.loud;
        stop = now.stop;
    }

    @Override
    public AudioFormat getFormat() {
        return channels == 1 ? MONO : STEREO;
    }

    private double loud(double t) {
        double v = 1;
        for (Param p : loud) v *= p.at(t);
        return v;
    }

    @Override
    public synchronized ByteBuffer read(int most) {
        int size = Math.min(most, PIECE * channels);
        ByteBuffer out = ByteBuffer.allocateDirect(size + STEP * 4).order(ByteOrder.nativeOrder());
        while (out.position() < size) {
            double t = begun + moment / (double) RATE;
            if (t >= stop) break;
            double step = high.at(t) * Math.pow(2, detune.at(t) / 1200) / RATE * (samples == null ? 1 : samples.rate);
            // How loud it is goes evenly from one step to the next: a jump would crack.
            double v = loud(t), more = (loud(t + STEP / (double) RATE) - v) / STEP;
            for (int k = 0; k < STEP; k++, moment++, v += more) {
                double now = begun + moment / (double) RATE;
                boolean on = now >= start && now < stop;
                if (!on) {
                    for (int c = 0; c < channels; c++) put(out, 0);
                    continue;
                }
                if (samples == null) {
                    put(out, wave() * v);
                    phase = (phase + step) % 1;
                    continue;
                }
                int all = samples.pcm.length / channels;
                if (phase >= all) {
                    if (!loop) return out.flip();
                    phase %= all;
                }
                int i = (int) phase, next = i + 1 < all ? i + 1 : loop ? 0 : i;
                for (int c = 0; c < channels; c++) {
                    double a = samples.pcm[i * channels + c] / 32768.0, b = samples.pcm[next * channels + c] / 32768.0;
                    put(out, (a + (b - a) * (phase - i)) * v);
                }
                phase = Math.max(0, phase + step);
            }
        }
        return out.flip();
    }

    private double wave() {
        double p = phase < 0 ? phase + 1 : phase;
        return switch (wave) {
            case "square" -> p < 0.5 ? 1 : -1;
            case "sawtooth" -> p < 0.5 ? 2 * p : 2 * p - 2;
            case "triangle" -> p < 0.25 ? 4 * p : p < 0.75 ? 2 - 4 * p : 4 * p - 4;
            default -> Math.sin(2 * Math.PI * p);
        };
    }

    private static void put(ByteBuffer out, double v) {
        out.putShort((short) (Math.clamp(v, -1, 1) * 32767));
    }

    @Override
    public void close() {
        closed = true;
    }
}
