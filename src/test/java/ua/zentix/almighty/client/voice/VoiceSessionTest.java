package ua.zentix.almighty.client.voice;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The client's voice states without the game: Idle → Recording → Finishing → Sent, cancel, the cap, stale events. */
class VoiceSessionTest {
    private final List<String> did = new ArrayList<>();
    private final List<String> ends = new ArrayList<>();
    private final VoiceSession s = new VoiceSession(new VoiceSession.Effects() {
        @Override
        public void start(int id) {
            did.add("start " + id);
        }

        @Override
        public void stop(int id) {
            did.add("stop " + id);
        }

        @Override
        public void abort(int id, String outcome, int textLength) {
            did.add("abort " + id);
            ends.add(outcome + " " + textLength);
        }

        @Override
        public void send(String text) {
            did.add("send " + text);
        }
    });

    @Test
    void toggleSpeakAndSend() {
        assertEquals(VoiceSession.State.IDLE, s.state());
        s.press(0);
        assertEquals(VoiceSession.State.RECORDING, s.state());
        s.partial(1, "постро");
        assertEquals("постро", s.text());
        s.committed(1, "Построй", 500);
        s.partial(1, "мост");
        assertEquals("Построй мост", s.text());
        s.press(3000);
        assertEquals(VoiceSession.State.FINISHING, s.state());
        s.committed(1, "мост здесь.", 3400);
        assertEquals(VoiceSession.State.SENT, s.state());
        assertEquals(List.of("start 1", "stop 1", "abort 1", "send Построй мост здесь."), did);
        assertEquals(List.of("sent " + "Построй мост здесь.".length()), ends, "the end reports how it went");
        s.tick(3400 + VoiceSession.SENT_MS);
        assertEquals(VoiceSession.State.IDLE, s.state());
    }

    /** Artem's bug: holding the key ticks isDown=true over and over (and 1.21.1 repeats clicks); it never restarts. */
    @Test
    void aHeldKeyNeverRestarts() {
        for (long t = 0; t <= 3000; t += 50) s.key(true, t);
        assertEquals(VoiceSession.State.RECORDING, s.state());
        assertEquals(List.of("start 1"), did);
    }

    /** Review of #129: a welcome turning voice off mid-utterance drops it; nothing is sent, late words are ignored. */
    @Test
    void voiceTurnedOffMidUtteranceIsDropped() {
        s.key(true, 0);
        s.partial(1, "build a");
        s.voiceOff();
        assertEquals(VoiceSession.State.IDLE, s.state());
        assertEquals(List.of("start 1", "abort 1"), did);
        assertEquals(List.of("cancelled 0"), ends);
        s.committed(1, "build a tower", 500);
        s.key(false, 600);
        s.tick(70_000);
        assertFalse(did.stream().anyMatch(d -> d.startsWith("send")), "nothing reaches the game master: " + did);
        s.voiceOff();
        assertEquals(List.of("start 1", "abort 1"), did, "idle: nothing more to drop");
    }

    /** Review: leaving a server with the key held must not swallow the first press on the next server. */
    @Test
    void leavingWithTheKeyHeldForgetsIt() {
        s.key(true, 0);
        assertEquals(VoiceSession.State.RECORDING, s.state());
        s.escape(100);
        s.resetKey();
        s.tick(100 + VoiceSession.CANCELLED_MS);
        s.key(true, 5000);
        assertEquals(VoiceSession.State.RECORDING, s.state(), "the first press on the next server starts");
        assertEquals(List.of("start 1", "abort 1", "start 2"), did);
    }

    /** Review: voice offered while the key is already held starts nothing until a fresh press. */
    @Test
    void aKeyHeldBeforeVoiceIsOfferedStartsNothing() {
        s.observeKey(true);
        for (long t = 0; t <= 1000; t += 50) s.key(true, t);
        assertEquals(VoiceSession.State.IDLE, s.state());
        s.key(false, 1050);
        assertEquals(VoiceSession.State.IDLE, s.state());
        s.key(true, 1100);
        assertEquals(VoiceSession.State.RECORDING, s.state(), "a real press after release starts");
        assertEquals(List.of("start 1"), did);
    }

    @Test
    void holdThenReleaseSends() {
        for (long t = 0; t <= 1000; t += 50) s.key(true, t);
        s.key(false, 1050);
        assertEquals(VoiceSession.State.FINISHING, s.state(), "push-to-talk: release sends");
        s.key(false, 1100);
        assertEquals(List.of("start 1", "stop 1"), did, "only transitions act");
    }

    @Test
    void tapThenTapSends() {
        s.key(true, 0);
        s.key(false, 150);
        assertEquals(VoiceSession.State.RECORDING, s.state(), "a tap shorter than the hold time keeps recording");
        s.key(false, 2000);
        s.key(true, 3000);
        assertEquals(VoiceSession.State.FINISHING, s.state(), "the next press sends");
        s.key(false, 4000);
        assertEquals(List.of("start 1", "stop 1"), did, "releasing that second press does nothing more");
        s.committed(1, "hello", 4100);
        assertEquals(VoiceSession.State.SENT, s.state());
    }

    @Test
    void aDoubleTapIsDroppedSilently() {
        s.key(true, 0);
        s.key(false, 60);
        s.key(true, 200);
        assertEquals(VoiceSession.State.IDLE, s.state(), "under 0.3 s: no status line");
        assertEquals(List.of("start 1", "abort 1"), did);
        assertEquals(List.of("cancelled 0"), ends);
    }

    @Test
    void providerGivingUpOnSilenceIsQuiet() {
        s.press(0);
        s.press(1000);
        s.failed(1, "provider", 1100);
        assertEquals(VoiceSession.State.IDLE, s.state(), "no words, after our own stop: no red line");
        assertEquals("error:nothing_heard 0", ends.get(ends.size() - 1));
        s.press(2000);
        s.failed(2, "provider", 2500);
        assertEquals(VoiceSession.State.ERROR, s.state(), "while recording it is a real failure");
    }

    @Test
    void escapeCancelsAndSendsNothing() {
        assertFalse(s.escape(0), "Esc when idle is the game's");
        s.press(0);
        s.partial(1, "never mind");
        assertTrue(s.escape(100));
        assertEquals(VoiceSession.State.CANCELLED, s.state());
        s.committed(1, "never mind", 200);
        assertEquals(List.of("start 1", "abort 1"), did);
        s.press(300);
        assertEquals(VoiceSession.State.RECORDING, s.state(), "a new utterance right away");
        s.press(800);
        assertTrue(s.escape(900), "Esc while finishing cancels too");
        assertFalse(did.stream().anyMatch(d -> d.startsWith("send")));
        assertEquals(List.of("cancelled 0", "cancelled 0"), ends);
    }

    @Test
    void capStopsTheRecording() {
        s.press(0);
        s.cap(1, 20);
        s.partial(1, "a long story");
        s.tick(19_999);
        assertEquals(VoiceSession.State.RECORDING, s.state());
        assertEquals(1, s.secondsLeft(19_000));
        s.tick(20_000);
        assertEquals(VoiceSession.State.FINISHING, s.state(), "the server's reservation is the cap");
        s.tick(20_000 + VoiceSession.FINISH_MS);
        assertEquals(VoiceSession.State.SENT, s.state(), "no final words in time: the live ones are sent");
        assertEquals("send a long story", did.get(did.size() - 1));
    }

    @Test
    void defaultCapIsSixtySeconds() {
        s.press(0);
        s.cap(1, 600);
        s.tick(60_000);
        assertEquals(VoiceSession.State.FINISHING, s.state());
    }

    @Test
    void nothingHeardAndErrors() {
        s.press(0);
        s.press(1000);
        s.committed(1, "  ", 1200);
        assertEquals(VoiceSession.State.ERROR, s.state());
        assertEquals("nothing_heard", s.error());
        assertEquals("error:nothing_heard 0", ends.get(ends.size() - 1));
        s.tick(1200 + VoiceSession.ERROR_MS);
        assertEquals(VoiceSession.State.IDLE, s.state());
        s.press(10_000);
        s.failed(2, "refused.quota_player", 10_100);
        assertEquals("refused.quota_player", s.error());
        s.press(20_000);
        s.closed(3, 20_100);
        assertEquals("network", s.error(), "the connection dropping mid-recording");
        s.press(30_000);
        s.partial(4, "hi");
        s.press(31_000);
        s.closed(4, 31_100);
        assertEquals(VoiceSession.State.SENT, s.state(), "closed after the commit: the words so far go");
        s.notSent(31_200);
        assertEquals("not_sent", s.error());
    }

    @Test
    void staleEventsAreIgnored() {
        s.press(0);
        s.escape(10);
        s.press(20);
        s.partial(1, "old");
        s.failed(1, "network", 30);
        s.cap(1, 5);
        assertEquals("", s.text());
        assertEquals(VoiceSession.State.RECORDING, s.state());
        s.tick(5_100);
        assertEquals(VoiceSession.State.RECORDING, s.state(), "the old utterance's cap does not apply");
    }

    @Test
    void longTextIsClippedAtAWord() {
        String text = "слово ".repeat(80).strip();
        String clipped = VoiceSession.clip(text);
        assertTrue(clipped.length() <= VoiceSession.MAX_TEXT);
        assertTrue(clipped.endsWith("слово"));
        assertEquals("short", VoiceSession.clip("short"));
    }
}
