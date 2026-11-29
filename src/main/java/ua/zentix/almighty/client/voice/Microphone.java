package ua.zentix.almighty.client.voice;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.util.Locale;

/**
 * The player's microphone through {@code javax.sound.sampled}: 16-bit signed little-endian PCM, mono, 16 kHz where
 * the device offers it, else the first rate the provider also takes (stereo is mixed down). Captures on its own
 * daemon thread, never the render thread, in chunks of about 100 ms. No microphone, a busy line or a denied
 * permission end in {@link Sink#failed}, never an exception in the game.
 */
public final class Microphone {
    /** Rates in order of preference; each is one of the provider's {@code pcm_<rate>} formats. */
    static final int[] RATES = {16000, 24000, 22050, 48000, 44100};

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
    private volatile TargetDataLine line;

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

    /** Stop after the chunk being read; {@link Sink#ended} follows. */
    public void stop() {
        running = false;
        TargetDataLine l = line;
        if (l != null) l.stop();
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
            line = l;
            int rate = (int) format.getSampleRate();
            int channels = format.getChannels();
            sink.opened(rate);
            l.start();
            byte[] raw = new byte[rate / 10 * 2 * channels];
            byte[] mono = new byte[rate / 10 * 2];
            while (running) {
                int n = l.read(raw, 0, raw.length);
                if (n <= 0) {
                    if (!running) break;
                    continue;
                }
                if (channels == 1) {
                    sink.audio(raw.clone(), n);
                } else {
                    int frames = n / 4;
                    for (int i = 0; i < frames; i++) {
                        int left = (short) ((raw[i * 4] & 0xff) | (raw[i * 4 + 1] << 8));
                        int right = (short) ((raw[i * 4 + 2] & 0xff) | (raw[i * 4 + 3] << 8));
                        int m = (left + right) / 2;
                        mono[i * 2] = (byte) m;
                        mono[i * 2 + 1] = (byte) (m >> 8);
                    }
                    sink.audio(mono.clone(), frames * 2);
                }
            }
            sink.ended();
        } catch (RuntimeException e) {
            sink.failed("no_mic");
        } finally {
            if (l != null) l.close();
        }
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
