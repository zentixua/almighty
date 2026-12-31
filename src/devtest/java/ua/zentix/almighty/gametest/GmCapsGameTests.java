package ua.zentix.almighty.gametest;

import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Policy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * The owner's limits: summed over a player's requests and refused with the number and who
 * can raise it, never a question; live GM mobs capped per player with an alternative; GM-made rules pause while the
 * server lags. Each test runs on an owner's profile {@code caps-test} (config/almighty/profiles) with small limits.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmCapsGameTests {
    private GmCapsGameTests() {}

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

    /** The area's cap counts what the earlier commands of the same call bring (a template's mobs are such a call). */
    @GameTest(template = "floor", batch = "gm_caps_area")
    public static void oneCallsMobsAddUpInTheirArea(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "cap-area", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        Path file = install(gm);
        Files.writeString(file, PROFILE.replace("live_mobs = 3", "live_mobs = 100\nlive_mobs_area = 2"));
        String pig = String.format(Locale.ROOT, "summon minecraft:pig %d %d %d", at.getX(), at.getY(), at.getZ());
        try {
            GmDecideGameTests.byEffect(h, gm, "caps-test", UUID.randomUUID());
            String t = GmDecideGameTests.ticket(h, gm, alex, "pigs");
            RpcException over = GmDecideGameTests.refused(gm, "command", GmDecideGameTests.commands(t, pig, pig, pig));
            check(over.status() == 429 && over.getMessage().contains("in this area"), "the area's cap: " + over.getMessage());
            check(GmDecideGameTests.allOk(GmDecideGameTests.run(gm, GmDecideGameTests.commands(t, pig, pig))), "two fit");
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
}
