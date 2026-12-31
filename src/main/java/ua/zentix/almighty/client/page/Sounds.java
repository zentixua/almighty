package ua.zentix.almighty.client.page;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.audio.SoundBuffer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.valueproviders.ConstantFloat;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.web.loader.Loader;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The sounds of one program: {@code <audio>}, {@code new Audio()} and {@code AudioContext} of {@code web/js/sound.js}, played by the
 * game's sound engine as any sound of its own, so the player's volume holds and a silenced game is silent. What the engine asks for by a
 * name of a resource pack it gets here ({@code SoundBufferMixin}). The program keeps the time itself; here a sound starts, changes and ends. Client thread, but for the mixin's questions.
 */
public final class Sounds implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");
    /** At once, of one program: the engine has 247 places for all of the game's. */
    static final int MAX_PLAYING = 32;
    /** Notes named ahead of their time. */
    static final int MAX_AHEAD = 2000;
    /** Up to this long it lies whole on the sound card; a longer one is unpacked while it plays, and of those the engine plays 8 at once, the game's music among them. */
    private static final double WHOLE = 10;
    /** Samples a program holds beside its own memory, bytes, and files unpacked or fetched at once. */
    static final int MAX_SAMPLES = 64 << 20, MAX_LOADING = 16;
    private static final int MAX_FILES = 32;
    /** A note is given to the engine this long before its time, with silence before it. */
    private static final double AHEAD = 0.12;
    private static final String PATH = "program/";

    private static final Map<ResourceLocation, Playing> PLAYING = new ConcurrentHashMap<>();
    private static final List<Sounds> OPEN = new ArrayList<>();
    /** Off the card a while after their source is gone: one still played from cannot go. */
    private static final Map<SoundBuffer, Long> DONE = new LinkedHashMap<>();
    private static final ExecutorService WORK = Executors.newVirtualThreadPerTaskExecutor();
    private static long number;

    private record Note(int id, JsonObject what, double start, long told, double now) {
        /** The program's clock now. */
        double clock() {
            return now + (System.nanoTime() - told) / 1e9;
        }
    }

    private final Map<Integer, Playing> playing = new HashMap<>();
    private final Map<Integer, Note> ahead = new LinkedHashMap<>();
    private final Map<Integer, Tone.Samples> samples = new ConcurrentHashMap<>();
    private final AtomicInteger loading = new AtomicInteger(), numbers = new AtomicInteger();
    private final Map<String, SoundFile> files = java.util.Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, SoundFile> eldest) {
            return size() > MAX_FILES;
        }
    });
    private final Page page;
    private boolean closed;

    /** A sound in the engine. */
    private static final class Playing extends AbstractTickableSoundInstance {
        final ResourceLocation file;
        final Callable<AudioStream> open;
        final boolean whole;
        final long since = System.nanoTime();
        @Nullable CompletableFuture<SoundBuffer> buffer;

        Playing(Callable<AudioStream> open, boolean whole, boolean loop, double volume, double rate) {
            super(SoundEvent.createVariableRangeEvent(name()), SoundSource.MASTER, SoundInstance.createUnseededRandom());
            this.open = open;
            this.whole = whole;
            looping = loop;
            relative = true;
            attenuation = Attenuation.NONE;
            set(volume, rate);
            //? if >=26.1 {
            /*sound = new Sound(identifier, ConstantFloat.of(1), ConstantFloat.of(1), 1, Sound.Type.FILE, !whole, false, 16);
            *///?} else
            sound = new Sound(location, ConstantFloat.of(1), ConstantFloat.of(1), 1, Sound.Type.FILE, !whole, false, 16);
            file = sound.getPath();
        }

        private static ResourceLocation name() {
            return ResourceLocation.fromNamespaceAndPath(Almighty.ID, PATH + ++number);
        }

        void set(double volume, double rate) {
            this.volume = (float) Math.clamp(volume, 0, 1);
            pitch = (float) Math.clamp(rate, 0.5, 2);
        }

        private static WeighedSoundEvents events() {
            //? if >=26.4 {
            /*return new WeighedSoundEvents(null);
            *///?} else
            return new WeighedSoundEvents(name(), null);
        }

        //? if >=26.4 {
        /*@Override
        public boolean resolveAndSelectSound(SoundManager manager) {
            soundEvent = events();
            return true;
        }
        *///?} elif >=26.3 {
        /*@Override
        public WeighedSoundEvents getOrResolve(SoundManager manager) {
            if (soundEvent == null) soundEvent = events();
            return soundEvent;
        }
        *///?} else {
        @Override
        public WeighedSoundEvents resolve(SoundManager manager) {
            return events();
        }
        //?}

        /** Else one that starts at volume 0 would never be there. */
        @Override
        public boolean canStartSilent() {
            return true;
        }

        @Override
        public void tick() {}

        void end() {
            stop();
        }
    }

    Sounds(Page page) {
        this.page = page;
        OPEN.add(this);
    }

    // ---- the engine's questions

    public static @Nullable CompletableFuture<SoundBuffer> whole(ResourceLocation path) {
        if (!(PLAYING.get(path) instanceof Playing p)) return null;
        return p.buffer = CompletableFuture.supplyAsync(() -> {
            try (AudioStream s = p.open.call()) {
                List<ByteBuffer> parts = new ArrayList<>();
                int size = 0;
                // Bounded: what lies whole is of WHOLE seconds, and a file that says less than it has is cut there.
                int most = (int) (s.getFormat().getSampleRate() * s.getFormat().getFrameSize() * (WHOLE + 1));
                for (ByteBuffer b; size < most && (b = s.read(1 << 16)) != null && b.hasRemaining(); parts.add(b)) size += b.remaining();
                ByteBuffer all = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
                parts.forEach(all::put);
                return new SoundBuffer(all.flip(), s.getFormat());
            } catch (Exception e) {
                // The engine drops it without a word.
                LOG.warn("Almighty: a program's sound does not play", e);
                throw new java.util.concurrent.CompletionException(e);
            }
        }, WORK);
    }

    public static @Nullable CompletableFuture<AudioStream> stream(ResourceLocation path) {
        if (!(PLAYING.get(path) instanceof Playing p)) return null;
        return CompletableFuture.supplyAsync(() -> {
            try {
                return p.open.call();
            } catch (Exception e) {
                // The engine drops it without a word.
                LOG.warn("Almighty: a program's sound does not play", e);
                throw new java.util.concurrent.CompletionException(e);
            }
        }, WORK);
    }

    /** The engine begins anew. */
    public static void cleared() {
        DONE.keySet().forEach(SoundBuffer::discardAlBuffer);
        DONE.clear();
        for (Playing p : PLAYING.values()) if (p.buffer != null) p.buffer.thenAccept(SoundBuffer::discardAlBuffer);
        PLAYING.clear();
        for (Sounds s : OPEN) s.playing.clear();
    }

    /** Every tick of the client. */
    static void tick() {
        for (Sounds s : OPEN) s.notes();
        if (PLAYING.isEmpty() && DONE.isEmpty()) return;
        long now = System.nanoTime();
        for (Iterator<Playing> i = PLAYING.values().iterator(); i.hasNext(); ) {
            Playing p = i.next();
            if (now - p.since < 1_500_000_000L || Minecraft.getInstance().getSoundManager().isActive(p)) continue;
            i.remove();
            for (Sounds s : OPEN) s.playing.values().remove(p);
            if (p.buffer != null) p.buffer.thenAccept(b -> Minecraft.getInstance().execute(() -> DONE.put(b, System.nanoTime())));
        }
        DONE.entrySet().removeIf(e -> {
            if (now - e.getValue() < 2_000_000_000L) return false;
            e.getKey().discardAlBuffer();
            return true;
        });
    }

    // ---- the program's

    @Nullable Object call(String op, List<Object> a, byte[] given) {
        switch (op) {
            case "load" -> {
                String address = Loader.resolve("", (String) a.get(0));
                if (files.get(address) instanceof SoundFile f) return CompletableFuture.completedFuture(f.seconds);
                return work(() -> {
                    SoundFile f = new SoundFile(Loader.bytes(address));
                    files.put(address, f);
                    return f.seconds;
                });
            }
            case "play" -> {
                String address = Loader.resolve("", (String) a.get(1));
                double from = number(a.get(2));
                boolean loop = Boolean.TRUE.equals(a.get(5));
                SoundFile f = files.get(address);
                if (f == null) throw new IllegalStateException("it is not loaded any more");
                boolean whole = f.seconds <= WHOLE && from == 0;
                start(id(a), new Playing(() -> f.open(from, loop && !whole), whole, loop && whole, number(a.get(3)), number(a.get(4))));
            }
            case "set" -> {
                if (playing.get(id(a)) instanceof Playing p) p.set(number(a.get(1)), number(a.get(2)));
            }
            case "stop" -> {
                ahead.remove(id(a));
                if (playing.remove(id(a)) instanceof Playing p) p.end();
            }
            case "voice" -> {
                JsonObject o = JsonParser.parseString((String) a.get(1)).getAsJsonObject();
                Note n = new Note(id(a), o, o.get("start").getAsDouble(), System.nanoTime(), number(a.get(2)));
                if (ahead.size() >= MAX_AHEAD) throw new IllegalStateException("over " + MAX_AHEAD + " sounds are named ahead of their time");
                ahead.put(n.id, n);
                notes();
            }
            case "samples" -> {
                return keep(new Tone.Samples(shorts(given), channels(a.get(0)), (float) Math.clamp(number(a.get(1)), 3000, 384_000)));
            }
            // decodeAudioData
            case "decode" -> {
                return work(() -> {
                    SoundFile f = new SoundFile(given);
                    if (f.seconds * f.format.getSampleRate() * f.format.getFrameSize() > MAX_SAMPLES) throw new IOException("too long to be unpacked whole: play it with new Audio()");
                    try (AudioStream s = f.open(0, false)) {
                        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
                        for (ByteBuffer b; all.size() < MAX_SAMPLES && (b = s.read(1 << 18)) != null && b.hasRemaining(); ) {
                            byte[] part = new byte[b.remaining()];
                            b.get(part);
                            all.writeBytes(part);
                        }
                        Tone.Samples got = new Tone.Samples(shorts(all.toByteArray()), f.format.getChannels(), f.format.getSampleRate());
                        return Map.of("id", keep(got), "channels", got.channels(), "rate", got.rate(), "length", got.pcm().length / got.channels());
                    }
                });
            }
            case "pcm" -> {
                Tone.Samples s = held(id(a));
                ByteBuffer out = ByteBuffer.allocate(s.pcm().length * 2).order(ByteOrder.LITTLE_ENDIAN);
                for (short x : s.pcm()) out.putShort(x);
                return page.lend(out.array());
            }
            case "forget" -> samples.remove(id(a));
            default -> throw new IllegalArgumentException("no " + op);
        }
        return null;
    }

    private static int id(List<Object> a) {
        return (int) number(a.get(0));
    }

    private static double number(Object v) {
        if (v instanceof Number n && Double.isFinite(n.doubleValue())) return n.doubleValue();
        throw new IllegalArgumentException("not a number: " + v);
    }

    private static int channels(Object v) {
        int n = (int) number(v);
        if (n < 1 || n > 2) throw new IllegalArgumentException("a sound has 1 or 2 channels here");
        return n;
    }

    private static short[] shorts(byte[] b) {
        short[] s = new short[b.length / 2];
        ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(s);
        return s;
    }

    private synchronized int keep(Tone.Samples s) {
        long all = s.pcm().length;
        if (all < s.channels()) throw new IllegalArgumentException("there is no sound in it");
        for (Tone.Samples x : samples.values()) all += x.pcm().length;
        if (all * 2 > MAX_SAMPLES) throw new IllegalStateException("the sounds a program holds are at most " + MAX_SAMPLES + " bytes together, two a sample");
        int id = numbers.incrementAndGet();
        samples.put(id, s);
        return id;
    }

    private Tone.Samples held(int id) {
        if (samples.get(id) instanceof Tone.Samples s) return s;
        throw new IllegalArgumentException("no such samples");
    }

    private CompletionStage<Object> work(Callable<Object> what) {
        if (loading.get() >= MAX_LOADING) throw new IllegalStateException("over " + MAX_LOADING + " sounds are being loaded: await some first");
        loading.incrementAndGet();
        return CompletableFuture.supplyAsync(() -> {
            try {
                return what.call();
            } catch (IOException e) {
                throw new UncheckedIOException(e.getMessage(), e);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                loading.decrementAndGet();
            }
        }, WORK);
    }

    private void start(int id, Playing p) {
        if (playing.remove(id) instanceof Playing before) before.end();
        if (playing.size() >= MAX_PLAYING) throw new IllegalStateException("over " + MAX_PLAYING + " sounds of this program at once");
        playing.put(id, p);
        PLAYING.put(p.file, p);
        Minecraft.getInstance().getSoundManager().play(p);
    }

    /** What comes within the next moment goes to the engine. */
    private void notes() {
        if (closed) return;
        for (Iterator<Note> i = ahead.values().iterator(); i.hasNext(); ) {
            Note n = i.next();
            double now = n.clock();
            if (n.start - now > AHEAD) continue;
            i.remove();
            boolean again = playing.containsKey(n.id);
            if (!again && playing.size() >= MAX_PLAYING) continue;
            Tone.Samples of = n.what.has("samples") ? held(n.what.get("samples").getAsInt()) : null;
            double end = n.what.has("stop") ? n.what.get("stop").getAsDouble() - now : Double.POSITIVE_INFINITY;
            if (end <= 0) {
                if (playing.remove(n.id) instanceof Playing p) p.end();
                continue;
            }
            // How long samples last changes with their pitch: only what says its end is known to be short.
            start(n.id, new Playing(() -> new Tone(n.what, of, n.start > now ? now : n.clock()), end <= WHOLE, false, 1, 1));
        }
    }

    @Override
    public void close() {
        closed = true;
        OPEN.remove(this);
        ahead.clear();
        playing.values().forEach(Playing::end);
        playing.clear();
        samples.clear();
        files.clear();
    }
}
