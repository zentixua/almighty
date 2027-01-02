package ua.zentix.almighty.policy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** What the install command asked becomes the first policy of a server, and never changes one that is there. */
class InstallAnswersTest {
    private static final UUID OWNER = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");

    @TempDir
    Path dir;

    private Policy start(String answers, boolean checked) throws IOException {
        if (answers != null) Files.writeString(dir.resolve("install.json"), answers);
        Policies p = new Policies(dir.resolve("policy.toml"));
        InstallAnswers.load(p, dir, checked);
        assertFalse(Files.exists(dir.resolve("install.json")), "taken in once");
        return p.current();
    }

    private static void is(Policy p, Policy.Preset preset, Set<UUID> owners, Identity.Mode identity) {
        assertEquals(preset, p.preset());
        assertEquals(owners, Set.copyOf(p.owners()));
        assertEquals(identity, p.identity());
    }

    @Test
    void theAnswersAreTheFirstPolicy() throws IOException {
        is(start("{\"players\": \"friends\", \"owner\": \"" + OWNER + "\"}", true), Policy.Preset.FRIENDS, Set.of(OWNER), Identity.Mode.AUTO);
    }

    @Test
    void anyoneIsAPublicServer() throws IOException {
        is(start("{\"players\": \"anyone\"}", true), Policy.Preset.PUBLIC, Set.of(), Identity.Mode.AUTO);
    }

    @Test
    void whereNothingChecksNamesFriendsAreTakenByThemAndNobodyIsOwner() throws IOException {
        is(start("{\"players\": \"friends\", \"owner\": \"" + OWNER + "\"}", false), Policy.Preset.FRIENDS, Set.of(), Identity.Mode.OFFLINE);
    }

    @Test
    void whereNothingChecksNamesAnyoneStaysAGuest() throws IOException {
        is(start("{\"players\": \"anyone\", \"owner\": \"" + OWNER + "\"}", false), Policy.Preset.PUBLIC, Set.of(), Identity.Mode.AUTO);
    }

    @Test
    void aServerThatIsSetUpKeepsItsPolicy() throws IOException {
        Files.writeString(dir.resolve("policy.toml"), "preset = \"private\"\n");
        is(start("{\"players\": \"anyone\", \"owner\": \"" + OWNER + "\"}", true), Policy.Preset.PRIVATE, Set.of(), Identity.Mode.AUTO);
        assertEquals("preset = \"private\"\n", Files.readString(dir.resolve("policy.toml")));
    }

    @Test
    void withoutAnswersOrWithBrokenOnesTheDefaultsStand() throws IOException {
        is(start(null, false), Policy.Preset.FRIENDS, Set.of(), Identity.Mode.AUTO);
        Files.delete(dir.resolve("policy.toml"));
        is(start("{\"owner\": \"me\"}", true), Policy.Preset.FRIENDS, Set.of(), Identity.Mode.AUTO);
    }
}
