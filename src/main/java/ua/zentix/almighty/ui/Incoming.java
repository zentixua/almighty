package ua.zentix.almighty.ui;

import java.util.function.LongSupplier;

/**
 * What one client sends, counted before it is read: so many characters a second, and past that a message is dropped unread and
 * whole, never a piece out of it. What programs emit has a share of its own, so a program that talks too much takes no word from voice, a program's
 * state or an answer. Only {@link UiProtocol#emit}'s own form is an event here; whatever else a client makes up counts as the
 * rest. One thread.
 */
final class Incoming {
    /** Characters a second and at once, for events and for the rest each; a short message counts as {@link #LEAST}. */
    static final int PER_SECOND = 1 << 17, BURST = 1 << 17, LEAST = 256;
    private static final String EVENT = "{\"type\":\"" + UiProtocol.PROGRAM_EVENT + "\"";

    private final Allowance events, rest;
    private final UiProtocol.Pieces pieces = new UiProtocol.Pieces(UiProtocol.MAX_TO_SERVER);
    /** The share the message in pieces that is coming in counts against; null between such messages. */
    private Allowance open;
    private boolean dropping;

    Incoming(LongSupplier nanos) {
        events = new Allowance(PER_SECOND, BURST, nanos);
        rest = new Allowance(PER_SECOND, BURST, nanos);
    }

    /** The message this payload completes; null while more is to come, or when it is dropped. */
    UiProtocol.Message add(String payload) throws UiProtocol.Malformed {
        int size = Math.max(payload.length(), LEAST);
        if (!UiProtocol.isPiece(payload)) return share(payload, 0).begin(size) ? pieces.add(payload) : null;
        if (open == null) {
            open = share(payload, 1);
            dropping = !open.begin(size);
        } else if (!dropping) {
            open.charge(size);
        }
        boolean drop = dropping;
        if (UiProtocol.isLast(payload)) open = null;
        return drop ? null : pieces.add(payload);
    }

    private Allowance share(String payload, int from) {
        return payload.startsWith(EVENT, from) ? events : rest;
    }

    /** The events dropped since this was last asked. */
    int droppedEvents() {
        return events.dropped();
    }
}
