package ua.zentix.almighty.policy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.effect.Decide;
import ua.zentix.almighty.policy.effect.Effects;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F15: on a server with a permission plugin the GM's rights are the plugin's groups. Its {@code almighty.role} and
 * {@code almighty.max_level} options set the role and level, and an explicit {@code almighty.kind.<kind>} wins over
 * the profile (false too). The plugin never makes an owner, never reaches an unverified player and never passes the
 * agent's ceiling. The handler here stands in for LuckPerms, as {@code Nodes.handler} does in GameTest.
 */
class NodesTest {
    private static final UUID PLAYER = UUID.randomUUID(), OWNER = UUID.randomUUID();
    /** An offline-mode UUID (version 3): never verified. */
    private static final UUID UNVERIFIED = UUID.nameUUIDFromBytes("OfflinePlayer:Mallory".getBytes(StandardCharsets.UTF_8));

    private static Profiles.Profile survivalFriends() throws Exception {
        try (InputStream in = NodesTest.class.getResourceAsStream("/data/almighty/almighty/profiles/survival-friends.toml")) {
            return Profiles.parse("survival-friends", "mod:almighty", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static void setUp(Nodes.Handler h) throws Exception {
        Identity.mode(Identity.Mode.PROXY);
        Policy friends = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + OWNER + "\"]");
        Nodes.start(null, () -> friends);
        Nodes.snapshot(Map.of(PLAYER, "Player", OWNER, "Owner"), Map.of(), true);
        Nodes.handler(h);
        Nodes.roleOption(() -> true);
    }

    @AfterEach
    void tearDown() {
        Nodes.handler(null);
        Nodes.roleOption(() -> false);
        Identity.mode(Identity.Mode.AUTO);
    }

    @Test
    void handlerRoleAndMaxLevel() throws Exception {
        String[] role = {"builder"};
        Integer[] level = {3};
        setUp(new Nodes.Handler() {
            public Boolean get(UUID player, Node node) {
                return null;
            }

            public String role(UUID player) {
                return role[0];
            }

            public Integer maxLevel(UUID player) {
                return level[0];
            }
        });
        assertEquals(Role.BUILDER, Nodes.role(PLAYER), "the plugin's role over the preset's member");
        Nodes.roleOption(() -> false);
        assertEquals(Role.MEMBER, Nodes.role(PLAYER), "on legacy (policy.toml v1) the meta changes nothing");
        Nodes.roleOption(() -> true);
        assertEquals(Role.OWNER, Nodes.role(OWNER), "policy owners stay owners whatever the plugin says");
        assertEquals(Role.GUEST, Nodes.role(UNVERIFIED), "an unverified player is a guest whatever the plugin says");
        role[0] = "owner";
        assertEquals(Role.ADMIN, Nodes.role(PLAYER), "the plugin never makes an owner");
        role[0] = "nonsense";
        assertEquals(Role.MEMBER, Nodes.role(PLAYER), "an unknown role is no answer: the preset decides");
        role[0] = null;
        assertEquals(3, Nodes.maxLevel(PLAYER));
        level[0] = 4;
        assertEquals(3, Nodes.maxLevel(PLAYER), "level 4 is the owner's");
        assertNull(Nodes.maxLevel(UNVERIFIED));
        assertNull(Nodes.maxLevel(OWNER), "the owner runs at 4 anyway");
        // The decision uses it: a member whose group says max_level 3, under an admin ceiling.
        level[0] = 3;
        Decide.Allowance a = Effects.allowance(survivalFriends(), Role.MEMBER, 0, Role.ADMIN, 3, java.util.Set.of(), PLAYER);
        assertEquals(3, a.power());
        // Under a builder ceiling the level is capped at the ceiling's.
        assertEquals(2, Effects.allowance(survivalFriends(), Role.MEMBER, 0, Role.BUILDER, 3, java.util.Set.of(), PLAYER).power());
        level[0] = null;
        assertEquals(2, Effects.allowance(survivalFriends(), Role.MEMBER, 0, Role.ADMIN, 3, java.util.Set.of(), PLAYER).power(), "unset: the profile's");
    }

    @Test
    void explicitFalseWins() throws Exception {
        setUp(new Nodes.Handler() {
            public Boolean get(UUID player, Node node) {
                return null;
            }

            public Boolean kind(UUID player, String kind) {
                return switch (kind) {
                    case "others.give" -> false;
                    case "others.harm" -> true;
                    default -> null;
                };
            }
        });
        Profiles.Profile p = survivalFriends();
        assertTrue(p.kinds("member").contains("others.give"), "the profile gives members gifts to others");
        Decide.Allowance a = Effects.allowance(p, Role.MEMBER, 0, Role.ADMIN, 0, java.util.Set.of(), PLAYER);
        assertFalse(a.kinds().contains("others.give"), "the plugin's explicit false wins over the profile");
        assertTrue(a.kinds().contains("others.harm"), "an explicit true adds a kind the role lacks");
        assertTrue(a.kinds().contains("self.move"), "unset kinds keep the profile's default");
        // Never past the agent's ceiling: under a builder ceiling, an admin kind stays out.
        assertFalse(Effects.allowance(p, Role.MEMBER, 0, Role.BUILDER, 0, java.util.Set.of(), PLAYER).kinds().contains("others.harm"));
        // An unverified player and the agent unasked (no player) get the profile as it is.
        assertTrue(Effects.allowance(p, Role.MEMBER, 0, Role.ADMIN, 0, java.util.Set.of(), UNVERIFIED).kinds().contains("others.give"));
        assertTrue(Effects.allowance(p, Role.MEMBER, 0, Role.ADMIN, 0, java.util.Set.of(), null).kinds().contains("others.give"));
        assertTrue(Nodes.KIND_NODES.contains("others.give") && !Nodes.KIND_NODES.contains("mods"), "mods is never a node");
    }
}
