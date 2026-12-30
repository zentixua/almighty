package ua.zentix.almighty.policy.effect;

import ua.zentix.almighty.policy.Facts;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What each recent call did, kept by its change for its receipt: what its commands were decided on
 * ({@link Facts.Described}, so a receipt never reads command text) and whether it did more than look ({@link #acted}).
 * Only what the receipt needs is kept, not the effects: the bounded facts. The oldest calls go first
 * past {@link #MAX}. Thread-safe (recorded on the server thread, read by the call's listeners).
 */
public final class DecidedCalls {
    /** Calls kept: far more than wait for a receipt at once. */
    static final int MAX = 512;

    private static final class Call {
        /** Null until a command of it was decided by effect. */
        volatile Facts.Described facts;
        volatile boolean acted;
    }

    private final Map<Long, Call> calls = java.util.Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Call> eldest) {
            return size() > MAX;
        }
    });

    /** Commands of the call that made {@code change} were decided on {@code effects} (a function's lines at their turn). */
    public void record(long change, List<Effect> effects, String requesterName) {
        if (change <= 0 || effects.isEmpty()) return;
        Call c = calls.computeIfAbsent(change, k -> new Call());
        synchronized (c) {
            if (c.facts == null) c.facts = new Facts.Described();
        }
        for (Effect e : effects) c.facts.add(e, requesterName);
    }

    /**
     * A call with effects recorded under {@code change} succeeded: the change's own call, or one a script made
     * ({@code Change.joinsCalls}). {@code commands}: it ran commands, which may all have only looked; those run without a
     * decision (in-process) count as acts.
     */
    public void done(long change, boolean commands) {
        if (change <= 0) return;
        Facts.Described f = commands ? facts(change) : null;
        if (f != null && !f.acts()) return;
        calls.computeIfAbsent(change, k -> new Call()).acted = true;
    }

    /** Whether a call recorded under {@code change} did more than look or speak ({@link #done}). */
    public boolean acted(long change) {
        Call c = calls.get(change);
        return c != null && c.acted;
    }

    /** The described commands of the call that made {@code change}; null when none were decided or it is gone. */
    public Facts.Described facts(long change) {
        Call c = calls.get(change);
        return c == null ? null : c.facts;
    }

    int size() {
        return calls.size();
    }
}
