package ua.zentix.almighty.engine.api.utils;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Written for Almighty: upstream writes to the client's chat, a server to the debug log ({@code almighty/engine}). */
public interface Helper {
    Logger LOG = LoggerFactory.getLogger("almighty/engine");
    Helper HELPER = new Helper() {};

    default void logDebug(String message) {
        LOG.debug(message);
    }

    default void logDirect(String message) {
        LOG.debug(message);
    }

    default void logNotification(String message, boolean error) {
        LOG.debug(message);
    }

    /** What upstream prints to the console every tick. */
    static void quiet(Object message) {}
}
