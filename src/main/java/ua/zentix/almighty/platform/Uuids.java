package ua.zentix.almighty.platform;

import java.util.UUID;

/** UUIDs written as text (parameters, files, chat): {@link UUID#fromString} without its exception. */
public final class Uuids {
    private Uuids() {}

    /** The UUID {@code text} spells (surrounding blanks allowed), or null for null or anything else. */
    public static UUID parse(String text) {
        if (text == null) return null;
        try {
            return UUID.fromString(text.strip());
        } catch (IllegalArgumentException notUuid) {
            return null;
        }
    }
}
