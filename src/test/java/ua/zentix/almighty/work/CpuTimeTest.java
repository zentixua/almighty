package ua.zentix.almighty.work;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** What {@link CpuTime} promises rules and scripts: work counts, waiting does not, however often it is asked. */
class CpuTimeTest {
    @Test
    void workCountsAndWaitingDoesNot() throws Exception {
        assumeTrue(java.lang.management.ManagementFactory.getThreadMXBean().isCurrentThreadCpuTimeSupported());
        long start = CpuTime.nanos();
        Thread.sleep(200);
        long waited = CpuTime.nanos() - start;
        assertTrue(waited < 100_000_000L, "a wait of 200 ms counted as " + waited + " ns");
        // Asked all the time, as a run's deadline is: the carried readings add up to the system's.
        var threads = java.lang.management.ManagementFactory.getThreadMXBean();
        long own = CpuTime.nanos(), system = threads.getCurrentThreadCpuTime();
        for (long end = system + 50_000_000L; threads.getCurrentThreadCpuTime() < end; ) CpuTime.nanos();
        long counted = CpuTime.nanos() - own, real = threads.getCurrentThreadCpuTime() - system;
        assertTrue(Math.abs(counted - real) < 5_000_000L, counted + " ns counted of " + real);
    }
}
