package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.GameProfileRepository;
import com.mojang.authlib.ProfileLookupCallback;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.Services;
import net.minecraft.server.players.GameProfileCache;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Reflect;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.inRealTime;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.policy.Confirmations.State.ASKED_AGAIN;
import static ua.zentix.almighty.policy.Confirmations.State.DONE;
import static ua.zentix.almighty.policy.Confirmations.State.FAILED;

/**
 * Player names in commands are looked up off the tick ({@code act/ProfileNames}). The test server has no name cache of a real
 * server's kind, so each test gives it vanilla's own over a stand-in for Mojang ({@link Mojang}), which says on which
 * thread it was asked.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmProfileNamesGameTests {
    private GmProfileNamesGameTests() {}

    /** At least that many milliseconds (a GameTest tick waits one: {@code inRealTime}). */
    private static final int LONG = 20_000;

    /** Knows every name that starts with {@code known}, answers slowly, and remembers who asked. */
    private static final class Mojang implements GameProfileRepository, AutoCloseable {
        final List<String> asked = Collections.synchronizedList(new ArrayList<>());
        final List<String> onTheTick = Collections.synchronizedList(new ArrayList<>());
        private final MinecraftServer server;
        private final Services before;

        Mojang(GameTestHelper h, boolean online) {
            server = h.getLevel().getServer();
            try {
                before = (Services) Reflect.field(MinecraftServer.class, "services").get(server);
                java.io.File file = java.io.File.createTempFile("usercache", ".json");
                file.deleteOnExit();
                GameProfileCache cache = new GameProfileCache(this, file);
                //? if >=26.1 {
                /*cache.resolveOfflineUsers(!online);
                put(new Services(before.sessionService(), before.servicesKeySet(), this, cache, before.profileResolver()));
                *///?} else {
                GameProfileCache.setUsesAuthentication(online);
                put(new Services(before.sessionService(), before.servicesKeySet(), this, cache));
                //?}
            } catch (java.io.IOException | IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        private void put(Services services) throws IllegalAccessException {
            Reflect.field(MinecraftServer.class, "services").set(server, services);
        }

        /** Nobody gets an answer until it is let go. */
        final java.util.concurrent.CountDownLatch answers = new java.util.concurrent.CountDownLatch(1);
        volatile boolean silent;

        private UUID ask(String name) {
            asked.add(name);
            if (server.isSameThread()) onTheTick.add(name);
            try {
                if (silent) answers.await();
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return name.toLowerCase(Locale.ROOT).startsWith("known") ? id(name) : null;
        }

        @Override
        public void findProfilesByNames(String[] names, ProfileLookupCallback callback) {
            for (String n : names) {
                UUID id = ask(n);
                //? if >=26.1 {
                /*if (id != null) callback.onProfileLookupSucceeded(n, id);
                *///?} else {
                if (id != null) callback.onProfileLookupSucceeded(new GameProfile(id, n));
                //?}
                else callback.onProfileLookupFailed(n, new IllegalStateException("nobody"));
            }
        }

        //? if >=26.3 {
        /*@Override
        public java.util.Optional<com.mojang.authlib.services.response.NameAndId> findProfileByName(String name) {
            return java.util.Optional.ofNullable(ask(name)).map(id -> new com.mojang.authlib.services.response.NameAndId(id, name));
        }
        *///?} elif >=26.1 {
        /*@Override
        public java.util.Optional<com.mojang.authlib.yggdrasil.response.NameAndId> findProfileByName(String name) {
            return java.util.Optional.ofNullable(ask(name)).map(id -> new com.mojang.authlib.yggdrasil.response.NameAndId(id, name));
        }
        *///?}

        void neverOnTheTick() {
            check(onTheTick.isEmpty(), "Mojang was asked on the server thread: " + onTheTick);
        }

        @Override
        public void close() {
            answers.countDown();
            try {
                put(before);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            server.getPlayerList().getWhiteList().getEntries().clear();
        }
    }

    private static final Caller AGENT = new Caller(ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm"), "test");

    //? if >=26.1 {
    /*private static net.minecraft.server.players.NameAndId profile(String name) {
        return new net.minecraft.server.players.NameAndId(id(name), name);
    }
    *///?} else {
    private static GameProfile profile(String name) {
        return new GameProfile(id(name), name);
    }
    //?}

    private static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.toLowerCase(Locale.ROOT).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static List<String> whitelisted(GameTestHelper h) {
        return List.of(h.getLevel().getServer().getPlayerList().getWhiteListNames());
    }

    /** A call as the bridge or a script makes it: from a thread of its own. */
    private static CompletableFuture<JsonElement> offThread(GmServer gm, String method, String params) {
        return offThread(gm, Caller.INTERNAL, method, params);
    }

    private static CompletableFuture<JsonElement> offThread(GmServer gm, Caller caller, String method, String params) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return gm.dispatch().invoke(caller, method, params(params));
            } catch (RpcException e) {
                throw new CompletionException(e);
            }
        }).thenCompose(f -> f);
    }

    /** Runs {@code then} once {@code done} holds; the stand-in goes when the test ends, however it ends. */
    private static void when(GameTestHelper h, Mojang mojang, java.util.function.BooleanSupplier done, Runnable then) {
        h.runAtTickTime(LONG - 1, mojang::close);
        // Checked once: the stand-in is gone after that, and a retry in the next tick would report something else.
        RuntimeException[] failed = {null};
        h.succeedWhen(() -> {
            if (failed[0] != null) throw failed[0];
            inRealTime(done.getAsBoolean(), "waiting for the names");
            try {
                then.run();
                mojang.neverOnTheTick();
            } catch (RuntimeException e) {
                failed[0] = e;
                throw e;
            } finally {
                mojang.close();
            }
        });
    }

    /** A call's lines run in order with their names known, behind execute and in a function too, and Mojang is never asked on the tick. */
    @GameTest(template = "floor", batch = "gm_names_call", timeoutTicks = LONG)
    public static void aCallsNamesAreLookedUpOffTheTick(GameTestHelper h) {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, true);
        var command = offThread(gm, "command", "{\"commands\": [\"whitelist add known_a\", \"execute as @e[limit=1] run whitelist add known_b\", \"whitelist list\"]}");
        var function = offThread(gm, "function", "{\"lines\": [\"# friends\", \"$whitelist add $(who)\"], \"args\": {\"who\": \"known_c\"}}");
        when(h, mojang, () -> command.isDone() && function.isDone(), () -> {
            JsonArray lines = command.join().getAsJsonArray();
            check(lines.get(0).getAsJsonObject().get("ok").getAsBoolean() && lines.get(2).toString().contains("known_a"), "each line in its turn: " + lines);
            check(function.join().getAsJsonObject().get("ok").getAsBoolean(), "the function ran: " + function.join());
            check(whitelisted(h).containsAll(List.of("known_a", "known_c")), "whitelisted: " + whitelisted(h));
            check(mojang.asked.stream().filter("known_a"::equals).count() == 1, "one question a name: " + mojang.asked);
        });
    }

    /** A name nobody has: the call says so and nothing of it ran. */
    @GameTest(template = "floor", batch = "gm_names_nobody", timeoutTicks = LONG)
    public static void aNameNobodyHasRunsNothing(GameTestHelper h) {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, true);
        var command = offThread(gm, "command", "{\"commands\": [\"whitelist add known_a\", \"whitelist add nobody_a\"]}");
        when(h, mojang, command::isDone, () -> {
            Throwable why = command.handle((v, e) -> e).join();
            while (why instanceof CompletionException) why = why.getCause();
            check(why instanceof RpcException r && r.status() == 404 && r.getMessage().contains("nobody_a") && !r.getMessage().contains("known_a"), "said: " + why);
            check(whitelisted(h).isEmpty(), "nothing ran: " + whitelisted(h));
        });
    }

    /** Known by the argument's type, not by a list of commands: every vanilla command that takes a player's name waits for it. */
    @GameTest(template = "floor", batch = "gm_names_every", timeoutTicks = LONG)
    public static void everyCommandWithANameWaits(GameTestHelper h) {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, true);
        List<String> verbs = List.of("whitelist add", "whitelist remove", "op", "deop", "ban", "pardon", "execute as @a run whitelist add");
        var calls = verbs.stream().map(v -> offThread(gm, "command", "{\"commands\": [\"" + v + " nobody_" + verbs.indexOf(v) + "\"]}")).toList();
        when(h, mojang, () -> calls.stream().allMatch(CompletableFuture::isDone), () -> {
            for (int i = 0; i < verbs.size(); i++) {
                check(calls.get(i).isCompletedExceptionally() && mojang.asked.contains("nobody_" + i), "/" + verbs.get(i) + " asked first: " + mojang.asked);
            }
        });
    }

    /** On an offline-mode server a name Mojang does not know is a player of the server's own, as vanilla has it. */
    @GameTest(template = "floor", batch = "gm_names_offline", timeoutTicks = LONG)
    public static void anOfflineServerKnowsEveryName(GameTestHelper h) {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, false);
        var command = offThread(gm, "command", "{\"commands\": [\"whitelist add nobody_b\"]}");
        when(h, mojang, command::isDone, () -> {
            check(command.join().getAsJsonArray().get(0).getAsJsonObject().get("ok").getAsBoolean(), "ran: " + command.join());
            check(whitelisted(h).equals(List.of("nobody_b")), "whitelisted: " + whitelisted(h));
        });
    }

    /** A script's line on the server thread cannot wait: it runs as a job once its name is known, or fails saying why; a known name runs at once. */
    @GameTest(template = "floor", batch = "gm_names_rule", timeoutTicks = LONG)
    public static void aRulesCommandRunsOnceItsNameIsKnown(GameTestHelper h) {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, true);
        JsonObject add = rule(h, "whitelist add known_d"), nobody = rule(h, "whitelist add nobody_d");
        check(whitelisted(h).isEmpty() && add.has("job") && nobody.has("job"), "both wait: " + add + nobody);
        var added = gm.jobs().get(add.get("job").getAsLong());
        var failed = gm.jobs().get(nobody.get("job").getAsLong());
        when(h, mojang, () -> added.state().finished() && failed.state().finished(), () -> {
            check(added.describe().getAsJsonObject("result").get("ok").getAsBoolean() && whitelisted(h).equals(List.of("known_d")), "it ran: " + added.describe());
            check(failed.state().id().equals("failed") && failed.describe().get("error").getAsString().contains("nobody_d"), "and says why not: " + failed.describe());
            JsonObject again = rule(h, "whitelist remove known_d");
            check(!again.has("job") && again.get("ok").getAsBoolean() && whitelisted(h).isEmpty(), "a known name runs at once: " + again);
        });
    }

    private static JsonObject rule(GameTestHelper h, String command) {
        return CommandRunner.runAs(h.getLevel().getServer(), h.getLevel(), Vec3.ZERO, List.of(command), CommandRunner.As.GM).get(0).getAsJsonObject();
    }

    /**
     * A call the owner allowed waits for its name like any other, on the server thread too, and is still the call they
     * allowed, for the player who asked ({@code @s}): it runs, or the question ends as failed when nobody has the name (never "done").
     */
    @GameTest(template = "floor", batch = "gm_names_allowed", timeoutTicks = LONG)
    public static void anAllowedCallWaitsForItsName(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var before = gm.policies().current();
        // Names the server knows when the question is put and no longer when it is answered.
        Mojang asking = new Mojang(h, true);
        ua.zentix.almighty.platform.Mc.profileCache(gm.server()).add(profile("known_f"));
        ua.zentix.almighty.platform.Mc.profileCache(gm.server()).add(profile("gone_f"));
        var admin = GmGameTests.player(h, "names-admin", UUID.randomUUID());
        // One each: a player asks the admins one thing at a time.
        var guests = List.of(GmGameTests.player(h, "names-guest", UUID.randomUUID()), GmGameTests.player(h, "names-guest2", UUID.randomUUID()));
        List<ua.zentix.almighty.policy.Confirmations.Pending> asked = new ArrayList<>();
        Mojang answering;
        try {
            gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"public\"\nidentity = \"proxy\"\nowners = [\""
                    + admin.getUUID() + "\"]\n[safety]\nask_admin = [\"server.admin\"]"));
            Gt.op(gm.server(), admin.getGameProfile(), 3);
            ua.zentix.almighty.policy.Nodes.refresh(gm.server());
            for (String name : List.of("known_f", "gone_f")) {
                String ticket = GmDecideGameTests.ticket(h, gm, guests.get(asked.size()), "let my friend in");
                try {
                    gm.dispatch().invoke(AGENT, "command", params("{\"commands\": [\"whitelist add " + name + "\", \"tag @s add gm_names_asker\"], \"for\": \"" + ticket + "\"}")).join();
                    throw new GameTestAssertException("a guest changed the whitelist");
                } catch (CompletionException e) {
                    check(e.getCause() instanceof RpcException r && r.status() == 202, "waits for an admin: " + e.getCause());
                    asked.add(gm.decisions().confirmations().get(((RpcException) e.getCause()).details().get("id").getAsString()));
                }
            }
            asking.close();
            answering = new Mojang(h, true);
            for (var p : asked) gm.decisions().decide(p.nonce(), admin, true);
        } catch (Exception | Error e) {
            asking.close();
            allowedEnds(h, gm, before, admin, guests);
            throw e;
        }
        h.runAtTickTime(LONG - 1, () -> allowedEnds(h, gm, before, admin, guests));
        when(h, answering, () -> asked.stream().allMatch(p -> p.state() == DONE || p.state() == FAILED || p.state() == ASKED_AGAIN), () -> {
            try {
                check(asked.get(0).state() == DONE && whitelisted(h).equals(List.of("known_f")), "allowed and done: " + asked.get(0).describe());
                check(ua.zentix.almighty.platform.Mc.tags(guests.get(0)).contains("gm_names_asker") && !ua.zentix.almighty.platform.Mc.tags(admin).contains("gm_names_asker"), "as the player who asked");
                check(asked.get(1).state() == FAILED && asked.get(1).describe().toString().contains("gone_f"), "nobody has it: " + asked.get(1).describe());
            } finally {
                allowedEnds(h, gm, before, admin, guests);
            }
        });
    }

    /**
     * A long call (parsed off the server thread) an admin allowed waits for its name; the admin stops being one meanwhile: it is
     * decided anew by the rights they have then, so nothing of it runs, and nobody is asked a second time.
     */
    @GameTest(template = "floor", batch = "gm_names_allowed_lost", timeoutTicks = LONG)
    public static void aLongAllowedCallIsDecidedByTheRightsOfThen(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var before = gm.policies().current();
        Mojang asking = new Mojang(h, true);
        ua.zentix.almighty.platform.Mc.profileCache(gm.server()).add(profile("known_x"));
        var admin = GmGameTests.player(h, "names-admin2", UUID.randomUUID());
        var guest = GmGameTests.player(h, "names-guest3", UUID.randomUUID());
        ua.zentix.almighty.policy.Confirmations.Pending p = null;
        gm.decisions().confirmations().forgetHourForTests();
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"public\"\nidentity = \"proxy\"\nowners = [\"" + UUID.randomUUID() + "\"]\n[safety]\nask_admin = [\"server.admin\"]"));
        Gt.op(gm.server(), admin.getGameProfile(), 3);
        ua.zentix.almighty.policy.Nodes.refresh(gm.server());
        String ticket = GmDecideGameTests.ticket(h, gm, guest, "let my friend in");
        try {
            gm.dispatch().invoke(AGENT, "command", params("{\"commands\": [\"tag @s add gm_names_lost\", \"whitelist add known_x\", \"say " + "a long line ".repeat(100) + "\"], \"for\": \"" + ticket + "\"}")).join();
        } catch (CompletionException e) {
            p = gm.decisions().confirmations().get(((RpcException) e.getCause()).details().get("id").getAsString());
        }
        asking.close();
        check(p != null && p.pages > 1, "asked: " + p);
        var asked = p;
        Mojang answering = new Mojang(h, true);
        answering.silent = true;
        int waiting = gm.decisions().confirmations().waiting().size();
        gm.decisions().decide(p.nonce(), admin, true);
        Runnable end = () -> allowedEnds(h, gm, before, admin, List.of(guest));
        h.runAtTickTime(LONG - 1, end);
        boolean[] taken = {false};
        when(h, answering, () -> {
            if (!taken[0] && answering.asked.size() == 1) {
                taken[0] = true;
                Gt.deop(gm.server(), admin.getGameProfile());
                ua.zentix.almighty.policy.Nodes.refresh(gm.server());
                answering.answers.countDown();
            }
            return asked.state() == DONE || asked.state() == FAILED || asked.state() == ASKED_AGAIN;
        }, () -> {
            String said = asked.describe().toString();
            int now = gm.decisions().confirmations().waiting().size();
            boolean tagged = ua.zentix.almighty.platform.Mc.tags(guest).contains("gm_names_lost");
            end.run();
            check(taken[0] && asked.state() == FAILED, "refused: " + said);
            check(whitelisted(h).isEmpty() && !tagged, "nothing ran: " + whitelisted(h) + said);
            check(now == waiting - 1, "no second question: " + waiting + " " + now);
        });
    }

    private static void allowedEnds(GameTestHelper h, GmServer gm, ua.zentix.almighty.policy.Policy before,
                                    net.minecraft.server.level.ServerPlayer admin, List<net.minecraft.server.level.ServerPlayer> guests) {
        Gt.deop(gm.server(), admin.getGameProfile());
        GmGameTests.restoreProfile(h, gm);
        gm.policies().set(before);
        gm.server().getPlayerList().remove(admin);
        guests.forEach(gm.server().getPlayerList()::remove);
    }

    /** The owner's pause while a call waits for its name: the call does not run once the name is known. */
    @GameTest(template = "floor", batch = "gm_names_pause", timeoutTicks = LONG)
    public static void aPauseStopsACallThatWaits(GameTestHelper h) {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, true);
        mojang.silent = true;
        CompletableFuture<JsonElement> command;
        try {
            command = gm.dispatch().invoke(AGENT, "command", params("{\"commands\": [\"whitelist add known_g\"]}"));
        } catch (RpcException e) {
            mojang.close();
            throw new GameTestAssertException("refused at once: " + e);
        }
        gm.pause().pause(AGENT.name());
        mojang.answers.countDown();
        h.runAtTickTime(LONG - 1, () -> gm.pause().resume(AGENT.name()));
        when(h, mojang, command::isDone, () -> {
            gm.pause().resume(AGENT.name());
            Throwable why = command.handle((v, e) -> e).join();
            while (why instanceof CompletionException) why = why.getCause();
            check(why instanceof RpcException r && r.status() == 423, "paused: " + why);
        });
    }

    /**
     * A rule that stops an act and puts a command in its place says what it did once the command ran, not while its name is
     * looked up: with a name nobody has it is a stop like any other, and what the rule says after its command is not said.
     */
    @GameTest(template = "floor", batch = "gm_names_instead", timeoutTicks = LONG)
    public static void aRuleSaysWhatItDidOnceItDid(GameTestHelper h) {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, true);
        mojang.silent = true;
        List<String> heard = new ArrayList<>();
        var p = GmGameTests.player(h, "names-breaker", UUID.randomUUID(), c -> {
            String line = GmConfirmGameTests.fallbacks(c);
            // Not the server's notice at the join.
            if (line.contains("names-") || line.contains("let in")) heard.add(line);
        });
        List<String> rules = List.of("names-lets-in", "names-nobody"), names = List.of("known_h", "nobody_h");
        Runnable end = () -> {
            for (String r : rules) removeRule(gm, r);
            gm.server().getPlayerList().remove(p);
        };
        try {
            for (int i = 0; i < 2; i++) {
                // The second fires once and is over by its limit while it waits.
                gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"on\": \"" + Gt.BREAK_EVENT + "\", \"name\": \"" + rules.get(i) + "\", \"limit\": 1, \"then\": [{\"command\": \"whitelist add "
                        + names.get(i) + "\"}, \"cancel\", {\"say\": [{\"to\": \"to/names-breaker\", \"text\": \"let in " + names.get(i) + "\"}]}]}")).join();
                check(!Gt.breaks(h.getLevel(), h.absolutePos(new net.minecraft.core.BlockPos(3, 2, 3)), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), p), "stopped at once");
            }
            check(heard.isEmpty(), "nothing is said before it is known: " + heard);
        } catch (RpcException | RuntimeException e) {
            end.run();
            mojang.close();
            throw new GameTestAssertException(e.getMessage());
        }
        h.runAtTickTime(LONG - 1, end);
        mojang.answers.countDown();
        when(h, mojang, () -> heard.stream().filter(l -> l.contains("names-lets-in") || l.contains("names-nobody")).count() == 2, () -> {
            end.run();
            check(heard.stream().anyMatch(l -> l.startsWith("Instead of that, the rule names-lets-in ran")), "it ran: " + heard);
            check(heard.stream().anyMatch(l -> l.startsWith("A rule stopped that: names-nobody")), "it did not: " + heard);
            check(heard.stream().anyMatch(l -> l.contains("let in known_h")), "said: " + heard);
            check(whitelisted(h).equals(List.of("known_h")), "whitelisted: " + whitelisted(h));
        });
    }

    private static void removeRule(GmServer gm, String name) {
        try {
            gm.dispatch().invoke(Caller.INTERNAL, "rule.remove", params("{\"name\": \"" + name + "\"}")).join();
        } catch (RpcException | CompletionException e) {
            // Its limit removed it.
        }
    }

    /** A script of a rule whose command waits for a name still runs within its event, which it may stop. */
    @GameTest(template = "floor", batch = "gm_names_script", timeoutTicks = LONG)
    public static void aRulesScriptStaysInItsEvent(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, true);
        var p = GmGameTests.player(h, "names-scripted", UUID.randomUUID());
        Runnable end = () -> {
            removeRule(gm, "names-script");
            gm.server().getPlayerList().remove(p);
        };
        try {
            gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"on\": \"" + Gt.BREAK_EVENT + "\", \"name\": \"names-script\", \"then\": [{\"command\": \"whitelist add known_s\"}, "
                    + "{\"script\": \"event.canceled = true\"}]}")).join();
            check(!Gt.breaks(h.getLevel(), h.absolutePos(new net.minecraft.core.BlockPos(3, 2, 3)), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), p), "the script stopped it");
            check(whitelisted(h).isEmpty(), "the command waits");
        } catch (Exception | Error e) {
            end.run();
            mojang.close();
            throw e;
        }
        h.runAtTickTime(LONG - 1, end);
        when(h, mojang, () -> !whitelisted(h).isEmpty(), () -> {
            end.run();
            check(whitelisted(h).equals(List.of("known_s")), "and ran: " + whitelisted(h));
        });
    }

    /** A claiming rule takes the line at once: only its command waits for the name, and one that then fails is the rule's error. */
    @GameTest(template = "floor", batch = "gm_names_claim", timeoutTicks = LONG)
    public static void aClaimTakesTheLineWhileItsCommandWaits(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, true);
        var p = GmGameTests.player(h, "names-asker", UUID.randomUUID());
        Runnable end = () -> {
            for (String r : List.of("names-first", "names-second")) removeRule(gm, r);
            gm.server().getPlayerList().remove(p);
        };
        long after = gm.streams().last();
        try {
            String[] then = {"[{\"command\": \"whitelist add nobody_c\"}, {\"command\": \"whitelist add known_c\"}, {\"say\": [{\"to\": \"out/names\", \"text\": \"on\"}]}]", "[{\"command\": \"whitelist add known_never\"}]"};
            for (int i = 0; i < 2; i++) {
                gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"on\": \"player/names-asker\", \"claim\": true, \"priority\": " + (90 - i) + ", \"name\": \""
                        + List.of("names-first", "names-second").get(i) + "\", \"then\": " + then[i] + "}")).join();
            }
            JsonObject d = new JsonObject();
            d.addProperty("player", "names-asker");
            d.addProperty("text", "let them in");
            long seq = gm.streams().append("player/names-asker", ua.zentix.almighty.stream.Streams.Source.player("names-asker"), GmServer.typed("line", d.deepCopy()));
            check("names-first".equals(gm.lines().heard(p, d, seq, "none", "command").rule()), "taken by the first");
            check(gm.streams().stream("out/names", after).size() == 1 && whitelisted(h).isEmpty(), "the rest went on, the commands wait");
        } catch (Exception | Error e) {
            end.run();
            mojang.close();
            throw e;
        }
        h.runAtTickTime(LONG - 1, end);
        when(h, mojang, () -> !whitelisted(h).isEmpty() && events(gm, after).contains("rule.error"), () -> {
            end.run();
            check(whitelisted(h).equals(List.of("known_c")), "one name nobody has held up nothing: " + whitelisted(h));
        });
    }

    /** A rule that ended by its limit while its command waits is not held when its creator lost the right: there is nothing to hold. */
    @GameTest(template = "floor", batch = "gm_names_ended", timeoutTicks = LONG)
    public static void anEndedRuleIsNotHeld(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var before = gm.policies().current();
        Mojang mojang = new Mojang(h, true);
        mojang.silent = true;
        var trusted = ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n");
        var not = ua.zentix.almighty.policy.Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"guest\"\nfloor = \"guest\"\n");
        try {
            gm.policies().set(trusted);
            gm.dispatch().invoke(AGENT, "rule.add", params("{\"on\": \"tick:1\", \"limit\": 1, \"name\": \"names-ended\", \"then\": [{\"command\": \"whitelist add known_l\"}]}")).join();
        } catch (Exception | Error e) {
            gm.policies().set(before);
            mojang.close();
            throw e;
        }
        long after = gm.streams().last();
        h.runAtTickTime(LONG - 1, () -> gm.policies().set(before));
        boolean[] taken = {false};
        when(h, mojang, () -> {
            if (!taken[0] && !mojang.asked.isEmpty()) {
                taken[0] = true;
                gm.policies().set(not);
                mojang.answers.countDown();
            }
            return taken[0] && events(gm, after).contains("rule.error");
        }, () -> {
            gm.policies().set(before);
            check(whitelisted(h).isEmpty(), "it did not run: " + whitelisted(h));
            check(!events(gm, after).contains("rule.held") && gm.rules().describe().toString().indexOf("names-ended") < 0, "said as an error, not held: " + events(gm, after));
        });
    }

    private static List<String> events(GmServer gm, long after) {
        List<String> out = new ArrayList<>();
        try {
            for (JsonElement e : gm.streams().read(after, 1000, 0).getAsJsonArray("events")) out.add(e.getAsJsonObject().get("type").getAsString());
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    /** A rule removed while its command waits for a name does not run it. */
    @GameTest(template = "floor", batch = "gm_names_rule_removed", timeoutTicks = LONG)
    public static void aRemovedRuleRunsNothingItWaitedFor(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, true);
        mojang.silent = true;
        try {
            gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"on\": \"tick:1\", \"every\": 72000, \"name\": \"names-removed\", \"then\": [{\"command\": \"whitelist add known_r\"}]}")).join();
        } catch (Exception e) {
            mojang.close();
            throw e;
        }
        h.runAtTickTime(LONG - 1, () -> removeRule(gm, "names-removed"));
        long[] letGo = {0};
        when(h, mojang, () -> {
            if (mojang.asked.isEmpty()) return false;
            if (letGo[0] == 0) {
                removeRule(gm, "names-removed");
                letGo[0] = System.currentTimeMillis();
                mojang.answers.countDown();
            }
            // The answer is there and half a second went by.
            return ua.zentix.almighty.platform.Mc.knowsProfile(gm.server(), "known_r") && System.currentTimeMillis() - letGo[0] > 500;
        }, () -> check(whitelisted(h).isEmpty(), "the rule is gone: " + whitelisted(h)));
    }

    /**
     * A right taken away while a call waits for its name is gone for that call: it is decided once the name is known. Here the
     * owner asks through an app they trust as themself, and takes that trust back.
     */
    @GameTest(template = "floor", batch = "gm_names_rights", timeoutTicks = LONG)
    public static void aRightTakenAwayReachesACallThatWaits(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var before = gm.policies().current();
        var owner = GmGameTests.player(h, "names-owner", UUID.randomUUID());
        String policy = "preset = \"private\"\nidentity = \"proxy\"\nowners = [\"" + owner.getUUID() + "\"]\n[agents.gm]\nceiling = ";
        var trusted = ua.zentix.almighty.policy.Policy.parse(policy + "\"owner\"\n");
        var not = ua.zentix.almighty.policy.Policy.parse(policy + "\"guest\"\n");
        Mojang mojang = new Mojang(h, true);
        mojang.silent = true;
        gm.policies().set(trusted);
        String ticket = GmDecideGameTests.ticket(h, gm, owner, "let my friends in");
        var command = offThread(gm, AGENT, "command", "{\"commands\": [\"whitelist add known_i\"], \"for\": \"" + ticket + "\"}");
        var function = offThread(gm, AGENT, "function", "{\"lines\": [\"whitelist add known_j\"], \"for\": \"" + ticket + "\"}");
        Runnable end = () -> {
            gm.policies().set(before);
            gm.server().getPlayerList().remove(owner);
        };
        h.runAtTickTime(LONG - 1, end);
        boolean[] taken = {false};
        when(h, mojang, () -> {
            if (!taken[0] && mojang.asked.size() == 2) {
                taken[0] = true;
                gm.policies().set(not);
                mojang.answers.countDown();
            }
            return command.isDone() && function.isDone();
        }, () -> {
            end.run();
            check(taken[0], "both waited: " + refusal(command) + refusal(function));
            check(whitelisted(h).isEmpty(), "nothing ran: " + whitelisted(h));
            for (var call : List.of(command, function)) check(refusal(call) instanceof RpcException r && r.status() == 403, "refused: " + refusal(call));
        });
    }

    /** A stop of its scope while a call waits for its name ends it. */
    @GameTest(template = "floor", batch = "gm_names_stop", timeoutTicks = LONG)
    public static void aStopEndsACallThatWaits(GameTestHelper h) {
        GmServer gm = gm(h);
        Mojang mojang = new Mojang(h, true);
        mojang.silent = true;
        // The root of the agent's scopes comes with its first call.
        String scope = gm.scopes().current(AGENT);
        var command = offThread(gm, AGENT, "command", "{\"commands\": [\"whitelist add known_k\"]}");
        boolean[] stopped = {false};
        when(h, mojang, () -> {
            if (!stopped[0] && mojang.asked.size() == 1) {
                stopped[0] = true;
                try {
                    gm.scopes().stop(scope, null, "the test", false);
                } catch (RpcException e) {
                    throw new IllegalStateException(e);
                }
                mojang.answers.countDown();
            }
            return command.isDone();
        }, () -> {
            check(refusal(command) instanceof RpcException r && r.status() == 409 || refusal(command) instanceof RpcException q && q.status() == 423, "ended: " + refusal(command));
            check(whitelisted(h).isEmpty(), "nothing ran: " + whitelisted(h));
        });
    }

    private static Throwable refusal(CompletableFuture<?> call) {
        Throwable why = call.handle((v, e) -> e).join();
        while (why instanceof CompletionException) why = why.getCause();
        return why;
    }

    /** A line for somebody the server never saw is refused from what the server knows: whoever that is, nobody is asked. */
    @GameTest(template = "floor", batch = "gm_names_say")
    public static void aLineForAStrangerAsksNobody(GameTestHelper h) {
        GmServer gm = gm(h);
        try (Mojang mojang = new Mojang(h, true)) {
            try {
                gm.dispatch().invoke(Caller.INTERNAL, "say", params("{\"deliveries\": [{\"to\": \"to/known_e\", \"text\": \"hello\"}]}")).join();
                throw new GameTestAssertException("a line for a stranger went out");
            } catch (CompletionException e) {
                check(e.getCause() instanceof RpcException r && r.status() == 404, "refused: " + e.getCause());
            } catch (RpcException e) {
                check(e.status() == 404, "refused: " + e);
            }
            check(mojang.asked.isEmpty(), "Mojang was asked: " + mojang.asked);
        }
        h.succeed();
    }
}
