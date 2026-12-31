package ua.zentix.almighty.client.voice;

/**
 * One player's voice messages as a state machine, plain Java (unit-tested without the game; the client calls it on
 * its main thread only). Idle → Recording (live words) → Finishing (the final words after the commit) → Sent (2 s)
 * → Idle; Esc cancels while recording or finishing; an error shows for a few seconds. The key is read as its state
 * each tick ({@link #key}), so only a real press counts, never the keyboard's auto-repeat: a press starts; released
 * after {@link #HOLD_MS} it was push-to-talk and sends; a shorter tap keeps recording until the next press sends.
 * A recording shorter than {@link #MIN_RECORDING_MS} is dropped silently (a double tap). A recording stops by itself at its cap
 * (what the server reserved, its owner's {@code [voice] utterance_seconds} at most; 60 s if it names none), and so does
 * one the provider ends by its own session limit. A line whose language is in doubt is read a second time before it is sent
 * ({@link Effects#again}); the player sees the same waiting. Every utterance has its own number: late events of an earlier one are ignored.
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

        /**
         * Everything of utterance {@code id} was heard: true if its language is in doubt and it is being read once more, in
         * the languages the player is known to speak. The second reading's events come as the first one's did.
         */
        boolean again(int id, Hearing heard);

        /** Send the final words to the game master. */
        void send(Hearing heard, String text);
    }

    public static final int DEFAULT_CAP_SECONDS = 60;
    /** A press held at least this long was push-to-talk: releasing it sends. */
    public static final long HOLD_MS = 400;
    /** A recording stopped sooner than this is dropped without a word: nothing was said yet. */
    public static final long MIN_RECORDING_MS = 300;
    /** How long to wait for the final words after the commit before using the last live words. */
    public static final long FINISH_MS = 6_000;

    /** How long a second reading may take (a token, a connection, the words) before the first one is sent. */
    public static final long AGAIN_MS = 4_000;
    /** How long to wait for the last segment's language, which comes after its words. */
    public static final long DETAILS_MS = 400;

    public static final long SENT_MS = 2_000;
    public static final long CANCELLED_MS = 1_500;
    public static final long ERROR_MS = 5_000;
    /** Longest text sent: the server's limit for a spoken message. */
    public static final int MAX_TEXT = ua.zentix.almighty.ui.UiProtocol.MAX_ASK;

    private final Effects effects;
    private State state = State.IDLE;
    private int id;
    private long startedAt;
    /** The key's state at the last {@link #key} call, and whether its current press started this recording. */
    private boolean keyDown;
    private boolean pressStarted;
    private long until;
    private int capSeconds = DEFAULT_CAP_SECONDS;
    private Hearing heard = new Hearing();
    /** The first reading, while the second one runs; null: none runs. */
    private Hearing first;
    /** The marker's empty answer came: the reading is whole, only segments' details may still be due. */
    private boolean allCommitted;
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
        return first != null ? first.text() : heard.text();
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

    /** The seconds the server reserved for this utterance: the recording stops there. */
    public void cap(int utterance, int seconds) {
        if (utterance == id && seconds > 0) capSeconds = seconds;
    }

    /** Live words of the segment not yet committed (they may still change). */
    public void partial(int utterance, String text) {
        if (utterance == id && active()) heard.partial(text);
    }

    /**
     * A committed segment: frozen, joined after the earlier ones. The provider commits on its own (silence, the end of
     * a turn) and answers each of the client's commits, in order: after the stop the client commits the tail and then
     * an empty marker (ScribeStream.end), so while finishing a non-empty commit (an own commit still on its way, or
     * the tail) is appended and the wait goes on, and the first empty one means every answer due has arrived.
     */
    public void committed(int utterance, String text, long now) {
        if (utterance != id || !active()) return;
        boolean words = heard.committed(text);
        if (state != State.FINISHING || words) return;
        allCommitted = true;
        if (heard.detailed()) {
            finish(now);
        } else {
            until = Math.min(until, now + DETAILS_MS);
        }
    }

    /** The language of a committed segment, and the log-probability of its words together and their number (after {@link #committed}). */
    public void details(int utterance, String text, String language, double logprob, int words, long now) {
        if (utterance != id || !active()) return;
        heard.details(text, language, logprob, words);
        if (allCommitted && heard.detailed()) finish(now);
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
        // The second reading failed (no token, no network, a language the provider lacks): the first one stands.
        if (first != null) {
            finish(now);
            return;
        }
        // The provider giving up on an utterance that brought back no words after we stopped it (too little audio):
        // nothing was heard, not a failure worth a red line.
        if (state == State.FINISHING && text().isEmpty() && (key.equals("provider") || key.equals("nothing_heard"))) {
            quiet("error:nothing_heard");
            return;
        }
        // The provider's own session limit (session_time_limit_exceeded), which no document gives a number for: like
        // the cap, the utterance ends and what was heard goes, the live words too (the provider cut the segment, so
        // no final words will come for them; after our own stop they still might, hence the branch below). Its report
        // says the provider cut it, and settles the reservation.
        if (key.equals("too_long") && !text().isEmpty()) {
            finish(now, "sent:too_long");
            return;
        }
        // Anything failing after the stop (the provider, the network) once words were committed: send what was committed.
        if (state == State.FINISHING && heard.hasCommitted()) {
            heard.dropPartial();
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

    /** Why the server may say it did not take a spoken message, each with its own HUD line (F12). */
    static final java.util.Set<String> NOT_SENT = java.util.Set.of("not_heard", "limit", "unavailable", "too_long");

    /**
     * The server did not take the message (it told the player why in chat too): the HUD names the reason when the
     * server gave a known one ({@code reason}), else the generic "not sent".
     */
    public void notSent(String reason, long now) {
        if (state == State.SENT) {
            state = State.ERROR;
            error = reason != null && NOT_SENT.contains(reason) ? reason : "not_sent";
            until = now + ERROR_MS;
        }
    }

    /** As {@link #notSent(String, long)} without a reason. */
    public void notSent(long now) {
        notSent(null, now);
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
        heard = new Hearing();
        first = null;
        allCommitted = false;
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
        // Bounded: if the answers never come (a lost connection that does not close), what was heard goes anyway.
        until = now + FINISH_MS;
        effects.stop(id);
    }

    private void finish(long now) {
        finish(now, "sent");
    }

    private void finish(long now, String outcome) {
        // Only a whole reading is weighed; one cut short goes as it is.
        if (first == null && allCommitted && effects.again(id, heard)) {
            first = heard;
            heard = new Hearing();
            allCommitted = false;
            until = now + AGAIN_MS;
            return;
        }
        Hearing best = first == null ? heard : allCommitted ? Languages.better(first, heard) : first;
        String text = best.text();
        if (text.isEmpty()) {
            fail("nothing_heard", now);
            return;
        }
        text = clip(text);
        effects.abort(id, outcome, text.length());
        sent = text;
        effects.send(best, text);
        state = State.SENT;
        until = now + SENT_MS;
    }

    private void fail(String key, long now) {
        effects.abort(id, "error:" + key, 0);
        state = State.ERROR;
        error = key;
        until = now + ERROR_MS;
    }

    /**
     * At most {@link #MAX_TEXT} characters, cut at a word where possible, never inside a surrogate pair; control
     * characters become spaces (JSON writes each as six characters, so 2000 of them would outgrow the packet).
     */
    static String clip(String text) {
        text = text.replaceAll("\\p{Cntrl}", " ");
        if (text.length() <= MAX_TEXT) return text;
        int end = Character.isHighSurrogate(text.charAt(MAX_TEXT - 1)) ? MAX_TEXT - 1 : MAX_TEXT;
        String cut = text.substring(0, end);
        int space = cut.lastIndexOf(' ');
        return (space > MAX_TEXT / 2 ? cut.substring(0, space) : cut).strip();
    }
}
