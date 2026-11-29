package ua.zentix.almighty.voice;

import ua.zentix.almighty.client.voice.ScribeStream;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A manual end-to-end check against the real provider (not a unit test; {@code tools/voice_smoke.sh} runs it): mints
 * a single-use token with {@code ELEVENLABS_API_KEY} exactly as the server does ({@link ElevenLabs#mint}), then
 * streams a WAV file (16-bit PCM mono, one of the provider's rates) in real time through the client's own
 * {@link ScribeStream}, printing partial and committed transcripts as they arrive. {@code ELEVENLABS_TOKEN} skips
 * the mint (a token minted elsewhere). Without either it mints with a dummy key to show the refusal's shape.
 */
public final class VoiceSmoke {
    private VoiceSmoke() {}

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

        CountDownLatch done = new CountDownLatch(1);
        long start = System.currentTimeMillis();
        ScribeStream stream = new ScribeStream(language, new ScribeStream.Listener() {
            @Override
            public void event(Scribe.Event e) {
                long ms = System.currentTimeMillis() - start;
                switch (e.kind()) {
                    case STARTED -> System.out.printf(java.util.Locale.ROOT, "%6d ms  session started%n", ms);
                    case PARTIAL -> System.out.printf(java.util.Locale.ROOT, "%6d ms  partial:   %s%n", ms, e.text());
                    case COMMITTED -> {
                        System.out.printf(java.util.Locale.ROOT, "%6d ms  COMMITTED: %s%n", ms, e.text());
                        done.countDown();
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
                System.out.println("connection closed");
                done.countDown();
            }

            @Override
            public void failed(String reason) {
                System.out.println("failed: " + reason);
                done.countDown();
            }
        });
        stream.rate(rate);
        stream.token(token, model);
        byte[] chunk = new byte[rate / 10 * 2];
        int n;
        while ((n = in.readNBytes(chunk, 0, chunk.length)) > 0) {
            stream.audio(chunk.clone(), n);
            // As a microphone would: 100 ms of audio every 100 ms.
            Thread.sleep(100);
        }
        stream.end();
        System.out.printf(java.util.Locale.ROOT, "%6d ms  committed the end (%.1f s sent so far)%n", System.currentTimeMillis() - start, stream.secondsSent());
        boolean answered = done.await(15, TimeUnit.SECONDS);
        stream.close();
        System.out.printf(java.util.Locale.ROOT, "%.1f s of audio sent; %s%n", stream.secondsSent(), answered ? "done" : "no final transcript within 15 s");
        System.exit(answered ? 0 : 1);
    }
}
