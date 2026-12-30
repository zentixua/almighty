package ua.zentix.almighty.work;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

/**
 * The CPU time of the current thread, for what a rule or script is charged with. The wall clock also counts what is not
 * its work: a garbage collection stops every thread, and a busy machine takes the thread off its core. {@link
 * System#nanoTime} stays the measure of how long the tick was held, whoever held it.
 *
 * <p>Asking the system costs about 0.2 microseconds on Linux, more than a rule that is about something else, so a reading is
 * carried on by the wall clock for {@value #CARRIED} nanoseconds: a thread computes no faster than time passes, so a reading is
 * at most that much ahead, and a difference off by no more. The resolution is that of the system: nanoseconds on Linux, microseconds on macOS, on
 * Windows the clock interrupt (about 16 ms), so there a sum over many runs is right and one longer run's reading is not:
 * compare sums, and never charge more than the wall clock shows (a rule close to its budget may still be over it there by one
 * step).
 */
public final class CpuTime {
    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private static final boolean SUPPORTED = THREADS.isCurrentThreadCpuTimeSupported();
    private static final long CARRIED = 20_000;

    /** A thread's last reading of the system, and when it was made. */
    private static final class Reading {
        private long wall = System.nanoTime() - CARRIED, cpu;
    }

    private static final ThreadLocal<Reading> LAST = ThreadLocal.withInitial(Reading::new);

    private CpuTime() {}

    /** Nanoseconds, only for differences on one thread; the wall clock where the JVM does not measure CPU time or was told not to. */
    public static long nanos() {
        Reading last = LAST.get();
        // After it: a thread's first reading must be older than what is carried on.
        long now = System.nanoTime();
        if (now - last.wall < CARRIED) return last.cpu + (now - last.wall);
        long nanos = SUPPORTED ? THREADS.getCurrentThreadCpuTime() : -1;
        if (nanos < 0) return now;
        last.wall = now;
        return last.cpu = nanos;
    }
}
