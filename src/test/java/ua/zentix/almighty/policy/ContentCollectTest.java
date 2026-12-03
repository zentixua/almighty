package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * One decision path (E2.6): a content check classifies and the rights decide. {@link ContentLimits#collect} finds every
 * kind (a nested scope's count for the outer one), a scope is gone after a throw, outside one a kind refuses at once,
 * and {@code within} refuses the first kind not held.
 */
class ContentCollectTest {
    @Test
    void collectFindsEveryKindAndWithinRefusesTheFirstNotHeld() throws Exception {
        var c = ContentLimits.collect(() -> {
            ContentLimits.refuse("blocks.data", "block data");
            ContentLimits.collect(() -> {
                ContentLimits.refuse("items.custom", "custom item");
                return null;
            });
            ContentLimits.refuse("blocks.data", "again");
            return 7;
        });
        assertEquals(List.of("blocks.data", "items.custom"), List.copyOf(c.found().keySet()), "in order, nested ones too");
        assertEquals("block data", c.found().get("blocks.data"), "the first line naming it");
        assertEquals(7, c.within(Set.of("blocks.data", "items.custom")::contains));
        RpcException e = assertThrows(RpcException.class, () -> c.within(Set.of("blocks.data")::contains));
        assertEquals("custom item", e.getMessage());
        assertEquals("items.custom", e.details().get("content_kind").getAsString());

        assertThrows(IllegalStateException.class, () -> ContentLimits.collect(() -> {
            throw new IllegalStateException("hard");
        }));
        // The scope is gone after the throw: a kind outside any scope refuses at once.
        assertThrows(RpcException.class, () -> ContentLimits.refuse("blocks.data", "block data"));
    }
}
