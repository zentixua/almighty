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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The sounds of one program: {@code <audio>}, {@code new Audio()} and {@code AudioContext} of {@code web/js/sound.js}, played by the
 * game's sound engine as any sound of its own, so the player's volume holds and a silenced game is silent. What the engine asks for by a
 * name of a resource pack it gets here ({@code SoundBufferMixin}). The program says what should sound and keeps the time itself; each tick
 * what should sound and does not is started where it is by now: the engine drops all of it when the player changes worlds, headphones or the volume. Client thread, but for the mixin's questions.
 */
public final class Sounds implements AutoCloseable {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");
    /** At once, of one program: the engine has 247 places for all of the game's. */
    static final int MAX_PLAYING = 32;
    /** Sounds wanted at once, notes named ahead of their time among them. */
    static final int MAX_AHEAD = 2000;
    /** Up to this long it lies whole on the sound card; a longer one is unpacked while it plays, and of those the engine plays 8 at once, the game's music among them. */
    private static final double WHOLE = 10;
    /** Bytes of all programs' that lie whole on the card: past it a sound waits for others to go. */
    private static final long MAX_WHOLE = 64 << 20;
    /** Samples a program holds beside its own memory, bytes; its files, bytes and number; files that wait to be read, of which a few are at once. */
    static final int MAX_SAMPLES = 64 << 20, MAX_FILES = 32 << 20, MAX_LOADING = 1000;
    /** Files of one question. */
    static final int MAX_NAMED = 256;
    /** A note is given to the engine this long before its time, with silence before it. */
    private static final double AHEAD = 0.12;
    /** Ticks after which the engine has given back the place of a sound that was ended. */
    private static final int GIVEN_BACK = 2;
    private static final String PATH = "program/";

    private static final Map<ResourceLocation, Playing> PLAYING = new ConcurrentHashMap<>();
    private static final List<Sounds> OPEN = new ArrayList<>();
    /** Over, with the time: off the card a while after, for one still played from cannot go. */
    private static final Map<Playing, Long> ENDED = new LinkedHashMap<>();
    private static final ExecutorService WORK = Executors.newVirtualThreadPerTaskExecutor();
    /** Unpacks a sound to hold it: one at a time, as each may be as large as all may be. */
    private static final ReentrantLock UNPACKING = new ReentrantLock();
    private static long number, ticks, whole;
    private static volatile long pausedSince, paused;

    /** What a program wants to sound. */
    private static final class Want {
        final int id;
        /** One of the two: a file, once it is here, or a voice. */
        SoundFile file;
        private Tone tone, live;
        /** Where it was, in its own seconds or on the program's clock, and when that was. */
        double from, rate = 1, volume = 1;
        long since = clock();
        boolean loop;
        Playing playing;
        /** Not before this tick. */
        long after;
        /** How often it was told to play: a file that comes late is not the one wanted now. */
        int turn;

        Want(int id) {
            this.id = id;
        }

        /** The voice as the engine takes it; what is told later is told to this one too. */
        synchronized Tone open() {
            return live = tone.from(now());
        }

        synchronized void tell(Tone now) {
            tone = now;
            if (live != null) live.tell(now);
        }

        double now() {
            return from + (clock() - since) / 1e9 * (tone == null ? rate : 1);
        }

        boolean over() {
            return tone != null ? now() >= tone.stop() : file != null && !loop && now() >= file.seconds;
        }

        void end() {
            if (playing == null) return;
            ended(playing);
            // Of the few places for long ones it needs its own again; those that lie whole on the card have many.
            if (!playing.whole) after = ticks + GIVEN_BACK;
            playing = null;
            live = null;
        }
    }

    private final Map<Integer, Want> wanted = new LinkedHashMap<>();
    /** What it made itself may be dropped, the one used longest ago first: it brings it again. */
    private final Map<Integer, Tone.Samples> samples = new LinkedHashMap<>(16, 0.75f, true);
    private final Semaphore reading = new Semaphore(4);
    private final AtomicInteger loading = new AtomicInteger(), numbers = new AtomicInteger();
    private final Map<String, SoundFile> files = new LinkedHashMap<>(16, 0.75f, true);
    /** Being read, by address: named again meanwhile it is the same reading. */
    private final Map<String, CompletableFuture<SoundFile>> pending = new HashMap<>();
    /** The lengths of files named together and not told of yet, by their number; the files themselves are not held here. */
    private final Map<Integer, Map<Integer, CompletableFuture<Double>>> loads = new HashMap<>();
    private int untold;
    /** Bytes that wait for {@code decode}. */
    private final AtomicLong waiting = new AtomicLong();
    private int places;
    private final Page page;

    /** A sound in the engine. */
    private static final class Playing extends AbstractTickableSoundInstance {
        final ResourceLocation file;
        final Callable<AudioStream> open;
        final boolean whole;
        final long since = ticks;
        private Sounds of;
        private long endedAt;
        /** On the card, if it lies there whole. */
        final long bytes;
        @Nullable CompletableFuture<SoundBuffer> buffer;

        Playing(Callable<AudioStream> open, long bytes, boolean loop, double volume, double rate) {
            super(SoundEvent.createVariableRangeEvent(name()), SoundSource.MASTER, SoundInstance.createUnseededRandom());
            this.open = open;
            this.bytes = bytes;
            whole = bytes > 0;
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
            endedAt = ticks;
        }
    }

    Sounds(Page page) {
        this.page = page;
        OPEN.add(this);
    }

    /** The time, which stands while the game is paused, as its sounds do. */
    private static long clock() {
        return (pausedSince == 0 ? System.nanoTime() : pausedSince) - paused;
    }

    private static SoundManager engine() {
        return Minecraft.getInstance().getSoundManager();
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

    /** The engine begins anew: what should sound does again with the next tick. */
    public static void cleared() {
        for (Sounds s : OPEN) for (Want w : s.wanted.values()) w.playing = null;
        PLAYING.values().forEach(Sounds::discard);
        PLAYING.clear();
        ENDED.clear();
        whole = 0;
    }

    private static void discard(Playing p) {
        if (p.buffer != null) p.buffer.thenAccept(b -> Minecraft.getInstance().execute(b::discardAlBuffer));
    }

    private static void silence(Playing p) {
        p.end();
        engine().stop(p);
    }

    private static void ended(Playing p) {
        silence(p);
        ENDED.put(p, clock());
    }

    /** Every tick of the client. */
    static void tick() {
        if (OPEN.isEmpty() && ENDED.isEmpty()) return;
        ticks++;
        if (Minecraft.getInstance().isPaused()) {
            if (pausedSince == 0) pausedSince = System.nanoTime();
            return;
        }
        if (pausedSince != 0) {
            paused += System.nanoTime() - pausedSince;
            pausedSince = 0;
        }
        for (Sounds s : List.copyOf(OPEN)) {
            try {
                s.count();
                s.wanted.values().removeIf(s::done);
            } catch (RuntimeException e) {
                s.page.box.stop("error: its sound: " + e.getMessage());
            }
        }
        long now = clock();
        ENDED.entrySet().removeIf(e -> {
            if (now - e.getValue() < 3_000_000_000L) return false;
            Playing p = e.getKey();
            // One that had more in it than it said ends here.
            silence(p);
            PLAYING.remove(p.file);
            whole -= p.bytes;
            discard(p);
            return true;
        });
    }

    /** Looks after one that is wanted; true when it is over. */
    private boolean done(Want w) {
        if (w.over()) {
            // It plays to its end by itself: the engine is a moment behind the clock. One that was told its end while it played has more on the way.
            if (w.playing != null && w.live != null && !w.playing.whole) w.end();
            else if (w.playing != null) ENDED.put(w.playing, clock());
            return true;
        }
        if (w.playing != null) {
            // At volume 0 the engine drops it, and says it is there. Another world, or a game that stood still for longer than was given ahead, and it is gone.
            boolean silent = Minecraft.getInstance().options.getSoundSourceVolume(SoundSource.MASTER) <= 0;
            if (silent || w.live != null && w.live.closed && !w.playing.whole || ticks - w.playing.since > 10 && !engine().isActive(w.playing)) w.end();
        }
        if (w.playing == null) start(w);
        return false;
    }

    /** Its places in the engine, those not given back yet as well. */
    private void count() {
        places = 0;
        for (Want x : wanted.values()) if (x.playing != null) places++;
        for (Playing p : ENDED.keySet()) if (p.of == this && ticks - p.endedAt < GIVEN_BACK) places++;
    }

    /** Starts it if it can be now; else the next tick tries again. */
    private void start(Want w) {
        if (ticks < w.after || w.tone == null && w.file == null || Minecraft.getInstance().isPaused()
                || Minecraft.getInstance().options.getSoundSourceVolume(SoundSource.MASTER) <= 0) return;
        double now = w.now();
        if (w.tone != null && w.tone.start() - now > AHEAD) return;
        if (places >= MAX_PLAYING) return;
        Callable<AudioStream> open;
        double left;
        boolean loops = false;
        int second;
        if (w.tone != null) {
            Tone t = w.tone;
            left = t.stop() - now;
            second = t.getFormat().getChannels() * 2 * Tone.RATE;
            open = w::open;
        } else {
            SoundFile f = w.file;
            double at = w.loop ? now % f.seconds : now;
            boolean loop = w.loop;
            left = f.seconds - (loop ? 0 : at);
            loops = loop && at < 0.05 && left <= WHOLE;
            if (loop && !loops) left = Double.POSITIVE_INFINITY;
            second = (int) (f.format.getSampleRate() * f.format.getFrameSize());
            boolean again = loop && !loops;
            open = () -> f.open(at < 0.05 ? 0 : at, again);
        }
        long bytes = left <= WHOLE ? (long) (left * second) + 1 : 0;
        if (whole + bytes > MAX_WHOLE) return;
        whole += bytes;
        Playing p = new Playing(open, bytes, loops, w.volume, w.tone == null ? w.rate : 1);
        p.of = this;
        w.playing = p;
        places++;
        PLAYING.put(p.file, p);
        engine().play(p);
    }

    // ---- the program's

    @Nullable Object call(String op, List<Object> a, byte[] given) {
        switch (op) {
            case "load" -> {
                List<?> names = (List<?>) a.get(0);
                if (names.isEmpty() || names.size() > MAX_NAMED) throw new IllegalArgumentException("1 to " + MAX_NAMED + " files are named at once");
                if (untold + names.size() > MAX_LOADING) throw new IllegalStateException("over " + MAX_LOADING + " sounds wait to be loaded: await some first");
                Map<Integer, CompletableFuture<Double>> all = new LinkedHashMap<>();
                for (Object name : names) {
                    CompletableFuture<Double> f;
                    try {
                        f = file(Loader.resolve("", (String) name)).thenApply(x -> x.seconds);
                    } catch (RuntimeException e) {
                        f = CompletableFuture.failedFuture(e);
                    }
                    all.put(all.size(), f);
                }
                int id = numbers.incrementAndGet();
                loads.put(id, all);
                untold += all.size();
                return ready(id);
            }
            case "loaded" -> {
                return ready(id(a));
            }
            case "play" -> {
                Want w = want(id(a));
                w.end();
                w.file = null;
                int turn = ++w.turn;
                w.from = number(a.get(2));
                w.volume = number(a.get(3));
                w.rate = Math.clamp(number(a.get(4)), 0.5, 2);
                w.loop = Boolean.TRUE.equals(a.get(5));
                w.since = clock();
                // Dropped meanwhile for others, it is read again.
                file(Loader.resolve("", (String) a.get(1))).whenComplete((f, e) -> {
                    if (f == null) return;
                    Runnable there = () -> {
                        if (wanted.get(w.id) != w || w.turn != turn) return;
                        Set<SoundFile> held = new HashSet<>(Set.of(f));
                        for (Want x : wanted.values()) if (x.file != null) held.add(x.file);
                        if (held.stream().mapToLong(SoundFile::size).sum() > 2L * MAX_FILES) {
                            LOG.warn("Almighty: a program's sound does not play: the files it plays at once hold over {} bytes", 2 * MAX_FILES);
                            return;
                        }
                        w.file = f;
                        count();
                        start(w);
                    };
                    if (Minecraft.getInstance().isSameThread()) there.run();
                    else Minecraft.getInstance().execute(there);
                });
            }
            case "set" -> {
                if (!(wanted.get(id(a)) instanceof Want w)) return null;
                w.from = w.now();
                w.since = clock();
                w.volume = number(a.get(1));
                w.rate = Math.clamp(number(a.get(2)), 0.5, 2);
                if (w.playing != null) w.playing.set(w.volume, w.rate);
            }
            case "stop" -> {
                if (wanted.remove(id(a)) instanceof Want w) w.end();
            }
            case "voices" -> {
                List<Integer> lacks = new ArrayList<>();
                List<String> errors = new ArrayList<>();
                count();
                for (var e : JsonParser.parseString((String) a.get(0)).getAsJsonArray()) {
                    JsonObject o = e.getAsJsonArray().get(1).getAsJsonObject();
                    int of = o.has("samples") ? o.get("samples").getAsInt() : 0;
                    if (of != 0 && samples.get(of) == null) lacks.add(of);
                    else try {
                        voice(e.getAsJsonArray().get(0).getAsInt(), o, samples.get(of), e.getAsJsonArray().get(2).getAsDouble());
                    } catch (RuntimeException wrong) {
                        errors.add(String.valueOf(wrong.getMessage()));
                    }
                }
                return Map.of("lacks", lacks, "errors", errors);
            }
            case "samples" -> {
                return keep(new Tone.Samples(shorts(given), channels(a.get(0)), (float) Math.clamp(number(a.get(1)), 3000, 384_000), true));
            }
            // decodeAudioData
            case "decode" -> {
                if (loading.get() >= MAX_LOADING) throw new IllegalStateException("over " + MAX_LOADING + " sounds wait to be loaded: await some first");
                if (waiting.addAndGet(given.length) > MAX_FILES && waiting.get() != given.length) {
                    waiting.addAndGet(-given.length);
                    throw new IllegalStateException("the sounds that wait to be unpacked hold over " + MAX_FILES + " bytes: await some first");
                }
                return work(() -> {
                    SoundFile f = new SoundFile(given);
                    int frames = (int) Math.min(MAX_SAMPLES, f.seconds * f.format.getSampleRate() + 8192), channels = f.format.getChannels();
                    if ((long) frames * channels * 2 > MAX_SAMPLES) throw new IOException("too long to be unpacked whole: play it with new Audio()");
                    UNPACKING.lock();
                    try (AudioStream s = f.open(0, false)) {
                        short[] all = new short[frames * channels];
                        int n = 0;
                        for (ByteBuffer b; n < all.length && (b = s.read(1 << 18)) != null && b.hasRemaining(); ) {
                            int k = Math.min(b.remaining() / 2, all.length - n);
                            b.asShortBuffer().get(all, n, k);
                            n += k;
                        }
                        return new Tone.Samples(java.util.Arrays.copyOf(all, n), channels, f.format.getSampleRate(), false);
                    } finally {
                        UNPACKING.unlock();
                    }
                }).whenComplete((got, e) -> waiting.addAndGet(-given.length)).thenApplyAsync(got -> Map.of("id", keep(got), "channels", got.channels(), "rate", got.rate(), "length", got.pcm().length / got.channels()), Minecraft.getInstance());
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

    /** Of the files named together those that are here, told once each; waits for the first. */
    private CompletableFuture<Object> ready(int id) {
        // Out of the list while it waits: asked twice, there would be two answers.
        Map<Integer, CompletableFuture<Double>> all = loads.remove(id);
        if (all == null) throw new IllegalArgumentException("no such files, or they are being waited for");
        return CompletableFuture.anyOf(all.values().stream().map(f -> f.handle((got, e) -> 0)).toArray(CompletableFuture[]::new)).thenApplyAsync(x -> {
            List<List<Object>> files = new ArrayList<>();
            all.entrySet().removeIf(e -> {
                if (!e.getValue().isDone()) return false;
                files.add(e.getValue().handle((seconds, wrong) -> wrong == null ? List.<Object>of(e.getKey(), seconds)
                        : List.<Object>of(e.getKey(), 0, String.valueOf((wrong.getCause() == null ? wrong : wrong.getCause()).getMessage()))).join());
                return true;
            });
            untold -= files.size();
            if (!all.isEmpty()) loads.put(id, all);
            return Map.of("id", id, "files", files);
        }, Minecraft.getInstance());
    }

    private void voice(int id, JsonObject o, @Nullable Tone.Samples of, double now) {
        Tone t = new Tone(o, of, now);
        Want w = want(id);
        w.from = now;
        w.since = clock();
        // One that is unpacked as it plays takes the change as it is; one that lies whole on the card begins anew where it is.
        if (w.playing != null && !w.playing.whole) w.tell(t);
        else {
            w.end();
            w.tone = t;
            start(w);
        }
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

    private int keep(Tone.Samples s) {
        if (s.pcm().length < s.channels()) throw new IllegalArgumentException("there is no sound in it");
        // Those let go that a waiting voice still has count as well.
        Set<Tone.Samples> held = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Want w : wanted.values()) if (w.tone != null && w.tone.samples() != null) held.add(w.tone.samples());
        long all = s.pcm().length;
        for (Tone.Samples x : samples.values()) if (!held.contains(x)) all += x.pcm().length;
        for (Tone.Samples x : held) all += x.pcm().length;
        for (var i = samples.values().iterator(); all * 2 > MAX_SAMPLES && i.hasNext(); ) {
            Tone.Samples old = i.next();
            if (!old.again() || held.contains(old)) continue;
            all -= old.pcm().length;
            i.remove();
        }
        if (all * 2 > MAX_SAMPLES) throw new IllegalStateException("the sounds a program unpacks to hold are at most " + MAX_SAMPLES + " bytes together, two a sample: play long ones with new Audio()");
        int id = numbers.incrementAndGet();
        samples.put(id, s);
        return id;
    }

    private Want want(int id) {
        if (!wanted.containsKey(id) && wanted.size() >= MAX_AHEAD) throw new IllegalStateException("over " + MAX_AHEAD + " sounds are wanted at once or ahead of their time");
        return wanted.computeIfAbsent(id, Want::new);
    }

    /** The file behind an address, from memory or read anew. */
    private CompletableFuture<SoundFile> file(String address) {
        synchronized (files) {
            if (files.get(address) instanceof SoundFile f) return CompletableFuture.completedFuture(f);
            if (pending.get(address) instanceof CompletableFuture<SoundFile> f) return f;
        }
        CompletableFuture<SoundFile> reading = work(() -> {
            SoundFile f = new SoundFile(Loader.bytes(address));
            synchronized (files) {
                files.put(address, f);
                long all = 0;
                for (SoundFile x : files.values()) all += x.size();
                for (var i = files.values().iterator(); files.size() > 1 && (all > MAX_FILES || files.size() > 256); i.remove()) all -= i.next().size();
            }
            return f;
        });
        synchronized (files) {
            pending.put(address, reading);
        }
        reading.whenComplete((f, e) -> {
            synchronized (files) {
                pending.remove(address, reading);
            }
        });
        return reading;
    }

    private Tone.Samples held(int id) {
        if (samples.get(id) instanceof Tone.Samples s) return s;
        throw new IllegalArgumentException("no such samples");
    }

    private <T> CompletableFuture<T> work(Callable<T> what) {
        if (loading.get() >= MAX_LOADING) throw new IllegalStateException("over " + MAX_LOADING + " sounds wait to be loaded: await some first");
        loading.incrementAndGet();
        return CompletableFuture.supplyAsync(() -> {
            boolean turn = false;
            try {
                reading.acquire();
                turn = true;
                return what.call();
            } catch (IOException e) {
                throw new UncheckedIOException(e.getMessage(), e);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            } finally {
                if (turn) reading.release();
                loading.decrementAndGet();
            }
        }, WORK);
    }

    @Override
    public void close() {
        OPEN.remove(this);
        wanted.values().forEach(Want::end);
        wanted.clear();
        for (Playing p : ENDED.keySet()) if (p.of == this) silence(p);
        samples.clear();
        loads.clear();
        synchronized (files) {
            files.clear();
        }
    }
}
