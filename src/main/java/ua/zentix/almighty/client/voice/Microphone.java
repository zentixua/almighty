package ua.zentix.almighty.client.voice;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;

/**
 * The player's microphone through {@code javax.sound.sampled}: 16-bit signed little-endian PCM, mono, 16 kHz where
 * the device offers it, else the first rate the provider also takes (stereo is mixed down). Captures on its own
 * daemon thread, never the render thread, in chunks of about 100 ms. No microphone, a busy line or a denied
 * permission end in {@link Sink#failed}, never an exception in the game.
 */
public final class Microphone {
    /** Rates in order of preference; each is one of the provider's {@code pcm_<rate>} formats. */
    static final int[] RATES = {16000, 24000, 22050, 48000, 44100};
    /** How often the line is asked what it holds: so long it may stay open after {@link #stop}. */
    private static final long POLL_NANOS = 10_000_000;

    /** Where captured audio goes (the capture thread calls it). */
    public interface Sink {
        /** The line opened at this sample rate (mono after mixing). */
        void opened(int sampleRate);

        /** One chunk of mono PCM. */
        void audio(byte[] pcm, int length);

        /** Capture stopped (after {@link Microphone#stop}); the last chunk was already given. */
        void ended();

        void failed(String key);
    }

    private final String device;
    private final Sink sink;
    private volatile boolean running = true;

    /** {@code device}: part of a mixer's name, or empty for the system default. */
    public Microphone(String device, Sink sink) {
        this.device = device == null ? "" : device.strip();
        this.sink = sink;
    }

    public void start() {
        Thread t = new Thread(this::run, "Almighty microphone");
        t.setDaemon(true);
        t.start();
    }

    /** Stop, once all that was said until now is handed over; {@link Sink#ended} follows. */
    public void stop() {
        running = false;
    }

    private void run() {
        TargetDataLine l = null;
        AudioFormat format = null;
        try {
            for (int rate : RATES) {
                for (int channels = 1; channels <= 2 && l == null; channels++) {
                    AudioFormat f = new AudioFormat(rate, 16, channels, true, false);
                    TargetDataLine candidate = find(f);
                    if (candidate == null) continue;
                    try {
                        candidate.open(f, rate * channels * 2 / 5);
                        l = candidate;
                        format = f;
                    } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) {
                        // Try the next format.
                    }
                }
                if (l != null) break;
            }
            if (l == null) {
                sink.failed("no_mic");
                return;
            }
            int rate = (int) format.getSampleRate();
            int channels = format.getChannels();
            sink.opened(rate);
            capture(l, rate, channels);
            sink.ended();
        } catch (RuntimeException e) {
            sink.failed("no_mic");
        } finally {
            if (l != null) l.close();
        }
    }

    /**
     * From the line's start to {@link #stop}, in chunks of 100 ms at most and the rest. Only what the line already holds is read:
     * its own waiting read is ended by {@code TargetDataLine.stop} alone, after which the JDK gives nothing more, so the
     * last sound before the key's release (up to 50 ms, measured) was lost.
     */
    void capture(TargetDataLine l, int rate, int channels) {
        l.start();
        // A driver may grant less room than asked for: a chunk is what the line can hold with as much to spare.
        byte[] raw = new byte[Math.min(rate / 10, l.getBufferSize() / (2 * channels) / 2) * 2 * channels];
        while (running) {
            // A line that gives nothing of what it says it holds is waited for too, never spun on.
            if (l.available() < raw.length || !give(raw, l.read(raw, 0, raw.length), channels)) LockSupport.parkNanos(POLL_NANOS);
        }
        int left = l.available();
        for (left -= left % (2 * channels); left > 0; left -= raw.length) give(raw, l.read(raw, 0, Math.min(left, raw.length)), channels);
        l.stop();
    }

    /** A chunk to the sink, mixed down to mono; false: it was empty. */
    private boolean give(byte[] raw, int n, int channels) {
        if (n <= 0) return false;
        if (channels == 1) {
            sink.audio(raw.clone(), n);
            return true;
        }
        int frames = n / 4;
        byte[] mono = new byte[frames * 2];
        for (int i = 0; i < frames; i++) {
            int left = (short) ((raw[i * 4] & 0xff) | (raw[i * 4 + 1] << 8));
            int right = (short) ((raw[i * 4 + 2] & 0xff) | (raw[i * 4 + 3] << 8));
            int m = (left + right) / 2;
            mono[i * 2] = (byte) m;
            mono[i * 2 + 1] = (byte) (m >> 8);
        }
        sink.audio(mono, mono.length);
        return true;
    }

    private TargetDataLine find(AudioFormat f) {
        DataLine.Info info = new DataLine.Info(TargetDataLine.class, f);
        try {
            if (!device.isEmpty()) {
                String want = device.toLowerCase(Locale.ROOT);
                for (Mixer.Info m : AudioSystem.getMixerInfo()) {
                    if (!m.getName().toLowerCase(Locale.ROOT).contains(want)) continue;
                    Mixer mixer = AudioSystem.getMixer(m);
                    if (mixer.isLineSupported(info)) return (TargetDataLine) mixer.getLine(info);
                }
            }
            return AudioSystem.isLineSupported(info) ? (TargetDataLine) AudioSystem.getLine(info) : null;
        } catch (LineUnavailableException | IllegalArgumentException | SecurityException e) {
            return null;
        }
    }

    /** Names of the capture devices (for the settings' description). */
    public static java.util.List<String> devices() {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, new AudioFormat(16000, 16, 1, true, false));
            for (Mixer.Info m : AudioSystem.getMixerInfo()) if (AudioSystem.getMixer(m).isLineSupported(info)) out.add(m.getName());
        } catch (RuntimeException ignored) {
            // No sound system.
        }
        return out;
    }
}
