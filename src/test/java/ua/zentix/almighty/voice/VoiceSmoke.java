package ua.zentix.almighty.voice;

import ua.zentix.almighty.client.voice.ScribeStream;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * A manual end-to-end check against the real provider (not a unit test; {@code tools/voice_smoke.sh} runs it): mints
 * a single-use token with {@code ELEVENLABS_API_KEY} exactly as the server does ({@link ElevenLabs#mint}), then
 * streams a WAV file (16-bit PCM mono, one of the provider's rates) in real time through the client's own
 * {@link ScribeStream}, printing partial and committed transcripts as they arrive. {@code ELEVENLABS_TOKEN} skips
 * the mint (a token minted elsewhere). Without either it mints with a dummy key to show the refusal's shape.
 * Like a real microphone: {@code SMOKE_TAIL} seconds after the speech before the end (key release),
 * {@code SMOKE_NOISE} gaussian noise amplitude in that tail (0: digital silence), {@code SMOKE_GAP} seconds of the
 * same tail between the speech and a second copy of it (two segments), {@code SMOKE_STRATEGY} a commit strategy
 * other than the model's (manual, vad, turn_prediction), {@code SMOKE_EXPECT} the languages a client would name with
 * language auto (tags, comma-separated: {@code en,ru}; none: no hint).
 */
public final class VoiceSmoke {
    private VoiceSmoke() {}

    private static double number(String env) {
        String v = System.getenv(env);
        return v == null || v.isBlank() ? 0 : Double.parseDouble(v);
    }

    /** {@code seconds} of a quiet room: gaussian noise of {@code amplitude} (16-bit PCM), or zeros. */
    private static byte[] room(double seconds, double amplitude, int rate, java.util.Random random) {
        int samples = (int) (seconds * rate);
        byte[] out = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            int v = (int) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, random.nextGaussian() * amplitude));
            out[2 * i] = (byte) v;
            out[2 * i + 1] = (byte) (v >> 8);
        }
        return out;
    }

    /** Stream PCM as a microphone would: 100 ms of audio every 100 ms. */
    private static void send(ScribeStream stream, byte[] pcm, int rate) throws InterruptedException {
        int chunk = rate / 10 * 2;
        for (int off = 0; off < pcm.length; off += chunk) {
            int n = Math.min(chunk, pcm.length - off);
            stream.audio(java.util.Arrays.copyOfRange(pcm, off, off + n), n);
            Thread.sleep(100);
        }
    }

    public static void main(String[] args) throws Exception {
        String wav = args.length > 0 ? args[0] : "src/test/resources/voice/ru.wav";
        String language = args.length > 1 ? args[1] : "auto";
        String model = ScribeModels.resolve(args.length > 2 ? args[2] : System.getenv("ELEVENLABS_MODEL"), null);
        String key = System.getenv("ELEVENLABS_API_KEY");
        String token = System.getenv("ELEVENLABS_TOKEN");
        if (token == null) {
            Secret secret = Secret.of(key != null ? key : "sk_dummy_key_0000000000000000");
            if (secret == null) throw new IllegalArgumentException("ELEVENLABS_API_KEY does not look like a key");
            try {
                token = new ElevenLabs().mint(secret, 60).get(15, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException e) {
                System.out.println("mint refused: " + (e.getCause() instanceof ElevenLabs.MintException m ? m.reason() + " (" + m.getMessage() + ")" : e.getCause()));
                if (key == null) System.out.println("(no ELEVENLABS_API_KEY: a dummy key was used to show the refusal)");
                System.exit(key == null ? 0 : 1);
                return;
            }
            System.out.println("token minted (" + token.length() + " characters)");
        }

        AudioInputStream in = AudioSystem.getAudioInputStream(new File(wav));
        AudioFormat f = in.getFormat();
        int rate = (int) f.getSampleRate();
        if (f.getChannels() != 1 || f.getSampleSizeInBits() != 16 || f.isBigEndian() || f.getEncoding() != AudioFormat.Encoding.PCM_SIGNED) {
            throw new IllegalArgumentException("need 16-bit signed little-endian mono PCM, got " + f);
        }
        System.out.println("streaming " + wav + " at " + rate + " Hz, language " + language + ", model " + model);

        String expect = System.getenv("SMOKE_EXPECT");
        List<Locale> expected = expect == null ? List.of() : Stream.of(expect.split(",")).map(Locale::forLanguageTag).toList();

        CountDownLatch done = new CountDownLatch(1);
        // The end was sent: from then a commit (or an error, or the close) is the answer to it.
        boolean[] ended = new boolean[1];
        long start = System.currentTimeMillis();
        ScribeStream stream = new ScribeStream(language, expected, new ScribeStream.Listener() {
            @Override
            public void event(Scribe.Event e) {
                long ms = System.currentTimeMillis() - start;
                switch (e.kind()) {
                    case STARTED -> System.out.printf(java.util.Locale.ROOT, "%6d ms  session started %s%n", ms, e.raw());
                    case PARTIAL -> System.out.printf(java.util.Locale.ROOT, "%6d ms  partial:   %s%n", ms, e.text());
                    case COMMITTED -> {
                        System.out.printf(java.util.Locale.ROOT, "%6d ms  COMMITTED: \"%s\"%n", ms, e.text());
                        // As the client: after the end, the first empty commit (the marker's answer) closes the utterance.
                        if (ended[0] && e.text().isBlank()) done.countDown();
                    }
                    case ERROR -> {
                        System.out.printf(java.util.Locale.ROOT, "%6d ms  error %s: %s%n", ms, e.text(), e.error());
                        done.countDown();
                    }
                    case OTHER -> { }
                }
            }

            @Override
            public void closed() {
                System.out.printf(java.util.Locale.ROOT, "%6d ms  connection closed by the provider%n", System.currentTimeMillis() - start);
                done.countDown();
            }

            @Override
            public void failed(String reason) {
                System.out.println("failed: " + reason);
                done.countDown();
            }
        });
        String strategy = System.getenv("SMOKE_STRATEGY");
        if (strategy != null) stream.strategy(strategy);
        double tail = number("SMOKE_TAIL"), noise = number("SMOKE_NOISE"), gap = number("SMOKE_GAP");
        System.out.printf(java.util.Locale.ROOT, "strategy %s, tail %.1f s, noise ±%.0f, gap %.1f s%n",
                strategy != null ? strategy : ScribeModels.commitStrategy(model), tail, noise, gap);
        stream.rate(rate);
        stream.token(token, model);
        byte[] speech = in.readAllBytes();
        java.util.Random random = new java.util.Random(7);
        send(stream, speech, rate);
        if (gap > 0) {
            send(stream, room(gap, noise, rate, random), rate);
            System.out.printf(java.util.Locale.ROOT, "%6d ms  second copy of the speech%n", System.currentTimeMillis() - start);
            send(stream, speech, rate);
        }
        if (tail > 0) send(stream, room(tail, noise, rate, random), rate);
        ended[0] = true;
        stream.end();
        System.out.printf(java.util.Locale.ROOT, "%6d ms  committed the end (%.1f s sent so far)%n", System.currentTimeMillis() - start, stream.secondsSent());
        boolean answered = done.await(Long.parseLong(System.getenv().getOrDefault("SMOKE_WAIT", "8")), TimeUnit.SECONDS);
        stream.close();
        System.out.printf(java.util.Locale.ROOT, "%.1f s of audio sent; %s%n", stream.secondsSent(), answered ? "done" : "no answer to the final commit within the wait");
        System.exit(answered ? 0 : 1);
    }
}
