package ua.zentix.almighty.client.page;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.JavaLayerException;
import javazoom.jl.decoder.SampleBuffer;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.JOrbisAudioStream;

import javax.sound.sampled.AudioFormat;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * A sound as a program names it: Ogg Vorbis by the game's own reader, MP3 by JLayer (the game reads none; Java has no reader
 * either), WAV here, for Java's reader asks every mod's. Kept as the file is and unpacked while it plays, as the game does. Any thread.
 */
final class SoundFile {
    private enum Kind { OGG, MP3, WAV }

    private final byte[] file;
    private final Kind kind;
    final AudioFormat format;
    final double seconds;
    // WAV alone: where its samples lie, how wide each is, whether they are fractions, how many a moment has.
    private int from, until, bits, among;
    private boolean fractions;

    SoundFile(byte[] file) throws IOException {
        this.file = file;
        try {
            if (starts("RIFF", 0) && starts("WAVE", 8)) {
                kind = Kind.WAV;
                format = wav();
                seconds = (until - from) / (bits / 8 * among) / (double) format.getSampleRate();
            } else if (starts("OggS", 0)) {
                kind = Kind.OGG;
                try (AudioStream s = new JOrbisAudioStream(new ByteArrayInputStream(file))) {
                    format = s.getFormat();
                }
                int last = file.length - 27;
                while (last > 0 && !starts("OggS", last)) last--;
                seconds = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN).getLong(last + 6) / (double) format.getSampleRate();
            } else if (starts("ID3", 0) || file.length > 2 && (file[0] & 0xff) == 0xff && (file[1] & 0xe0) == 0xe0 && (file[1] & 6) != 0) {
                kind = Kind.MP3;
                Bitstream in = new Bitstream(new ByteArrayInputStream(file));
                Header first = null;
                double all = 0;
                int rate = 0, channels = 0, others = 0;
                for (Header h; (h = in.readFrame()) != null; in.closeFrame()) {
                    int k = h.mode() == Header.SINGLE_CHANNEL ? 1 : 2;
                    if (first == null) {
                        first = h;
                        rate = h.frequency();
                        channels = k;
                    }
                    if (h.frequency() == rate && k == channels) all += h.ms_per_frame() / 1000;
                    else if (++others > 100) throw new IOException("its parts are of different kinds");
                }
                if (first == null) throw new IOException("the file is broken");
                format = new AudioFormat(rate, 16, channels, true, false);
                seconds = all;
            } else {
                throw new IOException("not a sound of a kind that is played here: Ogg Vorbis, MP3 or WAV");
            }
        } catch (RuntimeException | JavaLayerException broken) {
            throw new IOException("the file is broken");
        }
        if (format.getChannels() > 2) throw new IOException("a sound of " + format.getChannels() + " channels: at most 2");
        // The engine reads a second of it at once.
        if (!(format.getSampleRate() >= 1000 && format.getSampleRate() <= 400_000)) throw new IOException("a sound of " + (long) format.getSampleRate() + " samples a second: 1000 to 400000 are played");
        if (!(seconds > 0)) throw new IOException("there is no sound in it");
    }

    int size() {
        return file.length;
    }

    private boolean starts(String word, int at) {
        return file.length >= at + word.length() && new String(file, at, word.length(), StandardCharsets.ISO_8859_1).equals(word);
    }

    private AudioFormat wav() throws IOException {
        ByteBuffer b = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
        int kind = 0, rate = 0;
        for (int at = 12; at + 8 <= file.length; ) {
            int size = b.getInt(at + 4), in = at + 8;
            if (starts("fmt ", at)) {
                kind = b.getShort(in) & 0xffff;
                among = b.getShort(in + 2);
                rate = b.getInt(in + 4);
                bits = b.getShort(in + 14);
                if (kind == 0xfffe) kind = b.getShort(in + 24) & 0xffff;
            } else if (starts("data", at)) {
                from = in;
                // One written without going back says nothing, or the most there is.
                until = size <= 0 || in + (long) size > file.length ? file.length : in + size;
            }
            if (size < 0 || in + (long) size + 1 > file.length) break;
            at = in + size + (size & 1);
        }
        fractions = kind == 3;
        if (from == 0 || among < 1 || !(kind == 1 && (bits == 8 || bits == 16 || bits == 24 || bits == 32) || fractions && bits == 32)) {
            throw new IOException("a WAV of a kind that is not played here: 8 to 32 bits a sample, or fractions of 32");
        }
        return new AudioFormat(rate, 16, Math.min(among, 2), true, false);
    }

    /** Its samples from this moment on, again and again if {@code loop}. */
    AudioStream open(double second, boolean loop) throws IOException {
        AudioStream s = new Stream(loop);
        long skip = (long) (second * format.getSampleRate()) * format.getFrameSize();
        while (skip > 0) {
            ByteBuffer b = s.read((int) Math.min(skip, 1 << 16));
            if (b == null || !b.hasRemaining()) break;
            // A reader gives whole pieces: what is over is this many bytes too far, a hundredth of a second.
            skip -= b.remaining();
        }
        return s;
    }

    private final class Stream implements AudioStream {
        private final boolean loop;
        private AudioStream ogg;
        private Bitstream mp3;
        private Decoder decoder;
        private int at;

        Stream(boolean loop) throws IOException {
            this.loop = loop;
            begin();
        }

        private void begin() throws IOException {
            at = from;
            if (kind == Kind.OGG) ogg = new JOrbisAudioStream(new ByteArrayInputStream(file));
            if (kind == Kind.MP3) {
                mp3 = new Bitstream(new ByteArrayInputStream(file));
                decoder = new Decoder();
            }
        }

        @Override
        public AudioFormat getFormat() {
            return format;
        }

        @Override
        public ByteBuffer read(int size) throws IOException {
            try {
                ByteBuffer b = part(size);
                if (loop && !b.hasRemaining()) {
                    begin();
                    b = part(size);
                }
                return b;
            } catch (RuntimeException | JavaLayerException broken) {
                throw new IOException("the file is broken", broken);
            }
        }

        private ByteBuffer part(int size) throws IOException, JavaLayerException {
            if (kind == Kind.OGG) return ogg.read(size);
            // The room of one more frame of an MP3.
            ByteBuffer out = ByteBuffer.allocateDirect(size + 8192).order(ByteOrder.nativeOrder());
            if (kind == Kind.WAV) {
                ByteBuffer in = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN);
                int wide = bits / 8;
                for (; out.position() < size && at + wide * among <= until; at += wide * among) {
                    for (int c = 0; c < format.getChannels(); c++) {
                        int i = at + c * wide;
                        out.putShort(fractions ? (short) (Math.clamp(in.getFloat(i), -1f, 1f) * 32767) : bits == 8 ? (short) ((file[i] & 0xff) - 128 << 8) : in.getShort(i + wide - 2));
                    }
                }
                return out.flip();
            }
            while (out.position() < size) {
                Header h = mp3.readFrame();
                if (h == null) break;
                SampleBuffer s = (SampleBuffer) decoder.decodeFrame(h, mp3);
                // One frame of another kind in the middle would play at another speed.
                if (s.getSampleFrequency() == format.getSampleRate() && s.getChannelCount() == format.getChannels()) {
                    for (int i = 0; i < s.getBufferLength(); i++) out.putShort(s.getBuffer()[i]);
                }
                mp3.closeFrame();
            }
            return out.flip();
        }

        @Override
        public void close() throws IOException {
            if (ogg != null) ogg.close();
        }
    }
}
