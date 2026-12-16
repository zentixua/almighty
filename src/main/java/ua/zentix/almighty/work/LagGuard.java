package ua.zentix.almighty.work;

/**
 * Lag guard (plan 4.11): when the server's tick (its average tick time, or the measured tick period while it falls
 * behind its rate: {@link TickRate#guardMspt}) stays above the target tick length (50 ms at 20 ticks per
 * second; follows {@code /tick rate}) for {@value #HOLD_MS} ms, the GM budget drops to a quarter until it stays below
 * that for as long. GM work then deepens the lag less, yet builds and views still progress. The margin above the target
 * and the hold are the owner's defaults (G3: a modpack server that runs a little slow need not keep every rule paused);
 * the budget cut itself is the stability part and always applies once the guard is on.
 */
public final class LagGuard {
    public static final long HOLD_MS = 10_000;

    private boolean lagging;
    /** Since when the average has been on the other side of the threshold; -1 if it is on the current side. */
    private long crossedSince = -1;

    /** Feed the average mspt and the target tick length at {@code nowMs}; returns true if the state changed. */
    public boolean update(double mspt, double targetMspt, long nowMs) {
        return update(mspt, targetMspt, nowMs, 0, HOLD_MS);
    }

    /**
     * The same with the owner's defaults (G3, {@code [defaults] lag_margin_ms}, {@code lag_hold_seconds}): the guard trips
     * {@code marginMs} above the target and changes after {@code holdMs} on the other side.
     */
    public boolean update(double mspt, double targetMspt, long nowMs, double marginMs, long holdMs) {
        boolean over = mspt > targetMspt + marginMs;
        if (over == lagging) {
            crossedSince = -1;
            return false;
        }
        if (crossedSince < 0) crossedSince = nowMs;
        if (nowMs - crossedSince < holdMs) return false;
        lagging = over;
        crossedSince = -1;
        return true;
    }

    /**
     * Turn the guard on now, as if ticks had run long for the hold (a start after the server crashed, #654); it turns off
     * as usual once ticks stay below the threshold for the hold. Returns true if the state changed.
     */
    public boolean trip() {
        crossedSince = -1;
        if (lagging) return false;
        lagging = true;
        return true;
    }

    /**
     * Whether the previous run ended in a crash or a kill (#654), from the {@code server} stream's kept events (oldest
     * first) and the newest vanilla crash report's time ({@code crash-reports/crash-*-server.txt}, ms; 0: none). Its
     * newest event is not a {@code stop} (killed, or halted while its tick hung), or a crash report was written between
     * its {@code start} and that {@code stop} (vanilla's watchdog and a crash in the tick loop both write one before the
     * stop; the watchdog's {@code System.exit} can still let the server stop as usual once a slow tick ends). The window
     * keeps out reports of other runs sharing the folder (another world of the same game directory). A new world (no
     * events) did not crash; with its {@code start} no longer kept, only the newest event tells.
     */
    public static boolean crashedBefore(java.util.List<com.google.gson.JsonObject> serverEvents, long newestCrashReportMs) {
        if (serverEvents.isEmpty()) return false;
        com.google.gson.JsonObject newest = serverEvents.get(serverEvents.size() - 1);
        if (!"stop".equals(type(newest))) return true;
        long stopped = time(newest);
        for (int i = serverEvents.size() - 1; i >= 0; i--) {
            com.google.gson.JsonObject e = serverEvents.get(i);
            if ("start".equals(type(e))) return newestCrashReportMs > time(e) && newestCrashReportMs <= stopped;
        }
        return false;
    }

    private static long time(com.google.gson.JsonObject e) {
        return e.get("time") instanceof com.google.gson.JsonPrimitive t && t.isNumber() ? t.getAsLong() : 0;
    }

    private static String type(com.google.gson.JsonObject e) {
        return e.get("type") instanceof com.google.gson.JsonPrimitive t ? t.getAsString() : null;
    }

    public boolean lagging() {
        return lagging;
    }
}
