package ua.zentix.almighty.work;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;

/**
 * The CPU time of the current thread, for what a rule or script is charged with. The wall clock also counts what is not
 * its work: a garbage collection stops every thread, and a busy machine takes the thread off its core. {@link
 * System#nanoTime} stays the measure of how long the tick was held, whoever held it.
 *
 * <p>A reading costs about 0.2 microseconds on Linux. The resolution is that of the system: nanoseconds on Linux,
 * microseconds on macOS, on Windows the clock interrupt (about 16 ms), so there a sum over many runs is right and one
 * short run's reading is not: compare sums, and never charge more than the wall clock shows
 * (a rule close to its budget may still be over it there by one step).
 */
public final class CpuTime {
    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();
    private static final boolean SUPPORTED = THREADS.isCurrentThreadCpuTimeSupported();

    private CpuTime() {}

    /** Nanoseconds, only for differences on one thread; the wall clock where the JVM does not measure CPU time or was told not to. */
    public static long nanos() {
        long nanos = SUPPORTED ? THREADS.getCurrentThreadCpuTime() : -1;
        return nanos >= 0 ? nanos : System.nanoTime();
    }
}
