package ua.zentix.almighty.policy;

import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Profiles: every shipped template parses, holds no people, names only known kinds; a
 * datapack overrides a template at the same path and the owner's copy overrides both; a world without a choice is
 * the default template; the reply place follows the style.
 */
class ProfileTest {
    @TempDir
    Path tmp;

    static String template(String name) throws IOException {
        try (InputStream in = ProfileTest.class.getResourceAsStream("/data/almighty/almighty/profiles/" + name + ".toml")) {
            assertTrue(in != null, "template " + name + " ships");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void templatesParse() throws Exception {
        for (String name : Profiles.TEMPLATES) {
            Profiles.Profile p = Profiles.parse(name, "mod:almighty", template(name));
            assertFalse(p.description().isBlank(), name + " has a description");
            assertFalse(p.normsExample().isBlank(), name + " has a norms example");
            for (String role : p.roles().keySet()) {
                for (String kind : p.roles().get(role).kinds()) assertTrue(Profiles.KINDS.contains(kind) || kind.equals("*"), name + " " + kind);
            }
        }
        Profiles.Profile creative = Profiles.parse("creative-friends", "mod:almighty", template("creative-friends"));
        assertTrue(creative.kinds("member").containsAll(List.of("others.prank", "others.take", "world.explosive")), "war between friends");
        assertTrue(creative.kinds("admin").contains("read"), "each role adds to the roles below it");
        Profiles.Profile survival = Profiles.parse("survival-friends", "mod:almighty", template("survival-friends"));
        assertFalse(survival.kinds("member").contains("others.take"), "survival friends keep their items");
        Profiles.Profile pub = Profiles.parse("public", "mod:almighty", template("public"));
        assertTrue(pub.kinds("member").stream().noneMatch(k -> k.startsWith("others.")), "public closes others' things by rights");
        // The settings v1 kept as template data ([compat]) are gone: a table naming them is refused.
        assertThrows(Profiles.Invalid.class, () -> Profiles.parse("mine", "config", template("survival-friends") + "\n[compat]\nbutton_teleport_level = 2\n"));
    }

    @Test
    void templatesHoldNoPeople() throws Exception {
        for (String name : Profiles.TEMPLATES) {
            String text = template(name);
            assertFalse(text.matches("(?s).*[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-.*"), name + " holds a UUID");
            assertFalse(text.contains("ZentixUA"), name + " names a person");
        }
        String withOwner = template("survival-friends") + "\n# owner 4f6a1c2e-0000-4000-8000-000000000001\n";
        Profiles.Invalid e = assertThrows(Profiles.Invalid.class, () -> Profiles.parse("mine", "config", withOwner));
        assertTrue(e.getMessage().contains("no people"), e.getMessage());
    }

    @Test
    void mistakesAreNamed() {
        String base = "version = 2\ndescription = \"x\"\nabove_rights = \"refuse\"\nowner_decides_unrestorable = true\n";
        for (String[] bad : new String[][]{
                {base + "[roles.member]\nkinds = [\"fly\"]\nmax_level = 2\n", "unknown kind fly"},
                {base + "[roles.member]\nkinds = []\nmax_level = 7\n", "max_level is 0 to 4"},
                {base + "[roles.member]\nkinds = []\nmax_level = 2\n[roles.admin]\nkinds = []\nmax_level = 1\n", "below a lower role"},
                {base + "[limits]\nnukes = 3\n", "unknown key nukes"},
                {base + "[limits]\nothers.move = 3\n", "in quotes"},
                {base + "[style]\nreplies = \"loud\"\npublic_fallback_at = 1\n", "replies is one of"},
                {base.replace("above_rights = \"refuse\"", "above_rights = \"maybe\""), "above_rights is one of"},
                {base + "notify_victim = \"never\"\n", "unknown key notify_victim"},
                {base + "colour = 1\n", "unknown key colour"},
                {base.replace("version = 2", "version = 1"), "version = 2"}}) {
            Profiles.Invalid e = assertThrows(Profiles.Invalid.class, () -> Profiles.parse("mine", "config", bad[0]), bad[1]);
            assertTrue(e.getMessage().contains(bad[1]), e.getMessage());
        }
    }

    private Path pack(String name, Map<String, String> profiles) throws IOException {
        Path root = tmp.resolve(name);
        Files.createDirectories(root);
        Files.writeString(root.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":48,\"description\":\"" + name + "\"}}");
        for (var e : profiles.entrySet()) {
            Path file = root.resolve("data/almighty/almighty/profiles/" + e.getKey() + ".toml");
            Files.createDirectories(file.getParent());
            Files.writeString(file, e.getValue(), StandardCharsets.UTF_8);
        }
        return root;
    }

    private static PackResources resources(String id, Path root) {
        return new PathPackResources(new PackLocationInfo(id, Component.literal(id), PackSource.DEFAULT, Optional.empty()), root);
    }

    @Test
    void datapackOverride() throws Exception {
        Path mod = pack("mod", Map.of("rp", template("rp"), "public", template("public")));
        Path datapack = pack("datapack", Map.of("rp", template("rp").replaceFirst("description = \"[^\"]*\"", "description = \"Our RP\"")));
        List<String> errors = new ArrayList<>();
        try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.SERVER_DATA,
                List.of(resources("mod/almighty", mod), resources("file/ours", datapack)))) {
            Map<String, Profiles.Profile> data = Profiles.fromData(rm, errors);
            assertEquals(List.of(), errors);
            assertEquals("Our RP", data.get("rp").description());
            assertEquals("datapack:ours", data.get("rp").source());
            assertEquals("mod:almighty", data.get("public").source());
            // The owner's copy in config wins over every pack.
            Path owner = tmp.resolve("config");
            Files.createDirectories(owner);
            Files.writeString(owner.resolve("rp.toml"), template("rp").replaceFirst("description = \"[^\"]*\"", "description = \"Mine\""));
            Files.writeString(owner.resolve("broken.toml"), "version = 2\n");
            Map<String, Profiles.Profile> all = Profiles.withOwnerCopies(data, owner, errors, () -> {});
            assertEquals("Mine", all.get("rp").description());
            assertEquals("config", all.get("rp").source());
            assertFalse(all.containsKey("broken"));
            assertEquals(1, errors.size(), errors.toString());

            // A world picks its profile in world.toml; without one it is the default template (locked when unreadable).
            Path world = tmp.resolve("world.toml");
            Path server = tmp.resolve("server").resolve("world.toml");
            Profiles.Loaded loaded = new Profiles.Loaded(owner, server, world);
            assertTrue(loaded.fresh(), "nobody chose: setup starts here");
            loaded.refresh(rm, 0);
            String none = all.containsKey(Profiles.DEFAULT) ? Profiles.DEFAULT : "locked";
            assertEquals(none, loaded.active().name());
            Files.writeString(world, "profile = \"rp\"\n");
            loaded.refresh(rm, 1);
            assertEquals(none, loaded.active().name(), "files are read again only after a pause");
            loaded.refresh(rm, Profiles.Loaded.REREAD_MS + 1);
            assertEquals("rp", loaded.active().name());
            assertEquals("Mine", loaded.active().description());
            // Nothing changed: the same object, or the rights table would be made anew at every look.
            Profiles.Loaded kept = new Profiles.Loaded(owner, server, world);
            kept.refresh(rm, 10_000);
            Profiles.Profile same = kept.active();
            kept.refresh(rm, 20_000);
            assertSame(same, kept.active());
            assertTrue(kept.errors().stream().anyMatch(s -> s.contains("broken")), "a broken copy is still told of: " + kept.errors());
            Files.writeString(owner.resolve("rp.toml"), template("rp").replaceFirst("description = \"[^\"]*\"", "description = \"Edited\""));
            kept.refresh(rm, 30_000);
            assertEquals("Edited", kept.active().description(), "a hand edit is read");
            kept.refresh(rm, 1_000);
            Files.writeString(owner.resolve("rp.toml"), template("rp").replaceFirst("description = \"[^\"]*\"", "description = \"Mine\""));
            kept.refresh(rm, 7_000);
            assertEquals("Mine", kept.active().description(), "also after the clock went back");
            // A copy that cannot be read (here: no UTF-8) gives nothing of the template's, and is tried again though it does not change.
            Path copy = owner.resolve("rp.toml");
            byte[] good = Files.readAllBytes(copy), bad = good.clone();
            bad[bad.length - 1] = (byte) 0xff;
            var time = java.nio.file.attribute.FileTime.fromMillis(1_000_000);
            Files.write(copy, bad);
            Files.setLastModifiedTime(copy, time);
            kept.refresh(rm, 20_000);
            assertEquals("locked", kept.active().name());
            Files.write(copy, good);
            Files.setLastModifiedTime(copy, time);
            kept.refresh(rm, 30_000);
            assertEquals("Mine", kept.active().description());
            Files.writeString(copy, "version = 2\n");
            kept.refresh(rm, 40_000);
            assertEquals("locked", kept.active().name(), "a broken copy never opens the template under it");
            Files.delete(copy);
            kept.refresh(rm, 50_000);
            assertEquals(data.containsKey("rp") ? "rp" : "locked", kept.active().name(), "without a copy the template holds");
            Files.write(copy, good);
            Files.writeString(world, "profile = \"nope\"\n");
            loaded.refresh(rm, 3 * Profiles.Loaded.REREAD_MS);
            assertEquals("locked", loaded.active().name(), "an unknown choice locks to the owner");
            assertTrue(loaded.errors().stream().anyMatch(s -> s.contains("nope")), loaded.errors().toString());
            // A broken file never gives a template's rights (PURGE-345 review): locked too.
            Files.writeString(world, "profile = 3\n");
            loaded.refresh(rm, 5 * Profiles.Loaded.REREAD_MS);
            assertEquals("locked", loaded.active().name(), "a broken world.toml locks to the owner");

            // The server's choice outlives the world: a new one starts with it, setup done; a world's own wins there.
            Files.createDirectories(server.getParent());
            Files.writeString(server, "profile = \"rp\"\nsetup = \"done\"\n");
            Profiles.Loaded next = new Profiles.Loaded(owner, server, tmp.resolve("next").resolve("world.toml"));
            assertFalse(next.fresh(), "a new world of a server set up needs no setup");
            next.refresh(rm, 0);
            assertEquals("rp", next.active().name());
            assertEquals(new Setup.World("rp", false, false), next.world());
            Files.writeString(world, "profile = \"public\"\nsetup = \"pending\"\n");
            assertEquals(new Setup.World("rp", false, false), loaded.world(), "a suggestion nobody answered yields to the owner's choice");
            Files.writeString(world, "lan = \"asked\"\n");
            assertEquals(new Setup.World("rp", false, true), loaded.world());
            Files.writeString(world, "profile = \"public\"\n");
            assertEquals("public", loaded.world().profile(), "the world's own choice wins in it");
            loaded.suggested("public");
            Files.writeString(server, "# no profile\n");
            assertEquals(Profiles.DEFAULT, next.world().profile());
            assertEquals(none, loaded.others().name(), "a server file naming none: the default, as another world gets, not the suggestion");
            Files.delete(server);
            assertEquals("public", loaded.others().name(), "nobody chose: the suggestion");
            Files.writeString(server, "profile = 3\n");
            assertEquals("public", loaded.world().profile(), "which needs nothing of the server's file");
            assertEquals("locked", next.world().profile(), "a broken server choice locks the worlds that follow it");
        }
    }

    @Test
    void styleDecidesTheReplyPlace() {
        assertFalse(new Profiles.Style(Profiles.Replies.PUBLIC, 0).replyPrivately(100));
        assertTrue(new Profiles.Style(Profiles.Replies.PRIVATE, 20).replyPrivately(1));
        Profiles.Style auto = new Profiles.Style(Profiles.Replies.AUTO, 20);
        assertFalse(auto.replyPrivately(20), "a small server hears replies in public chat");
        assertTrue(auto.replyPrivately(21), "above the line replies go to the requester alone");
    }
}
