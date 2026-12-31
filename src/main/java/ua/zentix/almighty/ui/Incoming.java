package ua.zentix.almighty.ui;

import java.util.function.LongSupplier;

/**
 * What one client sends, counted before it is read: so many characters a second, and past that a message is dropped unread and
 * whole, never a piece out of it. What programs emit has a share of its own, so a program that talks too much takes no word from voice, a program's
 * state or an answer. A part of a file is counted by neither: it is read only when the server asked for it, one message for
 * each question. Only {@link UiProtocol#emit}'s own form is an event or a part here; whatever else a client makes up counts
 * as the rest. One thread.
 */
final class Incoming {
    /** Characters a second and at once, for events and for the rest each; a short message counts as {@link #LEAST}. */
    static final int PER_SECOND = 1 << 17, BURST = 1 << 17, LEAST = 256;
    private static final String EVENT = "{\"type\":\"" + UiProtocol.PROGRAM_EVENT + "\"";

    private static final String PART = "{\"type\":\"" + UiProtocol.MEDIA_DATA + "\"";

    private final Allowance events, rest;
    private final UiProtocol.Pieces pieces = new UiProtocol.Pieces(UiProtocol.MAX_TO_SERVER), parts = new UiProtocol.Pieces(UiProtocol.MAX_PART_MESSAGE);
    /** A message in pieces is coming in; the share it counts against, null for a part; and whether it is dropped. */
    private boolean open, dropping;
    private Allowance share;
    /** A part was asked for and has not begun to come. */
    private boolean wanted;

    Incoming(LongSupplier nanos) {
        events = new Allowance(PER_SECOND, BURST, nanos);
        rest = new Allowance(PER_SECOND, BURST, nanos);
    }

    /** The server asks for a part of a file: the next message that brings one is read. */
    void want() {
        wanted = true;
    }

    /** The message this payload completes; null while more is to come, or when it is dropped. */
    UiProtocol.Message add(String payload) throws UiProtocol.Malformed {
        int size = Math.max(payload.length(), LEAST);
        boolean piece = UiProtocol.isPiece(payload);
        if (piece && open) {
            if (!dropping && share != null) share.charge(size);
            boolean drop = dropping, part = share == null;
            open = !UiProtocol.isLast(payload);
            return drop ? null : (part ? parts : pieces).add(payload);
        }
        int from = piece ? 1 : 0;
        boolean part = payload.startsWith(PART, from);
        Allowance counted = part ? null : payload.startsWith(EVENT, from) ? events : rest;
        boolean drop = part ? !wanted : !counted.begin(size);
        if (part) wanted = false;
        if (piece) {
            open = !UiProtocol.isLast(payload);
            share = counted;
            dropping = drop;
        }
        return drop ? null : (part ? parts : pieces).add(payload);
    }

    /** The events dropped since this was last asked. */
    int droppedEvents() {
        return events.dropped();
    }
}
