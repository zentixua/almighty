package ua.zentix.almighty.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;

/** What the client part needs from its loader: whether the server has the channel, sending to it, and whose a key is. */
public interface ClientHooks {
    /** Whether the current server registered the {@code almighty:ui} channel. */
    boolean connected();

    /** Send a message to the server (only when {@link #connected}). */
    void send(String message);

    /**
     * Whether this mapping takes that key in the world. A loader may know mappings for screens alone, which do not, and
     * those with Ctrl, Shift or Alt, which do only {@code now}, while that is held.
     */
    default boolean takes(KeyMapping mapping, InputConstants.Key key, boolean now) {
        return mapping.saveString().equals(key.getName());
    }
}
