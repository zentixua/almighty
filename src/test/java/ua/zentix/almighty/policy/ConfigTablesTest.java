package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** G15: the owner's rights, effect and profile tables written by {@code file} are read by their own readers first. */
class ConfigTablesTest {
    /** Game 07.12 (D): the owner's profile confirmation names them by their real name, so the re-run acts as them alone. */
    @Test
    void theOwnersConfirmationNamesThem() {
        java.util.UUID artem = java.util.UUID.randomUUID();
        try {
            Nodes.snapshot(java.util.Map.of(artem, "ZentixUA"), java.util.Map.of(), true);
            assertEquals("ZentixUA", ConfigFiles.ownerName(artem));
            assertEquals("the owner", ConfigFiles.ownerName(java.util.UUID.randomUUID()), "nobody seen by that id: the label");
        } finally {
            Nodes.snapshot(java.util.Map.of(), java.util.Map.of(), true);
        }
    }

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
