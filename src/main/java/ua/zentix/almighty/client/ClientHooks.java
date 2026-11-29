package ua.zentix.almighty.client;

/** What the client part needs from its loader: whether the server has the channel, and sending to it. */
public interface ClientHooks {
    /** Whether the current server registered the {@code almighty:ui} channel. */
    boolean connected();

    /** Send a message to the server (only when {@link #connected}). */
    void send(String message);
}
