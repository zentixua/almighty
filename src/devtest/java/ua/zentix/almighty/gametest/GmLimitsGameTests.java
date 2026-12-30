package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policy;

import java.util.Map;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * Content limits (plan step 7): below owner a build takes block states only and never a command, structure or jigsaw
 * block; give hands the requester plain items, never #almighty:never_give; creative bots need bots.admin.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmLimitsGameTests {
    private GmLimitsGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    /** A refusal (at once, or a future already failed): never joins a call that would need another tick. */
    private static RpcException refused(GmServer gm, String method, JsonObject p) {
        return refused(GM, gm, method, p);
    }

    private static RpcException refused(Caller caller, GmServer gm, String method, JsonObject p) {
        java.util.concurrent.CompletableFuture<?> f;
        try {
            f = gm.dispatch().invoke(caller, method, p);
        } catch (RpcException e) {
            return e;
        }
        if (f.isCompletedExceptionally()) {
            try {
                f.join();
            } catch (java.util.concurrent.CompletionException e) {
                if (e.getCause() instanceof RpcException r) return r;
                throw e;
            }
        }
        throw new GameTestAssertException(method + " was allowed: " + p + (f.isDone() ? " → " + f.join() : " (still running)"));
    }

    private static String set(BlockPos at, String block) {
        return String.format(java.util.Locale.ROOT, "{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"%s\"}],\"wait\":0}",
                at.getX(), at.getY(), at.getZ(), block.replace("\"", "\\\""));
    }

    @GameTest(template = "floor", batch = "gm_limits")
    public static void buildsBelowOwnerTakeStatesOnly(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        try {
            gm.policies().set(Policy.parse("preset = \"friends\""));
            RpcException cb = refused(gm, "build", params(set(at, "minecraft:command_block")));
            check(cb.code().equals("policy"), "command block: " + cb.code() + " " + cb.getMessage());
            check(refused(gm, "build", params(set(at, "minecraft:jigsaw"))).code().equals("policy"), "jigsaw");
            RpcException nbt = refused(gm, "build", params(set(at, "minecraft:oak_sign{front_text:{messages:['\"a\"','\"\"','\"\"','\"\"']}}")));
            check(nbt.getMessage().contains("block data"), "sign with data: " + nbt.getMessage());
            gm.dispatch().invoke(GM, "build", params(set(at, "minecraft:oak_sign[rotation=4]")));
            RpcException palette = refused(gm, "build", params("{\"ops\":[{\"op\":\"layers\",\"origin\":[%d,%d,%d],\"palette\":{\"#\":\"minecraft:repeating_command_block\"},\"layers\":[[\"#\"]]}],\"wait\":0}",
                    at.getX(), at.getY(), at.getZ()));
            check(palette.code().equals("policy"), "a layers palette is checked too: " + palette.getMessage());
            // Owner (private: the floor is owner): anything, as before.
            gm.policies().set(Policy.parse("preset = \"private\""));
            gm.dispatch().invoke(GM, "build", params(set(at.east(), "minecraft:command_block")));
        } finally {
            gm.policies().set(before);
        }
        h.succeed();
    }

    /** An owner's build undone, then a member-level call tries to undo the undo (a redo of the command block): refused. */
    @GameTest(template = "floor", batch = "gm_limits", timeoutTicks = 200)
    public static void noRedoBelowOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        gm.policies().set(Policy.parse("preset = \"private\""));
        // Change ids from the calls' own answers.
        long[] ids = new long[2];
        gm.dispatch().invoke(GM, "build", params(set(at, "minecraft:command_block{Command:\"say hi\"}")))
                .thenAccept(d -> ids[0] = d.getAsJsonObject().get("change").getAsLong());
        h.runAfterDelay(10, () -> {
            check(ids[0] > 0, "build answered");
            try {
                gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", ids[0]))
                        .thenAccept(d -> ids[1] = gm.jobs().get(d.getAsJsonObject().getAsJsonArray("jobs").get(0).getAsLong()).changeId());
            } catch (RpcException e) {
                throw new GameTestAssertException("owner undo: " + e.getMessage());
            }
        });
        h.runAfterDelay(30, () -> {
            check(ids[1] > 0, "undo answered");
            try {
                gm.policies().set(Policy.parse("preset = \"friends\""));
                RpcException e = refused(gm, "undo", params("{\"change\":%d,\"wait\":0}", ids[1]));
                check(e.status() == 403 && e.getMessage().contains("redo"), "redo below owner: " + e.getMessage());
            } catch (Policy.Invalid e) {
                throw new GameTestAssertException(e.getMessage());
            } finally {
                gm.policies().set(before);
            }
            h.succeed();
        });
    }

    /**
     * E2.16: there is no give method; an item for the requester is {@code command give @s} with their ticket, decided
     * by effect like any command: plain bread is given (self.items), a never_give item and a spawn egg are refused
     * (content limits; components: commandGiveWithComponentsRefused), a creative bot at the member floor is refused, and the hourly item quota
     * (128) holds: 3 + 64 + 61 given, one more refused.
     */
    @GameTest(template = "floor", batch = "gm_limits")
    public static void giveOnlyPlainItemsToTheRequester(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "limits-alex", UUID.randomUUID());
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\""));
            String t = ticket(h, gm, alex, "some bread please");
            check(GmDecideGameTests.allOk(run(GM, gm, "command", commands(t, "give @s minecraft:bread 3"))) && alex.getInventory().countItem(Items.BREAD) == 3,
                    "bread given: " + alex.getInventory().countItem(Items.BREAD));
            check(refused(gm, "command", commands(t, "give @s minecraft:command_block")).status() == 403, "never_give");
            check(refused(gm, "bot.spawn", params("{\"name\":\"LimitsBot\",\"gamemode\":\"creative\"}")).status() == 403, "creative bot at member floor");
            check(refused(gm, "command", commands(t, "give @s minecraft:wither_spawn_egg")).status() == 403, "spawn eggs");
            check(refused(gm, "give", params("{\"item\":\"minecraft:bread\",\"for\":\"%s\"}", t)).status() == 404, "no give method (E2.16)");
            run(GM, gm, "command", commands(t, "give @s minecraft:dirt 64"));
            run(GM, gm, "command", commands(t, "give @s minecraft:dirt 61"));
            check(refused(gm, "command", commands(t, "give @s minecraft:dirt")).status() == 429, "item quota");
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * Game 08.12: the looping calls were a worker's script. A script started in a subagent's scope makes its calls in
     * that scope's window, so they go on while the caller's default window is spent.
     */
    @GameTest(template = "floor", batch = "gm_limits_script_scope", timeoutTicks = 400)
    public static void aScriptsCallsCountInItsScope(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Caller rate = new Caller(Agents.of(Map.of("ratescript", "q".repeat(32))).get("ratescript"), "test");
        gm.policies().set(Policy.parse("preset = \"private\"\n[agents.ratescript]\nceiling = \"owner\"\n[quotas]\ncalls_per_minute = 4"));
        java.util.concurrent.CompletableFuture<JsonElement> run;
        try {
            for (int i = 0; i < 4; i++) gm.dispatch().invoke(rate, "jobs", new JsonObject()).join();
            JsonObject code = new JsonObject();
            code.addProperty("code", "gm.call('job', [:]); gm.call('job', [:]); 'ok'");
            run = gm.dispatch().invoke(rate.withScope("agent:ratescript/worker-s"), "script", code);
        } catch (RuntimeException | RpcException e) {
            gm.policies().set(before);
            throw e;
        }
        // The quota is server-wide: if the script never answers, put the policy back before the timeout (400 ticks), or
        // every later test's agent stays at 4 calls a minute and fails for it.
        h.runAfterDelay(390, () -> gm.policies().set(before));
        h.succeedWhen(() -> {
            // The script compiles in wall time, and 400 idle ticks pass in less than that takes (26.4.1: under a second).
            if (!run.isDone()) GmGameTests.pace(10);
            check(run.isDone(), "the script has not answered yet");
            gm.policies().set(before);
            JsonObject r = run.join().getAsJsonObject();
            check(r.get("ok").getAsBoolean(), "the script's calls counted in its scope, not the spent default window: " + r);
        });
    }

    /**
     * Per-agent limits (plan 4.11, S6, F2, F12): calls a minute, bot minutes for bots spawned below owner, and a
     * script run below owner capped at 50 ms whatever it asks.
     */
    @GameTest(template = "floor", batch = "gm_limits_agent", timeoutTicks = 200)
    public static void agentLimitsHoldBelowOwner(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "limits-sam", UUID.randomUUID());
        Caller rate = new Caller(Agents.of(Map.of("ratetest", "r".repeat(32))).get("ratetest"), "test");
        try {
            // jobs, not status: the audit test reads recent refusals for status, and GameTest batches share the audit.
            gm.policies().set(Policy.parse("preset = \"private\"\n[agents.ratetest]\nceiling = \"owner\"\n[quotas]\ncalls_per_minute = 3"));
            for (int i = 0; i < 3; i++) gm.dispatch().invoke(rate, "jobs", new JsonObject()).join();
            RpcException over;
            try {
                gm.dispatch().invoke(rate, "jobs", new JsonObject());
                throw new GameTestAssertException("a fourth call in a minute was allowed");
            } catch (RpcException e) {
                over = e;
            }
            check(over.status() == 429, "calls a minute: " + over.getMessage());
            // Another agent is not limited by the first one's calls.
            gm.dispatch().invoke(new Caller(Agents.of(Map.of("ratetest2", "s".repeat(32))).get("ratetest2"), "test"), "jobs", new JsonObject()).join();
            // VISION V21: the limit is per worker; another worker on the same token goes on.
            gm.dispatch().invoke(rate.withWorker("w2"), "jobs", new JsonObject()).join();
            // Game 08.12: without a worker name the window is the scope's, so a mind's subagent acting in a scope of its
            // own goes on while a sibling loops; and cleaning up is never counted, so the looping caller can still cancel.
            gm.dispatch().invoke(rate.withScope("agent:ratetest/worker-a"), "jobs", new JsonObject()).join();
            try {
                gm.dispatch().invoke(rate, "cancel", params("{\"id\":%d}", 999_999)).join();
            } catch (RpcException e) {
                check(e.status() != 429, "a cancel over the call rate was refused for the rate: " + e.getMessage());
            } catch (java.util.concurrent.CompletionException e) {
                check(!(e.getCause() instanceof RpcException r) || r.status() != 429, "a cancel over the call rate: " + e.getCause());
            }
            // Only a feed poll that would park is free: one without a cursor returns at once and is counted, and so is
            // a job wait (a loop on a finished job), so neither escapes the limit.
            for (String[] call : new String[][]{{"events", "{\"wait\": 5}"}, {"job", "{\"id\": 1, \"wait\": 5}"}}) {
                try {
                    gm.dispatch().invoke(rate, call[0], com.google.gson.JsonParser.parseString(call[1]).getAsJsonObject());
                    throw new GameTestAssertException(call[0] + " with wait escaped the call rate");
                } catch (RpcException e) {
                    check(e.status() == 429, call[0] + ": " + e.getMessage());
                }
            }

            // At most 16 prepared areas per agent (stability audit M5): a loop of area.prepare is refused, not piled up.
            Caller areas = new Caller(Agents.of(Map.of("areatest", "a".repeat(32))).get("areatest"), "test");
            gm.policies().set(Policy.parse("preset = \"private\"\n[agents.areatest]\nceiling = \"owner\""));
            java.util.List<Long> held = new java.util.ArrayList<>();
            BlockPos base = h.absolutePos(new BlockPos(1, 2, 1));
            try {
                for (int i = 0; i < 16; i++) {
                    held.add(gm.dispatch().invoke(areas, "area.prepare", params("{\"from\":[%d,%d],\"to\":[%d,%d],\"wait\":0}",
                            base.getX(), base.getZ(), base.getX(), base.getZ())).join().getAsJsonObject().get("id").getAsLong());
                }
                check(refused(areas, gm, "area.prepare", params("{\"from\":[%d,%d],\"to\":[%d,%d],\"wait\":0}",
                        base.getX(), base.getZ(), base.getX(), base.getZ())).status() == 429, "a 17th prepared area");
            } finally {
                for (long id : held) gm.dispatch().invoke(areas, "area.release", params("{\"id\":%d}", id)).join();
            }

            gm.policies().set(Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"admin\"\n[quotas]\nbot_minutes = 0"));
            BlockPos at = h.absolutePos(new BlockPos(1, 2, 1));
            check(refused(gm, "bot.spawn", params("{\"name\":\"MinutesBot\",\"pos\":[%d,%d,%d]}", at.getX(), at.getY(), at.getZ()))
                    .status() == 429, "bot minutes used up");
            check(gm.bots().find("MinutesBot") == null, "no bot spawned");

            // A player granted engine (the LuckPerms path) asks for a script: it runs below owner, so it reaches the world only
            // through bridge methods; gm.sync (game objects on the server thread) is the owner's (P2, 06.12 review).
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nceiling = \"owner\""));
            Nodes.handler((player, node) -> player.equals(alex.getUUID()) && node == Node.ENGINE ? Boolean.TRUE : null);
            long after = gm.streams().last();
            h.getLevel().getServer().getCommands().performPrefixedCommand(alex.createCommandSourceStack(), "gm count forever please");
            String t = null;
            for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
                if (e.getAsJsonObject().get("type").getAsString().equals("gm")) t = e.getAsJsonObject().get("ticket").getAsString();
            }
            RpcException sync = refused(gm, "script", params("{\"code\":\"gm.sync { server -> server.tickCount }\",\"for\":\"%s\"}", t));
            check(sync.status() == 403 && sync.getMessage().contains("owner"), "gm.sync below the owner: " + sync.getMessage());
            JsonObject started = gm.dispatch().invoke(GM, "script", params("{\"code\":\"gm.sleep(60000)\",\"wait\":0,\"for\":\"%s\"}", t))
                    .join().getAsJsonObject();
            check(started.get("kind").getAsString().equals("script"), "a script without gm.sync runs as a job: " + started);
            // live_scripts = 1 (every shipped profile): one player's requests never hold every script thread.
            RpcException second = refused(gm, "script", params("{\"code\":\"1 + 1\",\"wait\":0,\"for\":\"%s\"}", t));
            check(second.status() == 429 && second.code().equals("limit"), "a second script for the same player: " + second.getMessage());
            gm.jobs().cancel(started.get("id").getAsLong());
        } finally {
            Nodes.handler(null);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    // Feedback F2: the same content limits and quotas on the command path (commands, function lines), read from
    // vanilla's own parse; a request is refused before anyone is asked to allow it.

    /** A ticket from the player's own /gm message (friends, identity proxy: a verified member). */
    private static String ticket(GameTestHelper h, GmServer gm, ServerPlayer p, String text) throws InterruptedException {
        long after = gm.streams().last();
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm " + text);
        for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
            if (e.getAsJsonObject().get("type").getAsString().equals("gm")) return e.getAsJsonObject().get("ticket").getAsString();
        }
        throw new GameTestAssertException("no ticket for " + text);
    }

    private static JsonObject commands(String ticket, String... commands) {
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray list = new com.google.gson.JsonArray();
        for (String c : commands) list.add(c);
        p.add("commands", list);
        if (ticket != null) p.addProperty("for", ticket);
        return p;
    }

    private static JsonObject lines(String ticket, String... lines) {
        JsonObject p = commands(ticket);
        p.add("lines", p.remove("commands"));
        for (String l : lines) p.getAsJsonArray("lines").add(l);
        return p;
    }

    private static String typeId(net.minecraft.world.entity.Entity e) {
        return String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()));
    }

    /** An enchantments component with one enchantment: 1.21.1 writes {levels:{…}}, 26.x the levels alone. */
    private static String enchantments(String levels) {
        //? if >=26.1 {
        /*return "enchantments={" + levels + "}";
        *///?} else {
        return "enchantments={levels:{" + levels + "}}";
        //?}
    }

    private static String xyz(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    /** Runs a call to its answer (refusals throw), with the server-thread path a GameTest takes. */
    private static JsonElement run(Caller caller, GmServer gm, String method, JsonObject p) throws RpcException {
        return gm.dispatch().invoke(caller, method, p).join();
    }

    private static void friends(GmServer gm, String extra) throws Policy.Invalid {
        gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n" + extra));
    }

    /** The key naming an inline loot function's type: 26.3 renamed {@code function} to {@code type}. */
    private static final String LOOT_FUNCTION =
            //? if >=26.3 {
            /*"type";
            *///?} else {
            "function";
            //?}

    /** An inline loot function enchanting past the maximum (26.3 names a function with type, as its pitfall says). */
    private static String sharpen() {
        //? if >=26.3 {
        /*return "{type:\"minecraft:set_enchantments\",enchantments:{\"minecraft:sharpness\":255}}";
        *///?} else {
        return "{function:\"minecraft:set_enchantments\",enchantments:{\"minecraft:sharpness\":255}}";
        //?}
    }

    /** An inline predicate that asks for a binomial of {@code n} rolls. */
    private static String binomial(String n) {
        String value = "{type:\"minecraft:binomial\",n:" + n + ",p:0.5}";
        //? if >=26.3 {
        /*return "{type:\"minecraft:int_value_check\",value:" + value + ",test:{min:0}}";
        *///?} else {
        return "{condition:\"minecraft:value_check\",value:" + value + ",range:{min:0}}";
        //?}
    }

    /**
     * #888: vanilla rolls a binomial in a loop as long as the command says, 24 s for the largest number, and no kind of effect
     * is in the way: a predicate only reads. The rolls are counted before the command runs, over all it runs for; a number
     * known only when it runs counts as the largest. What stays below the bound runs.
     */
    @GameTest(template = "floor", batch = "gm_limits_rolls")
    public static void aNumberRolledOneByOneIsBounded(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer alex = player(h, "f2-rolls", id);
        try {
            friends(gm, "");
            gm.roles().set(id, "f2-rolls", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            String t = ticket(h, gm, alex, "roll the dice");
            BlockPos on = h.absolutePos(new BlockPos(1, 2, 1));
            for (int i = 0; i < 2; i++) {
                h.getLevel().getServer().getCommands().performPrefixedCommand(h.getLevel().getServer().createCommandSourceStack().withSuppressedOutput(),
                        "summon armor_stand " + xyz(on) + " {Tags:[\"f2rolls\"]}");
            }
            String score = "{type:\"minecraft:score\",target:{type:\"minecraft:fixed\",name:\"x\"},score:\"x\"}";
            java.util.List<String> held = new java.util.ArrayList<>(java.util.List.of(
                    "execute if predicate " + binomial("2147483647"),
                    // As the game reads it: cut to an int, an id without its namespace, each entity and each predicate.
                    "execute if predicate " + binomial("1.0e300"),
                    "execute if predicate " + binomial("-2147483649L"),
                    "execute if predicate " + binomial("2147483647").replace("minecraft:binomial", ":binomial"),
                    "execute as @e[type=armor_stand,tag=f2rolls] if predicate " + binomial("1.0e300"),
                    "execute as @e[type=armor_stand,tag=f2rolls] if predicate " + binomial("600000"),
                    // Nobody yet, but an earlier line of the call may make them.
                    "execute as @e[type=armor_stand,tag=f2nobody] if predicate " + binomial("2147483647"),
                    "execute if predicate " + binomial("600000") + " if predicate " + binomial("600000"),
                    "execute if predicate " + binomial(score),
                    "execute if predicate " + binomial("{type:\"minecraft:binomial\",n:600000,p:1.0}"),
                    "execute if predicate " + binomial("{type:\"minecraft:uniform\",min:1,max:1000001}")));
            java.util.List<String> fine = new java.util.ArrayList<>(java.util.List.of(
                    "execute if predicate " + binomial("100"),
                    "execute if predicate " + binomial("{type:\"minecraft:uniform\",min:1,max:6}")));
            //? if >=26.1 {
            /*held.add("item modify entity @s weapon.mainhand {" + LOOT_FUNCTION + ":\"minecraft:set_random_dyes\",number_of_dyes:2147483647}");
            held.add("item modify entity @e[type=armor_stand,tag=f2rolls] weapon.mainhand {" + LOOT_FUNCTION + ":\"minecraft:set_random_dyes\",number_of_dyes:600000}");
            fine.add("item modify entity @s weapon.mainhand {" + LOOT_FUNCTION + ":\"minecraft:set_random_dyes\",number_of_dyes:2}");
            run(GM, gm, "command", commands(t, "give @s minecraft:leather_helmet"));
            *///?}
            //? if >=26.3 {
            /*held.add("compute default integer {type:\"minecraft:binomial\",n:2147483647,p:0.5}");
            held.add("compute default integer {type:\"minecraft:add\",inputs:[{type:\"minecraft:binomial\",n:600000,p:0.5},{type:\"minecraft:binomial\",n:600000,p:0.5}]}");
            held.add("item modify entity @s hotbar.* {type:\"minecraft:set_random_dyes\",number_of_dyes:200000}");
            fine.add("compute default integer {type:\"minecraft:binomial\",n:100,p:0.5}");
            *///?}
            for (String c : held) {
                RpcException e = refused(gm, "command", commands(t, c));
                check(e.status() == 403 && e.getMessage().contains("may roll 1000000 times"), c + ": " + e.getMessage());
            }
            for (String c : fine) run(GM, gm, "command", commands(t, c));
        } finally {
            gm.roles().set(id, "f2-rolls", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /** A text component with a click (1.21.1 JSON, 26.x SNBT); {@code action} may carry escapes the game's parser undoes. */
    private static String clicked(String text, String action) {
        //? if >=26.1 {
        /*return "{text:\"" + text + "\",click_event:{action:\"" + action + "\",command:\"/op x\",url:\"https://example.org\"}}";
        *///?} else {
        return "{\"text\":\"" + text + "\",\"clickEvent\":{\"action\":\"" + action + "\",\"value\":\"" + (action.contains("url") ? "https://example.org" : "/op x") + "\"}}";
        //?}
    }

    /**
     * E2.10: the forgery guard reads the game's own parse of the command. A click that acts as the clicker is refused
     * below owner however its action is escaped; the name split across parts or carried in translation arguments is
     * refused though the command's letters never spell it; an open_url click runs.
     */
    @GameTest(template = "floor", batch = "gm_limits_e210_forgery")
    public static void forgedTextIsReadOnTheParse(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "e210-member", UUID.randomUUID());
        try {
            friends(gm, "");
            String t = ticket(h, gm, alex, "say something nice to me");
            RpcException run = refused(gm, "command", commands(t, "tellraw @s " + clicked("[Allow]", "run_command")));
            check(run.status() == 403 && run.getMessage().contains("clicks"), "a run_command click: " + run.getMessage());
            RpcException escaped = refused(gm, "command", commands(t, "tellraw @s " + clicked("x", "run_com\\u006dand")));
            check(escaped.status() == 403 && escaped.getMessage().contains("clicks"), "an escaped action: " + escaped.getMessage());
            RpcException split = refused(gm, "command", commands(t, "tellraw @s [\"[Almi\",{\"text\":\"ghty] Allow\"}]"));
            check(split.status() == 403 && split.getMessage().contains("[Almighty]"), "split across parts: " + split.getMessage());
            RpcException args = refused(gm, "command", commands(t, "tellraw @s {\"translate\":\"chat.square_brackets\",\"with\":[\"Almi\",{\"text\":\"ghty\"}]}"));
            check(args.status() == 403 && args.getMessage().contains("[Almighty]"), "translation arguments: " + args.getMessage());
            run(GM, gm, "command", commands(t, "tellraw @s " + clicked("site", "open_url")));
            // An inline loot function carries text too (review of E2.10): item modify's set_name with a click.
            RpcException inline = refused(gm, "command", commands(t, "item modify entity @s weapon.mainhand {" + LOOT_FUNCTION + ":\"minecraft:set_name\",target:\"custom_name\",name:"
                    + clicked("x", "run_command") + "}"));
            check(inline.status() == 403, "an inline loot function's click: " + inline.getMessage());
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * E2.10: one call's fill volume is read from the parse with every execute fork counted: a fill repeated for five
     * entities is refused as over the bound (use build), for three it runs; the owner's calls are bounded the same way.
     */
    @GameTest(template = "floor", batch = "gm_limits_e210_volume")
    public static void fillVolumeCountsEveryFork(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        var server = h.getLevel().getServer();
        var quiet = server.createCommandSourceStack().withSuppressedOutput();
        BlockPos at = h.absolutePos(new BlockPos(1, 2, 1));
        try {
            gm.policies().set(Policy.parse("preset = \"private\"\n[agents.gm]\nceiling = \"owner\"\nfloor = \"owner\"\n"));
            for (int i = 0; i < 5; i++) {
                server.getCommands().performPrefixedCommand(quiet, "summon armor_stand " + xyz(at) + " {Tags:[\"e210vol\"],NoGravity:1b,Invisible:1b}");
            }
            String fill = "execute as @e[type=armor_stand,tag=e210vol] at @s run fill ~ ~ ~ ~31 ~31 ~31 minecraft:air replace minecraft:bedrock";
            RpcException five = refused(gm, "command", commands(null, fill));
            check(five.status() == 400 && five.getMessage().contains("use build"), "five forks of 32768: " + five.getMessage());
            server.getCommands().performPrefixedCommand(quiet, "kill @e[type=armor_stand,tag=e210vol,limit=2]");
            run(GM, gm, "command", commands(null, fill));
        } finally {
            server.getCommands().performPrefixedCommand(quiet, "kill @e[type=armor_stand,tag=e210vol]");
            gm.policies().set(before);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_limits_f2_spawner")
    public static void memberSetblockSpawnerRefused(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "f2-spawner", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        try {
            friends(gm, "");
            String t = ticket(h, gm, alex, "put a spawner here");
            RpcException e = refused(gm, "command", commands(t, "setblock " + xyz(at) + " minecraft:spawner"));
            check(e.status() == 403 && e.getMessage().contains("never_build"), "setblock spawner: " + e.getMessage());
            // Every spelling the parser reads the same: a fill, a namespaced block, a function line, execute run.
            check(refused(gm, "command", commands(t, "fill " + xyz(at) + " " + xyz(at) + " minecraft:spawner")).status() == 403, "fill spawner");
            check(refused(gm, "function", lines(t, "execute positioned " + xyz(at) + " run setblock ~ ~ ~ command_block")).status() == 403,
                    "function line, execute run");
            RpcException data = refused(gm, "command", commands(t, "setblock " + xyz(at) + " chest{Items:[{Slot:0b,id:\"minecraft:stone\",count:1}]}"));
            check(data.status() == 403 && data.getMessage().contains("block data"), "block data: " + data.getMessage());
            check(refused(gm, "command", commands(t, "data merge block " + xyz(at) + " {Command:\"op Alex\"}")).status() == 403, "data merge block");
            // place puts down features with spawners; clone copies a chest's contents; an item entity's count is item data.
            check(refused(gm, "command", commands(t, "place feature minecraft:monster_room " + xyz(at))).status() == 403, "place feature");
            BlockPos chest = at.east(3);
            h.getLevel().setBlockAndUpdate(chest, net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState());
            RpcException clone = refused(gm, "command", commands(t, "clone " + xyz(chest) + " " + xyz(chest) + " " + xyz(chest.above())));
            check(clone.status() == 403 && clone.getMessage().contains("hold data"), "clone of a chest: " + clone.getMessage());
            check(refused(gm, "command", commands(t, "data modify entity @e[type=item,limit=1] Item.count set value 99")).status() == 403,
                    "an item entity's count");
            // Reading item data is no write (#571): a member's data get of their own inventory is not refused for it.
            try {
                run(GM, gm, "command", commands(t, "data get entity f2-spawner Inventory"));
            } catch (RuntimeException | RpcException read) {
                check(!read.getMessage().contains("item data"), "data get only reads: " + read.getMessage());
            }
            check(refused(gm, "command", commands(t, "data remove entity f2-spawner Inventory")).getMessage().contains("item data"),
                    "data remove of item data still needs the owner");
            for (String read : new String[] {"execute store result score f2-spawner n run data get entity f2-spawner Inventory[0].count",
                    "execute if data entity f2-spawner Inventory run say hi"}) {
                try {
                    run(GM, gm, "command", commands(t, read));
                } catch (RuntimeException | RpcException x) {
                    check(!x.getMessage().contains("item data"), read + " only reads: " + x.getMessage());
                }
            }
            RpcException store = refused(gm, "command", commands(t, "execute store result entity f2-spawner Inventory[0].count int 1 run say hi"));
            check(store.status() == 403, "execute store into item data still needs the owner: " + store.getMessage());
            check(h.getLevel().getBlockState(at).isAir(), "nothing placed");
            // The owner (private: the floor is owner) still may.
            gm.policies().set(Policy.parse("preset = \"private\""));
            run(GM, gm, "command", commands(null, "setblock " + xyz(at) + " minecraft:spawner"));
            check(h.getLevel().getBlockState(at).is(net.minecraft.world.level.block.Blocks.SPAWNER), "the owner places a spawner");
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_limits_f2_wither")
    public static void memberSummonWitherRefused(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "f2-wither", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        try {
            friends(gm, "");
            String t = ticket(h, gm, alex, "summon a wither");
            RpcException e = refused(gm, "command", commands(t, "summon minecraft:wither " + xyz(at)));
            // Refused outright (403, not a 202 question to Alex: an Allow would only meet the refusal).
            check(e.status() == 403 && e.getMessage().contains("never_summon"), "wither: " + e.status() + " " + e.getMessage());
            check(refused(gm, "command", commands(t, "execute summon ender_dragon run say hi")).status() == 403, "execute summon dragon");
            check(refused(gm, "command", commands(t, "summon zombie " + xyz(at) + " {Passengers:[{id:\"minecraft:wither\"}]}")).status() == 403,
                    "a wither as a passenger");
            check(refused(gm, "command", commands(t, "summon falling_block " + xyz(at) + " {BlockState:{Name:\"minecraft:spawner\"}}")).status() == 403,
                    "a falling spawner");
            check(refused(gm, "command", commands(t, "summon minecraft:command_block_minecart " + xyz(at))).status() == 403, "command minecart");
            check(h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(at).inflate(8),
                    x -> typeId(x).equals("minecraft:wither")).isEmpty(), "no wither");
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_limits_f2_components")
    public static void commandGiveWithComponentsRefused(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer alex = player(h, "f2-sword", id);
        try {
            friends(gm, "");
            // A builder: vanilla's /give parses at their level, so only the content limit stands in the way.
            gm.roles().set(id, "f2-sword", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            String t = ticket(h, gm, alex, "a sharp sword please");
            RpcException e = refused(gm, "command", commands(t, "give @s minecraft:diamond_sword[" + enchantments("sharpness:255") + "]"));
            check(e.status() == 403 && e.getMessage().contains("maximum level"), "sharpness 255: " + e.getMessage());
            check(refused(gm, "command", commands(t, "give f2-sword command_block")).status() == 403, "never_give by name");
            check(refused(gm, "command", commands(t, "give @s wither_spawn_egg")).status() == 403, "spawn egg");
            RpcException unbreakable = refused(gm, "command", commands(t, "item replace entity @s hotbar.0 with diamond_sword[unbreakable={}]"));
            check(unbreakable.status() == 403 && unbreakable.getMessage().contains("components"), "item replace, unbreakable: " + unbreakable.getMessage());
            check(refused(gm, "command", commands(t, "summon item ~ ~ ~ {Item:{id:\"minecraft:diamond_sword\",count:1,components:{\"minecraft:enchantments\":{levels:{sharpness:255}}}}}"))
                    .status() == 403, "an item entity with components");
            check(refused(gm, "command", commands(t, "loot give @s loot minecraft:chests/end_city_treasure")).status() == 403, "loot table");
            // G103: items from a mined block or a copied slot are never checked first: needs the owner.
            check(refused(gm, "command", commands(t, "loot give @s mine " + xyz(h.absolutePos(new BlockPos(1, 1, 1))))).status() == 403, "loot … mine");
            check(refused(gm, "command", commands(t, "item replace entity @s hotbar.1 from entity @s hotbar.0")).status() == 403, "item … from");
            // G104: an inline loot function is read as a pack's loot is.
            check(refused(gm, "command", commands(t, "item modify entity @s weapon.mainhand " + sharpen())).status() == 403, "inline set_enchantments");
            check(refused(gm, "command", commands(t, "item modify entity @s weapon.mainhand " + sharpen().replace("minecraft:set_enchantments", ":set_enchantments")))
                    .status() == 403, "an id without its namespace is vanilla's");
            check(refused(gm, "command", commands(t, "item modify entity @s weapon.mainhand " + sharpen().replaceFirst("\\{", "{" + (LOOT_FUNCTION.equals("type") ? "function" : "type")
                    + ":\"x\","))).status() == 403, "a key the game ignores hides nothing");
            check(alex.getInventory().countItem(Items.DIAMOND_SWORD) == 0, "no sword");
            // G127: a named item modifier (a pack's set_enchantments) cannot be read first, on every node (review of
            // #542: 26.x hands a result record, not a Holder).
            RpcException named = refused(gm, "command", commands(t, "item modify entity @s weapon.mainhand e127:god"));
            check(named.status() == 403 && named.getMessage().contains("named item modifier"), "named modifier: " + named.getMessage());
            // A plain item still runs at the builder's own level, and so does a fully enchanted one (R48 of 29.11).
            run(GM, gm, "command", commands(t, "give @s minecraft:diamond_sword"));
            check(alex.getInventory().countItem(Items.DIAMOND_SWORD) == 1, "a plain sword given");
            run(GM, gm, "command", commands(t, "give @s minecraft:netherite_pickaxe[minecraft:" + enchantments("\"minecraft:efficiency\":5,\"minecraft:fortune\":3,\"minecraft:unbreaking\":3,\"minecraft:mending\":1") + "]"));
            check(alex.getInventory().countItem(Items.NETHERITE_PICKAXE) == 1, "a fully enchanted pickaxe given");
        } finally {
            gm.roles().set(id, "f2-sword", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /**
     * E2.6: content limits are liftable defaults. The owner's own profile names {@code items.custom} for builders: a
     * builder's enchanted-beyond-survival sword is given, a member's is still refused, and a never-given item stays
     * refused for the builder (only the named kind is lifted).
     */
    @GameTest(template = "floor", batch = "gm_limits_e26_lift")
    public static void ownerRowLiftsCustomItemsForBuilders(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID(), other = UUID.randomUUID();
        ServerPlayer alex = player(h, "e26-builder", id), sam = player(h, "e26-member", other);
        java.nio.file.Path file = gm.profiles().ownerDir().resolve("e26-lift.toml");
        try {
            friends(gm, "");
            String base = new String(GmLimitsGameTests.class.getResourceAsStream("/data/almighty/almighty/profiles/survival-friends.toml").readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.writeString(file, base.replace("kinds = [\"self.creative\",", "kinds = [\"items.custom\", \"blocks.data\", \"self.creative\","));
            GmGameTests.useProfile(h, gm, "e26-lift");
            gm.roles().set(id, "e26-builder", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            String t = ticket(h, gm, alex, "a sharp sword please");
            run(GM, gm, "command", commands(t, "give @s minecraft:diamond_sword[" + enchantments("sharpness:255") + "]"));
            check(alex.getInventory().countItem(Items.DIAMOND_SWORD) == 1, "the builder's sharpness 255 sword given");
            RpcException never = refused(gm, "command", commands(t, "give e26-builder command_block"));
            check(never.status() == 403 && never.getMessage().contains("never given"), "never_give still refused: " + never.getMessage());
            // Block data lifted: what it holds is still checked by its own kinds (review of E2.6).
            BlockPos at = h.absolutePos(new BlockPos(1, 2, 1));
            String xyz = at.getX() + " " + at.getY() + " " + at.getZ();
            RpcException egg = refused(gm, "command", commands(t, "setblock " + xyz + " chest{Items:[{Slot:0b,id:\"minecraft:wither_spawn_egg\",count:1}]}"));
            check(egg.status() == 403 && egg.getMessage().contains("spawn eggs"), "a chest holding a spawn egg: " + egg.getMessage());
            run(GM, gm, "command", commands(t, "setblock " + xyz + " chest{Items:[{Slot:0b,id:\"minecraft:bread\",count:2}]}"));
            check(h.getLevel().getBlockState(at).is(net.minecraft.world.level.block.Blocks.CHEST), "a chest with bread placed for the builder");
            String m = ticket(h, gm, sam, "a sharp sword for me too");
            RpcException member = refused(gm, "command", commands(m, "give @s minecraft:diamond_sword[" + enchantments("sharpness:255") + "]"));
            check(member.status() == 403 && member.getMessage().contains("maximum level"), "a member's still refused: " + member.getMessage());
        } finally {
            gm.roles().set(id, "e26-builder", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            java.nio.file.Files.deleteIfExists(file);
            GmGameTests.restoreProfile(h, gm);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(sam);
        }
        h.succeed();
    }

    /**
     * G30 (principle 2): others' claims are the content kind others.claims: a member's command writing into a claim they
     * may not build in is refused naming it, and a row lifting it for members (here the agent's own grant) lets it run.
     */
    @GameTest(template = "floor", batch = "gm_limits_g30_claims")
    public static void claimsAreALiftableKind(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        ServerPlayer alex = player(h, "g30-member", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(1, 2, 1));
        try {
            friends(gm, "");
            ua.zentix.almighty.world.Claims.testSource(new ua.zentix.almighty.world.Claims.Source() {
                public String name() {
                    return "test claims";
                }

                public boolean mayBuild(UUID player, net.minecraft.server.level.ServerLevel level, int cx, int cz) {
                    return cx != (at.getX() >> 4) || cz != (at.getZ() >> 4);
                }
            });
            String t = ticket(h, gm, alex, "a stone here");
            String setblock = String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:stone", at.getX(), at.getY(), at.getZ());
            RpcException claimed = refused(gm, "command", commands(t, setblock));
            check(claimed.status() == 403 && claimed.details() != null && claimed.details().has("content_kind")
                    && claimed.details().get("content_kind").getAsString().equals("others.claims"), "refused naming the kind: " + claimed.getMessage()
                    + " " + claimed.details());
            check(!h.getLevel().getBlockState(at).is(net.minecraft.world.level.block.Blocks.STONE), "nothing written in the claim");
            // G95: a summon in the claim (and so a kill of what stands there) meets the same claim.
            String summon = String.format(java.util.Locale.ROOT, "summon minecraft:pig %d %d %d", at.getX(), at.getY(), at.getZ());
            RpcException pig = refused(gm, "command", commands(t, summon));
            check(pig.details() != null && pig.details().has("content_kind") && pig.details().get("content_kind").getAsString().equals("others.claims"),
                    "a summon in the claim is refused naming the kind: " + pig.getMessage());
            friends(gm, "[agents.gm.grant]\nmember = [\"others.claims\"]\n");
            run(GM, gm, "command", commands(t, setblock));
            check(h.getLevel().getBlockState(at).is(net.minecraft.world.level.block.Blocks.STONE), "lifted: the member's stone is placed");
        } finally {
            ua.zentix.almighty.world.Claims.testSource(null);
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /** A JSON text component with a run_command click (26.x: click_event with command). */
    private static final String RUN_CLICK =
            //? if >=26.1 {
            /*"{\"text\":\"[Go]\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/gm hi\"}}";
            *///?} else {
            "{\"text\":\"[Go]\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/gm hi\"}}";
            //?}

    /**
     * G36 (principle 2): say strips clicks that act as whoever clicks below the owner (speak.clicks), and keeps them
     * where a row lifts speak.clicks for the speaker, as a command's components are.
     */
    @GameTest(template = "floor", batch = "gm_limits_g36_say_clicks")
    public static void sayKeepsClicksWhereSpeakClicksIsLifted(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        java.util.List<net.minecraft.network.chat.Component> heard = new java.util.ArrayList<>();
        ServerPlayer alex = player(h, "g36-member", UUID.randomUUID(), heard::add);
        try {
            friends(gm, "");
            String t = ticket(h, gm, alex, "a button please");
            String say = "{\"deliveries\":[{\"to\":\"to/g36-member\",\"component\":" + RUN_CLICK + "}],\"for\":\"" + t + "\"}";
            heard.clear();
            run(GM, gm, "say", params(say));
            check(!heard.isEmpty() && heard.stream().noneMatch(GmLimitsGameTests::clicks), "stripped below the owner: " + heard);
            friends(gm, "[agents.gm.grant]\nmember = [\"speak.clicks\"]\n");
            heard.clear();
            run(GM, gm, "say", params(say));
            check(heard.stream().anyMatch(GmLimitsGameTests::clicks), "kept where speak.clicks is lifted: " + heard);
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /** Whether any part of {@code c} carries a click. */
    private static boolean clicks(net.minecraft.network.chat.Component c) {
        if (c.getStyle().getClickEvent() != null) return true;
        if (c.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents tc) {
            for (Object a : tc.getArgs()) if (a instanceof net.minecraft.network.chat.Component ac && clicks(ac)) return true;
        }
        for (net.minecraft.network.chat.Component s : c.getSiblings()) if (clicks(s)) return true;
        return false;
    }

    @GameTest(template = "floor", batch = "gm_limits_f2_bundle")
    public static void bundleOfNeverGiveRefused(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer alex = player(h, "f2-bundle", id);
        try {
            friends(gm, "");
            gm.roles().set(id, "f2-bundle", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            String t = ticket(h, gm, alex, "a bundle please");
            check(refused(gm, "command", commands(t, "give @s bundle[bundle_contents=[{id:\"minecraft:command_block\",count:1}]]")).status() == 403,
                    "a bundle holding a command block");
            check(refused(gm, "command", commands(t, "give @s shulker_box[container=[{slot:0,item:{id:\"minecraft:spawner\",count:1}}]]")).status() == 403,
                    "a shulker box holding a spawner");
            // Hidden in a chest minecart's NBT instead.
            check(refused(gm, "command", commands(t, "summon chest_minecart ~ ~ ~ {Items:[{Slot:0b,id:\"minecraft:command_block\",count:1}]}")).status() == 403,
                    "a minecart of command blocks");
            check(alex.getInventory().countItem(Items.BUNDLE) == 0 && alex.getInventory().countItem(Items.SHULKER_BOX) == 0, "nothing given");
            // A bundle of bread is an ordinary item.
            run(GM, gm, "command", commands(t, "give @s bundle[bundle_contents=[{id:\"minecraft:bread\",count:3}]]"));
            check(alex.getInventory().countItem(Items.BUNDLE) == 1, "a bundle of bread given");
        } finally {
            gm.roles().set(id, "f2-bundle", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_limits_f2_give_quota")
    public static void commandGiveChargesGiveQuota(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer alex = player(h, "f2-bread", id);
        try {
            friends(gm, "[quotas]\ngive_items = 20");
            gm.roles().set(id, "f2-bread", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            String t = ticket(h, gm, alex, "bread");
            // Commands draw on one quota: 6 + 12 = 18 of 20.
            run(GM, gm, "command", commands(t, "give @s minecraft:bread 6"));
            run(GM, gm, "command", commands(t, "give @s minecraft:bread 12"));
            check(alex.getInventory().countItem(Items.BREAD) == 18, "18 bread: " + alex.getInventory().countItem(Items.BREAD));
            RpcException over = refused(gm, "command", commands(t, "give @s minecraft:bread 3"));
            check(over.status() == 429 && over.getMessage().contains("give.items"), "over the quota by command: " + over.getMessage());
            // A function line and item replace count too; nothing was charged for the refusal: 2 more still fit.
            run(GM, gm, "function", lines(t, "item replace entity @s hotbar.8 with minecraft:bread 2"));
            check(refused(gm, "command", commands(t, "give @s minecraft:bread")).status() == 429, "a give after the function line");
            //? if >=26.3 {
            /*// item fill puts its stack into every slot it names: 9 loaves, 8 are left.
            friends(gm, "[quotas]\ngive_items = 28");
            RpcException filled = refused(gm, "command", commands(t, "item fill entity @s hotbar.* with minecraft:bread"));
            check(filled.status() == 429 && filled.getMessage().contains("give.items"), "item fill: " + filled.getMessage());
            run(GM, gm, "command", commands(t, "item fill entity @s hotbar.8 with minecraft:bread 8"));
            // A computed slot source: the slots of who runs it whatever the target, and containers that grow as they are filled.
            String own = "{type:\"minecraft:slot_range\",source:\"this\",slots:\"hotbar.*\"}";
            String inside = "{type:\"minecraft:contents\",component:\"minecraft:container\",slot_source:{type:\"minecraft:slot_range\",slots:\"hotbar.0\"}}";
            for (String slots : new String[] {own, inside}) {
                for (String word : new String[] {"replace", "fill", "override"}) {
                    RpcException source = refused(gm, "command", commands(t, "item " + word + " entity @s " + slots + " with minecraft:bread"));
                    check(source.status() == 403 && source.getMessage().contains("slot source"), "item " + word + " " + slots + ": " + source.getMessage());
                }
            }
            check(refused(gm, "command", commands(t, "execute as @s run item override entity @s " + own + " with minecraft:bread")).getMessage()
                    .contains("slot source"), "under execute … run");
            // A condition only reads its slots.
            run(GM, gm, "command", commands(t, "execute if items entity @s " + own + " minecraft:bread"));
            *///?}
        } finally {
            gm.roles().set(id, "f2-bread", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    @GameTest(template = "floor", batch = "gm_limits_f2_block_quota")
    public static void commandFillChargesBlockQuota(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer alex = player(h, "f2-fill", id);
        BlockPos a = h.absolutePos(new BlockPos(1, 2, 1));
        try {
            friends(gm, "[quotas]\nbuild_blocks = 30");
            gm.roles().set(id, "f2-fill", ua.zentix.almighty.policy.Role.BUILDER, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            String t = ticket(h, gm, alex, "fill");
            // 3 x 3 x 3 = 27 of 30.
            run(GM, gm, "command", commands(t, "fill " + xyz(a) + " " + xyz(a.offset(2, 2, 2)) + " minecraft:stone"));
            check(h.getLevel().getBlockState(a.offset(2, 2, 2)).is(net.minecraft.world.level.block.Blocks.STONE), "27 placed");
            RpcException over = refused(gm, "command", commands(t, "fill " + xyz(a.offset(0, 3, 0)) + " " + xyz(a.offset(1, 3, 1)) + " minecraft:dirt"));
            check(over.status() == 429 && over.getMessage().contains("build.blocks"), "4 more: " + over.getMessage());
            check(h.getLevel().getBlockState(a.offset(0, 3, 0)).isAir(), "nothing placed over the quota");
            // setblock counts one each: 28, 29, 30, then the build method is over too.
            run(GM, gm, "command", commands(t, "setblock " + xyz(a.offset(0, 3, 0)) + " dirt", "setblock " + xyz(a.offset(1, 3, 0)) + " dirt",
                    "setblock " + xyz(a.offset(2, 3, 0)) + " dirt"));
            check(refused(gm, "build", params("{\"ops\":[{\"op\":\"set\",\"pos\":[%d,%d,%d],\"block\":\"minecraft:dirt\"}],\"wait\":0,\"for\":\"%s\"}",
                    a.getX(), a.getY() + 4, a.getZ(), t)).status() == 429, "the build method shares the quota");
        } finally {
            gm.roles().set(id, "f2-fill", null, null, ua.zentix.almighty.policy.Role.OWNER, "test");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(alex);
        }
        h.succeed();
    }

    /** The agent's own commands below owner are charged to the agent, each summon once per entity an execute runs it for. */
    @GameTest(template = "floor", batch = "gm_limits_f2_summon_quota")
    public static void commandSummonChargesSummonQuota(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        Caller agent = new Caller(Agents.of(Map.of("f2summon", "f".repeat(32))).get("f2summon"), "test");
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        try {
            gm.policies().set(Policy.parse("preset = \"private\"\n[agents.f2summon]\nceiling = \"admin\"\nfloor = \"builder\"\n[quotas]\nsummons = 3"));
            run(agent, gm, "command", commands(null, "summon minecraft:armor_stand " + xyz(at), "summon minecraft:armor_stand " + xyz(at)));
            // Two armor stands, so "as every armor stand here" summons two more: 4 > 3.
            String fan = "execute as @e[type=minecraft:armor_stand,x=" + at.getX() + ",y=" + at.getY() + ",z=" + at.getZ()
                    + ",distance=..2] run summon minecraft:armor_stand " + xyz(at);
            var takes = ua.zentix.almighty.policy.ContentLimits.check(ua.zentix.almighty.platform.CommandTree.of(h.getLevel().getServer()),
                    h.getLevel().getServer(), h.getLevel().getServer().createCommandSourceStack(), fan, gm.effects().table()).value();
            check(takes.summons() == 2, "the fan-out counts each armor stand: " + takes);
            // Each fork's own @s and position (the agent's source has no entity): at @s, then relative coordinates.
            var relative = ua.zentix.almighty.policy.ContentLimits.check(ua.zentix.almighty.platform.CommandTree.of(h.getLevel().getServer()),
                    h.getLevel().getServer(), h.getLevel().getServer().createCommandSourceStack(), "execute as @e[type=minecraft:armor_stand,x="
                            + at.getX() + ",y=" + at.getY() + ",z=" + at.getZ() + ",distance=..2] at @s run summon minecraft:armor_stand ~ ~ ~", gm.effects().table()).value();
            check(relative.summons() == 2, "at @s per fork: " + relative);
            // Passengers are summons too, and an item entity carries its count.
            var riders = ua.zentix.almighty.policy.ContentLimits.check(ua.zentix.almighty.platform.CommandTree.of(h.getLevel().getServer()),
                    h.getLevel().getServer(), h.getLevel().getServer().createCommandSourceStack(), "summon minecraft:armor_stand " + xyz(at)
                            + " {Passengers:[{id:\"minecraft:armor_stand\"},{id:\"minecraft:armor_stand\",Passengers:[{id:\"minecraft:pig\"}]}]}", gm.effects().table()).value();
            check(riders.summons() == 4, "three passengers and the stand: " + riders);
            var diamonds = ua.zentix.almighty.policy.ContentLimits.check(ua.zentix.almighty.platform.CommandTree.of(h.getLevel().getServer()),
                    h.getLevel().getServer(), h.getLevel().getServer().createCommandSourceStack(), "summon minecraft:item " + xyz(at)
                            + " {Item:{id:\"minecraft:diamond\",count:99}}", gm.effects().table()).value();
            check(diamonds.items() == 99 && diamonds.summons() == 1, "99 diamonds on the ground are 99 items: " + diamonds);
            // The box each command writes is the effect table's: fillbiome's 3x3x3 is 27 blocks, a setblock per fork 1.
            var biome = ua.zentix.almighty.policy.ContentLimits.check(ua.zentix.almighty.platform.CommandTree.of(h.getLevel().getServer()),
                    h.getLevel().getServer(), h.getLevel().getServer().createCommandSourceStack(), "fillbiome " + xyz(at) + " "
                            + xyz(at.offset(2, 2, 2)) + " minecraft:plains", gm.effects().table()).value();
            check(biome.blocks() == 27, "fillbiome charges its box: " + biome);
            var placed = ua.zentix.almighty.policy.ContentLimits.check(ua.zentix.almighty.platform.CommandTree.of(h.getLevel().getServer()),
                    h.getLevel().getServer(), h.getLevel().getServer().createCommandSourceStack(), "execute as @e[type=minecraft:armor_stand,x="
                            + at.getX() + ",y=" + at.getY() + ",z=" + at.getZ() + ",distance=..2] at @s run setblock ~ ~3 ~ minecraft:stone", gm.effects().table()).value();
            check(placed.blocks() == 2, "a setblock per fork: " + placed);
            // Through the call (Fabric's claim guard refuses execute as/at for the agent's own calls): a stand with two
            // passengers is 3 summons, 2 + 3 > 3.
            RpcException over = refused(agent, gm, "command", commands(null, "summon minecraft:armor_stand " + xyz(at)
                    + " {Passengers:[{id:\"minecraft:armor_stand\"},{id:\"minecraft:armor_stand\"}]}"));
            check(over.status() == 429 && over.getMessage().contains("summons"), "passengers charged: " + over.getMessage());
            run(agent, gm, "command", commands(null, "summon minecraft:armor_stand " + xyz(at)));
            check(refused(agent, gm, "command", commands(null, "summon minecraft:armor_stand " + xyz(at))).status() == 429, "the fourth");
        } finally {
            gm.policies().set(before);
            for (var e : h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(at).inflate(4),
                    x -> typeId(x).equals("minecraft:armor_stand"))) e.discard();
        }
        h.succeed();
    }

    /**
     * VISION P7 ("a lifted default can be seen by the players it affects"): the owner grants {@code others.prank} to
     * members on {@code public} while Bob is online. Bob hears the lifted-default line at once (the next notices tick),
     * once, and {@code /almighty whoami}'s rows list the grant with its source.
     */
    @GameTest(template = "floor", batch = "gm_limits_grant_told")
    public static void anOwnersGrantOfOthersKindIsToldOnline(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        Policy before = gm.policies().current();
        java.util.List<String> heard = new java.util.ArrayList<>();
        ServerPlayer bob = null;
        try {
            GmGameTests.useProfile(h, gm, "public");
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n"));
            bob = player(h, "p7-bob", UUID.randomUUID(), c -> heard.add(c.getString()));
            Nodes.refresh(server);
            gm.lifted().tick(gm, server.getPlayerList().getPlayers());
            check(gm.gate().concerning(bob.getUUID()).stream().noneMatch(r -> r[1].equals("others.prank") && r[3].equals("grant by p7-owner")),
                    "no owner's prank row before the grant");
            heard.clear();
            check(gm.roles().grantEffect("others.prank", ua.zentix.almighty.policy.Role.MEMBER, 0, "p7-owner") == null, "the owner's grant");
            gm.lifted().tick(gm, server.getPlayerList().getPlayers());
            String words = ua.zentix.almighty.policy.effect.Effect.words("others.prank");
            check(heard.stream().filter(s -> s.contains(words)).count() == 1, "Bob is told at once: " + heard);
            heard.clear();
            ua.zentix.almighty.policy.Policies.CHANGES.incrementAndGet();
            gm.lifted().tick(gm, server.getPlayerList().getPlayers());
            check(heard.stream().noneMatch(s -> s.contains(words)), "told once: " + heard);
            var rows = gm.gate().concerning(bob.getUUID());
            check(rows.stream().anyMatch(r -> r[0].equals("others") && r[1].equals("others.prank") && r[3].equals("grant by p7-owner")),
                    "whoami lists the grant with its source: " + rows.stream().map(java.util.Arrays::toString).toList());
        } finally {
            gm.roles().clearKey("effect:others.prank");
            GmGameTests.restoreProfile(h, gm);
            gm.policies().set(before);
            if (bob != null) server.getPlayerList().remove(bob);
        }
        h.succeed();
    }
}
