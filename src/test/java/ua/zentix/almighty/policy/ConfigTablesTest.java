package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** G15: the owner's rights, effect and profile tables written by {@code file} are read by their own readers first. */
class ConfigTablesTest {
    @Test
    void tablesAreValidatedByTheirOwnReaders() {
        assertNull(ConfigFiles.tableError("rights/mine.json", "{\"defaults\": {\"build\": \"member\"}}"));
        assertNotNull(ConfigFiles.tableError("rights/mine.json", "{\"defaults\": {\"nope\": \"member\"}}"), "an unknown node");
        assertNotNull(ConfigFiles.tableError("rights/mine.json", "not json"));
        assertNull(ConfigFiles.tableError("effects/mine.json", "{\"commands\": {}}"));
        assertNotNull(ConfigFiles.tableError("effects/mine.json", "[1"));
        assertNotNull(ConfigFiles.tableError("profiles/mine.toml", "this is = = not toml"));
    }
}
