package baritone.api.utils;
/** Upstream writes to the client's chat; the engine's log goes to a debug logger. */
public interface Helper {
    org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("almighty/engine");
    Helper HELPER = new Helper() {};
    default void logDebug(String m) { LOG.debug(m); if (Boolean.getBoolean("engine.log")) LOG.info(m); }
    default void logDirect(String m) { logDebug(m); }
    default void logNotification(String m, boolean error) { logDebug(m); }
    static void quiet(Object m) {}
}
