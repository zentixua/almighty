package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F9: the owner's limits sum a player's requests over a sliding 10 minutes, apart from the hourly quotas. */
class QuotasTest {
    @Test
    void cumulativeWithinWindow() {
        AtomicLong now = new AtomicLong(1_000_000);
        Quotas q = new Quotas(now::get);
        long ten = 600_000;
        Quotas.Charge three = new Quotas.Charge("explosives", 3, 20, ten, true);
        for (int i = 0; i < 6; i++) {
            assertDoesNotThrow(() -> q.chargeAll("alex", List.of(three)));
            now.addAndGet(60_000);
        }
        // 18 in the last 6 minutes: 3 more would make 21.
        RpcException e = assertThrows(RpcException.class, () -> q.chargeAll("alex", List.of(three)));
        assertEquals(429, e.status());
        assertEquals("limit", e.code(), "the owner's limit, not an hourly quota");
        assertTrue(e.getMessage().startsWith("20 explosives in 10 minutes is this server's limit"), e.getMessage());
        assertEquals(18, e.details().get("used").getAsLong());
        // Another player has their own window; the same counter as an hourly quota is a different window.
        assertDoesNotThrow(() -> q.chargeAll("bea", List.of(three)));
        assertDoesNotThrow(() -> q.chargeAll("alex", List.of(new Quotas.Charge("explosives", 3, 20))));
        // Ten minutes after the first charges they slide out: 4 minutes on, 2 of the 6 are gone.
        now.addAndGet(4 * 60_000 + 1);
        assertDoesNotThrow(() -> q.chargeAll("alex", List.of(three)));
        // All or nothing: a call over one limit takes nothing from another.
        Quotas.Charge blocks = new Quotas.Charge("blocks", 10, 100, ten, true);
        assertThrows(RpcException.class, () -> q.chargeAll("alex", List.of(blocks, new Quotas.Charge("explosives", 5, 20, ten, true))));
        assertDoesNotThrow(() -> q.chargeAll("alex", List.of(new Quotas.Charge("blocks", 100, 100, ten, true))));
    }
}
