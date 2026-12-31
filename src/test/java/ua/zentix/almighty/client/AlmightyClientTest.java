package ua.zentix.almighty.client;

import net.minecraft.client.Minecraft;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;

/** The client part starts before the game itself is there: NeoForge 26.x makes the mods first. */
final class AlmightyClientTest {
    @Test
    void itStartsBeforeTheGameIsThere() {
        assertNull(Minecraft.getInstance());
        AlmightyClient.init(new ClientHooks() {
            @Override
            public boolean connected() {
                return false;
            }

            @Override
            public void send(String message) {}
        });
    }
}
