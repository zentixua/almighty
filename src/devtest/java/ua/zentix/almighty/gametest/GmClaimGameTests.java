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

/**
 * Rules on a real server (gm-sessions WP4, the rule tool's description): a person's line has exactly one taker (the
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

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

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
        return new Minds.Opening(name, "agent:gm", null, null, null, Set.of(), List.of(), Set.of(), "A test mind.", null, null, 0, 0,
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
     * A person's lines are theirs to hand over: their own companion, acting for them on their line's ticket, claims them
     * for a game's mind (a member's join needs no admin); the same claim on someone else's lines is refused without
     * observe.lines. The base and compose_a_mode tell the joiner's companion to make it.
     */
    @GameTest(template = "floor", batch = "gm_claim_for", timeoutTicks = 100)
    public static void aPersonsCompanionClaimsTheirLinesForThem(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer eli = player(h, "cl-eli", UUID.randomUUID());
        String companion = Minds.companionName("cl-eli");
        Policy before = gm.policies().current();
        try {
            // The game master unasked is a member (no observe.lines); Eli's own rights (an owner here) come only with his
            // ticket: the claim is made for him or not at all.
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + eli.getUUID()
                    + "\"]\n[agents.gm]\nceiling = \"owner\"\nfloor = \"member\"\n"));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            gm.minds().open(opening("cl-story"));
            long after = gm.streams().last();
            check(gm.inbox().gm(eli, "im in", "gm", () -> {}), "accepted");
            String ticket = null;
            for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
                JsonObject o = e.getAsJsonObject();
                if (o.has("ticket") && "cl-eli".equals(o.has("player") ? o.get("player").getAsString() : null)) ticket = o.get("ticket").getAsString();
            }
            check(ticket != null, "Eli's line carries his ticket");
            Caller mind = GM.withMind(companion);
            GmGameTests.now(gm.dispatch().invoke(mind, "rule.add", params("{\"on\":\"player/cl-eli\",\"name\":\"cl-eli-story\",\"claim\":true,"
                    + "\"priority\":10,\"for\":\"%s\",\"then\":[{\"deliver\":\"mind/cl-story\"}]}", ticket)));
            check(gm.inbox().gm(eli, "where is the key?", "gm", () -> {}), "accepted");
            check(lines(gm, "cl-story").size() == 1, "the claim made for Eli took his line: " + lines(gm, "cl-story"));
            try {
                GmGameTests.now(gm.dispatch().invoke(mind, "rule.add", params("{\"on\":\"player/cl-someone\",\"name\":\"cl-other\","
                        + "\"claim\":true,\"then\":[{\"deliver\":\"mind/cl-story\"}]}")));
                throw new GameTestAssertException("someone else's lines were claimed without observe.lines");
            } catch (RpcException e) {
                check(e.status() == 403, "another's lines need observe.lines: " + e.getMessage());
            }
        } finally {
            remove(gm, "cl-eli-story", "cl-other");
            for (String m : List.of("cl-story", companion)) close(gm, m);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(eli);
        }
        h.succeed();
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
            check(gm.inbox().gm(alex, "to the arena", "gm", () -> {}), "accepted");
            List<JsonObject> arena = lines(gm, "cl-arena");
            check(arena.size() == 1 && arena.getFirst().get("text").getAsString().equals("to the arena"), "the claim took it: " + arena);
            check(gm.minds().serves("cl-arena", alex.getUUID()), "the line came with Alex's ticket: the mind may act for them");
            check(!gm.minds().isLive(companion) || lines(gm, companion).isEmpty(), "the companion got nothing");
            // A second claimer of higher priority takes the next line; the first gets nothing more.
            call(gm, "rule.add", "{\"on\":\"player/{p}\",\"name\":\"cl-judge\",\"claim\":true,\"priority\":50,"
                    + "\"when\":{\"text\":{\"contains\":\"duel\"}},\"then\":[{\"deliver\":\"mind/cl-judge\"}]}");
            check(gm.inbox().gm(alex, "a duel!", "gm", () -> {}), "accepted");
            check(lines(gm, "cl-judge").size() == 1, "the higher claim took it: " + lines(gm, "cl-judge"));
            check(lines(gm, "cl-arena").size() == 1, "the lower one did not: " + lines(gm, "cl-arena"));
            // Its when does not hold: the next claimer takes it.
            check(gm.inbox().gm(alex, "hello", "gm", () -> {}), "accepted");
            check(lines(gm, "cl-arena").size() == 2 && lines(gm, "cl-judge").size() == 1, "a claim whose when fails passes it on");
            // The line says what touches Alex now (the claims on their lines), so the mind need not guess what runs.
            String touching = String.valueOf(lines(gm, "cl-arena").get(1).get("touching"));
            check(touching.contains("\"rule\":\"cl-judge\"") && touching.contains("\"rule\":\"cl-arena\"") && !touching.contains("default-route"),
                    "the line carries the claims on Alex's lines: " + touching);
            // A claimer that handed the line on and then failed (a file it may not write) has still taken it: nobody else gets it.
            call(gm, "rule.add", "{\"on\":\"player/cl-alex\",\"name\":\"cl-half\",\"claim\":true,\"priority\":70,"
                    + "\"then\":[{\"deliver\":\"mind/cl-arena\"},{\"file\":{\"path\":\"notes/cl-half.md\",\"set\":\"x\"}}]}");
            check(gm.inbox().gm(alex, "half a duel", "gm", () -> {}), "accepted");
            check(lines(gm, "cl-arena").size() == 3 && lines(gm, "cl-judge").size() == 1, "taken once, by the half-failed claimer");
            check(!gm.minds().isLive(companion) || lines(gm, companion).isEmpty(), "the companion got nothing");
            remove(gm, "cl-half");
            // No claim left: the default route opens the companion.
            remove(gm, "cl-arena", "cl-judge");
            check(gm.inbox().gm(alex, "anyone?", "gm", () -> {}), "accepted");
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

    /** {@code /gm who}: a person sees the claims on their lines and takes one back; their next line goes past it. */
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
            check(gm.rules().claiming(alex.getUUID(), "cl-who").stream().noneMatch(c -> c[0].equals("cl-watch")), "released");
            check(gm.inbox().gm(alex, "just me", "gm", () -> {}), "accepted");
            check(lines(gm, "cl-watch").isEmpty(), "the released claim took nothing");
            check(gm.minds().isLive(companion) && lines(gm, companion).size() == 1, "the line went on to the companion");
            check(gm.rules().claiming(UUID.randomUUID(), "cl-other").stream().anyMatch(c -> c[0].equals("cl-watch")), "others' lines stay claimed");
        } finally {
            remove(gm, "cl-watch");
            for (String m : List.of("cl-watch", companion)) close(gm, m);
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
