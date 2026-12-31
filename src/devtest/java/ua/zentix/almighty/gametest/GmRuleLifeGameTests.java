package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.Absent;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.rules.Declarative;
import ua.zentix.almighty.rules.Guard;
import ua.zentix.almighty.rules.RuleSpec;
import ua.zentix.almighty.rules.Rules;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;

/**
 * How long a rule lasts and what it counts (the rule tool: "remove the rule after N firings", "expires after ttl_hours",
 * "what to do with times that fell while the server was down or the rule waited"): over a restart, a pause and its
 * creator's absence. Each on a rules copy with its own folder and clock.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmRuleLifeGameTests {
    private GmRuleLifeGameTests() {}

    /** A copy of the rules whose clock the test moves; what its rules say is counted, not sent. */
    private static final class Copy implements AutoCloseable {
        final Path dir;
        final GameTestHelper h;
        final AtomicLong now = new AtomicLong(1_800_000_000_000L);
        final AtomicBoolean paused = new AtomicBoolean();
        final List<String> said = new ArrayList<>();
        /** The rules' creator is away, so their commands skip the fire. */
        boolean away;
        Rules rules;

        Copy(GameTestHelper h, String name) throws Exception {
            this.h = h;
            // The folder is there only once something was written to it: this test may be the first.
            dir = Files.createTempDirectory(Files.createDirectories(h.getLevel().getServer().getWorldPath(LevelResource.ROOT).resolve("almighty")), name);
            start();
        }

        final void start() {
            GmServer gm = gm(h);
            rules = new Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(), gm.streams(), new HashMap<>(), dir.resolve("rules.json"));
            rules.guard(new Guard() {
                @Override
                public String lacks(Declarative.Creator c, Node node) {
                    return null;
                }

                @Override
                public String cancel(Declarative.Creator c, Object event) {
                    return null;
                }

                @Override
                public void say(Declarative.Creator c, String rule, JsonArray deliveries, JsonObject fields) {
                    said.add(rule);
                }

                @Override
                public boolean command(Declarative.Creator c, Object event, JsonObject fields, String command, String rule) throws RpcException {
                    if (away) throw Absent.away("Ann", "this command needs them");
                    said.add(rule);
                    return true;
                }

                @Override
                public boolean owner(Declarative.Creator c) {
                    return true;
                }
            }, now::get);
            rules.scopes(s -> paused.get(), (s, n) -> { });
            rules.load();
        }

        void restart() {
            rules.stop();
            start();
        }

        JsonObject add(String json) throws RpcException {
            Declarative.Creator ann = new Declarative.Creator("gm", new UUID(7, 7), "Ann", "agent:gm");
            return rules.add(RuleSpec.parse(new Args(JsonParser.parseString(json).getAsJsonObject()), ann, true, now.get()));
        }

        void minutes(double n) {
            now.addAndGet((long) (n * 60_000));
        }

        JsonObject only() {
            JsonArray all = rules.describe();
            check(all.size() == 1, "one rule: " + all);
            return all.get(0).getAsJsonObject();
        }

        @Override
        public void close() throws Exception {
            rules.stop();
            // Best effort: the state file is written off the server thread and may come back after this.
            try (var files = Files.list(dir)) {
                for (Path p : files.toList()) Files.deleteIfExists(p);
                Files.deleteIfExists(dir);
            } catch (java.io.IOException ignored) {
                // Written meanwhile.
            }
        }
    }

    private static final String SAY = "\"then\":[{\"say\":[{\"to\":\"out/gm-test-life\",\"text\":\"x\"}]}]}";

    /** "Remove the rule after N firings": counted over restarts, not from each start anew. */
    @GameTest(template = "floor", batch = "gm_rule_life_limit")
    public static void aLimitIsCountedOverARestart(GameTestHelper h) throws Exception {
        try (Copy c = new Copy(h, "limit")) {
            c.add("{\"on\":\"tick:1\",\"name\":\"three\",\"limit\":3," + SAY);
            c.rules.tick();
            c.rules.tick();
            c.restart();
            check(c.only().get("fired").getAsLong() == 2, "two of three are used: " + c.only());
            c.rules.tick();
            c.rules.tick();
            check(c.said.size() == 3 && c.rules.describe().isEmpty(), "three in all, then it is gone: " + c.said + c.rules.describe());
            c.add("{\"on\":\"tick:1\",\"name\":\"three\",\"limit\":3," + SAY);
            check(c.only().get("fired").getAsLong() == 0, "a new rule of the name counts from the start");
            c.rules.tick();
            c.add("{\"on\":\"tick:1\",\"name\":\"three\",\"limit\":3," + SAY);
            c.restart();
            check(c.only().get("fired").getAsLong() == 0, "one that replaces it too: " + c.only());
        }
        h.succeed();
    }

    /** A one-time rule whose time comes while its scope is paused waits for the resume: it never ends without having acted. */
    @GameTest(template = "floor", batch = "gm_rule_life_pause")
    public static void aTimeThatComesInAPauseIsMissedNotLost(GameTestHelper h) throws Exception {
        try (Copy c = new Copy(h, "pause")) {
            c.add("{\"on\":\"clock:at +5m\",\"name\":\"once\"," + SAY);
            c.add("{\"on\":\"clock:every 1h\",\"name\":\"skips\"," + SAY);
            c.add("{\"on\":\"clock:every 1h\",\"name\":\"all\",\"missed\":\"all\"," + SAY);
            c.paused.set(true);
            c.minutes(150);
            c.rules.tick();
            check(c.said.isEmpty() && c.rules.describe().size() == 3, "all wait: " + c.said + c.rules.describe());
            c.paused.set(false);
            c.rules.tick();
            c.rules.tick();
            check(c.said.stream().sorted().toList().equals(List.of("all", "all", "once")), "as after a downtime: " + c.said);
            c.minutes(30.5);
            c.rules.tick();
            check(c.said.stream().filter("skips"::equals).count() == 1, "the hours go on from where they were: " + c.said);
            c.add("{\"on\":\"clock:every 1s\",\"name\":\"often\"," + SAY);
            c.paused.set(true);
            c.minutes(0.5);
            c.rules.tick();
            c.paused.set(false);
            c.rules.tick();
            check(!c.said.contains("often"), "no burst of what fell in a short pause: " + c.said);
            c.minutes(0.02);
            c.rules.tick();
            check(c.said.stream().filter("often"::equals).count() == 1, "and on: " + c.said);
        }
        h.succeed();
    }

    /** A fire skipped because its creator is away uses up no {@code limit}; a one-time rule, which has no other, says it did not act. */
    @GameTest(template = "floor", batch = "gm_rule_life_away")
    public static void aSkippedFireIsNoFiring(GameTestHelper h) throws Exception {
        long after = gm(h).streams().last();
        try (Copy c = new Copy(h, "away")) {
            c.away = true;
            c.add("{\"on\":\"tick:1\",\"name\":\"gift\",\"limit\":1,\"then\":[{\"command\":\"say hi\"}]}");
            c.rules.tick();
            c.rules.tick();
            check(c.only().get("fired").getAsLong() == 0, "still there: " + c.only());
            c.away = false;
            c.rules.tick();
            check(c.said.equals(List.of("gift")) && c.rules.describe().isEmpty(), "it acts once they are back: " + c.said);
            c.away = true;
            c.said.clear();
            c.add("{\"on\":\"tick:1\",\"name\":\"half\",\"limit\":2," + SAY.replace("]}]}", "]},{\"command\":\"say hi\"}]}"));
            c.rules.tick();
            c.rules.tick();
            c.rules.tick();
            check(c.said.size() == 2 && c.rules.describe().isEmpty(), "what it did before counts: " + c.said + c.rules.describe());
            c.add("{\"on\":\"tick:1\",\"name\":\"many\",\"limit\":20," + SAY.replace("]}]}", "]},{\"command\":\"say hi\"}]}"));
            for (int i = 0; i < 12; i++) c.rules.tick();
            check(c.only().get("state").getAsString().equals("on") && c.only().get("errors").getAsLong() == 0, "their absence is no fault of the rule's: " + c.only());
            c.rules.remove(new Args(JsonParser.parseString("{\"name\":\"many\"}").getAsJsonObject()), x -> true);
            c.add("{\"on\":\"clock:at +1m\",\"name\":\"alarm\",\"then\":[{\"command\":\"say hi\"}]}");
            c.minutes(1.1);
            c.rules.tick();
            JsonObject told = gm(h).streams().stream("system", after).stream()
                    .filter(e -> e.get("type").getAsString().equals("rule.error") && "alarm".equals(ua.zentix.almighty.platform.JsonFields.string(e, "name")))
                    .findFirst().orElse(null);
            check(told != null && told.has("unasked") && told.get("error").getAsString().contains("Ann is offline"), "its mind hears that nothing was done: " + told);
        }
        h.succeed();
    }

    /** "Expires after ttl_hours": at that time, not at the next event it would have heard. */
    @GameTest(template = "floor", batch = "gm_rule_life_expiry")
    public static void aRuleExpiresAtItsTime(GameTestHelper h) throws Exception {
        try (Copy c = new Copy(h, "expiry")) {
            c.add("{\"on\":\"player/ann\",\"claim\":true,\"name\":\"claims\",\"ttl_hours\":1,\"then\":[{\"deliver\":\"mind/x\"}]}");
            c.minutes(59);
            c.rules.tick();
            check(c.rules.describe().size() == 1, "not yet");
            c.minutes(1);
            c.rules.tick();
            check(c.rules.describe().isEmpty(), "gone, though nobody spoke: " + c.rules.describe());
        }
        h.succeed();
    }

    /** A paused rule claims nobody's line, so the line does not name its mind as the one it goes to. */
    @GameTest(template = "floor", batch = "gm_rule_life_target")
    public static void aLineNamesTheMindThatTakesIt(GameTestHelper h) throws Exception {
        try (Copy c = new Copy(h, "target")) {
            c.add("{\"on\":\"player/ann\",\"claim\":true,\"name\":\"claims\",\"then\":[{\"deliver\":\"mind/x\"}]}");
            JsonObject line = JsonParser.parseString("{\"stream\":\"player/ann\"}").getAsJsonObject();
            check("x".equals(c.rules.claims().target("player/ann", line, null)), "its mind");
            c.paused.set(true);
            check(c.rules.claims().target("player/ann", line, null) == null, "a paused rule takes no line");
        }
        h.succeed();
    }

    /** Every rule has a name: the tool removes by name, and a clock's next time and a limit's count are kept under it. */
    @GameTest(template = "floor", batch = "gm_rule_life_name")
    public static void aRuleGivenNoNameGetsOne(GameTestHelper h) throws Exception {
        try (Copy c = new Copy(h, "name")) {
            String name = ua.zentix.almighty.platform.JsonFields.string(c.add("{\"on\":\"clock:every 1d\"," + SAY), "name");
            check(name != null, "the answer names it");
            c.minutes(23 * 60);
            c.restart();
            check(c.only().get("name").getAsString().equals(name), "the same after a restart: " + c.only());
            c.minutes(60.5);
            c.rules.tick();
            check(c.said.equals(List.of(name)), "a day from when it was made, not from the restart: " + c.said);
            c.rules.remove(new Args(JsonParser.parseString("{\"name\":\"" + name + "\"}").getAsJsonObject()), x -> true);
            check(c.rules.describe().isEmpty(), "removed by it");
        }
        h.succeed();
    }
}
