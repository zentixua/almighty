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
    /** #571: only vanilla's reads of an NBT path pass; writes and any other command's path need the owner. */
    @Test
    void onlyVanillasReadsOfAPathPass() {
        org.junit.jupiter.api.Assertions.assertTrue(CommandContent.readsPath("path", List.of("data", "get", "entity")));
        org.junit.jupiter.api.Assertions.assertTrue(CommandContent.readsPath("path", List.of("execute", "store", "result", "score", "run", "data", "get", "block")));
        org.junit.jupiter.api.Assertions.assertTrue(CommandContent.readsPath("path", List.of("execute", "unless", "data", "entity")));
        org.junit.jupiter.api.Assertions.assertTrue(CommandContent.readsPath("sourcePath", List.of("data", "modify", "storage", "set", "from", "entity")));
        org.junit.jupiter.api.Assertions.assertFalse(CommandContent.readsPath("path", List.of("data", "remove", "entity")));
        org.junit.jupiter.api.Assertions.assertFalse(CommandContent.readsPath("path", List.of("execute", "store", "result", "entity")));
        org.junit.jupiter.api.Assertions.assertFalse(CommandContent.readsPath("targetPath", List.of("data", "modify", "entity")));
        org.junit.jupiter.api.Assertions.assertFalse(CommandContent.readsPath("path", List.of("nbtedit", "entity")));
    }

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
