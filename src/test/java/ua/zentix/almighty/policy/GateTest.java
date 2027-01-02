package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The gate: floor without a ticket, requester's rights capped by the ceiling with one, deny by default. */
public class GateTest {
    /** A gate whose permission plugin says of every node what {@code holds} says. */
    public static Gate gate(Policies policies, Tickets tickets, java.util.function.BiPredicate<UUID, Node> holds, java.util.function.Predicate<String> isBot) {
        Gate g = new Gate(policies, tickets, isBot);
        g.table(new ua.zentix.almighty.policy.rights.LiveTable(policies::current, () -> null, List::of, (player, kind) -> {
            Node n = Node.byKind(kind);
            return n == null ? null : (Boolean) holds.test(player, n);
        }));
        return g;
    }

    /** Every method of Api (kept in step by GmGateGameTests, which checks the live table). */
    static final List<String> METHODS = List.of("status", "players", "player", "entities", "command", "function", "say",
            "blocks", "map", "look", "build", "undo", "jobs", "job", "cancel", "area.prepare", "area.release", "areas", "bots",
            "bot", "bot.spawn", "bot.remove", "bot.act", "see", "script", "rule.add", "rule.set", "rule.remove", "rules",
            "event.types", "events", "audit", "pending", "changes", "file");

    private final Agents agents = Agents.of(Map.of("gm", "g".repeat(32), "mod", "m".repeat(32)));
    private final Caller gm = new Caller(agents.get("gm"), "127.0.0.1");
    private final Tickets tickets = new Tickets(System::currentTimeMillis);
    private final UUID guest = UUID.randomUUID();
    private final UUID admin = UUID.randomUUID();
    /** A fake permission handler: admin holds everything up to admin, guest only guest nodes. */
    private final java.util.function.BiPredicate<UUID, Node> holder = (id, node) -> (id.equals(admin) ? Role.ADMIN : Role.GUEST).atLeast(node.defaultRole());

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private Gate gate(String toml) throws Exception {
        return gate(Policies.of(Policy.parse(toml)), tickets, holder, name -> name.equals("Robo"));
    }

    @Test
    void everyMethodDeclaresANode() throws Exception {
        for (String m : METHODS) assertNotNull(Methods.node(m, new JsonObject(), n -> false), m);
        assertEquals(Node.SCRIPTS_RUN, Methods.node("script", json("{\"name\":\"hello\"}"), n -> false), "an approved script by name");
        assertEquals(Node.ENGINE, Methods.node("script", json("{\"name\":\"hello\",\"code\":\"1\"}"), n -> false), "code is always the engine");
        assertNull(Methods.node("delete.world", new JsonObject(), n -> false), "unknown methods have none: refused");
    }

    @Test
    void privateIsTodaysBehaviour() throws Exception {
        Gate g = gate("preset = \"private\"");
        for (String m : METHODS) assertDoesNotThrow(() -> g.check(gm, m, new JsonObject()), m);
        assertThrows(RpcException.class, () -> g.check(gm, "delete.world", new JsonObject()), "deny by default");
    }

    @Test
    void noTicketNeverExceedsTheFloor() throws Exception {
        Gate g = gate("preset = \"friends\"");
        g.check(gm, "build", new JsonObject());
        RpcException e = assertThrows(RpcException.class, () -> g.check(gm, "script", json("{\"code\":\"1\"}")));
        assertEquals(403, e.status());
        assertEquals("policy", e.code());
        assertEquals("almighty.engine", e.details().get("node").getAsString());
        assertTrue(e.details().getAsJsonArray("allowed").toString().contains("almighty.build"), "the hint lists what is allowed");
        assertThrows(RpcException.class, () -> g.check(gm, "player", json("{\"player\":\"Bob\"}")));
        Gate pub = gate("preset = \"public\"");
        assertThrows(RpcException.class, () -> pub.check(gm, "build", new JsonObject()), "public floor is guest");
        assertThrows(RpcException.class, () -> pub.check(gm, "say", json("{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hi\"}]}")), "everyone needs speak.all");
        assertThrows(RpcException.class, () -> pub.check(gm, "say", json("{\"deliveries\":[{\"to\":\"to/Bob\",\"text\":\"hi\"}]}")),
                "unasked, even a whisper is speak.all: speak.reply is a reply to the requester alone");
        String t = Tickets.newId();
        tickets.mint(t, guest, "Guest", "gm", 1, true);
        pub.check(gm, "say", json("{\"deliveries\":[{\"to\":\"to/guest\",\"text\":\"hi\"},{\"to\":\"mind/gm\",\"text\":\"noted\"}],\"for\":\"" + t + "\"}"));
        pub.check(gm, "say", json("{\"deliveries\":[{\"to\":\"to/Guest\",\"text\":\"hi\",\"style\":\"actionbar\"}],\"for\":\"" + t + "\"}"));
        // Nothing said to anybody (a mind passes a line that was not for it) needs no more than a reply.
        pub.check(gm, "say", json("{\"pass\":[\"d1\"],\"for\":\"" + t + "\"}"));
        for (String bad : new String[]{"[]", "[{\"to\":\"to/@all\",\"text\":\"hi\"}]", "[{\"to\":\"to/Guest\",\"text\":\"hi\"},{\"to\":\"to/Bob\",\"text\":\"hi\"}]",
                "[{\"to\":\"to/Guest\",\"text\":\"hi\",\"style\":\"TITLE\"}]", "[{\"to\":\"to/@a\",\"text\":\"hi\"}]", "[{\"to\":\"out/log\",\"text\":\"hi\"}]"}) {
            assertThrows(RpcException.class, () -> pub.check(gm, "say", json("{\"deliveries\":" + bad + ",\"for\":\"" + t + "\"}")),
                    bad + ": not a private reply to the requester");
        }
        // A requester named All replies to to/All alone; everyone (to/@all) stays speak.all.
        String all = Tickets.newId();
        tickets.mint(all, UUID.randomUUID(), "All", "gm", 1, true);
        pub.check(gm, "say", json("{\"deliveries\":[{\"to\":\"to/All\",\"text\":\"hi\"}],\"for\":\"" + all + "\"}"));
        assertThrows(RpcException.class, () -> pub.check(gm, "say", json("{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hi\"}],\"for\":\"" + all + "\"}")),
                "everyone is never a reply, whatever the requester is named");
    }

    /** #745: a script's calls hold what its asker holds at each of them, within the agent's ceiling, and nobody else's. */
    @Test
    void aScriptsCallsHoldTheAskersPresentRights() throws Exception {
        UUID asker = UUID.randomUUID();
        var role = new java.util.concurrent.atomic.AtomicReference<>(Role.ADMIN);
        String friends = "preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"%s\"";
        java.util.function.BiPredicate<UUID, Node> live = (id, node) -> (id.equals(asker) ? role.get() : id.equals(admin) ? Role.ADMIN : Role.GUEST).atLeast(node.defaultRole());
        Gate g = gate(Policies.of(Policy.parse(friends.formatted("owner"))), tickets, live, name -> false);
        Gate low = gate(Policies.of(Policy.parse(friends.formatted("member"))), tickets, live, name -> false);
        Caller script = gm.withActs(List.of(new Gate.Actor(asker, "Olga")), asker);
        JsonObject pack = json("{\"action\":\"add\"}");
        g.check(script, "pack", pack);
        assertThrows(RpcException.class, () -> low.check(script, "pack", pack), "the agent's ceiling holds in a script");
        role.set(Role.MEMBER);
        assertEquals("policy", assertThrows(RpcException.class, () -> g.check(script, "pack", pack), "demoted while it runs").code());
        // As a call that waited for a yes runs again (Confirmations.run).
        assertThrows(RpcException.class, () -> g.check(script.withRequester(null), "pack", pack), "demoted while it waited");
        // Another person's live ticket, learned or remembered, is not the script's to use.
        String other = Tickets.newId();
        tickets.mint(other, admin, "Ada", "gm", 1, true);
        g.check(gm, "pack", json("{\"action\":\"add\",\"for\":\"" + other + "\"}"));
        assertEquals("for", assertThrows(RpcException.class, () -> g.designate(script, json("{\"for\":\"" + other + "\"}"))).code());
        assertEquals(asker, script.withScope("s").withMind(null).withRequester(null).acts().getFirst().person(), "kept by every copy");
    }

    @Test
    void ticketsUseTheRequestersRightsCappedByTheCeiling() throws Exception {
        Gate g = gate("preset = \"private\"");
        String t = Tickets.newId();
        tickets.mint(t, guest, "Guest", "gm", 1, true);
        // In private the floor is owner, yet a guest's request runs with the guest's rights: a ticket only narrows.
        assertThrows(RpcException.class, () -> g.check(gm, "build", json("{\"for\":\"" + t + "\"}")));
        g.check(gm, "status", json("{\"for\":\"" + t + "\"}"));
        String a = Tickets.newId();
        tickets.mint(a, admin, "Admin", "mod", 2, true);
        Caller mod = new Caller(agents.get("mod"), "127.0.0.1");
        Gate f = gate("preset = \"friends\"\n[agents.mod]\nceiling = \"builder\"");
        f.check(mod, "area.prepare", json("{\"for\":\"" + a + "\"}"));
        RpcException e = assertThrows(RpcException.class, () -> f.check(mod, "player", json("{\"for\":\"" + a + "\"}")));
        assertTrue(e.getMessage().contains("ceiling"), "an admin's request is still capped by the agent's ceiling: " + e.getMessage());
        assertThrows(RpcException.class, () -> f.check(gm, "status", json("{\"for\":\"" + a + "\"}")), "another agent's ticket");
    }

    @Test
    void nodesFollowParameters() throws Exception {
        assertEquals(Node.OBSERVE_WORLD, Methods.node("see", json("{\"who\":\"Robo\"}"), n -> n.equals("Robo")), "a bot's eyes");
        assertEquals(Node.OBSERVE_PLAYERS, Methods.node("see", json("{\"who\":\"Bob\"}"), n -> false), "a player's eyes");
        assertEquals(Node.ENGINE, Methods.node("rule.add", json("{\"then\":[{\"script\":\"x\"}]}"), n -> false));
        assertEquals(Node.RULES, Methods.node("rule.add", json("{\"event\":\"x\"}"), n -> false));
        assertEquals(Node.BOTS_ADMIN, Methods.node("bot.spawn", json("{\"gamemode\":\"creative\"}"), n -> false));
        assertEquals(Node.BOTS_ADMIN, Methods.node("bot.spawn", json("{\"marker\":false}"), n -> false));
        assertEquals(Node.BOTS, Methods.node("bot.spawn", json("{\"gamemode\":\"survival\"}"), n -> false));
        assertEquals(Node.BOTS_ADMIN, Methods.node("bot.act", json("{\"actions\":[{\"payload\":\"x:y\"}]}"), n -> false));
        // The game's own of a menu is a click like any other, and one a step sends is refused for that step; what nobody can judge is not.
        for (String own : List.of("select_trade", "minecraft:rename_item", "minecraft:chat_command")) {
            assertEquals(Node.BOTS, Methods.node("bot.act", json("{\"actions\":[{\"payload\":\"" + own + "\"}]}"), n -> false), own);
        }
        for (String other : List.of("minecraft:set_command_block", "minecraft:brand", "{it.name}", "mod:select_trade")) {
            assertEquals(Node.BOTS_ADMIN, Methods.node("bot.act", json("{\"actions\":[{\"payload\":\"" + other + "\"}]}"), n -> false), other);
        }
        // Wherever a program holds it.
        for (String in : List.of("{\"repeat\":[%s],\"times\":1}", "{\"if\":{\"health\":1},\"then\":[%s]}", "{\"if\":{\"health\":1},\"then\":[{\"slot\":1}],\"else\":%s}")) {
            assertEquals(Node.BOTS_ADMIN, Methods.node("bot.act", json("{\"actions\":[{\"wait\":1}," + in.replace("%s", "{\"payload\":\"x:y\"}") + "]}"), n -> false), in);
            assertEquals(Node.BOTS, Methods.node("bot.act", json("{\"actions\":[" + in.replace("%s", "{\"slot\":2}") + "]}"), n -> false), in);
        }
        // The world's files are read with knowledge, changed with files.write; the owner's tables stay under policy.
        assertEquals(Node.FILES_WRITE, Methods.node("file", json("{\"action\":\"write\",\"path\":\"memory/ann/a.md\",\"text\":\"t\"}"), n -> false));
        assertEquals(Node.FILES_WRITE, Methods.node("file", json("{\"action\":\"purge\",\"path\":\"memory/ann/a.md\"}"), n -> false));
        assertEquals(Node.KNOWLEDGE, Methods.node("file", json("{\"action\":\"search\",\"query\":\"x\"}"), n -> false));
        assertEquals(Node.KNOWLEDGE, Methods.node("file", json("{}"), n -> false));
        assertEquals(Node.POLICY, Methods.node("file", json("{\"action\":\"write\",\"path\":\"rights/x.json\",\"text\":\"{}\"}"), n -> false));
        assertEquals(Node.POLICY, Methods.node("file", json("{\"action\":\"read\",\"path\":\"/Policy.toml\"}"), n -> false));
        // A file inside a datapack needs what the pack does, whatever its name: long, deep or a Windows device's.
        for (String inside : List.of("", "/data/a/function/aux.mcfunction", "/data/a/function/" + "n".repeat(100) + ".mcfunction", "/data/a/function/a/b/c/d/e/f/g.mcfunction")) {
            for (String action : List.of("read", "write", "undo")) {
                assertEquals(Node.POLICY, Methods.node("file", json("{\"action\":\"" + action + "\",\"path\":\"datapacks/arena" + inside + "\"}"), n -> false), action + inside);
            }
        }
        assertEquals(Node.SPEAK_ALL, Methods.node("say", json("{\"deliveries\":[{\"to\":\"to/a\",\"style\":\"title\"}]}"), n -> false));
        assertEquals(Node.OBSERVE_WORLD, Methods.node("entities", json("{\"center\":[0,0,0]}"), n -> false), "the list leaves players out");
        assertEquals(Node.OBSERVE_PLAYERS, Methods.node("entities", json("{\"type\":\"player\"}"), n -> false));
        assertEquals(Node.OBSERVE_WORLD, Methods.node("entities", json("{\"type\":\"zombie\"}"), n -> false));
        assertEquals(Set.of(), Set.of());
    }

    /**
     * docs/admin/privacy.md: whose rows of the world's history a call may not read. Everyone whose words the turn carries
     * counts, and a name this server cannot verify, or nobody, comes back as null: it reads nothing of a real player's.
     */
    @Test
    void historyLacksWhoeverMayNotReadPlayers() throws Exception {
        Gate pub = gate("preset = \"public\"");
        java.util.function.BiFunction<UUID, String, JsonObject> as = (id, name) -> {
            String t = Tickets.newId();
            tickets.mint(t, id, name, "gm", 1, Identity.verified(id));
            return json("{\"for\":\"" + t + "\"}");
        };
        assertEquals(List.of(), pub.lacking(gm, as.apply(admin, "Admin"), Node.OBSERVE_PLAYERS), "an admin reads all");
        assertEquals(List.of(guest), pub.lacking(gm, as.apply(guest, "Guest"), Node.OBSERVE_PLAYERS));
        UUID offline = UUID.nameUUIDFromBytes("OfflinePlayer:Guest".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(java.util.Collections.singletonList(null), pub.lacking(gm, as.apply(offline, "Guest"), Node.OBSERVE_PLAYERS), "a taken name");
        assertEquals(java.util.Collections.singletonList(null), pub.lacking(gm, new JsonObject(), Node.OBSERVE_PLAYERS), "nobody asked");
        pub.minds(m -> new Gate.MindCap(null, Gate.Actor.FLOOR, Set.of()));
        pub.work(m -> List.of(new Gate.Request(Gate.Request.Kind.LINE, List.of(new Gate.Actor(admin, "Admin"))), new Gate.Request(Gate.Request.Kind.LINE, List.of(new Gate.Actor(guest, "Guest")))));
        assertEquals(List.of(guest), pub.lacking(new Caller(agents.get("gm"), "127.0.0.1", null, "main"), new JsonObject(),
                Node.OBSERVE_PLAYERS), "an admin's words beside a guest's lend the guest nothing");
    }

    /** A ticket reads its own player (observe.self, guest); never another player, never without a ticket. */
    @Test
    void ticketReadsItsOwnPlayerOnly() throws Exception {
        Gate pub = gate("preset = \"public\"");
        String t = Tickets.newId();
        tickets.mint(t, guest, "Guest", "gm", 1, true);
        pub.check(gm, "player", json("{\"player\":\"guest\",\"for\":\"" + t + "\"}"));
        pub.check(gm, "see", json("{\"who\":\"Guest\",\"for\":\"" + t + "\"}"));
        pub.check(gm, "see", json("{\"who\":\"" + guest + "\",\"for\":\"" + t + "\"}"));
        for (String other : new String[] {"{\"player\":\"Bob\"", "{\"player\":null"}) {
            RpcException e = assertThrows(RpcException.class, () -> pub.check(gm, "player", json(other + ",\"for\":\"" + t + "\"}")));
            assertEquals("almighty.observe.players", e.details().get("node").getAsString(), other);
        }
        assertThrows(RpcException.class, () -> pub.check(gm, "see", json("{\"who\":\"" + admin + "\",\"for\":\"" + t + "\"}")));
        assertThrows(RpcException.class, () -> pub.check(gm, "player", json("{\"player\":\"Guest\"}")), "no ticket: no self");
        assertThrows(RpcException.class, () -> pub.check(gm, "players", json("{\"for\":\"" + t + "\"}")), "the list is others too");
    }

    /**
     * #618: a mind's powers (the host's box, the web, an unboxed engine) are rights-table rows computed like every right
     * of the mind: its owner's rights (the opener at its floor when no person owns it) under the opener's ceiling, minus drop. No bridge method
     * reaches them; web and workspace are a member's by default.
     */
    @Test
    void aMindsPowersAreItsRights() throws Exception {
        assertNull(Methods.node("web.read", json("{\"url\":\"https://x.example/\"}"), n -> false), "web.read is gone");
        assertEquals(Role.MEMBER, Node.WEB.defaultRole());
        assertEquals(Role.MEMBER, Node.WORKSPACE.defaultRole());
        Gate.MindCap mine = new Gate.MindCap(null, Gate.Actor.FLOOR, Set.of());
        assertEquals(List.of("workspace", "web", "engine"), gate("preset = \"private\"").powers("gm", mine), "the owner's own mind");
        assertEquals(List.of("workspace", "engine"), gate("preset = \"private\"").powers("gm", new Gate.MindCap(null, Gate.Actor.FLOOR, Set.of("web"))),
                "drop web");
        assertEquals(List.of("workspace", "web"), gate("preset = \"friends\"").powers("gm", mine), "friends: a member's floor, no engine");
        assertEquals(List.of(), gate("preset = \"friends\"").powers("gm", new Gate.MindCap(null, new Gate.Actor(guest, "Guest"), Set.of())),
                "owned by a guest: the guest's");
        assertEquals(List.of(), gate("preset = \"public\"").powers("gm", mine), "public: the floor is a guest's");
        Gate pub = gate("preset = \"public\"");
        assertTrue(pub.personHolds("gm", admin, "web"), "an admin holds the web themself");
        assertFalse(pub.personHolds("gm", guest, "workspace"), "a guest does not");
        assertFalse(pub.personHolds("gm", admin, "nope"));
    }

    /**
     * #618, principle 4: what the GM host withholds without a call to refuse (a mind's missing power, one a speaker
     * lacks) comes with who can allow it, the same names a refused call gives: the owners for the power of a mind no
     * person owns (its floor is the owner's), the owners and the admins online for a verified person's (never the person).
     */
    @Test
    void aWithheldPowerSaysWhoCanAllowIt() throws Exception {
        UUID artem = UUID.randomUUID(), carl = UUID.randomUUID();
        Policy friends = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + artem + "\"]");
        try {
            Nodes.start(null, () -> friends);
            Nodes.snapshot(Map.of(artem, "Artem", carl, "Carl", guest, "Guest"), Map.of(carl, 3), true);
            Gate g = gate(Policies.of(friends), tickets, holder, name -> false);
            Gate.MindCap guests = new Gate.MindCap(null, new Gate.Actor(guest, "Guest"), Set.of());
            assertEquals("Artem or Carl can allow it.", g.canAllow("gm", guests, "workspace"),
                    "a guest's mind: its powers are the guest's (P1), so whoever can give them to the guest");
            assertEquals("Artem can allow it.", g.canAllow("gm", new Gate.MindCap(null, Gate.Actor.FLOOR, Set.of()), "engine"));
            assertNull(g.canAllow("gm", guests, "nope"));
            assertEquals(Gate.DROPPED, g.canAllow("gm", new Gate.MindCap(null, Gate.Actor.FLOOR, Set.of("web")), "web"),
                    "a drop is structural: nobody can give it back, as a call on it is refused");
            String who = g.canAllowPerson("gm", guest, "web");
            assertTrue(who.contains("Artem") && who.contains("Carl") && who.endsWith("can allow it."), who);
            assertFalse(g.canAllowPerson("gm", carl, "workspace").contains("Carl"), "never the person themself");
        } finally {
            Nodes.snapshot(Map.of(), Map.of(), true);
            Nodes.start(null, Policy::defaults);
        }
    }

    /**
     * #590: whether a refusal is the agent's ceiling (only the owner can change it) is read from the compiled table, not
     * the node's default role: an agent's own {@code deny} row on {@code build} makes a guest's build request "beyond what
     * this game master may ever do", decided by the owner alone, though its admin ceiling is above build's default.
     */
    @Test
    void theCeilingIsReadFromTheTable() throws Exception {
        UUID artem = UUID.randomUUID(), carl = UUID.randomUUID();
        Policy denied = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + artem + "\"]\n[agents.mod]\ndeny = [\"build\"]\n");
        try {
            Nodes.start(null, () -> denied);
            Nodes.snapshot(Map.of(artem, "Artem", carl, "Carl", guest, "Guest"), Map.of(carl, 3), true);
            Gate g = gate(Policies.of(denied), tickets, holder, name -> false);
            Caller mod = new Caller(agents.get("mod"), "127.0.0.1");
            String t = Tickets.newId();
            tickets.mint(t, guest, "Guest", "mod", 1, true);
            RpcException e = assertThrows(RpcException.class, () -> g.check(mod, "build", json("{\"for\":\"" + t + "\"}")));
            assertEquals("[\"Artem\"]", e.details().get("who_can_allow").toString(), "the agent's row: the owner alone");
            assertTrue(e.details().get("plain").getAsString().startsWith("This is beyond what this game master may ever do"), e.details().get("plain").getAsString());
            assertTrue(e.getMessage().contains("agent mod's ceiling"), e.getMessage());
        } finally {
            Nodes.snapshot(Map.of(), Map.of(), true);
            Nodes.start(null, Policy::defaults);
        }
    }

    /**
     * A "not yours" refusal says what is missing in plain words and who could allow it: the owners and the
     * admins online on a friends server (never the asker), the owners alone for the agent's ceiling or the owner's
     * engine, "staff" on a public server, nobody in single-player; and never a command that would grant it.
     */
    @Test
    void refusalNamesWhoCanAllow() throws Exception {
        UUID artem = UUID.randomUUID(), carl = UUID.randomUUID(), ghost = UUID.randomUUID();
        Policy friends = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + artem + "\"]");
        try {
            Nodes.start(null, () -> friends);
            Nodes.snapshot(Map.of(artem, "Artem", carl, "Carl", guest, "Guest"), Map.of(carl, 3), true);
            Gate g = gate(Policies.of(friends), tickets, holder, name -> false);
            String t = Tickets.newId();
            tickets.mint(t, guest, "Guest", "gm", 1, true);
            RpcException e = assertThrows(RpcException.class, () -> g.check(gm, "build", json("{\"for\":\"" + t + "\"}")));
            assertEquals("build and undo own builds", e.details().get("missing").getAsString());
            assertEquals("[\"Artem\",\"Carl\"]", e.details().get("who_can_allow").toString(), "the owner, then admins online");
            assertEquals("This is beyond Guest's rights here (build and undo own builds). Artem or Carl can allow it.", e.details().get("plain").getAsString());
            // The owner's engine: an admin cannot give it.
            e = assertThrows(RpcException.class, () -> g.check(gm, "script", json("{\"code\":\"1\",\"for\":\"" + t + "\"}")));
            assertEquals("[\"Artem\"]", e.details().get("who_can_allow").toString());
            // The asker is never their own decider; an owner never seen since start is "the server owner".
            Policy two = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + guest + "\", \"" + ghost + "\"]");
            Nodes.start(null, () -> two);
            Gate g2 = gate(Policies.of(two), tickets, (id, n) -> false, name -> false);
            // The asker is an owner here; agent mod's ceiling (admin, unlisted) keeps engine out of its reach (an owner
            // under gm's owner ceiling holds everything: the table short-circuits owners as Nodes.holds does).
            Caller mod = new Caller(agents.get("mod"), "127.0.0.1");
            String tm = Tickets.newId();
            tickets.mint(tm, guest, "Guest", "mod", 1, true);
            e = assertThrows(RpcException.class, () -> g2.check(mod, "script", json("{\"code\":\"1\",\"for\":\"" + tm + "\"}")));
            assertEquals("[]", e.details().get("who_can_allow").toString());
            assertTrue(e.details().get("plain").getAsString().endsWith("The server owner can allow it."), e.details().get("plain").getAsString());
            // Public: staff, never names to strangers.
            Nodes.start(null, () -> friends);
            Gate pub = gate("preset = \"public\"\nowners = [\"" + artem + "\"]");
            e = assertThrows(RpcException.class, () -> pub.check(gm, "build", json("{\"for\":\"" + t + "\"}")));
            assertEquals("[\"staff\"]", e.details().get("who_can_allow").toString());
            assertTrue(e.details().get("plain").getAsString().endsWith("The server's staff can allow it."), e.details().get("plain").getAsString());
            // Unasked: the agent's floor is the owner's file, so only the owner (no admin) can allow it.
            e = assertThrows(RpcException.class, () -> g.check(gm, "area.prepare", json("{}")));
            assertEquals("[\"Artem\"]", e.details().get("who_can_allow").toString(), "unasked: the owner only");
            assertTrue(e.details().get("plain").getAsString().startsWith("This is beyond what the game master may do here on its own"), e.details().get("plain").getAsString());
            // An unverified asker: an admin's role grant would not reach them; the owner only.
            String u = Tickets.newId();
            tickets.mint(u, guest, "Guest", "gm", 2, false);
            e = assertThrows(RpcException.class, () -> g.check(gm, "build", json("{\"for\":\"" + u + "\"}")));
            assertEquals("[\"Artem\"]", e.details().get("who_can_allow").toString(), "unverified: the owner only");
            // LAN: the host decides; single-player without a known host: nobody to ask.
            Nodes.snapshot(Map.of(artem, "Artem"), Map.of(), false);
            Nodes.host(artem);
            e = assertThrows(RpcException.class, () -> g.check(gm, "build", json("{\"for\":\"" + t + "\"}")));
            assertEquals("[\"Artem\"]", e.details().get("who_can_allow").toString(), "LAN: the host");
            Nodes.host(null);
            e = assertThrows(RpcException.class, () -> g.check(gm, "build", json("{\"for\":\"" + t + "\"}")));
            assertEquals("[]", e.details().get("who_can_allow").toString());
            assertTrue(e.details().get("plain").getAsString().endsWith("Nobody here can allow it."));
            // No executable grant in any refusal.
            for (String f : new String[] {"plain", "missing"}) {
                String text = e.details().get(f).getAsString();
                assertFalse(text.contains("/") || text.contains("lp ") || text.contains("almighty."), f + ": " + text);
            }
        } finally {
            Nodes.host(null);
            Nodes.snapshot(Map.of(), Map.of(), true);
            Nodes.start(null, Policy::defaults);
        }
    }

    @Test
    void malformedParametersAre400() {
        for (String[] c : new String[][]{{"see", "{\"who\":{}}"}, {"entities", "{\"type\":[]}"}, {"bot.spawn", "{\"gamemode\":{}}"}}) {
            RpcException e = assertThrows(RpcException.class, () -> Methods.node(c[0], json(c[1]), n -> false));
            assertEquals(400, e.status(), c[0] + " " + c[1]);
        }
        assertDoesNotThrow(() -> Methods.node("bot.spawn", json("{\"marker\":null}"), n -> false));
    }

    /**
     * A mind's call is decided as its
     * opener agent, that agent's own rows of the table included; a dropped node is refused with no ask; a closed mind
     * acts no more; what a mind made (a rule) is held to the same rights at each fire.
     */
    @Test
    void aMindActsAsItsOpenerMinusDrop() throws Exception {
        Gate g = gate("preset = \"private\"\n[agents.mod]\ndeny = [\"build\"]\n");
        g.minds(m -> switch (m) {
            case "judge" -> new Gate.MindCap("mod", Gate.Actor.FLOOR, Set.of());
            case "blind" -> new Gate.MindCap(null, Gate.Actor.FLOOR, Set.of("observe.players"));
            default -> null;
        });
        assertDoesNotThrow(() -> g.check(gm, "build", new JsonObject()), "the host agent builds");
        assertThrows(RpcException.class, () -> g.check(gm.withMind("judge"), "build", new JsonObject()), "mod's own deny row holds for its mind");
        assertDoesNotThrow(() -> g.check(gm.withMind("blind"), "status", new JsonObject()));
        RpcException dropped = assertThrows(RpcException.class, () -> g.check(gm.withMind("blind"), "players", new JsonObject()));
        assertEquals(403, dropped.status());
        RpcException closed = assertThrows(RpcException.class, () -> g.check(gm.withMind("gone"), "status", new JsonObject()));
        assertEquals("mind", closed.code());
        assertTrue(g.holds(new ua.zentix.almighty.policy.Doer("gm", null, null, java.util.Set.of()), Node.OBSERVE_PLAYERS));
        assertFalse(g.holds(new ua.zentix.almighty.policy.Doer("gm", null, "blind", java.util.Set.of()), Node.OBSERVE_PLAYERS), "a rule the mind made sees no more than the mind");
        assertFalse(g.holds(new ua.zentix.almighty.policy.Doer("gm", null, "gone", java.util.Set.of()), Node.OBSERVE_WORLD), "nor anything once it closed");
    }

    /** A friends server with an owner, a second owner, a builder and two members, and one mind {@code god} of the owner's. */
    private final class Work implements AutoCloseable {
        final Gate.Actor owner = new Gate.Actor(UUID.randomUUID(), "Artem"), second = new Gate.Actor(UUID.randomUUID(), "Olga"),
                newcomer = new Gate.Actor(guest, "Newcomer"), ann = new Gate.Actor(UUID.randomUUID(), "Ann");
        final Policy friends = Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner.person() + "\", \"" + second.person() + "\"]");
        /** Ann alone holds one node above a member's (a permission plugin's). */
        final Gate g = gate(Policies.of(friends), tickets, (id, node) -> id.equals(owner.person()) || id.equals(second.person())
                || id.equals(ann.person()) && node == Node.AREA || Role.MEMBER.atLeast(node.defaultRole()), name -> false);
        List<Gate.Request> held = List.of();
        Gate.Actor worksFor = owner;
        final Caller god = gm.withMind("god");

        Work() throws Exception {
            Nodes.start(null, () -> friends);
            Nodes.snapshot(Map.of(owner.person(), "Artem", second.person(), "Olga", guest, "Newcomer", ann.person(), "Ann"), Map.of(), true);
            g.minds(m -> m.equals("god") ? new Gate.MindCap(null, worksFor, Set.of(), "god") : null);
            g.work(m -> held);
        }

        /** As Dispatch does: whose request is worked out once, then the call is checked. */
        String as(String params) throws RpcException {
            JsonObject p = json(params);
            return g.as(g.designate(god, p), p);
        }

        RpcException refused(String params) {
            JsonObject p = json(params);
            return assertThrows(RpcException.class, () -> g.check(g.designate(god, p), "script", p));
        }

        void passes(String method, String params) {
            JsonObject p = json(params);
            assertDoesNotThrow(() -> g.check(g.designate(god, p), method, p), method + " " + params + " in " + held);
        }

        void stops(String method, String params) {
            JsonObject p = json(params);
            RpcException e = assertThrows(RpcException.class, () -> g.check(g.designate(god, p), method, p), method + " " + params + " in " + held);
            assertEquals("policy", e.code(), e.getMessage());
        }

        void allowed(String params) {
            JsonObject p = json(params);
            assertDoesNotThrow(() -> g.check(g.designate(god, p), "script", p));
        }

        @Override
        public void close() {
            Nodes.snapshot(Map.of(), Map.of(), true);
        }
    }

    private static Gate.Request line(Gate.Actor who) {
        return new Gate.Request(Gate.Request.Kind.LINE, List.of(who));
    }

    private static Gate.Request note(Gate.Actor... by) {
        return new Gate.Request(Gate.Request.Kind.NOTE, List.of(by));
    }

    private static final String ENGINE = "{\"code\":\"1\"}", FOR_OWNER = "{\"code\":\"1\",\"for\":\"Artem\"}";

    /** A call serves whoever spoke to the mind; a note that arrives meanwhile, from anyone, changes nothing. */
    @Test
    void aNoteDuringAnOwnersWorkChangesNothing() throws Exception {
        try (Work w = new Work()) {
            w.held = List.of(line(w.owner), note(w.newcomer));
            w.allowed(ENGINE);
            w.allowed(FOR_OWNER);
            assertEquals("Artem (owner)", w.as("{}"));
            // A mind nobody speaks to: the note that started the work, whatever comes after it.
            w.held = List.of(note(w.second), note(w.newcomer), note(w.newcomer, w.owner));
            w.allowed(ENGINE);
            assertEquals("Olga (owner) with Artem (owner)", w.as("{}"));
        }
    }

    /** The confused deputy: a newcomer's words, spoken or as their mind's note, never lend them the owner's rights. */
    @Test
    void aNewcomersWordsNeverLendThemTheOwnersRights() throws Exception {
        try (Work w = new Work()) {
            w.allowed(ENGINE);
            assertEquals("Artem (owner)", w.as("{}"), "the owner's own turn");
            for (Gate.Request q : List.of(line(w.newcomer), note(w.newcomer))) {
                w.held = List.of(q);
                RpcException deputy = w.refused(ENGINE);
                assertTrue(deputy.getMessage().contains("words of Newcomer (member); the mind works for Artem (owner); Newcomer lacks it"), deputy.getMessage());
                RpcException wider = w.refused(FOR_OWNER);
                assertEquals("for", wider.code(), "the owner asked nothing here: " + wider.getMessage());
                assertTrue(wider.getMessage().contains("requests of Newcomer") && wider.getMessage().contains("a button"), "and the way: " + wider.getMessage());
            }
            assertEquals("for", w.refused("{\"for\":\"Carl\"}").code());
            assertEquals("Newcomer (member) with Artem (owner)", w.as("{\"for\":\"newcomer\"}"), "in any case");
            // The owner's rule fired meanwhile (they entered an arena, say): the rule's order, not the owner asking now.
            w.held = List.of(line(w.newcomer), new Gate.Request(Gate.Request.Kind.RULE, List.of(w.owner)));
            assertEquals("for", w.refused(FOR_OWNER).code());
            w.held = List.of(new Gate.Request(Gate.Request.Kind.RULE, List.of(w.owner)));
            w.allowed(FOR_OWNER);
            // Words a rule overheard are bound by the rule's maker and their author, for whoever names either.
            w.held = List.of(note(w.owner, w.newcomer));
            assertEquals("policy", w.refused(FOR_OWNER).code());
        }
    }

    /**
     * Several people spoke in one work. A call that names none of them holds only what all of them may, one role or
     * not (nobody borrows a peer's own grant by leaving for out), and its refusal names who may and the way; for picks one.
     */
    @Test
    void amongSeveralSpeakersForPicksOne() throws Exception {
        try (Work w = new Work()) {
            w.held = List.of(line(w.owner), line(w.newcomer));
            RpcException all = w.refused(ENGINE);
            assertEquals("[\"Artem\"]", all.details().get("who_can_allow").toString());
            assertTrue(all.details().get("plain").getAsString().contains("if this is what Artem asked for, name them in for"), "the way: " + all.details());
            w.allowed(FOR_OWNER);
            // Their own line, not a later note of a mind of theirs that may do less.
            w.held = List.of(line(w.owner), line(w.newcomer), note(w.owner.through(Set.of("gm"), Set.of("engine"))));
            w.allowed(FOR_OWNER);
            String area = "{\"x\":0,\"z\":0,\"radius\":1%s}";
            for (List<Gate.Request> both : List.of(List.of(line(w.ann), line(w.newcomer)), List.of(line(w.newcomer), line(w.ann)))) {
                w.held = both;
                JsonObject p = json(area.formatted("")), ann = json(area.formatted(",\"for\":\"Ann\"")), other = json(area.formatted(",\"for\":\"Newcomer\""));
                assertThrows(RpcException.class, () -> w.g.check(w.g.designate(w.god, p), "area.prepare", p));
                assertDoesNotThrow(() -> w.g.check(w.g.designate(w.god, ann), "area.prepare", ann), "Ann's own node, her own request");
                assertThrows(RpcException.class, () -> w.g.check(w.g.designate(w.god, other), "area.prepare", other));
            }
        }
    }

    /**
     * What is the mind's own is nothing the words that woke it ask for (#987): whoever's they are, it may ask to end its work
     * (the method then asks whose the target is) and look at its own player. Whatever else it does stays bound by them.
     */
    @Test
    void whateverWokeItAMindKeepsWhatIsItsOwn() throws Exception {
        try (Work w = new Work()) {
            Gate.Actor unknown = Gate.Actor.FLOOR, agent = unknown.through(Set.of("gm"), Set.of());
            // An owner's rule that read the world; an agent's own note; a newcomer's line.
            for (Gate.Request q : List.of(new Gate.Request(Gate.Request.Kind.RULE, List.of(w.second, unknown)), note(agent), line(w.newcomer))) {
                w.held = List.of(q);
                for (String ends : List.of("cancel", "rule.remove", "bot.remove", "area.release", "mind.close")) w.passes(ends, "{\"id\":1}");
                w.passes("player", "{\"player\":\"Artem\"}");
                w.passes("see", "{\"who\":\"Artem\"}");
                // Of others, of the place around, of an agent that has no mind: bound as before.
                w.stops("player", "{\"player\":\"Olga\"}");
                w.stops("players", "{}");
                w.stops("see", "{\"who\":\"Artem\",\"eye\":[0,64,0]}");
                w.stops("entities", "{\"type\":\"player\"}");
                w.stops("script", ENGINE);
                w.stops("rule.add", "{\"on\":\"tick:1\"}");
                w.stops("area.prepare", "{}");
                w.stops("client.run", "{\"on\":\"Artem\"}");
                assertThrows(RpcException.class, () -> w.g.check(gm, "rule.remove", new JsonObject()), "an agent without a mind has no tree of its own");
                // Whose the target is decides: its own passes, anybody else's needs the right.
                assertDoesNotThrow(() -> w.g.requireEnds(w.god, "rule.remove", new JsonObject(), "mind:god/war"));
                for (String other : new String[]{"mind:goddess", "agent:gm", null}) {
                    assertThrows(RpcException.class, () -> w.g.requireEnds(w.god, "rule.remove", new JsonObject(), other), "not its own: " + other);
                }
            }
            // For its own person, who asked nothing: said of its own business only, and never by somebody else's name.
            assertTrue(w.g.ownFor(w.god, "file", json("{\"action\":\"append\",\"for\":\"artem\"}")));
            assertTrue(w.g.ownFor(w.god, "cancel", json("{\"for\":\"Artem\"}")));
            for (String[] no : new String[][]{{"script", FOR_OWNER}, {"file", "{\"action\":\"purge\",\"for\":\"Artem\"}"}, {"file", "{\"action\":\"write\"}"},
                    {"file", "{\"action\":\"write\",\"for\":\"Olga\"}"}, {"file", "{\"action\":\"write\",\"for\":\"Newcomer\"}"}}) {
                assertFalse(w.g.ownFor(w.god, no[0], json(no[1])), no[0] + " " + no[1]);
            }
            w.held = List.of(line(w.owner), line(w.newcomer));
            assertFalse(w.g.ownFor(w.god, "file", json("{\"action\":\"write\",\"for\":\"Artem\"}")), "they asked here: for picks their request");
        }
        // What its opener dropped stays dropped, its own person included.
        try (Work w = new Work()) {
            w.g.minds(m -> new Gate.MindCap(null, w.owner, Set.of("observe.self"), "god"));
            w.held = List.of(note(Gate.Actor.FLOOR));
            w.stops("player", "{\"player\":\"Artem\"}");
        }
    }

    /** A refusal says in order whose words the work serves, whom the mind works for, and which of them lacks the right. */
    @Test
    void aRefusalSaysWhoseWordsLackTheRight() throws Exception {
        try (Work w = new Work()) {
            w.held = List.of(new Gate.Request(Gate.Request.Kind.RULE, List.of(w.second, Gate.Actor.FLOOR)));
            String said = w.refused(ENGINE).getMessage();
            assertTrue(said.contains("; this work serves the words of Olga (owner), then somebody unknown (member); the mind works for Artem (owner); somebody unknown lacks it. Your own work needs no script"), said);
            w.held = List.of(note(Gate.Actor.FLOOR.through(Set.of("ops"), Set.of())), note(w.owner));
            said = w.refused(ENGINE).getMessage();
            assertTrue(said.contains("the words of agent ops on its own (member); the mind works for Artem (owner); agent ops on its own lacks it"), said);
            w.worksFor = w.newcomer;
            w.held = List.of();
            said = w.refused(ENGINE).getMessage();
            assertTrue(said.contains("the mind's own turn, as Newcomer (member); Newcomer lacks it"), said);
        }
    }

    /** A mind never does more than whoever it works for; an owner who asks in it is told whose it is and where to ask. */
    @Test
    void aMindNeverDoesMoreThanWhoeverItWorksFor() throws Exception {
        try (Work w = new Work()) {
            w.worksFor = w.newcomer;
            w.held = List.of(line(w.owner));
            for (String p : List.of(ENGINE, FOR_OWNER)) {
                RpcException e = w.refused(p);
                assertEquals("[\"Artem\"]", e.details().get("who_can_allow").toString(), "never another owner");
                String plain = e.details().get("plain").getAsString();
                assertTrue(plain.contains("works for Newcomer") && plain.contains("Artem may, and can ask their own companion"), plain);
            }
        }
    }

    /** Whose request a call serves is fixed when it starts; what arrives while it runs changes nothing, a demotion does. */
    @Test
    void startedWorkKeepsWhomItServes() throws Exception {
        try (Work w = new Work()) {
            w.held = List.of(line(w.owner));
            Caller script = w.g.designate(w.god, json(ENGINE));
            assertEquals(w.owner.person(), script.requester());
            w.held = List.of(line(w.newcomer));
            assertDoesNotThrow(() -> w.g.check(script, "script", json(ENGINE)));
            assertEquals(script.acts(), w.g.designate(script.withRequester(null), json(FOR_OWNER)).acts(), "and when a call that waited runs again");
            assertEquals("for", assertThrows(RpcException.class, () -> w.g.designate(script, json("{\"for\":\"Newcomer\"}"))).code());
            w.held = List.of();
            Caller own = w.g.designate(w.god, json(ENGINE));
            assertDoesNotThrow(() -> w.g.designate(own, json(FOR_OWNER)), "the owner's own turn may name them");
            w.g.minds(m -> new Gate.MindCap(null, w.owner, Set.of("engine"), "god"));
            assertThrows(RpcException.class, () -> w.g.check(script, "script", json(ENGINE)), "a drop holds at once");
            w.g.minds(m -> null);
            assertEquals("mind", assertThrows(RpcException.class, () -> w.g.check(script, "script", json(ENGINE))).code(), "a closed mind's too");
        }
    }

    /** An admin's yes lends their rights to the one call; what it makes is recorded as whoever asked, a mind's and an agent's alike. */
    @Test
    void anAdminsYesNeverMakesTheAskersWorkTheirs() throws Exception {
        try (Work w = new Work()) {
            w.held = List.of(line(w.newcomer));
            String t = Tickets.newId();
            tickets.mint(t, guest, "Newcomer", "gm", 1, true);
            for (Caller asker : List.of(w.god, gm)) {
                JsonObject p = asker == gm ? json("{\"for\":\"" + t + "\"}") : new JsonObject();
                java.util.concurrent.atomic.AtomicReference<Caller> ran = new java.util.concurrent.atomic.AtomicReference<>();
                ua.zentix.almighty.bridge.Dispatch d = new ua.zentix.almighty.bridge.Dispatch(Map.of("engine", a -> {
                    assertTrue(w.g.rights(a.caller(), a.raw()).owner(), "the admin's rights for this call");
                    ran.set(a.caller());
                    return java.util.concurrent.CompletableFuture.completedFuture(new JsonObject());
                }));
                d.requester(w.g::designate);
                Confirmations.Pending yes = new Confirmations.Pending(Confirmations.Kind.ADMIN, w.g.designate(asker, p), "engine", p, "x", null,
                        Node.ENGINE, guest, "Newcomer", null, true);
                yes.decider = w.owner.person();
                yes.deciderName = "Artem";
                Confirmations.run(yes, d, p, false).join();
                assertEquals(guest, ran.get().requester(), "recorded as the asker's");
                assertFalse(w.g.rights(ran.get(), p).owner(), "and their rights again once the call ended");
            }
        }
    }

    /** For takes the name as written first; two people who differ only in case are never guessed between. */
    @Test
    void forNeverGuessesBetweenNames() throws Exception {
        try (Work w = new Work()) {
            Gate.Actor twin = new Gate.Actor(UUID.randomUUID(), "artem");
            w.held = List.of(line(w.owner), line(twin));
            assertEquals("Artem (owner)", w.as("{\"for\":\"Artem\"}"));
            RpcException e = w.refused("{\"for\":\"ARTEM\"}");
            assertTrue(e.code().equals("for") && e.getMessage().contains("two people"), e.getMessage());
        }
    }

    /** A mind's call carries the mind's name into the table's subject, where its own rows ({@code ForMind}) match. */
    @Test
    void aMindsRightsNameTheMind() throws Exception {
        Gate g = gate("preset = \"private\"");
        g.minds(m -> m.equals("god") ? new Gate.MindCap(null, Gate.Actor.FLOOR, Set.of(), m) : null);
        assertEquals("god", Gate.subject(g.rights(gm.withMind("god"), new JsonObject())).mind());
        assertNull(Gate.subject(g.rights(gm, new JsonObject())).mind(), "the agent's own call names no mind");
    }
}
