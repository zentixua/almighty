package ua.zentix.almighty.policy.effect;

import ua.zentix.almighty.policy.Facts;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What each recent call's commands were decided on, kept by the call's change for its receipt's facts
 * ({@link Facts.Described}), so it never reads command text. Only what the receipt needs is kept, not the effects:
 * the bounded facts. The oldest calls go first
 * past {@link #MAX}. Thread-safe (recorded on the server thread, read by the call's listeners).
 */
public final class DecidedCalls {
    /** Calls kept: far more than wait for a receipt at once. */
    static final int MAX = 512;

    private static final class Call {
        final Facts.Described facts = new Facts.Described();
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
        for (Effect e : effects) c.facts.add(e, requesterName);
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
