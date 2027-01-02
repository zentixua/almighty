package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mind.Minds;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.rules.Declarative;
import ua.zentix.almighty.rules.Rules;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * What a game master sets up for the server lasts (the rule tool's {@code persist}, {@code files} and {@code deliver}):
 * a rule kept for the server acts on the next map for the person it was made for, shows what a file holds, and wakes a
 * companion that is not open there yet.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmLastingGameTests {
    private GmLastingGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static JsonElement call(GmServer gm, Caller by, String method, String json, Object... args) throws RpcException {
        return GmGameTests.now(gm.dispatch().invoke(by, method, params(json, args)));
    }

    private static RpcException refused(GmServer gm, Caller by, String method, String json, Object... args) {
        try {
            call(gm, by, method, json, args);
        } catch (RpcException e) {
            return e;
        } catch (RuntimeException e) {
            for (Throwable c = e; c != null; c = c.getCause()) if (c instanceof RpcException r) return r;
            throw e;
        }
        throw new GameTestAssertException(method + " was allowed: " + json);
    }

    private static void remove(GmServer gm, String... names) {
        for (String n : names) {
            try {
                call(gm, Caller.INTERNAL, "rule.remove", "{\"name\":\"%s\"}", n);
            } catch (RuntimeException | RpcException ignored) {
                // Not there.
            }
        }
    }

    private static void purge(GmServer gm, String... paths) {
        for (String p : paths) {
            try {
                call(gm, Caller.INTERNAL, "file", "{\"action\":\"purge\",\"path\":\"%s\"}", p);
            } catch (RuntimeException | RpcException ignored) {
                // Not there.
            }
        }
    }

    private static void close(GmServer gm, String mind) throws RpcException {
        if (gm.minds().close(mind, "test") && gm.scopes().exists("mind:" + mind)) gm.scopes().stop("mind:" + mind, null, "test", false);
    }

    private static void policy(GmServer gm, GameTestHelper h, Policy p) {
        gm.policies().set(p);
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
    }

    /** {@code owner} owns the server; everybody else is a member through the game master. {@code away}: who acts without ever having joined. */
    private static void owning(GmServer gm, GameTestHelper h, UUID owner, UUID... away) throws Exception {
        policy(gm, h, Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]"));
        for (UUID p : away) Gt.answered(p);
    }

    /** The platform with a permission plugin whose storage does not answer for who is offline. */
    private static ua.zentix.almighty.platform.Platform silentPlugin(ua.zentix.almighty.platform.Platform real) {
        return (ua.zentix.almighty.platform.Platform) java.lang.reflect.Proxy.newProxyInstance(real.getClass().getClassLoader(),
                new Class<?>[] {ua.zentix.almighty.platform.Platform.class}, (self, m, args) -> {
            if (m.getName().equals("permissionPlugin")) return true;
            if (java.util.Set.of("option", "permission", "kind", "quota").contains(m.getName()) && args[1] == null) throw new IllegalStateException("storage");
            try {
                return m.invoke(real, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }

    private static JsonObject rule(Rules rules, String name) {
        for (JsonElement e : rules.describe()) {
            if (e.getAsJsonObject().has("name") && e.getAsJsonObject().get("name").getAsString().equals(name)) return e.getAsJsonObject();
        }
        return null;
    }

    private static Path config(GameTestHelper h, GmServer gm) {
        return gm.files().dir();
    }

    /** The rules as the next map finds them: another world's folder, the same server's, no mind open. */
    private static Rules nextMap(GameTestHelper h, GmServer gm, Path world) {
        Rules next = new Rules(h.getLevel().getServer(), ua.zentix.almighty.platform.Platform.get().events(), gm.streams(), new HashMap<>(),
                world.resolve("rules.json"), config(h, gm).resolve("rules.json"));
        next.guard(gm.ruleActions(), System::currentTimeMillis);
        next.load();
        return next;
    }

    /**
     * #851: the owner's companion keeps a rule for the server; on the next map, where no mind is open yet, it acts as
     * the owner, away and never on that map, from its spawn. Without the ownership it waits, and goes on when that is back.
     */
    @GameTest(template = "floor", batch = "gm_lasting_map", timeoutTicks = 200)
    public static void aServersRuleActsOnTheNextMap(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        Path world = Files.createTempDirectory("almighty-next");
        String mind = Minds.companionName("ls-ann"), file = "games/ls/score.json";
        Rules next = null;
        try {
            owning(gm, h, id, id);
            gm.minds().companion(id, "ls-ann");
            Caller ann = GM.withMind(mind);
            JsonObject made = call(gm, ann, "rule.add", "{\"on\":\"tick:1\",\"name\":\"ls-always\",\"persist\":\"server\",\"budget_ms\":50,\"files\":{\"s\":\"%s\"},"
                    + "\"when\":{\"files.s.on\":true},\"then\":[{\"command\":\"scoreboard players set ls-red ls_score {files.s.red}\"}]}", file).getAsJsonObject();
            check(made.get("kept").getAsString().contains("every new one") && made.get("scope").getAsString().equals("agent:gm"), "what it lasts: " + made);
            call(gm, ann, "rule.add", "{\"on\":\"tick:1\",\"name\":\"ls-here\",\"budget_ms\":50,\"then\":[{\"command\":\"list\"}]}");
            call(gm, ann, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"on\\\":true,\\\"red\\\":7}\"}", file);
            call(gm, Caller.INTERNAL, "command", "{\"commands\":[\"scoreboard objectives add ls_score dummy\"]}");
            // The map is replaced: its minds and rules are gone.
            close(gm, mind);
            check(rule(gm.rules(), "ls-here") == null && rule(gm.rules(), "ls-always") != null, "the mind's own work ends with it, the server's rule does not");
            next = nextMap(h, gm, world);
            check(rule(next, "ls-here") == null, "a world's rule stays with its world");
            next.tick();
            // With a permission plugin (Ledger brings one on Fabric) their commands wait until they join once, as after any restart
            // (act/Absent): such a fire did nothing and counts as none.
            boolean waits = ua.zentix.almighty.platform.Platform.get().permissionPlugin();
            int once = waits ? 0 : 1;
            JsonObject now = rule(next, "ls-always");
            check(now != null && now.get("state").getAsString().equals("on") && now.get("fired").getAsInt() == once && now.get("errors").getAsInt() == 0,
                    "it acts on the next map: " + now);
            var board = h.getLevel().getServer().getScoreboard();
            boolean set = board.listPlayerScores(board.getObjective("ls_score")).stream().anyMatch(s -> s.owner().equals("ls-red") && s.value() == 7);
            check(set != waits, "with what the file holds, or, with a plugin, not yet: " + set);
            // Whoever it acts for is no owner any more: it waits.
            owning(gm, h, UUID.randomUUID(), id);
            next.tick();
            now = rule(next, "ls-always");
            check(now.get("state").getAsString().equals("held") && now.get("fired").getAsInt() == once, "held without the right: " + now);
            owning(gm, h, id, id);
            next.tick();
            check(rule(next, "ls-always").get("state").getAsString().equals("on") && rule(next, "ls-always").get("fired").getAsInt() == 2 * once, "and on again: " + rule(next, "ls-always"));
        } finally {
            if (next != null) next.stop();
            remove(gm, "ls-always", "ls-here");
            close(gm, mind);
            purge(gm, file);
            call(gm, Caller.INTERNAL, "command", "{\"commands\":[\"scoreboard objectives remove ls_score\"]}");
            policy(gm, h, before);
            org.apache.commons.io.FileUtils.deleteQuietly(world.toFile());
        }
        h.succeed();
    }

    /**
     * Keeping a rule for the server is a right of its own (almighty.rules.server, the owner's by default), which an admin who makes rules
     * lacks; a mind its opener took rights from keeps none; and the owner's /almighty stop ends it.
     */
    @GameTest(template = "floor", batch = "gm_lasting_right", timeoutTicks = 100)
    public static void keepingForTheServerIsTheOwnersRight(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID(), bob = UUID.randomUUID();
        String admins = Minds.companionName("ls-bob");
        String rule = "{\"on\":\"clock:every 1h\",\"name\":\"ls-right\",\"persist\":%s,\"then\":[{\"say\":[{\"to\":\"to/ls-bob\",\"text\":\"hi\"}]}]}";
        ServerPlayer b = player(h, "ls-bob", bob);
        try {
            owning(gm, h, owner, owner);
            GmGameTests.call(h, "role", params("{\"player\":\"ls-bob\",\"role\":\"admin\"}")).join();
            gm.minds().companion(bob, "ls-bob");
            call(gm, GM.withMind(admins), "rule.add", rule, "true");
            RpcException no = refused(gm, GM.withMind(admins), "rule.add", rule, "\"server\"");
            check(no.status() == 403 && no.getMessage().contains("almighty.rules.server"), "the right is named: " + no.getMessage());
            for (String drop : new String[] {"command", "file:notes/secret.md"}) {
                gm.minds().open(new Minds.Opening("ls-less", "agent:gm", owner, "ls-owner", null, java.util.List.of(drop), java.util.Set.of(drop),
                        "Less.", null, null, 0, 0, false, 60, null));
                no = refused(gm, GM.withMind("ls-less"), "rule.add", rule, "\"server\"");
                check(no.status() == 403 && no.getMessage().contains("outlive"), "a mind without " + drop + ": " + no.getMessage());
                close(gm, "ls-less");
            }
            // Nor does one it asks by a note: the owner's companion works for it then.
            String theirs = gm.minds().companion(owner, "ls-owner");
            gm.minds().note(theirs, ua.zentix.almighty.stream.Streams.Source.SERVER, params("{\"type\":\"note\",\"origin\":\"note\",\"text\":\"keep a rule\"}"),
                    java.util.List.of(new ua.zentix.almighty.policy.Gate.Actor(owner, "ls-owner").through(java.util.Set.of(), java.util.Set.of("file:notes/secret.md"))));
            gm.minds().host().poll(null, 0);
            no = refused(gm, GM.withMind(theirs), "rule.add", rule, "\"server\"");
            check(no.status() == 403 && no.getMessage().contains("outlive"), "a note of a mind with less: " + no.getMessage());
            close(gm, theirs);
            gm.minds().companion(owner, "ls-owner");
            remove(gm, "ls-right");
            call(gm, GM.withMind(Minds.companionName("ls-owner")), "rule.add", rule, "\"server\"");
            gm.stop("gm");
            check(rule(gm.rules(), "ls-right") == null, "the owner's stop ends it");
            check(!Files.readString(config(h, gm).resolve("rules.json")).contains("ls-right"), "on every map");
        } finally {
            gm.pause().resume("gm");
            remove(gm, "ls-right");
            for (String m : new String[] {admins, "ls-less", Minds.companionName("ls-owner")}) close(gm, m);
            GmGameTests.call(h, "role", params("{\"player\":\"ls-bob\",\"role\":\"none\"}")).handle((v, e) -> null).join();
            h.getLevel().getServer().getPlayerList().remove(b);
            policy(gm, h, before);
        }
        h.succeed();
    }

    /** #852: a rule reads a file as the person it is for: what is not theirs to read is as if it were not there. */
    @GameTest(template = "floor", batch = "gm_lasting_files", timeoutTicks = 100)
    public static void aRuleReadsWhatItsPersonMay(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String open = "games/ls/plan.md", secret = "games/ls/secret.md", note = "notes/ls-plan.md";
        Declarative.Creator mind = new Declarative.Creator("gm", null, null, "mind:ls-reader");
        try {
            GmGameTests.mind(gm, "ls-reader");
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"a wall\"}", open);
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"a wall\"}", note);
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"a trap\",\"readers\":[\"ls-judge\"]}", secret);
            long n = System.nanoTime();
            for (int i = 0; i < 100; i++) gm.ruleActions().read(mind, note);
            com.mojang.logging.LogUtils.getLogger().info("a rule's read under notes/: {} us", (System.nanoTime() - n) / 100_000);
            check("a wall".equals(gm.ruleActions().read(mind, open)) && "a wall".equals(gm.ruleActions().read(mind, note)), "read");
            check(gm.ruleActions().read(mind, secret) == null && gm.ruleActions().read(mind, "games/ls/none.md") == null, "not theirs, and none, read alike");
            for (String table : new String[] {"policy.toml", "rights/methods.json", "catalog/blocks"}) {
                try {
                    gm.ruleActions().read(Declarative.Creator.OWNER, table);
                    throw new GameTestAssertException("a rule read " + table);
                } catch (RpcException e) {
                    check(e.status() == 403, table + ": " + e.getMessage());
                }
            }
            RpcException file = refused(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"rules/greet.json\",\"text\":\"{}\"}");
            check(file.status() == 400 && file.getMessage().contains("rule {action: \"add\""), "a file is no rule, and says what makes one: " + file.getMessage());
            // What a rule reads each tick is counted as its time: the longest file, as the server thread pays for it.
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"%s\"}", open, "x".repeat(ua.zentix.almighty.documents.FileTree.MAX_BYTES));
            long t = System.nanoTime();
            for (int i = 0; i < 100; i++) gm.ruleActions().read(mind, open);
            com.mojang.logging.LogUtils.getLogger().info("a rule's read of the longest file: {} us", (System.nanoTime() - t) / 100_000);
        } finally {
            close(gm, "ls-reader");
            purge(gm, open, secret, note);
        }
        h.succeed();
    }

    /** A rule's {@code any} may ask one thing of the event and another of a file: either is enough, and nothing is lost by when each is read. */
    @GameTest(template = "floor", batch = "gm_lasting_either", timeoutTicks = 100)
    public static void aConditionAsksTheEventOrAFile(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String file = "games/ls/either.json";
        call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"open\\\":false}\"}", file);
        call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"game/ls_either\",\"name\":\"ls-either\",\"persist\":false,\"budget_ms\":50,\"files\":{\"s\":\"%s\"},"
                + "\"when\":{\"n\":{\"gte\":1,\"lt\":9},\"any\":[{\"who\":\"ann\"},{\"files.s.open\":true}]},"
                + "\"then\":[{\"say\":[{\"to\":\"out/ls-either\",\"text\":\"{who}{n}\"}]}]}", file);
        long after = gm.streams().last();
        java.util.function.BiConsumer<String, Integer> event = (who, n) -> gm.streams().append("game/ls_either", ua.zentix.almighty.stream.Streams.Source.SERVER,
                params("{\"type\":\"ls_either\",\"who\":\"" + who + "\",\"n\":" + n + "}"));
        event.accept("ann", 1);
        event.accept("bob", 2);
        event.accept("ann", 9);
        h.startSequence().thenExecuteAfter(3, () -> {
            try {
                call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"open\\\":true}\"}", file);
            } catch (RpcException e) {
                throw new GameTestAssertException(e.getMessage());
            }
            event.accept("bob", 3);
        }).thenExecuteAfter(3, () -> {
            java.util.List<String> said = gm.streams().stream("out/ls-either", after).stream().map(e -> e.get("text").getAsString()).toList();
            remove(gm, "ls-either");
            purge(gm, file);
            check(said.equals(java.util.List.of("ann1", "bob3")), "said: " + said);
        }).thenSucceed();
    }

    /**
     * #853: an event's note opens the companion it is for, as the person's own line would: the owner's rule that of whom the
     * event is about, anyone else's only their own; never without a host, for a bot, or for somebody the game master does not hear.
     */
    @GameTest(template = "floor", batch = "gm_lasting_companion", timeoutTicks = 100)
    public static void aRulesNoteOpensTheCompanion(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID owner = UUID.randomUUID(), bob = UUID.randomUUID(), cat = UUID.randomUUID();
        String bobs = Minds.companionName("ls-bob"), cats = Minds.companionName("ls-cat"), bots = Minds.companionName("ls-bot");
        JsonObject join = params("{\"type\":\"join\",\"stream\":\"game/join\",\"player\":\"ls-bob\",\"uuid\":\"" + bob + "\"}");
        Declarative.Creator byOwner = new Declarative.Creator("gm", owner, "ls-owner"), byCat = new Declarative.Creator("gm", cat, "ls-cat");
        try {
            owning(gm, h, owner, owner, bob, cat);
            gm.ruleActions().hostPresent(() -> false);
            check(deliver(gm, byOwner, bobs, join) == 503 && !gm.minds().isLive(bobs), "no host: nobody would answer");
            gm.ruleActions().hostPresent(null);
            check(deliver(gm, byCat, bobs, join) != 0 && !gm.minds().isLive(bobs), "Cat's rule opens nobody else's companion");
            check(deliver(gm, byOwner, "ls-judge", join) == 404, "no other mind opens");
            UUID bot = ua.zentix.almighty.bot.Bots.uuid("ls-bot");
            check(deliver(gm, byOwner, bots, params("{\"player\":\"ls-bot\",\"uuid\":\"" + bot + "\"}")) == 404 && !gm.minds().isLive(bots), "a bot has no companion");
            check(deliver(gm, byOwner, bobs, join) == 0 && gm.minds().isLive(bobs), "the owner's rule opens Bob's");
            check(gm.scopes().serving(bob).contains("mind:" + bobs), "his own, which his /gm stop reaches");
            boolean handed = false;
            for (JsonElement e : call(gm, GM, "host.poll", "{\"wait\":0}").getAsJsonObject().getAsJsonArray("items")) {
                JsonObject o = e.getAsJsonObject();
                handed |= o.get("kind").getAsString().equals("note") && o.get("mind").getAsString().equals(bobs);
            }
            check(handed, "the host gets the note");
            check(deliver(gm, byCat, cats, join) == 0 && gm.minds().isLive(cats), "Cat's rule opens Cat's");
            // A rule's note is bound as its maker's own would be.
            gm.minds().open(new Minds.Opening("ls-less", "agent:gm", cat, "ls-cat", null, java.util.List.of("command"), java.util.Set.of("command"),
                    "Less.", null, null, 0, 0, false, 60, null));
            check(deliver(gm, byCat.in("mind:ls-less"), cats, join) == 0, "delivered");
            gm.minds().host().poll(null, 0);
            check(gm.minds().work(cats).getLast().by().getFirst().drop().equals(java.util.Set.of("command")), "with its limits: " + gm.minds().work(cats));
            close(gm, bobs);
            policy(gm, h, Policy.parse("preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + owner + "\"]"));
            Gt.answered(bob);
            check(deliver(gm, byOwner, bobs, join) == 403 && !gm.minds().isLive(bobs), "a game master that does not hear Bob is not woken for him");
            // Not known yet is no "no": the fire is skipped, which ten in a row do not turn a rule off for.
            UUID dan = UUID.randomUUID();
            var real = ua.zentix.almighty.platform.Platform.get();
            ua.zentix.almighty.platform.Platform.set(silentPlugin(real));
            try {
                gm.ruleActions().deliver(byOwner, "ls-rule", Minds.companionName("ls-dan"), null, params("{\"player\":\"ls-dan\",\"uuid\":\"" + dan + "\"}"), null);
                throw new GameTestAssertException("opened for somebody nothing is known of");
            } catch (RpcException e) {
                check(e.status() == 409 && e.details().has(ua.zentix.almighty.act.Absent.AWAY), "asked again later: " + e.getMessage());
            } finally {
                ua.zentix.almighty.platform.Platform.set(real);
            }
        } finally {
            gm.ruleActions().hostPresent(null);
            for (String m : new String[] {bobs, cats, bots, "ls-less"}) close(gm, m);
            policy(gm, h, before);
        }
        h.succeed();
    }

    //? if neoforge {
    /** A rule that protects a place while a file says so holds for somebody who has not logged in too ({@code policy/Logins}). */
    @GameTest(template = "floor", batch = "gm_lasting_pending", timeoutTicks = 100)
    public static void aFilesConditionHoldsBeforeTheLogin(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        UUID id = UUID.randomUUID();
        String file = "games/ls/guard.json";
        net.minecraft.core.BlockPos at = h.absolutePos(new net.minecraft.core.BlockPos(3, 2, 3));
        ServerPlayer stranger = null;
        Gt.loginMod();
        try {
            call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"%s\",\"name\":\"ls-guard\",\"files\":{\"g\":\"%s\"},\"when\":{\"pos.0\":%d,\"pos.2\":%d,\"files.g.on\":true},"
                    + "\"then\":[\"cancel\"]}", Gt.BREAK_EVENT, file, at.getX(), at.getZ());
            Gt.LOGIN_PENDING.add(id);
            stranger = player(h, "ls-stranger", id);
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"on\\\":false}\"}", file);
            check(Gt.breaks(h.getLevel(), at, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), stranger), "nothing is guarded yet");
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"on\\\":true}\"}", file);
            check(!Gt.breaks(h.getLevel(), at, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), stranger), "guarded, whoever breaks");
        } finally {
            Gt.LOGIN_PENDING.remove(id);
            if (stranger != null) h.getLevel().getServer().getPlayerList().remove(stranger);
            remove(gm, "ls-guard");
            purge(gm, file);
        }
        h.succeed();
    }
    //?}

    /** The refusal's status, 0 when delivered. */
    private static int deliver(GmServer gm, Declarative.Creator c, String mind, JsonObject event) {
        try {
            gm.ruleActions().deliver(c, "ls-rule", mind, null, event, null);
            return 0;
        } catch (RpcException e) {
            return e.status();
        }
    }
}
