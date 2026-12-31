package ua.zentix.almighty.client.voice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import javax.sound.sampled.TargetDataLine;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the microphone hands over of the sound its line took, on a line that behaves as the JDK's own. */
@Timeout(10)
class MicrophoneTest {
    /** 1000 samples a second, 1, 2, 3 …, 250 of them by the time the key is released. */
    private static final int RATE = 1000, SAID = 250;

    private final ByteArrayOutputStream heard = new ByteArrayOutputStream();
    private boolean started, stopped;
    private int read;
    private int room = RATE / 5 * 2 * 2;

    /** Everything said is there at once; after its stop, the line gives nothing more ({@code DirectAudioDevice}). */
    private TargetDataLine line(byte[] said, Runnable release) {
        return (TargetDataLine) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {TargetDataLine.class}, (p, m, a) -> switch (m.getName()) {
            case "start" -> {
                started = true;
                yield null;
            }
            case "stop" -> {
                stopped = true;
                yield null;
            }
            case "getBufferSize" -> room;
            case "available" -> {
                if (said.length - read < room / 2) release.run();
                yield started && !stopped ? Math.min(room, said.length - read) : 0;
            }
            case "read" -> {
                int n = stopped ? 0 : Math.min((int) a[2], said.length - read);
                System.arraycopy(said, read, (byte[]) a[0], (int) a[1], n);
                read += n;
                yield n;
            }
            default -> throw new UnsupportedOperationException(m.getName());
        });
    }

    private static byte[] samples(int channels) {
        byte[] b = new byte[SAID * 2 * channels];
        for (int i = 0; i < SAID * channels; i++) {
            int v = i / channels + 1;
            b[i * 2] = (byte) v;
            b[i * 2 + 1] = (byte) (v >> 8);
        }
        return b;
    }

    private Microphone microphone() {
        return new Microphone("", new Microphone.Sink() {
            @Override
            public void opened(int sampleRate) {}

            @Override
            public void audio(byte[] pcm, int length) {
                heard.write(pcm, 0, length);
            }

            @Override
            public void ended() {}

            @Override
            public void failed(String key) {}
        });
    }

    /** The end of the last word stands in the line when the key is released: less than a chunk, and all of it counts. */
    @Test
    void allSaidUntilTheReleaseIsHandedOver() {
        Microphone m = microphone();
        m.capture(line(samples(1), m::stop), RATE, 1);
        assertArrayEquals(samples(1), heard.toByteArray());
        assertTrue(stopped, "and the line is closed to sound then");
    }

    /** A driver that gives the line 30 ms where 200 were asked. */
    @Test
    void aSmallBufferIsReadToo() {
        room = 60;
        Microphone m = microphone();
        m.capture(line(samples(1), m::stop), RATE, 1);
        assertArrayEquals(samples(1), heard.toByteArray());
    }

    /** Released before the line opened: it is closed again, and what came meanwhile counts. */
    @Test
    void aStopBeforeTheStartEnds() {
        Microphone m = microphone();
        m.stop();
        m.capture(line(samples(1), m::stop), RATE, 1);
        assertArrayEquals(samples(1), heard.toByteArray());
        assertTrue(stopped);
    }

    @Test
    void stereoIsMixedDownToItsLastSample() {
        Microphone m = microphone();
        m.capture(line(samples(2), m::stop), RATE, 2);
        assertArrayEquals(samples(1), heard.toByteArray());
    }
}
