package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.rights.RightsCompiler;
import ua.zentix.almighty.policy.rights.RightsTable;
import ua.zentix.almighty.policy.rights.Usage;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F9: the owner's limits sum a player's requests over a sliding 10 minutes, apart from the hourly quotas. */
class UsageTest {
    private static Usage.Need need(String counter, long amount, long n, long windowMs) {
        return new Usage.Need(new RightsTable.HowMuch("rate", counter, n, windowMs), amount);
    }

    @Test
    void cumulativeWithinWindow() {
        AtomicLong now = new AtomicLong(1_000_000);
        Usage q = new Usage(now::get);
        long ten = RightsCompiler.TEN_MIN;
        Usage.Need three = need("explosives", 3, 20, ten);
        for (int i = 0; i < 6; i++) {
            assertNull(q.charge("alex", List.of(three)));
            now.addAndGet(60_000);
        }
        // 18 in the last 6 minutes: 3 more would make 21.
        Usage.Over over = q.charge("alex", List.of(three));
        assertNotNull(over);
        RpcException e = Charges.overLimit(over, null);
        assertEquals(429, e.status());
        assertEquals("limit", e.code(), "the owner's limit, not an hourly quota");
        assertTrue(e.getMessage().startsWith("20 explosives in 10 minutes is this server's limit"), e.getMessage());
        assertEquals(18, e.details().get("used").getAsLong());
        // Asked beforehand it says the same and takes nothing.
        assertNotNull(q.over("alex", List.of(three)));
        assertNull(q.over("alex", List.of(need("explosives", 2, 20, ten))));
        assertEquals(18, q.over("alex", List.of(three)).used());
        // Another player has their own window; the same counter as an hourly quota is a different window.
        assertNull(q.charge("bea", List.of(three)));
        assertNull(q.charge("alex", List.of(need("explosives", 3, 20, RightsCompiler.HOUR))));
        // Ten minutes after the first charges they slide out: 4 minutes on, 2 of the 6 are gone.
        now.addAndGet(4 * 60_000 + 1);
        assertNull(q.charge("alex", List.of(three)));
        // All or nothing: a call over one limit takes nothing from another.
        assertNotNull(q.charge("alex", List.of(need("blocks", 10, 100, ten), need("explosives", 5, 20, ten))));
        assertNull(q.charge("alex", List.of(need("blocks", 100, 100, ten))));
        assertEquals("quota", Charges.overLimit(q.charge("alex", List.of(need("give.items", 5, 1, RightsCompiler.HOUR))), null).code());
    }
}
