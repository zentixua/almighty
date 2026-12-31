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
    private boolean doubt;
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
        public boolean again(int id, Hearing heard) {
            if (!doubt) return false;
            did.add("again " + heard.text());
            return true;
        }

        @Override
        public void send(Hearing heard, String text) {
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
        s.details(1, "Построй", "ru", -1, 1, 500);
        s.partial(1, "мост");
        assertEquals("Построй мост", s.text());
        s.press(3000);
        assertEquals(VoiceSession.State.FINISHING, s.state());
        s.committed(1, "мост здесь.", 3400);
        s.details(1, "мост здесь.", "ru", -1, 1, 3400);
        assertEquals(VoiceSession.State.FINISHING, s.state(), "a non-empty commit after the stop: the marker's answer is still due");
        s.committed(1, "", 3440);
        assertEquals(VoiceSession.State.SENT, s.state());
        assertEquals(List.of("start 1", "stop 1", "abort 1", "send Построй мост здесь."), did);
        assertEquals(List.of("sent " + "Построй мост здесь.".length()), ends, "the end reports how it went");
        s.tick(3440 + VoiceSession.SENT_MS);
        assertEquals(VoiceSession.State.IDLE, s.state());
    }

    /** Artem's bug: holding the key ticks isDown=true over and over (and 1.21.1 repeats clicks); it never restarts. */
    @Test
    void aHeldKeyNeverRestarts() {
        for (long t = 0; t <= 3000; t += 50) s.key(true, t);
        assertEquals(VoiceSession.State.RECORDING, s.state());
        assertEquals(List.of("start 1"), did);
    }

    /** The provider commits each segment on its own (silence, end of a turn): they join, frozen, in order. */
    @Test
    void segmentsJoinAndTheEmptyFinalCommitSendsAtOnce() {
        s.key(true, 0);
        s.partial(1, "Привет, ведущий!");
        s.committed(1, "Привет, ведущий!", 3000);
        s.details(1, "Привет, ведущий!", "ru", -1, 1, 3000);
        s.partial(1, "Построй");
        assertEquals("Привет, ведущий! Построй", s.text(), "the live words follow the frozen ones");
        s.committed(1, "Построй мост.", 6000);
        s.details(1, "Построй мост.", "ru", -1, 1, 6000);
        s.key(false, 7000);
        assertEquals(VoiceSession.State.FINISHING, s.state());
        s.committed(1, "", 7050);
        assertEquals(VoiceSession.State.SENT, s.state(), "the empty answer to the final commit: nothing left, send now");
        assertEquals("send Привет, ведущий! Построй мост.", did.get(did.size() - 1));
    }

    /** Released after a pause: everything committed; the tail's empty answer finishes it at once. */
    @Test
    void releaseAfterFullCommitFinishesWithoutWaiting() {
        s.key(true, 0);
        s.committed(1, "Построй мост.", 4000);
        s.details(1, "Построй мост.", "ru", -1, 1, 4000);
        s.key(false, 6000);
        s.committed(1, "", 6040);
        assertEquals(VoiceSession.State.SENT, s.state(), "not the 6 s wait");
        assertEquals("send Построй мост.", did.get(did.size() - 1));
    }

    /** Review of #133 (1): A committed, B started, released before B's first partial: B's answer is waited for. */
    @Test
    void releasedBeforeTheNextSegmentsFirstWordsWaitsForThem() {
        s.key(true, 0);
        s.committed(1, "Привет.", 2000);
        s.details(1, "Привет.", "ru", -1, 1, 2000);
        s.key(false, 3100);
        s.tick(3100 + 1000);
        assertEquals(VoiceSession.State.FINISHING, s.state(), "no timer from the state at release");
        s.committed(1, "Построй мост.", 4200);
        s.details(1, "Построй мост.", "ru", -1, 1, 4200);
        assertEquals(VoiceSession.State.FINISHING, s.state());
        s.committed(1, "", 4240);
        assertEquals("send Привет. Построй мост.", did.get(did.size() - 1));
    }

    /** Review of #133 (2): the provider's own commit of A lands right after release; the tail B still comes. */
    @Test
    void anOwnCommitRightAfterReleaseDoesNotEndTheWait() {
        s.key(true, 0);
        s.partial(1, "Привет");
        s.key(false, 3000);
        s.committed(1, "Привет.", 3010);
        s.details(1, "Привет.", "ru", -1, 1, 3010);
        s.tick(3010 + 1000);
        assertEquals(VoiceSession.State.FINISHING, s.state(), "a non-empty commit never ends the wait");
        s.committed(1, "Построй мост.", 4100);
        s.details(1, "Построй мост.", "ru", -1, 1, 4100);
        s.committed(1, "", 4140);
        assertEquals("send Привет. Построй мост.", did.get(did.size() - 1));
    }

    /** No answer at all (a connection that neither answers nor closes): what was heard goes after the bounded wait. */
    @Test
    void noAnswerFallsBackAfterTheBoundedWait() {
        s.key(true, 0);
        s.committed(1, "Привет.", 2000);
        s.details(1, "Привет.", "ru", -1, 1, 2000);
        s.partial(1, "Построй");
        s.key(false, 3000);
        s.tick(3000 + VoiceSession.FINISH_MS - 1);
        assertEquals(VoiceSession.State.FINISHING, s.state());
        s.tick(3000 + VoiceSession.FINISH_MS);
        assertEquals("send Привет. Построй", did.get(did.size() - 1));
    }

    /** Review of #133 (3): the connection failing after the stop sends what was committed, no red line. */
    @Test
    void aNetworkErrorAfterCommittedWordsSendsThem() {
        s.key(true, 0);
        s.committed(1, "Построй мост.", 3000);
        s.details(1, "Построй мост.", "ru", -1, 1, 3000);
        s.partial(1, "и баш");
        s.key(false, 4000);
        s.failed(1, "network", 4050);
        assertEquals(VoiceSession.State.SENT, s.state());
        assertEquals("send Построй мост.", did.get(did.size() - 1), "committed words only: the live ones may still be wrong");
    }

    /** The provider failing on the final commit after words were committed: what was committed is sent, no red line. */
    @Test
    void anErrorAfterCommittedWordsSendsThem() {
        s.key(true, 0);
        s.committed(1, "Построй мост.", 3000);
        s.details(1, "Построй мост.", "ru", -1, 1, 3000);
        s.key(false, 4000);
        s.failed(1, "provider", 4100);
        assertEquals(VoiceSession.State.SENT, s.state());
        assertEquals("send Построй мост.", did.get(did.size() - 1));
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
        s.details(1, "build a tower", "ru", -1, 1, 500);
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
        s.details(1, "hello", "ru", -1, 1, 4100);
        s.committed(1, "", 4140);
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
        s.details(1, "never mind", "ru", -1, 1, 200);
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

    /** Item 6 of 07.12b ([voice] utterance_seconds): the server's reservation is the cap, also above 60 s. */
    @Test
    void theServersCapHoldsAboveSixtySeconds() {
        s.press(0);
        s.cap(1, 600);
        s.tick(60_000);
        assertEquals(VoiceSession.State.RECORDING, s.state(), "the owner's longer cap");
        s.tick(600_000);
        assertEquals(VoiceSession.State.FINISHING, s.state());
    }

    @Test
    void defaultCapIsSixtySeconds() {
        s.press(0);
        s.tick(60_000);
        assertEquals(VoiceSession.State.FINISHING, s.state(), "no cap named: 60 s");
    }

    /** Item 6 of 07.12b: the provider's own session limit ends the utterance like the cap: what was heard is sent. */
    @Test
    void theProvidersSessionLimitSendsWhatWasHeard() {
        s.press(0);
        s.committed(1, "a very long", 30_000);
        s.partial(1, "story");
        s.failed(1, "too_long", 40_000);
        assertEquals(VoiceSession.State.SENT, s.state());
        assertEquals("send a very long story", did.get(did.size() - 1));
        assertEquals("sent:too_long " + "a very long story".length(), ends.get(ends.size() - 1), "the log says the provider cut it");
        s.tick(40_000 + VoiceSession.SENT_MS);
        s.press(50_000);
        s.failed(2, "too_long", 50_500);
        assertEquals(VoiceSession.State.ERROR, s.state(), "nothing heard: the error stays");
    }

    @Test
    void nothingHeardAndErrors() {
        s.press(0);
        s.press(1000);
        s.committed(1, "  ", 1200);
        s.details(1, "  ", "ru", -1, 1, 1200);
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

    /** A spoken message the server did not take shows why on the HUD, not a bare "not sent". */
    @Test
    void notSentShowsReason() {
        long t = 0;
        int id = 0;
        for (String[] c : new String[][] {{"limit", "limit"}, {"not_heard", "not_heard"}, 
                {"unavailable", "unavailable"}, {"something_new", "not_sent"}, {null, "not_sent"}}) {
            id++;
            s.press(t);
            s.committed(id, "Построй мост.", t + 500);
            s.details(id, "Построй мост.", "ru", -1, 1, t + 500);
            s.press(t + 1000);
            s.committed(id, "", t + 1100);
            assertEquals(VoiceSession.State.SENT, s.state(), "sent first: " + c[0]);
            s.notSent(c[0], t + 1200);
            assertEquals(VoiceSession.State.ERROR, s.state());
            assertEquals(c[1], s.error(), "reason " + c[0]);
            t += 1200 + VoiceSession.ERROR_MS;
            s.tick(t);
            assertEquals(VoiceSession.State.IDLE, s.state());
            t += 10;
        }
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
        // 06.12 session B14: a minute of speech (about 1000 characters) reaches the server whole.
        String minute = "слово ".repeat(250).strip();
        assertEquals(minute, VoiceSession.clip(minute), "a minute of speech is not cut");
        assertEquals(ua.zentix.almighty.ui.UiProtocol.MAX_ASK, VoiceSession.MAX_TEXT, "the client sends what the server takes");
        String text = "слово ".repeat(500).strip();
        String clipped = VoiceSession.clip(text);
        assertTrue(clipped.length() <= VoiceSession.MAX_TEXT);
        assertTrue(clipped.endsWith("слово"));
        assertEquals("short", VoiceSession.clip("short"));
        // A transcript without spaces is cut hard, never inside a surrogate pair; control characters never reach the packet.
        String emoji = "a".repeat(VoiceSession.MAX_TEXT - 1) + "\uD83D\uDE00";
        assertEquals(VoiceSession.MAX_TEXT - 1, VoiceSession.clip(emoji).length());
        assertEquals("a b", VoiceSession.clip("a\u0001b"));
    }

    private void doubtfulLine() {
        doubt = true;
        s.key(true, 0);
        s.key(false, 2000);
        s.committed(1, "こんにちは", 2300);
        s.details(1, "こんにちは", "ja", -6, 1, 2310);
        s.committed(1, "", 2320);
    }

    /** A line of doubtful language is read again, still "finishing" to the player, and the more probable reading goes. */
    @Test
    void aDoubtfulLineIsReadAgain() {
        doubtfulLine();
        assertEquals(VoiceSession.State.FINISHING, s.state());
        assertEquals("こんにちは", s.text(), "the line does not blink away meanwhile");
        s.committed(1, "Привет", 2900);
        s.details(1, "Привет", "ru", -2, 1, 2910);
        s.committed(1, "", 2920);
        assertEquals(List.of("start 1", "stop 1", "again こんにちは", "abort 1", "send Привет"), did);
    }

    /** The second reading only ever helps: refused, broken, silent or late, the first one goes. */
    @Test
    void aFailedSecondReadingSendsTheFirst() {
        for (Runnable end : List.<Runnable>of(() -> s.failed(s.id(), "refused.quota_player", 2500), () -> s.closed(s.id(), 2500),
                () -> s.committed(s.id(), "", 2500), () -> s.tick(2320 + VoiceSession.AGAIN_MS), () -> {
                    cutShort();
                    s.closed(s.id(), 2500);
                }, () -> {
                    cutShort();
                    s.failed(s.id(), "network", 2500);
                }, () -> {
                    cutShort();
                    s.tick(2320 + VoiceSession.AGAIN_MS);
                })) {
            did.clear();
            doubt = true;
            s.press(0);
            s.press(2000);
            s.committed(s.id(), "こんにちは", 2300);
            s.details(s.id(), "こんにちは", "ja", -6, 1, 2310);
            s.committed(s.id(), "", 2320);
            end.run();
            assertEquals("send こんにちは", did.get(did.size() - 1));
            assertEquals(VoiceSession.State.SENT, s.state());
        }
    }

    /** The second reading's first segment came, surer than the first reading, and no more. */
    private void cutShort() {
        s.committed(s.id(), "Привет", 2400);
        s.details(s.id(), "Привет", "ru", -1, 1, 2400);
    }

    @Test
    void escapeCancelsTheSecondReading() {
        doubtfulLine();
        assertTrue(s.escape(2400));
        assertEquals("abort 1", did.get(did.size() - 1));
    }

    /** A segment's details may come after the marker's answer: they are waited for, briefly. */
    @Test
    void lateDetailsAreWaitedFor() {
        s.key(true, 0);
        s.key(false, 2000);
        s.committed(1, "Привет", 2300);
        s.committed(1, "", 2320);
        assertEquals(VoiceSession.State.FINISHING, s.state());
        s.details(1, "Привет", "ru", -2, 1, 2400);
        assertEquals(VoiceSession.State.SENT, s.state());
    }

    /** A provider that never tells details costs {@link VoiceSession#DETAILS_MS}, no more. */
    @Test
    void missingDetailsDoNotHoldTheLine() {
        s.key(true, 0);
        s.key(false, 2000);
        s.committed(1, "Привет", 2300);
        s.committed(1, "", 2320);
        s.tick(2320 + VoiceSession.DETAILS_MS);
        assertEquals("send Привет", did.get(did.size() - 1));
    }
}
