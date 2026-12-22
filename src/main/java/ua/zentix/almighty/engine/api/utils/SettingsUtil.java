package ua.zentix.almighty.engine.api.utils;

/** Written for Almighty: upstream can hide coordinates in its texts; here they go only to the debug log. */
public final class SettingsUtil {
    private SettingsUtil() {}

    public static String maybeCensor(int coordinate) {
        return Integer.toString(coordinate);
    }
}
