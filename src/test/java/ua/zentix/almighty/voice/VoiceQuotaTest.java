package ua.zentix.almighty.voice;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Speech minutes: a token reserves its utterance, the report for that utterance settles it once it was issued (never
 * below the minimum charge), the hour and the day slide, and an under-reporting client is bounded by the minimum.
 */
class VoiceQuotaTest {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final VoiceQuota quota = new VoiceQuota(now::get);
    private final UUID alex = UUID.randomUUID();
    private final UUID sam = UUID.randomUUID();
    private long n;

    /** One utterance: reserved, issued, reported. */
    private VoiceQuota.Reservation speak(UUID who, double seconds, int perHour, int perDay) {
        long id = ++n;
        VoiceQuota.Reservation r = quota.reserve(who, id, perHour, perDay, VoiceConfig.UTTERANCE_SECONDS.get());
        if (r.granted()) {
            quota.issued(who, id);
            quota.settle(who, id, seconds);
        }
        return r;
    }

    @Test
    void reservationSettlesToWhatWasStreamed() {
        VoiceQuota.Reservation r = quota.reserve(alex, 1, 600, 7200, 60);
        assertTrue(r.granted());
        assertEquals(60, r.seconds());
        assertEquals(540, quota.left(alex, 600, 7200), "reserved in full until reported");
        quota.settle(alex, 1, 3);
        assertEquals(540, quota.left(alex, 600, 7200), "a report before the token was issued counts for nothing");
        quota.issued(alex, 1);
        quota.settle(alex, 2, 3);
        assertEquals(540, quota.left(alex, 600, 7200), "a report for another utterance counts for nothing");
        quota.settle(alex, 1, 20.2);
        assertEquals(579, quota.left(alex, 600, 7200), "charged 21 s (rounded up)");
        quota.settle(alex, 1, 0);
        assertEquals(579, quota.left(alex, 600, 7200), "a second report changes nothing");
        speak(alex, 0, 600, 7200);
        assertEquals(579 - VoiceQuota.MIN_CHARGE, quota.left(alex, 600, 7200), "at least the minimum charge");
        speak(alex, 1e9, 600, 7200);
        assertEquals(579 - VoiceQuota.MIN_CHARGE - 60, quota.left(alex, 600, 7200), "never more than reserved");
        speak(alex, Double.NaN, 600, 7200);
        assertEquals(579 - VoiceQuota.MIN_CHARGE - 120, quota.left(alex, 600, 7200), "a bad report keeps the reservation");
    }

    @Test
    void anUnreportedTokenStaysCharged() {
        quota.reserve(alex, 1, 600, 7200, 60);
        quota.issued(alex, 1);
        quota.reserve(alex, 2, 600, 7200, 60);
        quota.settle(alex, 1, 3);
        assertEquals(600 - 60 - 60, quota.left(alex, 600, 7200), "the next token settled the first in full");
        quota.issued(alex, 2);
        quota.settle(alex, 2, 20);
        assertEquals(600 - 60 - 20, quota.left(alex, 600, 7200));
    }

    @Test
    void aTokenStillMintingIsNotSettledByTheNext() {
        quota.reserve(alex, 1, 600, 7200, 60);
        quota.reserve(alex, 2, 600, 7200, 60);
        quota.issued(alex, 2);
        quota.settle(alex, 2, 30);
        quota.issued(alex, 1);
        quota.settle(alex, 1, 0);
        assertEquals(600 - 30 - VoiceQuota.MIN_CHARGE, quota.left(alex, 600, 7200), "each settled by its own report");
    }

    @Test
    void refundOnAFailedMint() {
        quota.reserve(alex, 1, 600, 7200, 60);
        quota.refund(alex, 2);
        assertEquals(540, quota.left(alex, 600, 7200), "another utterance's refund returns nothing");
        quota.refund(alex, 1);
        assertEquals(600, quota.left(alex, 600, 7200));
        quota.reserve(alex, 3, 600, 7200, 60);
        quota.issued(alex, 3);
        quota.refund(alex, 3);
        assertEquals(540, quota.left(alex, 600, 7200), "an issued token is never refunded");
    }

    @Test
    void playerHourAndServerDay() {
        for (int i = 0; i < 10; i++) quota.reserve(alex, ++n, 600, 7200, 60);
        VoiceQuota.Reservation r = quota.reserve(alex, ++n, 600, 7200, 60);
        assertFalse(r.granted());
        assertEquals("quota_player", r.refusal());
        assertTrue(quota.reserve(sam, ++n, 600, 7200, 60).granted(), "another player has their own hour");
        now.addAndGet(VoiceQuota.HOUR_MS);
        assertTrue(quota.reserve(alex, ++n, 600, 7200, 60).granted(), "the hour slides");
        assertEquals(12 * 60, quota.usedToday());
        assertEquals("quota_server", quota.reserve(UUID.randomUUID(), ++n, 600, 12 * 60, 60).refusal(), "the server's day is shared");
        now.addAndGet(VoiceQuota.DAY_MS);
        assertEquals(0, quota.usedToday(), "the day slides");
    }

    @Test
    void theLastMinutesAreReservedShort() {
        for (int i = 0; i < 9; i++) speak(alex, 60, 600, 7200);
        speak(alex, 40, 600, 7200);
        VoiceQuota.Reservation r = quota.reserve(alex, ++n, 600, 7200, 60);
        assertEquals(20, r.seconds(), "only what is left");
        quota.issued(alex, n);
        quota.settle(alex, n, 17);
        assertEquals("quota_player", quota.reserve(alex, ++n, 600, 7200, 60).refusal(), "less than " + VoiceQuota.MIN_START + " s left");
        assertFalse(quota.reserve(sam, ++n, 0, 7200, 60).granted(), "a zero quota grants nothing");
    }

    /** The review's case: a client reporting 0 at once gets at most quota / MIN_CHARGE tokens an hour. */
    @Test
    void anUnderReportingClientIsBounded() {
        int tokens = 0;
        while (speak(alex, 0, 600, 7200).granted()) tokens++;
        assertEquals(600 / VoiceQuota.MIN_CHARGE, tokens);
        assertTrue(tokens * (VoiceConfig.UTTERANCE_SECONDS.get() + ElevenLabs.SESSION_GRACE) <= 600 * 5,
                "at most about " + (VoiceConfig.UTTERANCE_SECONDS.get() + ElevenLabs.SESSION_GRACE) / VoiceQuota.MIN_CHARGE + " times the quota");
    }

    /** Item 6 of 07.12b: the owner's [voice] utterance_seconds is the reservation, within what is left. */
    @Test
    void theOwnersCapIsTheReservation() {
        assertEquals(300, quota.reserve(alex, 1, 3600, 7200, 300).seconds());
        assertEquals(200, quota.reserve(sam, 2, 200, 7200, 300).seconds(), "never more than the player has left");
        assertEquals(60, VoiceConfig.UTTERANCE_SECONDS.get(), "the default: the cap this release always had (no provider maximum documented)");
    }
}
