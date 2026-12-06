package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.ChatActions;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * Consent as rights on a real server (gm-sessions WP8; JUDGMENT X4, X12; the {@code file} and {@code say} tool
 * descriptions: "a join button writes their grant, so the game may act on them until they leave"; "rights/grants/:
 * checked live, never beyond their own rights or the mind's, deleting it, its end or their /gm leave ends it at once").
 * A build battle's end: three participants granted {@code self.state} and {@code self.move} in zone {@code arena} to
 * mind {@code judge} by clicking its join button; none of them speaks; the judge puts all three in adventure mode and
 * teleports them. A non-participant is refused, and so is a participant once their grant ended or they left. The
 * judge runs at the host agent's member floor, where another player's game mode ({@code others.harm}) is the admin's,
 * so only consent lets it set theirs; an owner's deny of that kind to the agent stands above the consent.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmConsentGameTests {
    private GmConsentGameTests() {}

    private static final Agents AGENTS = Agents.of(Map.of("gm", "g".repeat(32)));
    private static final Caller GM = new Caller(AGENTS.get("gm"), "test");
    private static final String JUDGE = "cg-judge";

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static CompletableFuture<JsonElement> as(GmServer gm, Caller c, String method, JsonObject p) {
        try {
            return gm.dispatch().invoke(c, method, p);
        } catch (RpcException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static RpcException refused(CompletableFuture<JsonElement> f, String what) {
        try {
            f.join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw new GameTestAssertException(what + ": " + e.getCause());
        }
        throw new GameTestAssertException(what + ": it ran");
    }

    private static JsonObject commands(String... lines) {
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray c = new com.google.gson.JsonArray();
        for (String l : lines) c.add(l);
        p.add("commands", c);
        return p;
    }

    private static String xyz(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    /** X4 and X12: the judge acts on its participants by their grants, never on others, never past a grant's end or a leave. */
    @GameTest(template = "floor", batch = "gm_consent", timeoutTicks = 200)
    public static void aJudgeActsOnParticipantsWhoGrantedItUntilTheyLeave(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        Policy before = gm.policies().current();
        String dim = ua.zentix.almighty.world.Dims.id(h.getLevel());
        BlockPos lo = h.absolutePos(new BlockPos(0, -8, 0)), hi = h.absolutePos(new BlockPos(8, 12, 8));
        BlockPos stand = h.absolutePos(new BlockPos(2, 2, 2)), out = h.absolutePos(new BlockPos(6, 2, 6));
        List<String> names = List.of("cg_a", "cg_b", "cg_c");
        List<ServerPlayer> them = new java.util.ArrayList<>();
        ServerPlayer outsider = null;
        Caller judge = GM.withMind(JUDGE);
        try {
            // The host agent's floor is member (self.state, self.move; others.harm, another player's mode, is the
            // admin's): the judge may set the mode of another player only by that player's consent.
            String owner = UUID.randomUUID().toString();
            java.util.function.Function<String, Policy> policy = deny -> {
                try {
                    return Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]\n"
                            + "[agents.gm]\nceiling = \"admin\"\nfloor = \"member\"\ndeny = [" + deny + "]\n"
                            + "[zones.arena]\ndim = \"" + dim + "\"\nfrom = [" + lo.getX() + ", " + lo.getY() + ", " + lo.getZ() + "]\nto = ["
                            + hi.getX() + ", " + hi.getY() + ", " + hi.getZ() + "]\n");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            };
            gm.policies().set(policy.apply(""));
            for (String n : names) them.add(player(h, n, UUID.randomUUID()));
            outsider = player(h, "cg_d", UUID.randomUUID());
            Nodes.refresh(server);
            for (ServerPlayer p : them) GmGameTests.now(GmGameTests.call(h, "command", commands("tp " + ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + " " + xyz(stand))));
            GmGameTests.now(GmGameTests.call(h, "command", commands("tp cg_d " + xyz(stand))));
            GmGameTests.mind(gm, JUDGE);

            // Before anyone joined: refused, and the refusal names the person who could allow it themselves.
            RpcException early = refused(as(gm, judge, "command", commands("gamemode adventure cg_a")), "no grant yet");
            check(early.status() == 403 && early.details().get("grant_from").toString().contains("cg_a"),
                    "refused, naming cg_a as who can allow it: " + early.getMessage() + " " + early.details());
            // Words never grant: the judge itself cannot write a grant in a participant's name.
            RpcException forged = refused(as(gm, judge, "file", params("{\"action\":\"write\",\"path\":\"rights/grants/cg_a/x.json\",\"text\":"
                    + "\"{\\\"grantee\\\":\\\"cg-judge\\\",\\\"kinds\\\":[\\\"self.state\\\"]}\"}")), "a mind writing a person's grant");
            check(forged.status() == 403, "a mind cannot grant for a person: " + forged.getMessage());

            // The join button: its call writes the clicker's grant (their own click, their consent), one file each.
            String join = "{\"deliveries\": [{\"to\": \"to/@a[name=!cg_d]\", \"text\": \"Build battle: join?\", \"buttons\": [{\"label\": \"Join\","
                    + " \"call\": {\"tool\": \"file\", \"args\": {\"action\": \"write\", \"path\": \"rights/grants/bb.json\", \"text\":"
                    + " \"{\\\"grantee\\\": \\\"cg-judge\\\", \\\"kinds\\\": [\\\"self.state\\\", \\\"self.move\\\"], \\\"zone\\\": \\\"arena\\\"}\"}}}]}]}";
            GmGameTests.now(as(gm, judge, "say", params(join)));
            String button = ChatActions.newest().id();
            for (ServerPlayer p : them) server.getCommands().performPrefixedCommand(p.createCommandSourceStack(), "almighty act " + button);
            for (ServerPlayer p : them) {
                check(gm.grants().of(p.getUUID()).size() == 1, ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + "'s click wrote their grant: " + gm.grants().all().keySet());
                check(gm.grants().of(p.getUUID()).get(0).path().equals("rights/grants/" + ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + "/bb.json"),
                        "filed under its grantor: " + gm.grants().of(p.getUUID()).get(0).path());
            }

            // The battle ends; nobody speaks. The judge sets all three to adventure and teleports them out of the plots.
            for (ServerPlayer p : them) p.setGameMode(GameType.SURVIVAL);
            List<String> end = new java.util.ArrayList<>();
            for (String n : names) end.add("gamemode adventure " + n);
            for (String n : names) end.add("tp " + n + " " + xyz(out));
            GmGameTests.now(as(gm, judge, "command", commands(end.toArray(String[]::new))));
            for (ServerPlayer p : them) {
                check(p.gameMode.getGameModeForPlayer() == GameType.ADVENTURE, ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + " in adventure: " + p.gameMode.getGameModeForPlayer());
                check(p.blockPosition().equals(out), ua.zentix.almighty.platform.Mc.name(p.getGameProfile()) + " teleported: " + p.blockPosition());
            }

            // A non-participant: refused, and the call as a whole (the teleport beside it does not run either).
            RpcException other = refused(as(gm, judge, "command", commands("gamemode adventure cg_d", "tp cg_d " + xyz(out))), "a non-participant's mode");
            check(other.status() == 403, "a non-participant is refused: " + other.getMessage());
            check(outsider.blockPosition().equals(stand) && outsider.gameMode.getGameModeForPlayer() != GameType.ADVENTURE, "nothing ran on cg_d");

            // The owner's word stands above a player's consent: denying the kind to the agent refuses it for participants too.
            gm.policies().set(policy.apply("\"others.harm\""));
            RpcException denied = refused(as(gm, judge, "command", commands("gamemode survival cg_a")), "an owner's deny");
            check(denied.status() == 403, "an owner's deny holds over consent: " + denied.getMessage());
            check(them.get(0).gameMode.getGameModeForPlayer() == GameType.ADVENTURE, "cg_a untouched");
            gm.policies().set(policy.apply(""));

            // A participant who left: /gm leave ends their consent at once; the others' stands.
            ServerPlayer c = them.get(2);
            server.getCommands().performPrefixedCommand(c.createCommandSourceStack(), "gm leave " + JUDGE);
            check(gm.grants().of(c.getUUID()).isEmpty(), "leaving removed cg_c's grant: " + gm.grants().all().keySet());
            RpcException left = refused(as(gm, judge, "command", commands("gamemode survival cg_c")), "a participant who left");
            check(left.status() == 403 && left.details().get("grant_from").toString().contains("cg_c"), "refused, naming cg_c: " + left.details());
            GmGameTests.now(as(gm, judge, "command", commands("gamemode survival cg_a")));
            check(them.get(0).gameMode.getGameModeForPlayer() == GameType.SURVIVAL, "cg_a's grant still stands");

            // After its end the same call is refused at once.
            long now = System.currentTimeMillis();
            gm.grants().clock(() -> now + ua.zentix.almighty.policy.Grants.DEFAULT_MINUTES * 60_000 + 1);
            RpcException ended = refused(as(gm, judge, "command", commands("gamemode adventure cg_a")), "a grant past its end");
            check(ended.status() == 403, "past its end: refused: " + ended.getMessage());
        } finally {
            gm.grants().clock(null);
            for (ServerPlayer p : them) {
                for (String g : gm.grants().leaving(p.getUUID(), null)) {
                    gm.fileTree().call(new ua.zentix.almighty.bridge.Args(params("{\"action\":\"purge\",\"path\":\"%s\"}", g)),
                            ua.zentix.almighty.documents.FileAccess.Who.SERVER).join();
                }
            }
            if (gm.minds().close(JUDGE, "test") && gm.scopes().exists("mind:" + JUDGE)) gm.scopes().stop("mind:" + JUDGE, null, "test", false);
            gm.policies().set(before);
            for (ServerPlayer p : them) server.getPlayerList().remove(p);
            if (outsider != null) server.getPlayerList().remove(outsider);
        }
        h.succeed();
    }
}
