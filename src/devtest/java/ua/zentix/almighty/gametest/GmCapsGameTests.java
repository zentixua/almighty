package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Role;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * The owner's limits (feedback F9, design 3.5-3.6): summed over a player's requests and refused with the number and who
 * can raise it, never a question; live GM mobs capped per player with an alternative; GM-made rules pause while the
 * server lags. Each test runs on an owner's profile {@code caps-test} (config/almighty/profiles) with small limits.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmCapsGameTests {
    private GmCapsGameTests() {}

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    /** Limits alone: what undo cannot restore (an explosive) runs without asking, so only the limits decide. */
    private static final String PROFILE = """
            version = 2
            description = "Limits under test"
            above_rights = "refuse"
            owner_decides_unrestorable = false
            norms_example = "test"

            [roles.guest]
            kinds = ["read", "chat.reply"]
            max_level = 0

            [roles.member]
            kinds = ["read", "chat.reply", "blocks", "self.move", "self.state", "spawn", "world.explosive"]
            max_level = 2

            [limits]
            explosives = 3
            summons = 100
            live_mobs = 3

            [style]
            replies = "auto"
            public_fallback_at = 20
            """;

    private static Path install(GmServer gm) throws Exception {
        Path file = gm.profiles().ownerDir().resolve("caps-test.toml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, PROFILE);
        return file;
    }

    private static void discard(GameTestHelper h, AABB box) {
        for (Entity e : h.getLevel().getEntities((Entity) null, box, e -> Mc.tags(e).stream().anyMatch(t -> t.startsWith("almighty.c")))) e.discard();
    }

    @GameTest(template = "floor", batch = "gm_caps_live")
    public static void summonOverCapRefusedWithAlternative(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "cap-alex", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        Path file = install(gm);
        String pig = String.format(Locale.ROOT, "summon minecraft:pig %d %d %d", at.getX(), at.getY(), at.getZ());
        try {
            GmDecideGameTests.byEffect(h, gm, "caps-test", UUID.randomUUID());
            String t = GmDecideGameTests.ticket(h, gm, alex, "pigs");
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, pig, pig))), "two pigs");
            RpcException over = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(t, pig, pig));
            check(over.status() == 429 && over.code().equals("limit") && over.getMessage().contains("3 live mobs"), "the cap: " + over.getMessage());
            check(over.details().get("try").getAsString().contains("at most 1 more") && over.details().get("try").getAsString().contains("NoAI"),
                    "the alternative: " + over.details());
            // NoAI mobs stand still and do not count: the GM's suggested alternative runs.
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, pig + " {NoAI:1b}", pig + " {NoAI:1b}"))),
                    "NoAI pigs run");
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, pig))), "one more pig fits the cap");
        } finally {
            discard(h, new AABB(at).inflate(16));
            Files.deleteIfExists(file);
            GmDecideGameTests.restore(h, gm, before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_caps_explosives")
    public static void explosivesSummedOverWindow(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID();
        ServerPlayer artem = player(h, "cap-owner", owner);
        ServerPlayer alex = player(h, "cap-alex2", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        Path file = install(gm);
        // A long fuse: counted as an explosive, discarded before it goes off.
        String tnt = String.format(Locale.ROOT, "summon minecraft:tnt %d %d %d {fuse:32000}", at.getX(), at.getY(), at.getZ());
        try {
            GmDecideGameTests.byEffect(h, gm, "caps-test", owner);
            String t = GmDecideGameTests.ticket(h, gm, alex, "fireworks");
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, tnt, tnt))), "two explosives");
            // Summed over requests: one more is the third, a fourth is over.
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, tnt))), "the third");
            // The names come from the snapshot of who is online (refreshed once a second; now here).
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            RpcException over = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(t, tnt));
            check(over.status() == 429 && over.code().equals("limit") && over.getMessage().startsWith("3 explosives in 10 minutes"),
                    "the limit with its number and window: " + over.getMessage());
            check(over.details().get("who_can_allow").toString().contains("cap-owner") && over.details().get("plain").getAsString().contains("can raise it"),
                    "who can raise it: " + over.details());
            // Never a question: the owner's own requests have no limit.
            String to = GmDecideGameTests.ticket(h, gm, artem, "more");
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(to, tnt, tnt))), "the owner is not limited");
        } finally {
            discard(h, new AABB(at).inflate(16));
            Files.deleteIfExists(file);
            GmDecideGameTests.restore(h, gm, before);
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(artem);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_caps_lag")
    public static void lagGuardPausesGmRules(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer bea = player(h, "cap-bea", id);
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3)), mark = h.absolutePos(new BlockPos(6, 2, 6));
        long now = System.currentTimeMillis();
        UUID owner = UUID.randomUUID();
        try {
            // On a world deciding by effect (legacy keeps its rules running under lag, as before).
            GmDecideGameTests.byEffect(h, gm, "survival-friends", owner);
            gm.roles().set(id, "cap-bea", Role.BUILDER, null, Role.OWNER, "test");
            String t = GmDecideGameTests.ticket(h, gm, bea, "a rule");
            JsonObject p = com.google.gson.JsonParser.parseString(String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"cap-lag-rule\","
                    + "\"then\":[{\"command\":\"setblock %d %d %d minecraft:gold_block\"}],\"for\":\"%s\"}", Gt.BREAK_EVENT,
                    mark.getX(), mark.getY(), mark.getZ(), t)).getAsJsonObject();
            GmDecideGameTests.run(gm, "rule.add", p);
            long after = gm.streams().last();
            // Lagging for 10 s (the guard's hold): rules made below the owner pause, and the event names them.
            gm.ticks().lagUpdate(500, 50, now);
            gm.ticks().lagUpdate(500, 50, now + 10_001);
            JsonObject lag = null;
            for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
                if (e.getAsJsonObject().get("type").getAsString().equals("lag_guard")) lag = e.getAsJsonObject();
            }
            check(lag != null && lag.toString().contains("cap-lag-rule") && lag.toString().contains("gm_mobs"), "the lag event names the rule: " + lag);
            Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), bea);
            check(!h.getLevel().getBlockState(mark).is(Blocks.GOLD_BLOCK), "paused while lagging");
            // Caught up for 10 s: the rule runs again.
            gm.ticks().lagUpdate(10, 50, now + 20_002);
            gm.ticks().lagUpdate(10, 50, now + 30_003);
            Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), bea);
            check(h.getLevel().getBlockState(mark).is(Blocks.GOLD_BLOCK), "runs again after the lag");
            // G3: the owner's default lag_pauses_rules = false keeps rules below the owner firing through lag.
            h.getLevel().setBlockAndUpdate(mark, Blocks.AIR.defaultBlockState());
            GmDecideGameTests.byEffect(h, gm, "survival-friends", owner, "[defaults]\nlag_pauses_rules = false\n");
            gm.ticks().lagUpdate(500, 50, now + 31_000);
            gm.ticks().lagUpdate(500, 50, now + 41_001);
            Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), bea);
            check(h.getLevel().getBlockState(mark).is(Blocks.GOLD_BLOCK), "the owner's default lets the rule run through lag");
        } finally {
            // Off whatever happened (twice, 10 s apart: the guard's hold), so no other test runs in a lag.
            gm.ticks().lagUpdate(10, 50, now + 60_004);
            gm.ticks().lagUpdate(10, 50, now + 70_005);
            try {
                gm.rules().remove(new ua.zentix.almighty.bridge.Args(com.google.gson.JsonParser.parseString("{\"name\":\"cap-lag-rule\"}").getAsJsonObject()),
                        c -> true);
            } catch (RpcException ignored) {
                // Not added.
            }
            gm.roles().set(id, "cap-bea", null, null, Role.OWNER, "test");
            GmDecideGameTests.restore(h, gm, before);
            h.getLevel().getServer().getPlayerList().remove(bea);
        }
        h.succeed();
    }

    /**
     * #654: after a crash or a kill the server starts with the lag guard on, so a rule made below the owner on
     * {@code server/restart} misses that start (it cannot bring back the work that stopped the server); once the guard
     * lets go, the next start reaches it.
     */
    @GameTest(template = "floor", batch = "gm_caps_after_crash", timeoutTicks = 100)
    public static void aRuleBelowTheOwnerMissesTheRestartAfterACrash(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer bea = player(h, "cap-crash", id);
        BlockPos mark = h.absolutePos(new BlockPos(6, 2, 6));
        UUID owner = UUID.randomUUID();
        boolean[] firedAfterCrash = new boolean[1];
        Runnable cleanup = () -> {
            // Off whatever happened, so no other test runs in a lag.
            healthy(gm);
            try {
                gm.rules().remove(new ua.zentix.almighty.bridge.Args(com.google.gson.JsonParser.parseString("{\"name\":\"cap-crash-rule\"}").getAsJsonObject()),
                        c -> true);
            } catch (RpcException ignored) {
                // Not added.
            }
            gm.roles().set(id, "cap-crash", null, null, Role.OWNER, "test");
            GmDecideGameTests.restore(h, gm, before);
            h.getLevel().getServer().getPlayerList().remove(bea);
        };
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", owner);
            gm.roles().set(id, "cap-crash", Role.BUILDER, null, Role.OWNER, "test");
            String t = GmDecideGameTests.ticket(h, gm, bea, "a rule");
            JsonObject p = com.google.gson.JsonParser.parseString(String.format(Locale.ROOT, "{\"on\":\"server/restart\",\"name\":\"cap-crash-rule\","
                    + "\"then\":[{\"command\":\"setblock %d %d %d minecraft:gold_block\"}],\"for\":\"%s\"}",
                    mark.getX(), mark.getY(), mark.getZ(), t)).getAsJsonObject();
            GmDecideGameTests.run(gm, "rule.add", p);
            // As GmServer.start after a crash: the start event says so, and the guard is on before rules see it.
            JsonObject up = new JsonObject();
            up.addProperty("after_crash", true);
            gm.streams().append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, GmServer.typed("start", up));
            gm.ticks().afterCrash();
            check(gm.ticks().lagging(), "the guard is on after a crash");
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        h.startSequence()
                .thenExecuteAfter(3, () -> {
                    firedAfterCrash[0] = h.getLevel().getBlockState(mark).is(Blocks.GOLD_BLOCK);
                    // Healthy for the hold: the guard lets go, and the next start reaches the rule.
                    healthy(gm);
                    gm.streams().append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, GmServer.typed("start", new JsonObject()));
                })
                .thenExecuteAfter(3, () -> {
                    boolean firedAfter = h.getLevel().getBlockState(mark).is(Blocks.GOLD_BLOCK);
                    cleanup.run();
                    check(!firedAfterCrash[0], "a rule below the owner ran on the restart after a crash");
                    check(firedAfter, "the rule runs on a start once the guard let go");
                })
                .thenSucceed();
    }

    /**
     * Healthy ticks past the guard's hold. A GameTest server feeds the guard no readings of its own (Ticks.measuredLag);
     * the times stay ahead of the wall clock all the same, after any reading another test fed.
     */
    private static void healthy(GmServer gm) {
        long t = System.currentTimeMillis() + 3_600_000L;
        gm.ticks().lagUpdate(10, 50, t);
        gm.ticks().lagUpdate(10, 50, t + 10_001);
    }
}
