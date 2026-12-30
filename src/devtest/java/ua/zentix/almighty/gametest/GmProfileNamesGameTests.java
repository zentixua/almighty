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
    private static final int LONG = 60_000;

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
        return CompletableFuture.supplyAsync(() -> {
            try {
                return gm.dispatch().invoke(Caller.INTERNAL, method, params(params));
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

    /** A rule's command (any on the server thread) cannot wait: it runs as a job once its name is known, or fails saying why; a known name runs at once. */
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
                String ticket = GmConfirmGameTests.ticket(h, gm, guests.get(asked.size()), "let my friend in");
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
