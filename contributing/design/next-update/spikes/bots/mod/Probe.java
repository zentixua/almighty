package ua.zentix.almighty.bot;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** SPIKE measurements: times by kind, and every chunk load that happens inside a call of ours (stack check). */
public final class Probe {
    private Probe() {}

    private static final Map<String, long[]> TIMES = new TreeMap<>();
    private static final Map<String, Integer> COUNT = new TreeMap<>();
    public static volatile int loads, loadsInEngine, loadsInBotTick, loadsInRespawn;
    public static volatile String lastStack = "";
    private static boolean listening;

    public static synchronized void add(String kind, long nanos) {
        int n = COUNT.merge(kind, 1, Integer::sum);
        long[] a = TIMES.computeIfAbsent(kind, k -> new long[1024]);
        if (n > a.length) TIMES.put(kind, a = Arrays.copyOf(a, a.length * 2));
        a[n - 1] = nanos;
    }

    public static synchronized void reset() {
        TIMES.clear();
        COUNT.clear();
        loads = loadsInEngine = loadsInBotTick = loadsInRespawn = 0;
    }

    public static synchronized String report() {
        StringBuilder s = new StringBuilder();
        COUNT.forEach((k, n) -> {
            long[] a = Arrays.copyOf(TIMES.get(k), n);
            Arrays.sort(a);
            s.append(String.format(Locale.ROOT, "%n    %-22s n=%-6d avg %8.1f us  p50 %8.1f  p99 %8.1f  max %8.1f", k, n, Arrays.stream(a).average().orElse(0) / 1e3,
                    a[n / 2] / 1e3, a[Math.min(n - 1, n * 99 / 100)] / 1e3, a[n - 1] / 1e3));
        });
        return s + String.format(Locale.ROOT, "%n    chunk loads seen %d, inside the engine %d, inside a bot tick %d, in vanilla's respawn %d", loads, loadsInEngine, loadsInBotTick, loadsInRespawn);
    }

    /** A synchronous load runs the load event inside getChunk's caller, so the caller is on this stack. */
    static void loaded() {
        loads++;
        // A dead bot's respawn is vanilla's PlayerList.respawn, which loads the spawn as it does for every player.
        for (StackTraceElement e : Thread.currentThread().getStackTrace()) if (e.getClassName().endsWith(".PlayerList") && e.getMethodName().equals("respawn")) {
            loadsInRespawn++;
            return;
        }
        for (StackTraceElement e : Thread.currentThread().getStackTrace()) {
            if (e.getClassName().startsWith("ua.zentix.almighty.engine.") || e.getClassName().endsWith(".PathWalk")) {
                loadsInEngine++;
                lastStack = Arrays.toString(Thread.currentThread().getStackTrace());
                return;
            }
            if (e.getClassName().endsWith(".bot.Bot") && e.getMethodName().equals("tick")) {
                loadsInBotTick++;
                lastStack = Arrays.toString(Thread.currentThread().getStackTrace());
                return;
            }
        }
    }

    public static synchronized void listen() {
        if (listening) return;
        listening = true;
        //? if neoforge {
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.level.ChunkEvent.Load e) -> { if (!e.getLevel().isClientSide()) loaded(); });
        //?} else
        /*net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> loaded());*/
    }

    /** Positive control: a synchronous load made from a bot tick's stack must be seen by the detector. */
    static void loadOnPurpose(net.minecraft.server.level.ServerLevel level, int cx, int cz) {
        level.getChunk(cx, cz);
    }
}
