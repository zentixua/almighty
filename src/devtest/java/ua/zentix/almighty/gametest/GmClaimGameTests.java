package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mind.Minds;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.rules.Rules;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * Rules on a real server (the rule tool's description): a person's line has exactly one taker (the
 * claiming rule of the highest priority whose {@code when} holds, else the owner's default route to their companion,
 * else the person is told nobody is listening and why); a person sees and takes back the claims on their lines
 * ({@code /gm who}); clock rules fire and catch up on times the server was down as {@code missed} says; a rule fires on
 * a file's change; a say reaches several audiences at once; a line handed to a mind says what touches its person.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmClaimGameTests {
    private GmClaimGameTests() {}

    private static final Agents AGENTS = Agents.of(Map.of("gm", "g".repeat(32)));
    private static final Caller GM = new Caller(AGENTS.get("gm"), "test");

    private static JsonElement call(GmServer gm, String method, String json, Object... args) throws RpcException {
        return GmGameTests.now(gm.dispatch().invoke(GM, method, params(json, args)));
    }

    private static void remove(GmServer gm, String... names) {
        for (String n : names) {
            try {
                call(gm, "rule.remove", "{\"name\":\"%s\"}", n);
            } catch (RuntimeException | RpcException ignored) {
                // Not there.
            }
        }
    }

    private static Minds.Opening opening(String name) {
        return new Minds.Opening(name, "agent:gm", null, null, null, List.of(), Set.of(), "A test mind.", null, null, 0, 0,
                false, 60, null);
    }

    private static void close(GmServer gm, String mind) {
        try {
            if (gm.minds().close(mind, "test") && gm.scopes().exists("mind:" + mind)) gm.scopes().stop("mind:" + mind, null, "test", false);
        } catch (RpcException e) {
            throw new GameTestAssertException("stop: " + e);
        }
    }

    /** The lines the host is handed for {@code mind} now. */
    private static List<JsonObject> lines(GmServer gm, String mind) {
        List<JsonObject> out = new ArrayList<>();
        JsonObject r;
        gm.minds().quiet(() -> 0);   // the quiet window would hold a line just sent
        try {
            r = call(gm, "host.poll", "{\"wait\":0}").getAsJsonObject();
        } catch (RpcException e) {
            throw new GameTestAssertException("host.poll: " + e);
        }
        for (JsonElement e : r.getAsJsonArray("items")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("kind").getAsString().equals("line") && o.get("mind").getAsString().equals(mind)) out.add(o);
        }
        return out;
    }

    /** The person owns the server: their lines reach the agent whatever the preset. */
    private static Policy owning(GmServer gm, GameTestHelper h, ServerPlayer p) throws Exception {
        Policy before = gm.policies().current();
        gm.policies().set(Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + p.getUUID() + "\"]"));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        return before;
    }

    private static String text(String key, Object... args) {
        return ua.zentix.almighty.feed.GmMessages.get(key, "en_us", args).getString();
    }

    /**
     * Exactly one taker: a claiming rule takes Alex's line (as Alex's own line with their ticket: the mind serves Alex)
     * and the companion gets nothing; with two claimers only the higher priority takes it; with no claim left, the
     * owner's default route takes it to Alex's companion.
     */
    @GameTest(template = "floor", batch = "gm_claim_take", timeoutTicks = 100)
    public static void aClaimTakesTheLineAndOnlyTheHighest(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "cl-alex", UUID.randomUUID());
        String companion = Minds.companionName("cl-alex");
        Policy before = owning(gm, h, alex);
        try {
            check(gm.rules().describe().toString().contains("default-route"), "the owner's default route is loaded: " + gm.rules().describe());
            gm.minds().open(opening("cl-arena"));
            gm.minds().open(opening("cl-judge"));
            call(gm, "rule.add", "{\"on\":\"player/cl-alex\",\"name\":\"cl-arena\",\"claim\":true,\"priority\":10,\"then\":[{\"deliver\":\"mind/cl-arena\"}]}");
            check(gm.inbox().gm(alex, "to the arena", "gm", () -> {}) == null, "accepted");
            List<JsonObject> arena = lines(gm, "cl-arena");
            check(arena.size() == 1 && arena.getFirst().get("text").getAsString().equals("to the arena"), "the claim took it: " + arena);
            check(gm.minds().serves("cl-arena", alex.getUUID()), "the line came with Alex's ticket: the mind may act for them");
            check(!gm.minds().isLive(companion) || lines(gm, companion).isEmpty(), "the companion got nothing");
            // A second claimer of higher priority takes the next line; the first gets nothing more.
            call(gm, "rule.add", "{\"on\":\"player/{p}\",\"name\":\"cl-judge\",\"claim\":true,\"priority\":50,"
                    + "\"when\":{\"text\":{\"contains\":\"duel\"}},\"then\":[{\"deliver\":\"mind/cl-judge\"}]}");
            check(gm.inbox().gm(alex, "a duel!", "gm", () -> {}) == null, "accepted");
            check(lines(gm, "cl-judge").size() == 1, "the higher claim took it: " + lines(gm, "cl-judge"));
            check(lines(gm, "cl-arena").size() == 1, "the lower one did not: " + lines(gm, "cl-arena"));
            // Its when does not hold: the next claimer takes it.
            check(gm.inbox().gm(alex, "hello", "gm", () -> {}) == null, "accepted");
            check(lines(gm, "cl-arena").size() == 2 && lines(gm, "cl-judge").size() == 1, "a claim whose when fails passes it on");
            // The line says what touches Alex now (the claims on their lines), so the mind need not guess what runs.
            String touching = String.valueOf(lines(gm, "cl-arena").get(1).get("touching"));
            check(touching.contains("\"rule\":\"cl-judge\"") && touching.contains("\"rule\":\"cl-arena\"") && !touching.contains("default-route"),
                    "the line carries the claims on Alex's lines: " + touching);
            // A claimer that handed the line on and then failed (a file it may not write) has still taken it: nobody else gets it.
            call(gm, "rule.add", "{\"on\":\"player/cl-alex\",\"name\":\"cl-half\",\"claim\":true,\"priority\":70,"
                    + "\"then\":[{\"deliver\":\"mind/cl-arena\"},{\"file\":{\"path\":\"notes/cl-half.md\",\"text\":\"x\"}}]}");
            check(gm.inbox().gm(alex, "half a duel", "gm", () -> {}) == null, "accepted");
            check(lines(gm, "cl-arena").size() == 3 && lines(gm, "cl-judge").size() == 1, "taken once, by the half-failed claimer");
            check(!gm.minds().isLive(companion) || lines(gm, companion).isEmpty(), "the companion got nothing");
            remove(gm, "cl-half");
            // No claim left: the default route opens the companion.
            remove(gm, "cl-arena", "cl-judge");
            check(gm.inbox().gm(alex, "anyone?", "gm", () -> {}) == null, "accepted");
            check(gm.minds().isLive(companion) && lines(gm, companion).size() == 1, "the default route reached the companion");
            check(!lines(gm, companion).getFirst().has("touching"), "nothing touches Alex but their companion: no touching");
        } finally {
            remove(gm, "cl-arena", "cl-judge", "cl-half");
            for (String m : List.of("cl-arena", "cl-judge", companion)) close(gm, m);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * A line says where its person stands and what is under their crosshair, as status {player} does: a block, or the
     * entity before it with the scope whose change summoned it. A mind that dropped observe.self gets neither.
     */
    @GameTest(template = "floor", batch = "gm_claim_place", timeoutTicks = 100)
    public static void aLineSaysWhereItsPersonStandsAndLooks(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer alex = player(h, "pl-alex", UUID.randomUUID());
        Policy before = owning(gm, h, alex);
        net.minecraft.core.BlockPos feet = h.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1)), wall = feet.offset(0, 1, 5);
        net.minecraft.world.entity.Entity pig = null;
        try {
            gm.minds().open(opening("pl-host"));
            gm.minds().open(new Minds.Opening("pl-blind", "agent:gm", null, null, null, List.of("observe.self"), Set.of("observe.self"),
                    "A test mind.", null, null, 0, 0, false, 60, null));
            h.getLevel().setBlockAndUpdate(wall, net.minecraft.world.level.block.Blocks.GOLD_BLOCK.defaultBlockState());
            alex.teleportTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5);
            alex.setYRot(0);
            alex.setYHeadRot(0);
            alex.setXRot(0);
            call(gm, "rule.add", "{\"on\":\"player/pl-alex\",\"name\":\"pl-host\",\"claim\":true,\"priority\":10,\"then\":[{\"deliver\":\"mind/pl-host\"}]}");
            check(gm.inbox().gm(alex, "paint this", "gm", () -> {}) == null, "accepted");
            JsonObject line = lines(gm, "pl-host").getFirst();
            check(line.get("x").getAsInt() == feet.getX() && line.get("y").getAsInt() == feet.getY() && line.get("z").getAsInt() == feet.getZ()
                    && line.has("dimension"), "where they stand: " + line);
            JsonObject look = line.getAsJsonObject("looking_at");
            check(look != null && look.get("block").getAsString().equals("minecraft:gold_block")
                    && look.get("pos").equals(ua.zentix.almighty.world.Observe.pos(wall)), "the block under the crosshair: " + line);
            // An entity before the wall, summoned in a game's scope.
            gm.scopes().open(GM.withMind("pl-host"), "mind:pl-host/zoo", null, null);
            pig = h.spawn(Gt.PIG, new net.minecraft.core.BlockPos(1, 3, 4));
            pig.setNoGravity(true);
            var change = gm.journal().begin("gm", "command", null, "mind:pl-host/zoo");
            change.summoned(line.get("dimension").getAsString(), pig, false);
            change.release();
            check(gm.inbox().gm(alex, "feed this", "gm", () -> {}) == null, "accepted");
            look = lines(gm, "pl-host").get(1).getAsJsonObject("looking_at");
            check(look != null && look.has("entity") && look.getAsJsonObject("entity").get("uuid").getAsString().equals(pig.getUUID().toString())
                    && "mind:pl-host/zoo".equals(look.get("scope").getAsString()), "the entity before the block, with its scope: " + look);
            JsonObject status = call(gm, "player", "{\"player\":\"pl-alex\"}").getAsJsonObject().getAsJsonObject("looking_at");
            check(status.getAsJsonObject("entity").get("uuid").equals(look.getAsJsonObject("entity").get("uuid")), "status {player} sees the same: " + status);
            // A mind that may not look at people is not told where they are.
            remove(gm, "pl-host");
            call(gm, "rule.add", "{\"on\":\"player/pl-alex\",\"name\":\"pl-blind\",\"claim\":true,\"priority\":10,\"then\":[{\"deliver\":\"mind/pl-blind\"}]}");
            check(gm.inbox().gm(alex, "where am I?", "gm", () -> {}) == null, "accepted");
            JsonObject blind = lines(gm, "pl-blind").getFirst();
            check(!blind.has("x") && !blind.has("dimension") && !blind.has("looking_at"), "no place, no look: " + blind);
        } finally {
            remove(gm, "pl-host", "pl-blind");
            for (String m : List.of("pl-host", "pl-blind")) close(gm, m);
            if (pig != null) pig.discard();
            h.getLevel().removeBlock(wall, false);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * A line in an open conversation that called nobody may answer another player: it brings what others had just said, and a mind that
     * sees it was not for it passes it by its id, after which its turn's own text reaches nobody (30.12: "in the
     * middle", said to the other player, was answered). A line that called is owed an answer.
     */
    @GameTest(template = "floor", batch = "gm_claim_uncalled", timeoutTicks = 100)
    public static void aLineToAnotherPlayerCanBePassedOver(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        long from = gm.streams().last();
        ServerPlayer alex = player(h, "un-alex", UUID.randomUUID(), c -> { }), bo = player(h, "un-bo", UUID.randomUUID(), c -> { });
        Policy before = gm.policies().current();
        gm.policies().set(Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + alex.getUUID() + "\", \"" + bo.getUUID() + "\"]"));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        String mind = "un-host";
        Runnable cleanup = () -> {
            remove(gm, "un-host");
            close(gm, mind);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bo);
        };
        try {
            gm.minds().open(opening(mind));
            call(gm, "rule.add", "{\"on\":\"player/un-alex\",\"name\":\"un-host\",\"claim\":true,\"priority\":10,\"then\":[{\"deliver\":\"mind/un-host\"}]}");
            chat(gm, bo, "an old line");
            check(gm.inbox().gm(alex, "hello", "gm", () -> { }) == null, "accepted");
            JsonObject called = lines(gm, mind).getFirst();
            check(!called.has("chat"), "a line that called brings no chat: " + called);
            RpcException owed = refused(gm, GM.withMind(mind), "say", "{\"pass\":[\"" + called.get("delivery").getAsString() + "\"]}");
            check(owed.getMessage().contains("un-alex called you"), owed.getMessage());
            call(gm, "host.ack", "{\"mind\":\"un-host\",\"delivery\":\"" + called.get("delivery").getAsString() + "\",\"reply\":\"Hi!\"}");
            chat(gm, alex, "back in a moment");
            chat(gm, bo, "where did you put it?");
            chat(gm, alex, "in the middle");
            List<JsonObject> lines = lines(gm, mind);
            JsonObject line = lines.getLast();
            check(line.get("text").getAsString().equals("in the middle") && line.get("via").getAsString().equals("conversation"), "the line: " + lines);
            check(line.getAsJsonArray("chat").size() == 1 && line.getAsJsonArray("chat").get(0).getAsJsonObject().get("text").getAsString().equals("where did you put it?"),
                    "what the other had said since their line before: " + line);
            call(gm, "host.ack", "{\"mind\":\"un-host\",\"delivery\":\"" + lines.getFirst().get("delivery").getAsString() + "\",\"reply\":\"See you.\"}");
            // A line that came meanwhile stays owed: only the one named is passed.
            chat(gm, alex, "now build me a house");
            JsonObject next = lines(gm, mind).getLast();
            String id = line.get("delivery").getAsString();
            JsonObject passed = gm.dispatch().invoke(GM.withMind(mind), "say", com.google.gson.JsonParser.parseString("{\"pass\":[\"" + id + "\"]}").getAsJsonObject()).join().getAsJsonObject();
            check(passed.getAsJsonArray("passed").size() == 1, "the line named: " + passed);
            call(gm, "host.ack", "{\"mind\":\"un-host\",\"delivery\":\"" + id + "\",\"reply\":\"That was for Bo.\"}");
            call(gm, "host.ack", "{\"mind\":\"un-host\",\"delivery\":\"" + next.get("delivery").getAsString() + "\",\"reply\":\"A house it is.\"}");
        } catch (Exception | AssertionError e) {
            cleanup.run();
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> {
                    List<String> said = gm.streams().stream("to/un-alex", from).stream().filter(e -> e.has("text")).map(e -> e.get("text").getAsString()).toList();
                    check(said.contains("A house it is."), "the line that came meanwhile is answered: " + said);
                    check(said.stream().noneMatch(s -> s.contains("That was for Bo")), "nobody hears a word of the one passed: " + said);
                    check(gm.minds().host().waiting(alex.getUUID()) == null, "nothing waits");
                })
                .thenExecute(cleanup)
                .thenSucceed();
    }

    private static void chat(GmServer gm, ServerPlayer p, String text) {
        JsonObject d = new JsonObject();
        d.addProperty("player", ua.zentix.almighty.platform.Mc.name(p.getGameProfile()));
        d.addProperty("uuid", p.getUUID().toString());
        d.addProperty("text", text);
        gm.inbox().chat(p, d, text);
    }

    private static RpcException refused(GmServer gm, Caller c, String method, String params) {
        try {
            gm.dispatch().invoke(c, method, com.google.gson.JsonParser.parseString(params).getAsJsonObject()).join();
        } catch (RpcException e) {
            return e;
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw e;
        }
        throw new GameTestAssertException(method + " " + params + " was not refused");
    }

    /** Never silent: no host connected, the person is told nobody is listening and why, in their language. */
    @GameTest(template = "floor", batch = "gm_claim_nobody", timeoutTicks = 100)
    public static void withNoHostThePersonIsToldNobodyListens(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        List<String> heard = new ArrayList<>();
        ServerPlayer alex = player(h, "cl-nobody", UUID.randomUUID(), c -> heard.add(c.getString()));
        String companion = Minds.companionName("cl-nobody");
        Policy before = owning(gm, h, alex);
        try {
            gm.ruleActions().hostPresent(() -> false);
            gm.inbox().gm(alex, "hello?", "gm", () -> {});
            String expected = text("almighty.gm.nobody.host");
            check(heard.stream().anyMatch(s -> s.equals(expected)), "told why: " + heard);
            check(!gm.minds().isLive(companion), "no companion opened for a line nobody takes");
        } finally {
            gm.ruleActions().hostPresent(null);
            close(gm, companion);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /** {@code /gm who}: a person sees the claims on their lines and takes one back; their next line goes past it. It also says
     * what the mind that serves them is doing in the background. */
    @GameTest(template = "floor", batch = "gm_claim_who", timeoutTicks = 100)
    public static void aPersonSeesAndReleasesClaims(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        List<Component> heard = new ArrayList<>();
        ServerPlayer alex = player(h, "cl-who", UUID.randomUUID(), heard::add);
        String companion = Minds.companionName("cl-who");
        Policy before = owning(gm, h, alex);
        try {
            gm.minds().open(opening("cl-watch"));
            call(gm, "rule.add", "{\"on\":\"player/*\",\"name\":\"cl-watch\",\"claim\":true,\"priority\":5,\"then\":[{\"deliver\":\"mind/cl-watch\"}]}");
            var commands = h.getLevel().getServer().getCommands();
            commands.performPrefixedCommand(alex.createCommandSourceStack(), "gm who");
            String said = heard.stream().map(Component::getString).reduce("", (a, b) -> a + "\n" + b);
            check(said.contains("cl-watch") && said.contains("default-route"), "both claims listed: " + said);
            commands.performPrefixedCommand(alex.createCommandSourceStack(), "gm who release cl-watch");
            check(gm.rules().claims().claiming(alex.getUUID(), "cl-who").stream().noneMatch(c -> c[0].equals("cl-watch")), "released");
            check(gm.inbox().gm(alex, "just me", "gm", () -> {}) == null, "accepted");
            check(lines(gm, "cl-watch").isEmpty(), "the released claim took nothing");
            check(gm.minds().isLive(companion) && lines(gm, companion).size() == 1, "the line went on to the companion");
            check(gm.rules().claims().claiming(UUID.randomUUID(), "cl-other").stream().anyMatch(c -> c[0].equals("cl-watch")), "others' lines stay claimed");
            // What the mind that has their line does in the background, in its words.
            call(gm, "host.report", "{\"mind\":\"" + companion + "\",\"tasks\":[{\"id\":\"t1\",\"description\":\"Build a tower\"}]}");
            heard.clear();
            commands.performPrefixedCommand(alex.createCommandSourceStack(), "gm who");
            check(heard.stream().anyMatch(c -> c.getString().contains("Build a tower")), "the background work: " + heard);
        } finally {
            remove(gm, "cl-watch");
            for (String m : List.of("cl-watch", companion)) close(gm, m);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * A rights-table section through one mind, which the owner wrote for an event, is
     * visible to the players it reaches in {@code /gm who} while it lasts, with its end; one past its end is not.
     */
    @GameTest(template = "floor", batch = "gm_claim_who_minds", timeoutTicks = 100)
    public static void aPlayerSeesWhatAMindMayDoForThem(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        List<Component> heard = new ArrayList<>();
        ServerPlayer alex = player(h, "cl-minds", UUID.randomUUID(), heard::add);
        Policy before = gm.policies().current();
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\ntimezone = \"UTC\"\n"
                    + "[agents.gm.minds.chaos-god]\nuntil = 2999-01-01T23:00:00\n[agents.gm.minds.chaos-god.grant]\nmember = [\"self.creative\"]\n"
                    + "[agents.gm.minds.old-event]\nuntil = 2000-01-01T00:00:00\n[agents.gm.minds.old-event.grant]\nmember = [\"self.creative\"]\n"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            h.getLevel().getServer().getCommands().performPrefixedCommand(alex.createCommandSourceStack(), "gm who");
            String said = heard.stream().map(Component::getString).reduce("", (a, b) -> a + "\n" + b);
            check(said.contains("chaos-god") && said.contains("self.creative") && said.contains("2999-01-01 23:00"), "the live section is shown: " + said);
            check(!said.contains("old-event"), "one past its end is not: " + said);
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * A clock rule fires at its time ({@code clock:at +1m}) and then ends. The GameTest server ticks faster than the
     * wall clock, so the rules' clock is moved two minutes on (the seam {@code Rules.guard}) and put back.
     */
    @GameTest(template = "floor", batch = "gm_claim_clock", timeoutTicks = 200)
    public static void aClockRuleFires(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        call(gm, "rule.add", "{\"on\":\"clock:at +1m\",\"name\":\"cl-clock\",\"then\":[" + Gt.EMIT + "]}");
        h.startSequence()
                .thenExecuteAfter(2, () -> {
                    check(Gt.fires(gm, after) == 0, "fired before its time");
                    gm.rules().guard(gm.ruleActions(), () -> System.currentTimeMillis() + 120_000);
                })
                .thenWaitUntil(() -> check(Gt.fires(gm, after) == 1, "not fired yet"))
                .thenExecuteAfter(2, () -> {
                    gm.rules().guard(gm.ruleActions(), System::currentTimeMillis);
                    check(Gt.fires(gm, after) == 1, "fired once: " + Gt.fires(gm, after));
                    check(!gm.rules().describe().toString().contains("cl-clock"), "an at rule ends after its time");
                })
                .thenSucceed();
    }

    /**
     * Times that fell while the server was down ({@code missed}): from the saved next fire time, five hours ago with
     * {@code every 1h}, {@code once} fires once, {@code skip} not at all, {@code all} each time; all wait for the next.
     */
    @GameTest(template = "floor", batch = "gm_claim_missed")
    public static void missedTimesAfterADowntime(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Path dir = h.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("gm-test-missed");
        Path store = dir.resolve("rules.json");
        Files.createDirectories(dir);
        long now = System.currentTimeMillis();
        long down = now - 5 * 3_600_000L + 3_600_000L / 2;   // the next time was 4.5 h ago: 5 times fell meanwhile
        JsonArray specs = new JsonArray();
        JsonObject clock = new JsonObject();
        for (String missed : List.of("once", "skip", "all")) {
            JsonObject r = new JsonObject();
            r.addProperty("on", "clock:every 1h");
            r.addProperty("name", "gm-missed-" + missed);
            r.addProperty("missed", missed);
            r.addProperty("persist", true);
            r.add("then", com.google.gson.JsonParser.parseString("[{\"say\":[{\"to\":\"out/gm-test-missed\",\"text\":\"" + missed + "\"}]}]"));
            specs.add(r);
            clock.addProperty("gm-missed-" + missed, down);
        }
        JsonObject saved = new JsonObject();
        saved.add("rules", specs);
        JsonObject state = new JsonObject();
        state.add("clock", clock);
        Files.writeString(store, saved.toString());
        Files.writeString(dir.resolve("rules.state.json"), state.toString());
        Rules rules = new Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(), gm.streams(), new java.util.HashMap<>(), store);
        try {
            rules.load();
            rules.tick();
            Map<String, Long> fired = new java.util.HashMap<>();
            for (JsonElement e : rules.describe()) {
                JsonObject o = e.getAsJsonObject();
                fired.put(o.get("name").getAsString(), o.get("fired").getAsLong());
                check(o.has("next") && java.time.Instant.parse(o.get("next").getAsString()).toEpochMilli() > now, "the next time is ahead: " + o);
            }
            check(fired.equals(Map.of("gm-missed-once", 1L, "gm-missed-skip", 0L, "gm-missed-all", 5L)), "fires by missed: " + fired);
            rules.tick();
            long again = 0;
            for (JsonElement e : rules.describe()) again += e.getAsJsonObject().get("fired").getAsLong();
            check(again == 6, "nothing more until the next time: " + again);
        } finally {
            rules.stop();
            // Best effort: the state file is written off the server thread and may come back after this.
            try (var files = Files.list(dir)) {
                for (Path p : files.toList()) Files.deleteIfExists(p);
                Files.deleteIfExists(dir);
            } catch (java.io.IOException ignored) {
                // Left for the next run, which overwrites it.
            }
        }
        h.succeed();
    }

    /** {@code on: file/<path>}: a change to a file fires the rule, which says on a stream and appends to another file. */
    @GameTest(template = "floor", batch = "gm_claim_file", timeoutTicks = 100)
    public static void aFileChangeFiresARule(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        call(gm, "rule.add", "{\"on\":\"file/world/gm-claim-test/*\",\"name\":\"cl-file\",\"then\":[" + Gt.EMIT
                + ",{\"file\":{\"path\":\"world/gm-claim-log.md\",\"append\":\"changed {path}\\n\"}}]}");
        call(gm, "file", "{\"action\":\"write\",\"path\":\"world/gm-claim-test/a.md\",\"text\":\"hello\"}");
        h.startSequence()
                .thenWaitUntil(() -> check(Gt.fires(gm, after) == 1, "not fired"))
                .thenExecute(() -> {
                    try {
                        String log = call(gm, "file", "{\"action\":\"read\",\"path\":\"world/gm-claim-log.md\"}").toString();
                        check(log.contains("changed world/gm-claim-test/a.md"), "the rule appended to the log: " + log);
                    } catch (RpcException e) {
                        throw new GameTestAssertException(e.toString());
                    } finally {
                        remove(gm, "cl-file");
                        for (String p : List.of("world/gm-claim-test/a.md", "world/gm-claim-log.md")) {
                            try {
                                call(gm, "file", "{\"action\":\"delete\",\"path\":\"%s\"}", p);
                            } catch (RuntimeException | RpcException ignored) {
                                // Not there.
                            }
                        }
                    }
                })
                .thenSucceed();
    }

    /** One say, two audiences: a line on an outside stream and a person's chat, each from the same fire. */
    @GameTest(template = "floor", batch = "gm_claim_say", timeoutTicks = 100)
    public static void aSayReachesTwoAudiences(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        List<String> heard = new ArrayList<>();
        ServerPlayer bob = player(h, "cl-bob", UUID.randomUUID(), c -> heard.add(c.getString()));
        long after = gm.streams().last();
        call(gm, "rule.add", "{\"on\":\"out/gm-claim-say\",\"name\":\"cl-say\",\"then\":[{\"say\":["
                + "{\"to\":\"out/gm-claim-a\",\"text\":\"to the log: {word}\"},{\"to\":\"to/cl-bob\",\"text\":\"to Bob: {word}\"}]}]}");
        JsonObject e = new JsonObject();
        e.addProperty("type", "ping");
        e.addProperty("word", "hello");
        gm.streams().append("out/gm-claim-say", ua.zentix.almighty.stream.Streams.Source.SERVER, e);
        h.startSequence()
                .thenWaitUntil(() -> check(heard.stream().anyMatch(s -> s.contains("to Bob: hello")), "Bob heard: " + heard))
                .thenExecute(() -> {
                    check(gm.streams().stream("out/gm-claim-a", after).toString().contains("to the log: hello"),
                            "the stream got it: " + gm.streams().stream("out/gm-claim-a", after));
                    remove(gm, "cl-say");
                    h.getLevel().getServer().getPlayerList().remove(bob);
                })
                .thenSucceed();
    }
}
