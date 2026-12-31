package ua.zentix.almighty.diagnose;

import jdk.jfr.Event;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Name;
import jdk.jfr.StackTrace;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingStream;
import jdk.jfr.consumer.RecordedThread;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/**
 * What slows a thread of the game down, by mod: Java's own recorder (JDK Flight Recorder) read inside the game from
 * {@link #start} to {@link #stop}. Used for a client's render thread ({@code client/diagnose}) and, from a script, for
 * the server's thread.
 *
 * <p>Own code, because nothing ready fits: spark has no interface for its profiler and on NeoForge counts code a mixin
 * put into a game class as the game's; the other profilers lack a loader or a licence.
 *
 * <p>Which events are recorded stands here and no caller chooses it: Java's ready "profile" set also records the
 * computer's environment variables. The recorder keeps its working data in a folder of its own under the temporary
 * folder while it runs and deletes it itself.
 */
public final class Profile implements AutoCloseable {
    public static final String CLIENT = "Render thread", SERVER = "Server thread";
    /** What a recording keeps in memory grows with its time. */
    public static final int MAX_SECONDS = 120;
    /** 1 ms gave seven times the samples and the same answer. */
    private static final Duration PERIOD = Duration.ofMillis(10);
    private static final int MODS = 8, CHAINS = 2, METHODS = 3;
    /** Fewer laps than this name no slow ones. */
    private static final int ENOUGH_LAPS = 20;

    /** One frame of a client or one tick of a server. */
    @Name("almighty.Lap")
    @StackTrace(false)
    static final class Lap extends Event {}

    /**
     * The laps of one thread, told by its loop; costs a field read while nothing records. Their lengths alone can be kept all
     * the time, on the loop's thread ({@link #keep}, {@link #take}): the recorder costs too much for that.
     */
    public static final class Laps {
        private static final AtomicInteger RECORDING = new AtomicInteger();
        /** More than a span of a very fast client holds; past it a lap is not kept. */
        private static final int KEPT = 8192;
        private Lap lap;
        private double[] lengths;
        private int count;
        private long last;

        public void start() {
            if (RECORDING.get() == 0) return;
            lap = new Lap();
            lap.begin();
        }

        public void end() {
            if (lap == null) return;
            lap.commit();
            lap = null;
        }

        /** For a loop that is always in a lap: a client's frames. */
        public void next() {
            end();
            start();
            if (lengths == null) return;
            long now = System.nanoTime();
            if (last != 0 && count < KEPT) {
                if (count == lengths.length) lengths = Arrays.copyOf(lengths, count * 2);
                lengths[count++] = (now - last) / 1e6;
            }
            last = now;
        }

        /** From now on the lengths are kept, or no longer. */
        public void keep(boolean on) {
            lengths = on ? new double[512] : null;
            count = 0;
            last = 0;
        }

        /** The lengths since this was last asked, ms. */
        public double[] take() {
            double[] out = lengths == null ? new double[0] : Arrays.copyOf(lengths, count);
            count = 0;
            return out;
        }
    }

    public static final Laps FRAMES = new Laps(), TICKS = new Laps();

    private record Span(Instant from, Instant to) {
        boolean has(Instant t) {
            return !t.isBefore(from) && !t.isAfter(to);
        }

        double ms() {
            return Duration.between(from, to).toNanos() / 1e6;
        }
    }

    private record Sample(Instant at, Blame blame, boolean inNative, long bytes) {}

    private final RecordingStream stream = new RecordingStream();
    private final String thread;
    private final long started = System.nanoTime();
    private final List<Sample> time = new ArrayList<>(), garbage = new ArrayList<>();
    private final List<Span> laps = new ArrayList<>(), pauses = new ArrayList<>();
    private final List<Float> gameLoad = new ArrayList<>(), machineLoad = new ArrayList<>();
    private long heapAfterGc = -1;
    private boolean closed;

    private Profile(String thread) {
        this.thread = thread;
        for (String event : List.of("jdk.ExecutionSample", "jdk.NativeMethodSample")) {
            stream.enable(event).withPeriod(PERIOD);
            stream.onEvent(event, e -> {
                if (here(e.getThread("sampledThread"))) time.add(new Sample(e.getStartTime(), Blame.of(e.getStackTrace()), event.contains("Native"), 0));
            });
        }
        stream.enable("jdk.ObjectAllocationSample").with("throttle", "300/s");
        // A thread's first sample carries all it allocated before the recording.
        Set<Long> seen = new HashSet<>();
        stream.onEvent("jdk.ObjectAllocationSample", e -> {
            if (here(e.getThread()) && !seen.add(e.getThread().getId())) {
                garbage.add(new Sample(e.getStartTime(), Blame.of(e.getStackTrace()), false, e.getLong("weight")));
            }
        });
        stream.enable("jdk.GCPhasePause").withoutThreshold();
        stream.onEvent("jdk.GCPhasePause", e -> pauses.add(span(e)));
        stream.enable("jdk.GCHeapSummary");
        stream.onEvent("jdk.GCHeapSummary", e -> {
            if ("After GC".equals(e.getString("when"))) heapAfterGc = e.getLong("heapUsed");
        });
        stream.enable("jdk.CPULoad").withPeriod(Duration.ofSeconds(1));
        stream.onEvent("jdk.CPULoad", e -> {
            gameLoad.add(e.getFloat("jvmUser") + e.getFloat("jvmSystem"));
            machineLoad.add(e.getFloat("machineTotal"));
        });
        stream.enable(Lap.class).withoutThreshold();
        stream.onEvent("almighty.Lap", e -> {
            if (here(e.getThread())) laps.add(span(e));
        });
    }

    /** Starts recording the thread of that name; the caller stops or closes it. */
    public static Profile start(String thread) {
        if (!FlightRecorder.isAvailable()) throw new IllegalStateException("this Java has no Flight Recorder");
        Profile p = new Profile(thread);
        p.stream.startAsync();
        Laps.RECORDING.incrementAndGet();
        return p;
    }

    /** Records for so long on the caller's own time (a script's thread, never the game's) and answers as {@link #stop}. */
    public static Map<String, Object> record(String thread, double seconds) throws InterruptedException {
        checkSeconds(seconds);
        try (Profile p = start(thread)) {
            Thread.sleep((long) (seconds * 1000));
            return p.stop();
        }
    }

    public static void checkSeconds(double seconds) {
        if (!(seconds > 0 && seconds <= MAX_SECONDS)) throw new IllegalArgumentException("seconds: a number above 0, at most " + MAX_SECONDS);
    }

    /** Ends the recording and tells what it saw, as plain maps, lists and numbers. */
    public Map<String, Object> stop() {
        if (closed) throw new IllegalStateException("this recording has ended");
        double seconds = (System.nanoTime() - started) / 1e9;
        // Returns once every event is read; from then on the lists are this thread's alone.
        stream.stop();
        close();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("seconds", round(seconds));
        out.put("laps", laps(seconds));
        out.put("samples", time.size());
        out.put("time", byMod(time, s -> 1));
        out.put("slow", slow());
        out.put("garbage_mb_s", round(garbage.stream().mapToLong(Sample::bytes).sum() / 1e6 / seconds));
        out.put("garbage", byMod(garbage, Sample::bytes));
        out.put("memory", memory());
        out.put("cpu", Map.of("game", percent(gameLoad), "machine", percent(machineLoad)));
        return out;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        Laps.RECORDING.decrementAndGet();
        stream.close();
    }

    private boolean here(RecordedThread t) {
        return t != null && thread.equals(t.getJavaName());
    }

    private static Span span(RecordedEvent e) {
        return new Span(e.getStartTime(), e.getEndTime());
    }

    private Map<String, Object> laps(double seconds) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", laps.size());
        out.put("per_second", round(laps.size() / seconds));
        double[] ms = laps.stream().mapToDouble(Span::ms).sorted().toArray();
        if (ms.length == 0) return out;
        out.put("median_ms", round(at(ms, 50)));
        out.put("p95_ms", round(at(ms, 95)));
        out.put("p99_ms", round(at(ms, 99)));
        out.put("longest_ms", round(ms[ms.length - 1]));
        return out;
    }

    /** The slow laps apart: what a stutter is made of. */
    private Map<String, Object> slow() {
        if (laps.size() < ENOUGH_LAPS) return Map.of("count", 0);
        double[] ms = laps.stream().mapToDouble(Span::ms).sorted().toArray();
        double from = Math.max(2 * at(ms, 50), at(ms, 95));
        List<Span> slow = laps.stream().filter(l -> l.ms() >= from).toList();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", slow.size());
        out.put("from_ms", round(from));
        out.put("with_gc", slow.stream().filter(l -> pauses.stream().anyMatch(p -> l.has(p.from()))).count());
        out.put("time", byMod(time.stream().filter(s -> slow.stream().anyMatch(l -> l.has(s.at()))).toList(), s -> 1));
        return out;
    }

    private Map<String, Object> memory() {
        Map<String, Object> out = new LinkedHashMap<>();
        Runtime r = Runtime.getRuntime();
        out.put("max_mb", r.maxMemory() >> 20);
        out.put("used_mb", (r.totalMemory() - r.freeMemory()) >> 20);
        if (heapAfterGc >= 0) out.put("after_gc_mb", heapAfterGc >> 20);
        out.put("gc_pauses", pauses.size());
        out.put("gc_ms", round(pauses.stream().mapToDouble(Span::ms).sum()));
        out.put("gc_longest_ms", round(pauses.stream().mapToDouble(Span::ms).max().orElse(0)));
        return out;
    }

    private static List<Map<String, Object>> byMod(List<Sample> samples, ToLongFunction<Sample> weight) {
        double all = samples.stream().mapToLong(weight).sum();
        Map<String, List<Sample>> mods = samples.stream().collect(Collectors.groupingBy(s -> s.blame().mod()));
        List<Map<String, Object>> out = new ArrayList<>();
        mods.forEach((mod, of) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("mod", mod);
            row.put("percent", round(100 * of.stream().mapToLong(weight).sum() / all));
            row.put("native", Math.round(100.0 * of.stream().filter(Sample::inNative).count() / of.size()));
            row.put("chain", most(of, CHAINS, Blame::chain));
            row.put("methods", most(of, METHODS, Blame::method));
            out.add(row);
        });
        out.sort(Comparator.comparingDouble(row -> -(double) row.get("percent")));
        return List.copyOf(out.subList(0, Math.min(MODS, out.size())));
    }

    private static List<String> most(List<Sample> samples, int n, Function<Blame, String> what) {
        return samples.stream().collect(Collectors.groupingBy(s -> what.apply(s.blame()), Collectors.counting())).entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(n)
                .map(e -> e.getKey() + " x" + e.getValue()).toList();
    }

    static double at(double[] sorted, int percent) {
        return sorted[Math.min(sorted.length - 1, sorted.length * percent / 100)];
    }

    private static double percent(List<Float> loads) {
        return round(100 * loads.stream().mapToDouble(Float::doubleValue).average().orElse(0));
    }

    private static double round(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
