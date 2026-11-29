package ua.zentix.almighty.voice;

import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Speech minutes: a token reserves its utterance, the report settles it, the hour and the day slide. */
class VoiceQuotaTest {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final VoiceQuota quota = new VoiceQuota(now::get);
    private final UUID alex = UUID.randomUUID();
    private final UUID sam = UUID.randomUUID();

    @Test
    void reservationSettlesToWhatWasStreamed() {
        VoiceQuota.Reservation r = quota.reserve(alex, 600, 7200);
        assertTrue(r.granted());
        assertEquals(60, r.seconds());
        assertEquals(540, quota.left(alex, 600, 7200), "reserved in full until reported");
        quota.settle(alex, 4.2);
        assertEquals(595, quota.left(alex, 600, 7200), "charged 5 s (rounded up)");
        quota.settle(alex, 0);
        assertEquals(595, quota.left(alex, 600, 7200), "a second report changes nothing");
        quota.reserve(alex, 600, 7200);
        quota.settle(alex, 0);
        assertEquals(595 - VoiceQuota.MIN_CHARGE, quota.left(alex, 600, 7200), "at least the minimum");
        quota.reserve(alex, 600, 7200);
        quota.settle(alex, 1e9);
        assertEquals(595 - VoiceQuota.MIN_CHARGE - 60, quota.left(alex, 600, 7200), "never more than reserved");
        quota.reserve(alex, 600, 7200);
        quota.settle(alex, Double.NaN);
        assertEquals(595 - VoiceQuota.MIN_CHARGE - 120, quota.left(alex, 600, 7200), "a bad report keeps the reservation");
    }

    @Test
    void anUnreportedTokenStaysCharged() {
        quota.reserve(alex, 600, 7200);
        quota.reserve(alex, 600, 7200);
        quota.settle(alex, 3);
        assertEquals(600 - 60 - 3, quota.left(alex, 600, 7200));
    }

    @Test
    void refundOnAFailedMint() {
        quota.reserve(alex, 600, 7200);
        quota.refund(alex);
        assertEquals(600, quota.left(alex, 600, 7200));
    }

    @Test
    void playerHourAndServerDay() {
        for (int i = 0; i < 10; i++) quota.reserve(alex, 600, 7200);
        VoiceQuota.Reservation r = quota.reserve(alex, 600, 7200);
        assertFalse(r.granted());
        assertEquals("quota_player", r.refusal());
        assertTrue(quota.reserve(sam, 600, 7200).granted(), "another player has their own hour");
        now.addAndGet(VoiceQuota.HOUR_MS);
        assertTrue(quota.reserve(alex, 600, 7200).granted(), "the hour slides");
        assertEquals(12 * 60, quota.usedToday());
        assertEquals("quota_server", quota.reserve(UUID.randomUUID(), 600, 12 * 60).refusal(), "the server's day is shared");
        now.addAndGet(VoiceQuota.DAY_MS);
        assertEquals(0, quota.usedToday(), "the day slides");
    }

    @Test
    void theLastMinutesAreReservedShort() {
        for (int i = 0; i < 9; i++) {
            quota.reserve(alex, 600, 7200);
            quota.settle(alex, 60);
        }
        quota.reserve(alex, 600, 7200);
        quota.settle(alex, 40);
        VoiceQuota.Reservation r = quota.reserve(alex, 600, 7200);
        assertEquals(20, r.seconds(), "only what is left");
        quota.settle(alex, 17);
        assertEquals("quota_player", quota.reserve(alex, 600, 7200).refusal(), "less than " + VoiceQuota.MIN_START + " s left");
        assertEquals(0, quota.reserve(alex, 0, 7200).seconds(), "a zero quota grants nothing");
    }
}
