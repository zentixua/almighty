package ua.zentix.almighty.bridge;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * A call that has to know something before it is decided, and did nothing yet: {@link Dispatch} starts it over once
 * {@code until} is done, from its checks on, so it is decided by the rights, pauses and stops of that moment. It starts
 * over once; a call that still waits then is refused (503).
 */
public final class Waits extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final transient CompletableFuture<?> until;
    private final transient Executor on;

    /** {@code on}: runs the call again as it was begun (its thread, its change, the approval it runs by). */
    public Waits(CompletableFuture<?> until, Executor on) {
        super("The server could not find out what this call needs: nothing ran. Try again", null, false, false);
        this.until = until;
        this.on = on;
    }

    CompletableFuture<?> until() {
        return until;
    }

    Executor on() {
        return on;
    }
}
