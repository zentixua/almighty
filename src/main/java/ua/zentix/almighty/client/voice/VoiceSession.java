package ua.zentix.almighty.client.voice;

/**
 * One player's voice messages as a state machine, plain Java (unit-tested without the game; the client calls it on
 * its main thread only). Idle → Recording (live words) → Finishing (the final words after the commit) → Sent (2 s)
 * → Idle; Esc cancels while recording or finishing; an error shows for a few seconds. The key is read as its state
 * each tick ({@link #key}), so only a real press counts, never the keyboard's auto-repeat: a press starts; released
 * after {@link #HOLD_MS} it was push-to-talk and sends; a shorter tap keeps recording until the next press sends.
 * A recording shorter than {@link #MIN_RECORDING_MS} is dropped silently (a double tap). A recording stops by itself at its cap
 * (60 s, or what the server reserved). Every utterance has its own number: late events of an earlier one are ignored.
 */
public final class VoiceSession {
    public enum State { IDLE, RECORDING, FINISHING, SENT, CANCELLED, ERROR }

    /** What the session asks of the client: microphone, provider connection, server messages. */
    public interface Effects {
        /** Start capturing for utterance {@code id} (and ask the server for a token). */
        void start(int id);

        /** Stop capturing and commit what was said (the provider answers with the final words). */
        void stop(int id);

        /**
         * Utterance {@code id} is over: stop capturing, close the connection. {@code outcome}: {@code sent},
         * {@code cancelled} or {@code error:<key>}; {@code textLength}: the characters sent (0 unless sent).
         */
        void abort(int id, String outcome, int textLength);

        /** Send the final words to the game master. */
        void send(String text);
    }

    public static final int DEFAULT_CAP_SECONDS = 60;
    /** A press held at least this long was push-to-talk: releasing it sends. */
    public static final long HOLD_MS = 400;
    /** A recording stopped sooner than this is dropped without a word: nothing was said yet. */
    public static final long MIN_RECORDING_MS = 300;
    /** How long to wait for the final words after the commit before using the last live words. */
    public static final long FINISH_MS = 6_000;
    /**
     * After the stop, with everything already committed and no live words: how long to wait for the provider's answer
     * to the final commit (it answers within ~50 ms, an empty commit when nothing was left) before sending anyway.
     */
    public static final long QUIET_FINISH_MS = 500;
    /** After a non-empty commit while finishing: how long to wait in case another segment's commit follows. */
    public static final long SETTLE_MS = 300;
    public static final long SENT_MS = 2_000;
    public static final long CANCELLED_MS = 1_500;
    public static final long ERROR_MS = 5_000;
    /** Longest text sent (the server's limit, as {@code /gm}). */
    public static final int MAX_TEXT = 256;

    private final Effects effects;
    private State state = State.IDLE;
    private int id;
    private long startedAt;
    /** The key's state at the last {@link #key} call, and whether its current press started this recording. */
    private boolean keyDown;
    private boolean pressStarted;
    private long until;
    private int capSeconds = DEFAULT_CAP_SECONDS;
    private String partial = "";
    private final StringBuilder committed = new StringBuilder();
    private String error;
    private String sent;

    public VoiceSession(Effects effects) {
        this.effects = effects;
    }

    public State state() {
        return state;
    }

    public int id() {
        return id;
    }

    /** Recording or finishing: the utterance still runs (Esc cancels it). */
    public boolean active() {
        return state == State.RECORDING || state == State.FINISHING;
    }

    /** The words so far: committed segments, then the live partial. */
    public String text() {
        String c = committed.toString().strip();
        String p = partial.strip();
        if (c.isEmpty()) return p;
        return p.isEmpty() ? c : c + " " + p;
    }

    /** The error key while in {@link State#ERROR}. */
    public String error() {
        return error;
    }

    /** The text last sent (shown with "Sent"). */
    public String sent() {
        return sent;
    }

    /** Seconds the recording has left before its cap. */
    public int secondsLeft(long now) {
        if (state != State.RECORDING) return 0;
        return (int) Math.max(0, (startedAt + capSeconds * 1000L - now + 999) / 1000);
    }

    /**
     * The key's physical state, every tick: only its transitions act. Down while idle starts; down while recording
     * stops and sends; up after a press that started the recording and lasted {@link #HOLD_MS} stops and sends.
     */
    public void key(boolean down, long now) {
        if (down == keyDown) return;
        keyDown = down;
        if (down) press(now);
        else if (pressStarted && state == State.RECORDING && now - startedAt >= HOLD_MS) stop(now);
        if (!down) pressStarted = false;
    }

    /**
     * The key's state while voice is not offered (no server feature yet, or none): recorded without acting, so a key
     * still held when voice becomes available starts nothing until it is released and pressed again.
     */
    public void observeKey(boolean down) {
        keyDown = down;
        pressStarted = false;
    }

    /**
     * Voice went away (leaving the server, or the server turned it off mid-utterance): an utterance still running is
     * dropped without sending, and the key is forgotten, so nothing keeps streaming once the key is no longer read.
     */
    public void voiceOff() {
        if (active()) {
            effects.abort(id, "cancelled", 0);
            state = State.IDLE;
        }
        resetKey();
    }

    /** Forget the key's state (leaving a server): the next press on the next server is a fresh press. */
    public void resetKey() {
        keyDown = false;
        pressStarted = false;
    }

    /** One press (the key went down). */
    public void press(long now) {
        switch (state) {
            case IDLE, SENT, CANCELLED, ERROR -> {
                begin(now);
                pressStarted = true;
            }
            case RECORDING -> {
                pressStarted = false;
                stop(now);
            }
            case FINISHING -> { /* the final words are on their way */ }
        }
    }

    /** Esc: true if it cancelled an utterance (the caller consumes the key). */
    public boolean escape(long now) {
        if (!active()) return false;
        effects.abort(id, "cancelled", 0);
        state = State.CANCELLED;
        until = now + CANCELLED_MS;
        return true;
    }

    /** The server reserved fewer seconds than the default cap. */
    public void cap(int utterance, int seconds) {
        if (utterance == id && seconds > 0) capSeconds = Math.min(DEFAULT_CAP_SECONDS, seconds);
    }

    public void partial(int utterance, String text) {
        partial(utterance, text, 0);
    }

    /** Live words of the segment not yet committed (they may still change); while finishing, wait for their commit. */
    public void partial(int utterance, String text, long now) {
        if (utterance != id || !active()) return;
        partial = text == null ? "" : text;
        if (state == State.FINISHING && !partial.isBlank() && now > 0) until = Math.max(until, now + FINISH_MS);
    }

    /**
     * A committed segment: frozen, joined after the earlier ones. The provider commits on its own (silence, the end of
     * a turn) and once more for the client's final commit: while finishing, an empty commit is that answer with nothing
     * left, so the message goes at once; a non-empty one may be the tail, so the message goes after a short settle.
     */
    public void committed(int utterance, String text, long now) {
        if (utterance != id || !active()) return;
        boolean words = text != null && !text.isBlank();
        if (words) {
            if (!committed.isEmpty()) committed.append(' ');
            committed.append(text.strip());
        }
        partial = "";
        if (state == State.FINISHING) {
            if (!words) finish(now);
            else until = now + SETTLE_MS;
        }
    }

    /** The provider's connection ended (after a commit it means no more words will come). */
    public void closed(int utterance, long now) {
        if (utterance != id) return;
        if (state == State.FINISHING) finish(now);
        else if (state == State.RECORDING) fail("network", now);
    }

    /** Something failed for this utterance: the microphone, the token, the provider. */
    public void failed(int utterance, String key, long now) {
        if (utterance != id || !active()) return;
        // The provider giving up on an utterance that brought back no words after we stopped it (too little audio):
        // nothing was heard, not a failure worth a red line.
        if (state == State.FINISHING && text().isEmpty() && (key.equals("provider") || key.equals("nothing_heard"))) {
            quiet("error:nothing_heard");
            return;
        }
        // The provider failing on the final commit after words were committed: send what was committed.
        if (state == State.FINISHING && !committed.isEmpty() && (key.equals("provider") || key.equals("nothing_heard"))) {
            partial = "";
            finish(now);
            return;
        }
        fail(key, now);
    }

    /** End the utterance without a status line. */
    private void quiet(String outcome) {
        effects.abort(id, outcome, 0);
        state = State.IDLE;
    }

    /** The server did not take the message (it told the player why in chat). */
    public void notSent(long now) {
        if (state == State.SENT) {
            state = State.ERROR;
            error = "not_sent";
            until = now + ERROR_MS;
        }
    }

    public void tick(long now) {
        switch (state) {
            case RECORDING -> {
                if (now - startedAt >= capSeconds * 1000L) stop(now);
            }
            case FINISHING -> {
                if (now >= until) finish(now);
            }
            case SENT, CANCELLED, ERROR -> {
                if (now >= until) state = State.IDLE;
            }
            case IDLE -> { }
        }
    }

    private void begin(long now) {
        id++;
        state = State.RECORDING;
        startedAt = now;
        capSeconds = DEFAULT_CAP_SECONDS;
        partial = "";
        committed.setLength(0);
        error = null;
        sent = null;
        effects.start(id);
    }

    private void stop(long now) {
        if (now - startedAt < MIN_RECORDING_MS) {
            quiet("cancelled");
            return;
        }
        state = State.FINISHING;
        // Everything already committed (the speaker paused before releasing): only the answer to the final commit is due.
        until = now + (partial.isBlank() && !committed.isEmpty() ? QUIET_FINISH_MS : FINISH_MS);
        effects.stop(id);
    }

    private void finish(long now) {
        String text = text();
        if (text.isEmpty()) {
            fail("nothing_heard", now);
            return;
        }
        text = clip(text);
        effects.abort(id, "sent", text.length());
        sent = text;
        effects.send(text);
        state = State.SENT;
        until = now + SENT_MS;
    }

    private void fail(String key, long now) {
        effects.abort(id, "error:" + key, 0);
        state = State.ERROR;
        error = key;
        until = now + ERROR_MS;
    }

    /** At most {@link #MAX_TEXT} characters, cut at a word where possible. */
    static String clip(String text) {
        if (text.length() <= MAX_TEXT) return text;
        String cut = text.substring(0, MAX_TEXT);
        int space = cut.lastIndexOf(' ');
        return (space > MAX_TEXT / 2 ? cut.substring(0, space) : cut).strip();
    }
}
