import com.mojang.blaze3d.audio.Channel;
import com.mojang.blaze3d.audio.Library;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Base64;
import javax.sound.sampled.AudioFormat;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.world.phys.Vec3;

/**
 * Throwaway spike (never merged): vanilla's own sound classes play speech that is still arriving. PCM goes through
 * the real message shape (JSON + base64, at most 8192 characters), is queued, and vanilla's Library/Channel pump it
 * once per 50 ms tick as SoundEngine does. OpenAL Soft's wave writer records what a player would hear.
 * Args: pcm file (s16le mono), rate, mode (speech | naive).
 */
public final class SpeechSpike {
    /** What the client part would hand to vanilla: never empty before the end, or the source stops and is dropped. */
    static final class SpeechStream implements AudioStream {
        final AudioFormat format;
        final boolean naive;
        final ArrayDeque<byte[]> parts = new ArrayDeque<>();
        int available, silence;
        boolean ended;

        SpeechStream(int rate, boolean naive) {
            format = new AudioFormat(rate, 16, 1, true, false);
            this.naive = naive;
        }

        int bytes(int ms) {
            return (int) format.getSampleRate() * ms / 1000 * 2;
        }

        synchronized void add(byte[] pcm) {
            parts.add(pcm);
            available += pcm.length;
        }

        synchronized void end() {
            ended = true;
        }

        public AudioFormat getFormat() {
            return format;
        }

        public synchronized ByteBuffer read(int expected) {
            if (available == 0 && (ended || naive)) return null;
            int n;
            if (available == 0) n = 0;
            else n = Math.min(Math.min(available, expected), Math.max(bytes(50), Math.min(available / 2, bytes(500))) & ~1);
            ByteBuffer out = ByteBuffer.allocateDirect(n == 0 ? bytes(50) : n).order(ByteOrder.nativeOrder());
            if (n == 0) {
                silence++;
                return out;
            }
            while (out.hasRemaining()) {
                byte[] p = parts.poll();
                int k = Math.min(p.length, out.remaining());
                out.put(p, 0, k);
                if (k < p.length) parts.addFirst(java.util.Arrays.copyOfRange(p, k, p.length));
            }
            available -= n;
            return out.flip();
        }

        public void close() {}
    }

    /** Library.init differs per version: (String, boolean) on 1.21.1, (String, DeviceList, boolean) on 26.x. */
    static void init(Library library) throws Exception {
        for (var m : Library.class.getMethods()) {
            if (!m.getName().equals("init")) continue;
            if (m.getParameterCount() == 2) m.invoke(library, null, false);
            else m.invoke(library, null, m.getParameterTypes()[1].getMethod("query").invoke(null), false);
        }
    }

    public static void main(String[] a) throws Exception {
        byte[] pcm = Files.readAllBytes(Path.of(a[0]));
        int rate = Integer.parseInt(a[1]);
        SpeechStream s = new SpeechStream(rate, a[2].equals("naive"));
        int part = s.bytes(100);
        int parts = (pcm.length + part - 1) / part;
        Library library = new Library();
        init(library);
        library.getListener().setTransform(new com.mojang.blaze3d.audio.ListenerTransform(Vec3.ZERO, new Vec3(0, 0, -1), new Vec3(0, 1, 0)));
        Channel channel = library.acquireChannel(Library.Pool.STREAMING);
        channel.setVolume(1);
        channel.linearAttenuation(16);
        channel.setSelfPosition(new Vec3(-8, 0, 0));
        long t0 = System.nanoTime();
        int sent = 0, largest = 0, tick = 0;
        long started = -1, stopped = -1;
        while (true) {
            long ms = (System.nanoTime() - t0) / 1_000_000;
            // The server: first audio 300 ms after the call, then 1.5x real time; the network stalls from 4.0 to 7.5 s.
            boolean gap = ms > 4000 && ms < 7500;
            while (!gap && sent < parts && ms > 300 && sent * 100L < (ms - 300) * 3 / 2 + 200) {
                byte[] c = java.util.Arrays.copyOfRange(pcm, sent * part, Math.min(pcm.length, (sent + 1) * part));
                String msg = "{\"type\":\"speech.audio\",\"n\":12,\"pcm\":\"" + Base64.getEncoder().encodeToString(c) + "\"}";
                largest = Math.max(largest, msg.length());
                String b64 = com.google.gson.JsonParser.parseString(msg).getAsJsonObject().get("pcm").getAsString();
                s.add(Base64.getDecoder().decode(b64));
                if (++sent == parts) s.end();
            }
            if (started < 0) {
                if (s.available >= s.bytes(200)) {
                    channel.attachBufferStream(s);
                    channel.play();
                    started = ms;
                }
            } else {
                channel.updateStream();
                if (channel.stopped()) {
                    stopped = ms;
                    break;
                }
            }
            tick++;
            // One 300 ms client hitch at about 2 s.
            Thread.sleep(tick == 40 ? 300 : 50);
        }
        System.out.printf(java.util.Locale.ROOT, "%s: speech %.1f s in %d messages (largest %d characters), playing after %d ms, "
                        + "stopped at %d ms, received %d/%d, never played %d ms, %d silent 50 ms fillers%n", a[2], pcm.length / 2.0 / rate, parts,
                largest, started, stopped, sent, parts, s.available * 1000L / (rate * 2L), s.silence);
        library.releaseChannel(channel);
        library.cleanup();
    }
}
