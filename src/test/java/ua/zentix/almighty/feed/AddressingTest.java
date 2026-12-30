package ua.zentix.almighty.feed;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Server-side addressing: the cases of the Claude channel's router tests, now for every harness. Cyrillic fixtures on purpose. */
class AddressingTest {
    private static final List<String> NAMES = List.of("клод", "клоду", "ведучий");
    private static final List<String> TYPO = List.of("ведущий", "ведущему", "claude");
    private final AtomicLong now = new AtomicLong();
    private final Addressing a = new Addressing(NAMES, TYPO, now::get);
    private final UUID sam = UUID.randomUUID();

    private static boolean named(String text) {
        Addressing x = new Addressing(NAMES, TYPO, () -> 0);
        return x.chat(UUID.randomUUID(), text, false) == Addressing.Via.NAME;
    }

    @Test
    void nameInAnyForm() {
        for (String t : List.of("Ведущий, привет", "ведууущииий", "ВЕДУЩИЙ!!!", "ведуший помоги", "вeдущему", "Привет, клод",
                "клоооод", "Claude?", "cluade", "ведучий, дай меч", "ведущму скажи")) assertTrue(named(t), t);
        for (String t : List.of("проведущий", "я веду машину", "они ведут бой", "везучий ты", "клад нашёл", "код красный",
                "сведущий человек")) assertFalse(named(t), t);
    }

    @Test
    void conversationWindow() {
        assertNull(a.chat(sam, "всем привет", false));
        assertEquals(Addressing.Via.NAME, a.chat(sam, "ведущему: дай меч", false));
        a.opened(sam);
        now.set(30_000);
        assertEquals(Addressing.Via.CONVERSATION, a.chat(sam, "и щит", false));
        now.set(300_000);
        assertNull(a.chat(sam, "ещё", false));
        a.replied(List.of(sam));
        now.set(300_000 + ua.zentix.almighty.policy.PolicyNumbers.DEFAULT.get(ua.zentix.almighty.policy.PolicyNumbers.Key.CONVERSATION_SECONDS) * 1000 - 1);
        assertEquals(Addressing.Via.CONVERSATION, a.chat(sam, "спасибо", false), "a reply opens a conversation");
        a.forget(sam);
        assertNull(a.chat(sam, "пока", false), "leaving ends it");
    }

    /** The window is the owner's default ([defaults] conversation_seconds). */
    @Test
    void conversationWindowIsTheOwnersDefault() throws Exception {
        ua.zentix.almighty.policy.Policies p = ua.zentix.almighty.policy.Policies.of(ua.zentix.almighty.policy.Policy.defaults());
        try {
            p.set(ua.zentix.almighty.policy.Policy.parse("[defaults]\nconversation_seconds = 20"));
            a.opened(sam);
            now.set(19_000);
            assertEquals(Addressing.Via.CONVERSATION, a.chat(sam, "и щит", false));
            now.set(21_000);
            assertNull(a.chat(sam, "ещё", false), "20 s: the conversation has closed");
        } finally {
            p.set(ua.zentix.almighty.policy.Policy.defaults());
        }
    }

    /**
     * Any agent's own words call the game master; which agent or mind takes the line is the rules' (claims
     * and the owner's default route), not the addressing's. An exact name or a typo of a typo-tolerant one.
     */
    @Test
    void anyAgentsNameCallsTheGameMaster() {
        Addressing x = new Addressing(List.of(), List.of(), () -> 0);
        x.book(java.util.Map.of("gm", List.of(List.of("almighty"), List.of("almighty")), "chaos", List.of(List.of("chaos", "хаос"), List.of()),
                "helper", List.of(List.of("helper"), List.of("helper"))));
        assertTrue(x.called("Chaos, blow it up"));
        assertTrue(x.called("ХАОС давай"));
        assertTrue(x.called("helpr, a ladder"), "a typo of a typo-tolerant name");
        assertTrue(x.called("almighty hi"));
        assertFalse(x.called("chaotic weather"));
        assertEquals(Addressing.Via.NAME, x.chat(sam, "Chaos, hi", false));
    }

    @Test
    void aloneOnTheServer() {
        assertEquals(Addressing.Via.ALONE, a.chat(sam, "кто-нибудь тут?", true));
    }

    @Test
    void perPlayerLimitBeforeMinting() {
        for (int i = 0; i < 20; i++) assertTrue(a.asked.allow(sam, 20));
        assertFalse(a.asked.allow(sam, 20), "21st message in an hour is refused");
        assertTrue(a.asked.allow(UUID.randomUUID(), 20), "per player");
        now.addAndGet(Addressing.HOUR_MS);
        assertTrue(a.asked.allow(sam, 20), "the window slides");
    }

    /** A conversation line over its own, larger limit tells the player when to try again, from its own counter. */
    @Test
    void implicitLimitSaysWhenItFrees() {
        for (int i = 0; i < 5; i++) assertTrue(a.implicit.allow(sam, 5));
        assertEquals(0, a.asked.retryIn(sam, 1), "the addressed counter is apart");
        assertFalse(a.implicit.allow(sam, 5));
        assertEquals(Addressing.HOUR_MS, a.implicit.retryIn(sam, 5), "the oldest line leaves the window in an hour");
        now.addAndGet(60_000);
        assertEquals(Addressing.HOUR_MS - 60_000, a.implicit.retryIn(sam, 5));
    }

    @Test
    void blankNamesIgnoredAndCountersPruned() {
        Addressing x = new Addressing(List.of("", " "), List.of(""), now::get);
        assertNull(x.chat(sam, "hello", false), "a blank name neither matches nor throws");
        x.asked.allow(sam, 20);
        x.implicit.allow(UUID.randomUUID(), 100);
        now.addAndGet(Addressing.HOUR_MS);
        x.prune();
        assertEquals(0, x.tracked(), "counters of an hour ago are dropped: no growth over uptime");
    }
}
