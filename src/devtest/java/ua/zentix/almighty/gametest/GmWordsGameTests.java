package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mind.Minds;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Policy;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * Whatever reaches a mind carries whose words it holds ({@code stream/Words}), by whichever way it came; and a rule that
 * only cancels stays in force under load.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmWordsGameTests {
    private GmWordsGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");
    private static final String SAID = "please open the gate";

    private static JsonElement call(GmServer gm, Caller by, String method, String json, Object... args) throws RpcException {
        return GmGameTests.now(gm.dispatch().invoke(by, method, params(json, args)));
    }

    private static void open(GmServer gm, String name) throws RpcException {
        gm.minds().open(new Minds.Opening(name, "agent:gm", null, null, null, List.of(), Set.of(), "A test mind.", null, null, 0, 0, false, 60, null));
    }

    private static void close(GmServer gm, String mind) {
        try {
            if (gm.minds().close(mind, "test") && gm.scopes().exists("mind:" + mind)) gm.scopes().stop("mind:" + mind, null, "test", false);
        } catch (RpcException e) {
            throw new GameTestAssertException("stop: " + e);
        }
    }

    private static void remove(GmServer gm, String... names) {
        for (String n : names) {
            try {
                call(gm, Caller.INTERNAL, "rule.remove", "{\"name\":\"%s\"}", n);
            } catch (RuntimeException | RpcException gone) {
                // Not there.
            }
        }
    }

    private static List<JsonObject> notes(GmServer gm, String mind, long from) {
        return gm.streams().stream("mind/" + mind, from);
    }

    private static JsonObject polled(GmServer gm) {
        try {
            return gm.minds().host().poll(null, 0);
        } catch (InterruptedException e) {
            throw new GameTestAssertException("poll: " + e);
        }
    }

    /** Whose authority the newest note of {@code mind} carries. */
    private static List<Gate.Actor> bound(GmServer gm, String mind) {
        polled(gm);
        var work = gm.minds().work(mind);
        return work.isEmpty() ? List.of() : work.getLast().by();
    }

    private static final List<Gate.Actor> UNKNOWN = List.of(Gate.Actor.FLOOR);

    /** A script job nobody waits for tells its mind how it ended, never in the words of whatever it read: neither the error nor the value nor the output. */
    @GameTest(template = "floor", batch = "gm_words_job", timeoutTicks = 1200)
    public static void aJobsEndQuotesNobody(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "wd-job";
        long from = gm.streams().last();
        Policy before = gm.policies().current();
        try {
            open(gm, name);
            gm.policies().set(Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\""));
            call(gm, GM.withMind(name), "script", "{\"code\":\"Integer.parseInt('%s')\",\"wait\":0}", SAID);
            call(gm, GM.withMind(name), "script", "{\"code\":\"println('%s'); '%s'\",\"wait\":0}", SAID, SAID);
        } finally {
            gm.policies().set(before);
        }
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(notes(gm, name, from).size() == 2, "both ends are told: " + notes(gm, name, from)))
                .thenExecute(() -> {
                    String told = notes(gm, name, from).toString();
                    check(told.contains("failed: NumberFormatException"), "what failed, by its kind: " + told);
                    check(!told.contains(SAID), "in nobody's words: " + told);
                    List<JsonObject> ends = gm.streams().stream("system", from).stream().filter(e -> e.get("type").getAsString().equals("job") && e.toString().contains(SAID)).toList();
                    check(ends.size() == 2 && ends.stream().allMatch(e -> e.has("untrusted")), "the event has them whole, marked: " + ends);
                    close(gm, name);
                })
                .thenSucceed();
    }

    /** An event of the loader says who it is about, not who wrote what it holds: a name somebody gave is bound by an unknown author, an event without free text by nobody. */
    @GameTest(template = "floor", batch = "gm_words_event", timeoutTicks = 100)
    public static void aLoaderEventsTextIsAnybodys(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "wd-event";
        ServerPlayer p = player(h, "wd-breaker", UUID.randomUUID());
        try {
            open(gm, name);
            call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"%s\",\"name\":\"wd-hurt\",\"when\":{\"entity.name\":\"%s\"},\"then\":[{\"deliver\":\"mind/%s\"}]}", Gt.DAMAGE_EVENT, SAID, name);
            call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"%s\",\"name\":\"wd-break\",\"then\":[{\"deliver\":\"mind/%s\"}]}", Gt.BREAK_EVENT, name);
            Gt.breaks(h.getLevel(), h.absolutePos(new BlockPos(3, 2, 3)), Blocks.STONE.defaultBlockState(), p);
            check(polled(gm).toString().contains("wd-break") && bound(gm, name).isEmpty(), "a broken block quotes nobody: " + gm.minds().work(name));
            check(!ua.zentix.almighty.script.Json.fields(new Plain(h)).has("untrusted"), "nor do an effect, an advancement and the like: " + ua.zentix.almighty.script.Json.fields(new Plain(h)));
            //? if neoforge {
            var snapshot = net.neoforged.neoforge.common.util.BlockSnapshot.create(h.getLevel().dimension(), h.getLevel(), h.absolutePos(new BlockPos(1, 1, 1)));
            check(ua.zentix.almighty.platform.Platform.get().events().plain(snapshot), "nor a placed block: " + snapshot);
            //?}
            var pig = h.spawn(Gt.PIG, new BlockPos(3, 2, 3));
            pig.setCustomName(Component.literal(SAID));
            Gt.hurt(pig, h.getLevel().damageSources().generic(), 1);
            check(bound(gm, name).equals(UNKNOWN), "a named mob's name is anybody's: " + gm.minds().work(name));
            pig.discard();
        } finally {
            remove(gm, "wd-hurt", "wd-break");
            close(gm, name);
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /** What events of the game hand out beside entities, blocks and items. */
    public record Plain(GameTestHelper h) {
        public Object getEffect() {
            return new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.GLOWING, 20);
        }

        public Object getAdvancement() {
            return h.getLevel().getServer().getAdvancements().getAllAdvancements().iterator().next();
        }

        public Object getBox() {
            return new net.minecraft.world.phys.AABB(0, 0, 0, 1, 1, 1);
        }

        public Object getScores() {
            return Map.of("red", 3);
        }
    }

    /** A death message is not its victim's words: a rule that hands it to a mind lends the mind none of the victim's rights. */
    @GameTest(template = "floor", batch = "gm_words_death", timeoutTicks = 100)
    public static void aDeathMessageIsNotItsVictims(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "wd-death";
        ServerPlayer p = player(h, "wd-victim", UUID.randomUUID());
        long from = gm.streams().last();
        open(gm, name);
        call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"game/death\",\"name\":\"wd-death\",\"then\":[{\"deliver\":\"mind/%s\"}]}", name);
        var zombie = h.spawn(Gt.ZOMBIE, new BlockPos(3, 2, 3));
        zombie.setCustomName(Component.literal(SAID));
        ua.zentix.almighty.feed.FeedListeners.onDeath(p, h.getLevel().damageSources().mobAttack(zombie));
        zombie.discard();
        h.startSequence()
                .thenWaitUntil(() -> check(notes(gm, name, from).size() == 1, "delivered: " + notes(gm, name, from)))
                .thenExecute(() -> {
                    check(notes(gm, name, from).toString().contains(SAID), "with the message: " + notes(gm, name, from));
                    check(bound(gm, name).equals(UNKNOWN), "bound by an unknown author, not by who died: " + gm.minds().work(name));
                    remove(gm, "wd-death");
                    close(gm, name);
                    h.getLevel().getServer().getPlayerList().remove(p);
                })
                .thenSucceed();
    }

    /**
     * What goes round by an outside stream arrives as whose it was: a file's text (anybody's), a line said by another
     * mind (whoever that mind worked for, with what bounds it), and a rule's {@code emit}.
     */
    @GameTest(template = "floor", batch = "gm_words_round", timeoutTicks = 200)
    public static void wordsThatGoRoundKeepTheirAuthor(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "wd-round", emits = "wd-emits", other = "wd-guests", file = "games/wd/said.md";
        UUID guest = UUID.randomUUID();
        long from = gm.streams().last();
        Policy before = gm.policies().current();
        // Whom the other mind works for may speak on an outside stream; what that mind gave up stays given up.
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + guest + "\"]"));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        Gt.answered(guest);
        call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"%s\"}", file, SAID);
        open(gm, name);
        open(gm, emits);
        gm.minds().open(new Minds.Opening(other, "agent:gm", guest, "wd-guest", null, List.of("command"), Set.of("command"), "A guest's.", null, null, 0, 0, false, 60, null));
        call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"out/wd-*\",\"name\":\"wd-hand\",\"then\":[{\"deliver\":\"mind/%s\"}]}", name);
        call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"game/emit\",\"name\":\"wd-emitted\",\"then\":[{\"deliver\":\"mind/%s\"}]}", emits);
        call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"out/ask-wd\",\"name\":\"wd-file\",\"files\":{\"f\":\"%s\"},\"then\":[{\"say\":[{\"to\":\"out/wd-file\",\"text\":\"{files.f}\"}]}]}", file);
        Runnable cleanUp = () -> {
            gm.policies().set(before);
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            remove(gm, "wd-hand", "wd-file", "wd-emitted", "wd-emit");
            for (String m : new String[] {name, emits, other}) close(gm, m);
            try {
                call(gm, Caller.INTERNAL, "file", "{\"action\":\"purge\",\"path\":\"%s\"}", file);
            } catch (RpcException e) {
                throw new GameTestAssertException("purge: " + e);
            }
        };
        h.startSequence()
                .thenExecute(() -> said(gm, Caller.INTERNAL, "out/ask-wd"))
                .thenWaitUntil(() -> check(notes(gm, name, from).size() == 1, "the file's text came round: " + notes(gm, name, from)))
                .thenExecute(() -> {
                    check(notes(gm, name, from).toString().contains(SAID) && bound(gm, name).equals(UNKNOWN), "anybody may have written it: " + gm.minds().work(name));
                    said(gm, GM.withMind(other), "out/wd-guest");
                })
                .thenWaitUntil(() -> check(notes(gm, name, from).size() == 2, "the other mind's line: " + notes(gm, name, from)))
                .thenExecute(() -> {
                    List<Gate.Actor> by = bound(gm, name);
                    check(by.size() == 1 && guest.equals(by.getFirst().person()) && by.getFirst().drop().equals(Set.of("command")), "the guest's, with that mind's limits: " + by);
                    check(!notes(gm, name, from).getLast().getAsJsonObject("event").has(ua.zentix.almighty.stream.Words.AUTHORS), "the record is the server's: " + notes(gm, name, from));
                    try {
                        call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"tick:1\",\"name\":\"wd-emit\",\"limit\":1,\"then\":[{\"script\":\"gm.emit('%s')\"}]}", SAID);
                    } catch (RpcException e) {
                        throw new GameTestAssertException("rule.add: " + e);
                    }
                })
                .thenWaitUntil(() -> check(notes(gm, emits, from).size() == 1, "what the script emitted: " + notes(gm, emits, from)))
                .thenExecute(() -> {
                    check(bound(gm, emits).equals(UNKNOWN), "a script reads what anybody wrote: " + gm.minds().work(emits));
                    cleanUp.run();
                })
                .thenSucceed();
    }

    private static void said(GmServer gm, Caller by, String to) {
        try {
            call(gm, by, "say", "{\"deliveries\":[{\"to\":\"%s\",\"text\":\"%s\"}]}", to, SAID);
        } catch (RpcException e) {
            throw new GameTestAssertException("say: " + e);
        }
    }

    /**
     * A guard stays in force under load: past its budget it says so and goes on, reading its files (here one as long as one
     * can be) once a second. The log says what a fire costs.
     */
    @GameTest(template = "floor", batch = "gm_words_guard", timeoutTicks = 200)
    public static void aGuardHoldsUnderLoad(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String file = "games/wd/guard.json", big = "{\\\"on\\\":%s,\\\"pad\\\":\\\"" + "x".repeat(ua.zentix.almighty.documents.FileTree.MAX_BYTES - 40) + "\\\"}";
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        ServerPlayer p = player(h, "wd-flood", UUID.randomUUID());
        long from = gm.streams().last();
        try {
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"" + big + "\"}", file, "true");
            String place = String.format(java.util.Locale.ROOT, "\"when\":{\"pos.0\":%d,\"pos.2\":%d", at.getX(), at.getZ());
            call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"%s\",\"name\":\"wd-plain\",%s},\"then\":[\"cancel\"]}", Gt.BREAK_EVENT, place);
            cost(h, at, p, "without files");
            remove(gm, "wd-plain");
            call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"%s\",\"name\":\"wd-guard\",\"budget_ms\":0.1,\"files\":{\"g\":\"%s\"},%s,\"files.g.on\":true},\"then\":[\"cancel\"]}",
                    Gt.BREAK_EVENT, file, place);
            cost(h, at, p, "with a file of the longest kind");
            check(gm.streams().stream("system", from).stream().anyMatch(e -> e.get("type").getAsString().equals("rule.slow") && e.toString().contains("wd-guard")),
                    "past its budget it says so: " + gm.streams().stream("system", from));
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"on\\\":false}\"}", file);
            check(!Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), p), "past its budget it reads no more this second");
        } finally {
            remove(gm, "wd-plain", "wd-guard");
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"purge\",\"path\":\"%s\"}", file);
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /**
     * A mind keeps what is its own whoever's words woke it (#987): an agent's own note, a rule that read the world, a
     * stranger's words. It ends its rules and areas, writes down where the work stands and looks at the player it works for;
     * what acts on others or on the world, and others' work, stays bound by those words.
     */
    @GameTest(template = "floor", batch = "gm_words_own", timeoutTicks = 200)
    public static void whateverWokeItAMindKeepsItsOwn(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String name = "wd-own", other = "wd-stranger", file = "games/wd/state.md";
        Caller mind = GM.withMind(name);
        ServerPlayer host = player(h, "wd-host", UUID.randomUUID()), stranger = player(h, "wd-else", UUID.randomUUID()), third = player(h, "wd-third", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        long from = gm.streams().last();
        Policy before = gm.policies().current();
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + host.getUUID() + "\"]"));
        ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
        Runnable cleanUp = () -> {
            gm.policies().set(before);
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            remove(gm, "wd-theirs", "wd-watch", "wd-round-0", "wd-round-1", "wd-round-2");
            close(gm, name);
            close(gm, other);
            for (ServerPlayer p : List.of(host, stranger, third)) h.getLevel().getServer().getPlayerList().remove(p);
            try {
                call(gm, Caller.INTERNAL, "file", "{\"action\":\"purge\",\"path\":\"%s\"}", file);
            } catch (RpcException e) {
                throw new GameTestAssertException("purge: " + e);
            }
        };
        gm.minds().open(new Minds.Opening(name, "agent:gm", host.getUUID(), "wd-host", null, List.of(), Set.of(), "A host's.", null, null, 0, 0, false, 60, null));
        gm.minds().open(new Minds.Opening(other, "agent:gm", stranger.getUUID(), "wd-else", null, List.of(), Set.of(), "A stranger's.", null, null, 0, 0, false, 60, null));
        long[] areas = new long[3];
        for (int i = 0; i < areas.length; i++) {
            call(gm, mind, "rule.add", "{\"on\":\"game/never\",\"name\":\"wd-round-%s\",\"then\":[{\"deliver\":\"mind/%s\"}]}", i, name);
            areas[i] = call(gm, mind, "area.prepare", "{\"from\":[%s,%s],\"to\":[%s,%s]}", at.getX(), at.getZ(), at.getX(), at.getZ()).getAsJsonObject().get("id").getAsLong();
        }
        call(gm, mind, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"round 1\"}", file);
        call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"game/never\",\"name\":\"wd-theirs\",\"then\":[{\"deliver\":\"mind/%s\"}]}", other);
        h.startSequence()
                .thenExecute(() -> {
                    said(gm, GM, "mind/" + name);
                    keepsItsOwn(gm, mind, name, file, "wd-round-0", areas[0], "agent gm on its own");
                    try {
                        call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"game/emit\",\"name\":\"wd-watch\",\"then\":[{\"deliver\":\"mind/%s\"}]}", name);
                        call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"tick:1\",\"name\":\"wd-emit\",\"limit\":1,\"then\":[{\"script\":\"gm.emit('%s')\"}]}", SAID);
                    } catch (RpcException e) {
                        throw new GameTestAssertException("rule.add: " + e);
                    }
                    rested(gm, name);
                })
                .thenWaitUntil(() -> check(notes(gm, name, from).size() == 2, "the rule's note: " + notes(gm, name, from)))
                .thenExecute(() -> {
                    keepsItsOwn(gm, mind, name, file, "wd-round-1", areas[1], "somebody unknown");
                    rested(gm, name);
                    said(gm, GM.withMind(other), "mind/" + name);
                    keepsItsOwn(gm, mind, name, file, "wd-round-2", areas[2], "wd-else");
                    cleanUp.run();
                })
                .thenSucceed();
    }

    /** The host has handed over all there was and the mind is at rest: the next note starts new work. */
    private static void rested(GmServer gm, String mind) {
        try {
            for (JsonObject n : notes(gm, mind, 0)) call(gm, GM, "host.ack", "{\"mind\":\"%s\",\"delivery\":\"d%s\"}", mind, n.get("seq").getAsLong());
            call(gm, GM, "host.report", "{\"mind\":\"%s\",\"tasks\":[],\"busy\":false}", mind);
        } catch (RpcException e) {
            throw new GameTestAssertException("rest: " + e);
        }
    }

    private static void keepsItsOwn(GmServer gm, Caller mind, String name, String file, String rule, long area, String whose) {
        polled(gm);
        String work = whose + ": " + gm.minds().work(name);
        String engine = refused(gm, mind, "script", "{\"code\":\"1\"}");
        check(engine.contains("words of") && engine.contains("the mind works for wd-host (owner); " + whose + " lacks it"), work + ": whose words and who lacks it: " + engine);
        refused(gm, mind, "rule.add", "{\"on\":\"game/never\",\"name\":\"wd-more\",\"then\":[{\"deliver\":\"mind/" + name + "\"}]}");
        refused(gm, mind, "player", "{\"player\":\"wd-third\"}");
        String theirs = refused(gm, mind, "rule.remove", "{\"name\":\"wd-theirs\"}");
        check(theirs.contains("almighty.rules"), work + ": another's rule needs the right: " + theirs);
        check(gm.rules().describe(c -> true, false).toString().contains("wd-theirs"), work + ": it stands");
        try {
            JsonElement seen = call(gm, mind, "player", "{\"player\":\"wd-host\"}");
            check(seen.toString().contains("wd-host"), work + ": its own player: " + seen);
            call(gm, mind, "rule.remove", "{\"name\":\"%s\"}", rule);
            call(gm, mind, "area.release", "{\"id\":%s}", area);
            call(gm, mind, "file", "{\"action\":\"append\",\"path\":\"%s\",\"text\":\"stopped\",\"for\":\"wd-host\"}", file);
        } catch (RpcException e) {
            throw new GameTestAssertException(work + ": its own: " + e.getMessage());
        }
        check(!gm.rules().describe(c -> true, false).toString().contains(rule), work + ": its rule ended");
    }

    private static String refused(GmServer gm, Caller by, String method, String json) {
        try {
            try {
                call(gm, by, method, json);
            } catch (java.util.concurrent.CompletionException onTheServerThread) {
                if (onTheServerThread.getCause() instanceof RpcException e) throw e;
                throw onTheServerThread;
            }
        } catch (RpcException e) {
            check(e.status() == 403 && e.code().equals("policy"), method + ": " + e.code() + " " + e.getMessage());
            return e.getMessage();
        }
        throw new GameTestAssertException(method + " " + json + " went through, bound by " + gm.minds().work(by.mind()));
    }

    /**
     * With an unknown author's words and no right at all (a guest's floor), whose the target is decides alone, for each way to
     * end something: a mind's own job, bot, area and helper end; another mind's stand, and so does the mind itself, whose
     * inbox holds other people's lines.
     */
    @GameTest(template = "floor", batch = "gm_words_ends", timeoutTicks = 200, skyAccess = true)
    public static void unknownWordsEndOnlyTheMindsOwn(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        String[] minds = {"wd-mine", "wd-theirs-too"};
        ServerPlayer host = player(h, "wd-host", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        Policy before = gm.policies().current();
        String policy = "preset = \"friends\"\nidentity = \"proxy\"\nowners = [\"" + host.getUUID() + "\"]\n[agents.gm]\nceiling = \"owner\"\nfloor = \"guest\"";
        try {
            gm.policies().set(Policy.parse(policy));
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            // For each mind, on its owner's own turn: a job that waits for its chunks, a bot, an area and a helper.
            String[][] ends = new String[2][];
            for (int i = 0; i < 2; i++) {
                gm.minds().open(new Minds.Opening(minds[i], "agent:gm", host.getUUID(), "wd-host", null, List.of(), Set.of(), "A host's.", null, null, 0, 0, false, 60, null));
                Caller by = GM.withMind(minds[i]);
                int x = at.getX() + 4000 + 400 * i;
                gm.dispatch().invoke(by, "area.prepare", params("{\"from\":[%s,0],\"to\":[%s,0],\"wait\":5}", x, x));
                long job = gm.jobs().describe().asList().stream().mapToLong(j -> j.getAsJsonObject().get("id").getAsLong()).max().orElseThrow();
                long area = call(gm, by, "area.prepare", "{\"from\":[%s,%s],\"to\":[%s,%s]}", at.getX(), at.getZ(), at.getX(), at.getZ()).getAsJsonObject().get("id").getAsLong();
                call(gm, by, "bot.spawn", "{\"name\":\"WdBot%s\",\"pos\":[%s,%s,%s]}", i, at.getX() + 2 * i, at.getY(), at.getZ());
                call(gm, by, "mind.open", "{\"name\":\"wd-helper-%s\",\"brief\":\"Helps.\"}", i);
                ends[i] = new String[] {"cancel", "{\"id\":" + job + "}", "bot.remove", "{\"name\":\"WdBot" + i + "\"}", "area.release", "{\"id\":" + area + "}",
                        "mind.close", "{\"name\":\"wd-helper-" + i + "\"}"};
            }
            Caller mine = GM.withMind(minds[0]);
            JsonObject note = new JsonObject();
            note.addProperty("text", SAID);
            gm.minds().note(minds[0], ua.zentix.almighty.stream.Streams.Source.SERVER, note, UNKNOWN);
            check(bound(gm, minds[0]).equals(UNKNOWN), "woken by an unknown author: " + gm.minds().work(minds[0]));
            for (int i = 0; i < ends[1].length; i += 2) refused(gm, mine, ends[1][i], ends[1][i + 1]);
            check(gm.minds().isLive("wd-helper-1") && gm.bots().get("WdBot1") != null, "the other mind's work stands");
            refused(gm, mine, "mind.close", "{\"name\":\"" + minds[0] + "\"}");
            check(gm.minds().isLive(minds[0]), "it does not end itself");
            for (int i = 0; i < ends[0].length; i += 2) call(gm, mine, ends[0][i], ends[0][i + 1]);
            check(!gm.minds().isLive("wd-helper-0"), "its helper ended");
        } finally {
            gm.policies().set(before);
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            for (String m : new String[] {"wd-helper-0", "wd-helper-1", minds[0], minds[1]}) close(gm, m);
            h.getLevel().getServer().getPlayerList().remove(host);
        }
        h.succeed();
    }

    /** Two thousand tries in this tick, each stopped. */
    private static void cost(GameTestHelper h, BlockPos at, ServerPlayer p, String what) {
        int n = 2000;
        for (int round = 0; round < 3; round++) {
            long t = System.nanoTime();
            for (int i = 0; i < n; i++) check(!Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), p), what + ": try " + i + " got through");
            com.mojang.logging.LogUtils.getLogger().info("a guard {}: {} us an event", what, (System.nanoTime() - t) / 1000 / n);
        }
    }

    /** What a rule read is kept while those files stand, whatever else is written, and a change of one of them holds from the next event on. */
    @GameTest(template = "floor", batch = "gm_words_files", timeoutTicks = 100)
    public static void aRuleReadsAgainWhatChanged(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        ServerPlayer p = player(h, "wd-files", UUID.randomUUID());
        String file = "games/wd/kept.json", other = "games/wd/other.md";
        java.util.function.BooleanSupplier stopped = () -> !Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), p);
        try {
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"on\\\":true}\"}", file);
            call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"%s\",\"name\":\"wd-files\",\"budget_ms\":1000,\"files\":{\"g\":\"%s\"},\"when\":{\"files.g.on\":true},\"then\":[\"cancel\"]}", Gt.BREAK_EVENT, file);
            check(stopped.getAsBoolean(), "it guards");
            java.nio.file.Files.writeString(gm.fileTree().dir().resolve(file), "{\"on\":false}");
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"x\"}", other);
            check(stopped.getAsBoolean(), "another file's change costs it no read");
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"on\\\":0}\"}", file);
            check(!stopped.getAsBoolean(), "its own does, at once");
        } finally {
            remove(gm, "wd-files");
            for (String f : new String[] {file, other}) call(gm, Caller.INTERNAL, "file", "{\"action\":\"purge\",\"path\":\"%s\"}", f);
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /** Errors do not turn a guard off either: it still stops what it can read. */
    @GameTest(template = "floor", batch = "gm_words_guard_errors", timeoutTicks = 100)
    public static void aGuardOutlivesItsErrors(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        ServerPlayer p = player(h, "wd-errors", UUID.randomUUID());
        String file = "games/wd/off.json";
        try {
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"not json\"}", file);
            call(gm, Caller.INTERNAL, "rule.add", "{\"on\":\"%s\",\"name\":\"wd-errors\",\"files\":{\"g\":\"%s\"},\"when\":{\"files.g.on\":true},\"then\":[\"cancel\"]}", Gt.BREAK_EVENT, file);
            for (int i = 0; i < 3 * ua.zentix.almighty.rules.Rules.ERRORS_OFF; i++) Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), p);
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"write\",\"path\":\"%s\",\"text\":\"{\\\"on\\\":true}\"}", file);
            check(!Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), p), "it still guards");
        } finally {
            remove(gm, "wd-errors");
            call(gm, Caller.INTERNAL, "file", "{\"action\":\"purge\",\"path\":\"%s\"}", file);
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }
}
