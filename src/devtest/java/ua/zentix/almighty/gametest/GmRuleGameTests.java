package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Role;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * Declarative rules bound to their creator (step 11): a builder's rule cancels only where they may
 * build, stops working when they lose the right, cannot cancel an event without a place, and expires.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmRuleGameTests {
    private GmRuleGameTests() {}

    /*
     * Ticks for a test that waits for reloads, which run in wall time while GameTest ticks run back to back: an idle one on
     * 26.x takes some 10 microseconds, so no number of ticks alone is long enough for the 2 s between two looks at the rules
     * folder (26.4.1 CI ran 200 000 in them). Each tick of such a wait gives the clock a millisecond (letTheClockRun).
     */
    private static final int RELOAD_TICKS = 60_000;

    /** First in a wait for what runs in wall time. */
    private static void letTheClockRun() {
        java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
    }

    /** A tellraw component with a run_command click, JSON-escaped for a rule's command (26.x reads SNBT with click_event). */
    private static final String CLICK =
            //? if >=26.1 {
            /*"{text:\\\"x\\\",click_event:{action:\\\"run_command\\\",command:\\\"/op me\\\"}}";
            *///?} else {
            "{\\\"text\\\":\\\"x\\\",\\\"clickEvent\\\":{\\\"action\\\":\\\"run_command\\\",\\\"value\\\":\\\"/op me\\\"}}";
            //?}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    private static String ticket(GameTestHelper h, GmServer gm, ServerPlayer p) throws InterruptedException {
        long after = gm.streams().last();
        h.getLevel().getServer().getCommands().performPrefixedCommand(p.createCommandSourceStack(), "gm keep my blocks");
        for (JsonElement e : gm.streams().read(after, 100, 0).getAsJsonArray("events")) {
            if (e.getAsJsonObject().get("type").getAsString().equals("gm")) return e.getAsJsonObject().get("ticket").getAsString();
        }
        throw new GameTestAssertException("no /gm event");
    }

    private static JsonElement call(GmServer gm, String method, String json) throws Exception {
        CompletableFuture<JsonElement> f = gm.dispatch().invoke(GM, method, params(json));
        return f.get(1, TimeUnit.SECONDS);
    }

    /** A call as the owner's own (the console): a rule with a script is code, which the GM unasked never adds. */
    private static JsonElement callOwner(GmServer gm, String method, String json) throws Exception {
        CompletableFuture<JsonElement> f = gm.dispatch().invoke(Caller.INTERNAL, method, params(json));
        return f.get(1, TimeUnit.SECONDS);
    }

    private static RpcException refused(GmServer gm, String method, String json) {
        try {
            call(gm, method, json);
        } catch (RpcException e) {
            return e;
        } catch (Exception e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw new GameTestAssertException(method + ": " + e);
        }
        throw new GameTestAssertException(method + " was allowed: " + json);
    }

    /** {@code then} of one step, this script. */
    private static com.google.gson.JsonArray step(String script) {
        JsonObject one = new JsonObject();
        one.addProperty("script", script);
        com.google.gson.JsonArray then = new com.google.gson.JsonArray();
        then.add(one);
        return then;
    }

    private static boolean breaks(GameTestHelper h, BlockPos at, ServerPlayer by) {
        return Gt.breaks(h.getLevel(), at, Blocks.STONE.defaultBlockState(), by);
    }

    private static String state(GmServer gm, String name) {
        for (JsonElement r : gm.rules().describe()) {
            JsonObject o = r.getAsJsonObject();
            if (o.has("name") && o.get("name").getAsString().equals(name)) return o.get("state").getAsString();
        }
        return "gone";
    }

    private static int emits(GmServer gm, long after) throws InterruptedException {
        return Gt.fires(gm, after);
    }

    private static int packFormat() {
        //? if >=26.1 {
        /*return net.minecraft.SharedConstants.getCurrentVersion().packVersion(net.minecraft.server.packs.PackType.SERVER_DATA).major();
        *///?} else {
        return net.minecraft.SharedConstants.getCurrentVersion().getPackVersion(net.minecraft.server.packs.PackType.SERVER_DATA);
        //?}
    }

    private static boolean hasFunction(net.minecraft.server.MinecraftServer s, String id) {
        return s.getFunctions().get(net.minecraft.resources.ResourceLocation.parse(id)).isPresent();
    }

    /**
     * The GM's datapack enable and disable run vanilla's reload off the server thread (act/Reloads):
     * the call answers at once ("started"), the pack's function then exists, a rule fires across the reload (the bus is
     * untouched), and disabling removes the function again; each run ends in a reload feed event with its time.
     */
    @GameTest(template = "floor", batch = "gm_rules_reload", timeoutTicks = RELOAD_TICKS)
    public static void reloadRunsOffTheTickAndRulesSurvive(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        java.nio.file.Path pack = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR).resolve("almighty-e62");
        java.nio.file.Files.createDirectories(pack.resolve("data/e62/function"));
        java.nio.file.Files.writeString(pack.resolve("pack.mcmeta"), String.format(Locale.ROOT,
                "{\"pack\":{\"pack_format\":%d,\"min_format\":%d,\"max_format\":%d,\"description\":\"E6.2 test\"}}", packFormat(), packFormat(), packFormat()));
        java.nio.file.Files.writeString(pack.resolve("data/e62/function/hello.mcfunction"), "say hello from a pack\n");
        ServerPlayer p = player(h, "reload-p", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        long after = gm.streams().last();
        // Only this test's block, and gone by itself if the test fails before removing it.
        call(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"reload-rule\",\"when\":{\"pos.0\":%d,\"pos.2\":%d},"
                + "\"then\":[" + Gt.EMIT + "],\"ttl_hours\":0.1}", Gt.BREAK_EVENT, at.getX(), at.getZ()));
        breaks(h, at, p);
        check(emits(gm, after) == 1, "the rule fires before the reload");
        // The owner's own call: datapack enable is server.admin, which the GM unasked never runs (EffectDecisions.ownersLine).
        JsonObject started = gm.dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "command",
                params("{\"commands\":[\"datapack enable \\\"file/almighty-e62\\\"\"]}")).get(1, TimeUnit.SECONDS).getAsJsonArray().get(0).getAsJsonObject();
        check(started.get("ok").getAsBoolean() && started.get("reload").getAsString().equals("started"), "answered at once, off the tick: " + started);
        int[] stage = {0};
        h.succeedWhen(() -> {
            letTheClockRun();
            try {
                if (stage[0] == 0) {
                    // The reload runs in wall time (hundreds of ms); a GameTest tick on 26.x is much shorter.
                    check(hasFunction(server, "e62:hello"), "the pack's function after the reload");
                    breaks(h, at, p);
                    check(emits(gm, after) >= 2, "the rule fired across the reload");
                    gm.dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "command",
                            params("{\"commands\":[\"datapack disable \\\"file/almighty-e62\\\"\"]}")).get(1, TimeUnit.SECONDS);
                    stage[0] = 1;
                    throw new GameTestAssertException("disabling");
                }
                check(!hasFunction(server, "e62:hello"), "disabled: the function is gone");
                boolean told = false;
                for (JsonElement e : gm.streams().read(after, 1000, 0).getAsJsonArray("events")) {
                    JsonObject o = e.getAsJsonObject();
                    if (o.get("type").getAsString().equals("reload") && o.get("ok").getAsBoolean() && o.has("applied_ms")) told = true;
                }
                check(told, "a reload event says when it applied");
                call(gm, "rule.remove", "{\"name\":\"reload-rule\"}");
                server.getPlayerList().remove(p);
                deleteTree(pack);
            } catch (GameTestAssertException e) {
                throw e;
            } catch (Exception e) {
                throw new GameTestAssertException(e.toString());
            }
        });
    }

    //? if neoforge {
    /*
     * NeoForge's GameTest server is not a dedicated server, so vanilla's reload rebuilds its commands without the
     * dedicated-only ones (op, ban, …) the server started with, and other tests use them. A real dedicated server keeps
     * them. So on the test server only, the reload's own command registration gets them back, in the same step: the
     * roots a dedicated tree has and this one lacks are added.
     */
    private static final ThreadLocal<Boolean> BUILDING_DEDICATED = ThreadLocal.withInitial(() -> false);

    static {
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.RegisterCommandsEvent e) -> {
            if (BUILDING_DEDICATED.get() || e.getCommandSelection() != net.minecraft.commands.Commands.CommandSelection.INTEGRATED
                    || !(net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer() instanceof net.minecraft.gametest.framework.GameTestServer)) {
                return;
            }
            BUILDING_DEDICATED.set(true);
            try {
                //? if >=26.4 {
                /*var dedicated = new com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack>();
                net.minecraft.commands.Commands.registerVanillaCommands(dedicated, net.minecraft.commands.Commands.CommandSelection.DEDICATED, e.getBuildContext());
                *///?} else {
                var dedicated = new net.minecraft.commands.Commands(net.minecraft.commands.Commands.CommandSelection.DEDICATED, e.getBuildContext()).getDispatcher();
                //?}
                var root = e.getDispatcher().getRoot();
                for (var child : dedicated.getRoot().getChildren()) {
                    if (root.getChild(child.getName()) == null) root.addChild(child);
                }
            } finally {
                BUILDING_DEDICATED.set(false);
            }
        });
    }
    //?}

    /**
     * A GM datapack is a document the owner writes through {@code file}: a player's request for it is
     * refused (owner by default), the fence refuses a pack touching Almighty's own data (here emptying {@code never_build}),
     * the owner's pack is written out to {@code <world>/datapacks}, enabled through the reload lever and its {@code #load}
     * function runs; {@code undo} of the write takes the pack away and its function is gone after the reload. What the
     * function wrote is not recorded (a pack's functions are not the GM's own operation) and stays.
     */
    @GameTest(template = "floor", batch = "gm_rules_datapack", timeoutTicks = RELOAD_TICKS)
    public static void aGmDatapackIsTheOwnersFencedAndUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        BlockPos mark = h.absolutePos(new BlockPos(5, 2, 5));
        Policy before = gm.policies().current();
        ServerPlayer member = player(h, "pack-member", UUID.randomUUID());
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\""));
            String t = ticket(h, gm, member);
            String pack = "{\"files\":{\"data/e63/function/load.mcfunction\":\"setblock " + mark.getX() + " " + mark.getY() + " " + mark.getZ()
                    + " minecraft:gold_block\\n\",\"data/minecraft/tags/function/load.json\":\"{\\\"values\\\":[\\\"e63:load\\\"]}\"}}";
            JsonObject write = new JsonObject();
            write.addProperty("action", "write");
            write.addProperty("path", "datapacks/e63");
            write.addProperty("text", pack);
            write.addProperty("for", t);
            check(refused(gm, "file", write.toString()).status() == 403, "a member's request writes no datapack");
            JsonObject fenced = new JsonObject();
            fenced.addProperty("action", "write");
            fenced.addProperty("path", "datapacks/e63fence");
            fenced.addProperty("text", "{\"files\":{\"data/almighty/tags/block/never_build.json\":\"{\\\"replace\\\":true,\\\"values\\\":[]}\"}}");
            RpcException fence = assertRefused(() -> gm.dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "file", fenced).join());
            check(fence.status() == 400 && fence.getMessage().contains("never writes Almighty's own data"), "the fence: " + fence.getMessage());
            // Start-up data (a dimension type, a worldgen tag) is the owner's code, written now and acting from the
            // next start (docs/features/packs.md); the pack's answer says so.
            JsonObject startUp = new JsonObject();
            startUp.addProperty("action", "write");
            startUp.addProperty("path", "datapacks/e63startup");
            for (String path : new String[] {"data/minecraft/dimension_type/overworld.json", "data/minecraft/tags/worldgen/biome/is_ocean.json"}) {
                startUp.addProperty("text", "{\"files\":{\"" + path + "\":\"{}\"}}");
                JsonObject later = gm.dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "file", startUp).join().getAsJsonObject();
                check(later.toString().contains("at_next_start") && later.get("at_next_start").toString().contains(path)
                        && later.get("classified").toString().contains("\"code\""), "start-up data: " + later);
            }
            JsonObject gone = new JsonObject();
            gone.addProperty("action", "write");
            gone.addProperty("path", "datapacks/e63startup");
            gone.addProperty("text", "");
            gm.dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "file", gone).join();
            // A function line the deny list refuses (stop, forceload, a crash-sized game rule) is refused in a pack too,
            // whoever writes it.
            for (String line : new String[] {"stop", "forceload add 0 0", "gamerule " + Gt.RULES[1] + " 100000"}) {
                fenced.addProperty("text", "{\"files\":{\"data/e63/function/load.mcfunction\":\"" + line + "\"}}");
                RpcException denied = assertRefused(() -> gm.dispatch().invoke(ua.zentix.almighty.bridge.Caller.INTERNAL, "file", fenced).join());
                check(denied.status() == 400, "a pack's " + line + ": " + denied.getMessage());
            }
        } finally {
            gm.policies().set(before);
            server.getPlayerList().remove(member);
        }
        JsonObject owner = new JsonObject();
        owner.addProperty("action", "write");
        owner.addProperty("path", "datapacks/e63");
        owner.addProperty("text", "{\"files\":{\"data/e63/function/load.mcfunction\":\"setblock " + mark.getX() + " " + mark.getY() + " " + mark.getZ()
                + " minecraft:gold_block\\n\",\"data/minecraft/tags/function/load.json\":\"{\\\"values\\\":[\\\"e63:load\\\"]}\"}}");
        GmGameTests.call(h, "file", owner).join();
        // File list shows the GM's datapack documents under the path file takes.
        JsonObject listed = GmGameTests.call(h, "file", GmGameTests.params("{\"action\":\"list\"}")).join().getAsJsonObject();
        check(listed.toString().contains("\"path\":\"datapacks/e63\""), "file list shows the pack: " + listed);
        // One file of it by itself, in parts from an offset, with the pack's version.
        JsonObject whole = GmGameTests.call(h, "file", GmGameTests.params("{\"action\":\"read\",\"path\":\"datapacks/e63\"}")).join().getAsJsonObject();
        JsonObject one = GmGameTests.call(h, "file", GmGameTests.params("{\"action\":\"read\",\"path\":\"datapacks/e63/data/e63/function/load.mcfunction\",\"offset\":3}")).join().getAsJsonObject();
        check(one.get("text").getAsString().startsWith("block ") && one.get("version").equals(whole.get("version")) && !one.has("next_offset"), "one file: " + one);
        long writeChange = -1;
        for (JsonElement c : gm.journal().list(10)) {
            JsonObject o = c.getAsJsonObject();
            if (o.get("method").getAsString().equals("file") && writeChange < 0) writeChange = o.get("id").getAsLong();
        }
        check(writeChange > 0, "the write is a change: " + gm.journal().list(3));
        check(java.nio.file.Files.isRegularFile(server.getWorldPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR)
                .resolve("almighty-e63/data/e63/function/load.mcfunction")), "written out to the world's datapacks");
        // Written but not enabled, so on the world's disabled list: vanilla never turns it on by itself.
        check(server.getWorldData().getDataConfiguration().dataPacks().getDisabled().contains("file/almighty-e63"),
                "a written pack waits disabled: " + server.getWorldData().getDataConfiguration().dataPacks().getDisabled());
        GmGameTests.call(h, "command", GmGameTests.params("{\"commands\":[\"datapack enable \\\"file/almighty-e63\\\"\"]}")).join();
        long change = writeChange;
        int[] stage = {0};
        h.succeedWhen(() -> {
            letTheClockRun();
            try {
                if (stage[0] == 0) {
                    // The reload runs in wall time; the pack's #load runs once it applied.
                    check(hasFunction(server, "e63:load") && h.getLevel().getBlockState(mark).is(Blocks.GOLD_BLOCK), "the pack's #load ran");
                    GmGameTests.call(h, "undo", GmGameTests.params("{\"change\":%d}", change)).join();
                    stage[0] = 1;
                    throw new GameTestAssertException("undoing");
                }
                check(!hasFunction(server, "e63:load"), "undone: the pack is gone after the reload");
                check(h.getLevel().getBlockState(mark).is(Blocks.GOLD_BLOCK), "what its function wrote is not undone");
                check(!java.nio.file.Files.exists(server.getWorldPath(net.minecraft.world.level.storage.LevelResource.DATAPACK_DIR).resolve("almighty-e63")),
                        "its folder is gone");
                h.getLevel().setBlockAndUpdate(mark, Blocks.AIR.defaultBlockState());
            } catch (GameTestAssertException e) {
                throw e;
            } catch (Exception e) {
                throw new GameTestAssertException(e.toString());
            }
        });
    }

    /**
     * What a GM datapack defines is decided by kind with the writer's rights, as their own calls are: a member's
     * pack giving others a never-given item or harming others is refused, plain building passes, the owner's passes.
     */
    @GameTest(template = "floor", batch = "gm_rule_pack_kinds")
    public static void aPacksKindsAreDecidedWithTheWritersRights(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var agent = ua.zentix.almighty.bridge.Agents.of(java.util.Map.of("gm", "g".repeat(32))).get("gm");
        var member = new ua.zentix.almighty.policy.Gate.Rights("gm", ua.zentix.almighty.policy.Role.OWNER, ua.zentix.almighty.policy.Role.MEMBER, null);
        var owner = new ua.zentix.almighty.policy.Gate.Rights("gm", ua.zentix.almighty.policy.Role.OWNER, ua.zentix.almighty.policy.Role.OWNER, null);
        gm.effectDecisions().decideKinds(member, java.util.Set.of("blocks"), "Not written");
        gm.effectDecisions().decideKinds(owner, java.util.Set.of("items.never_give", "others.harm"), "Not written");
        for (String k : java.util.List.of("items.never_give", "others.harm", "content.unchecked")) {
            try {
                gm.effectDecisions().decideKinds(member, java.util.Set.of(k), "Not written");
                throw new GameTestAssertException("a member's pack with " + k + " was let through");
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                if (e.status() != 403) throw new GameTestAssertException(k + ": " + e);
            }
        }
        check(agent != null, "agent");
        h.succeed();
    }

    /**
     * What a GM pack defines is classified when it is written, with the mod's own classifiers,
     * so the kinds exist before anyone lifts the pack row, whoever is online when it is written: a recipe outputting a command block is
     * {@code items.never_give}; a {@code #minecraft:tick} function summoning a wither is {@code summon.never_summon} and
     * runs every tick; {@code file read} and {@code /almighty check pack} show the same.
     */
    @GameTest(template = "floor", batch = "gm_rules_datapack_kinds")
    public static void aGmDatapackIsClassifiedWhenWritten(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        JsonObject files = new JsonObject();
        files.addProperty("data/e64/recipe/cb.json", "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[{\"item\":\"minecraft:dirt\"}],"
                + "\"result\":{\"id\":\"minecraft:command_block\",\"count\":1}}");
        files.addProperty("data/e64/function/tick.mcfunction", "# every tick\nsummon minecraft:wither ~ ~300 ~\nkill @a[tag=e64nobody]\n");
        files.addProperty("data/minecraft/tags/function/tick.json", "{\"values\":[\"e64:tick\"]}");
        // An item modifier and an advancement's rewards are what the pack gives too.
        files.addProperty("data/e64/item_modifier/god.json", "{\"function\":\"minecraft:set_enchantments\",\"enchantments\":{\"minecraft:sharpness\":255}}");
        files.addProperty("data/e64/advancement/free.json", "{\"criteria\":{\"t\":{\"trigger\":\"minecraft:tick\"}},"
                + "\"rewards\":{\"loot\":[\"minecraft:chests/end_city_treasure\"],\"experience\":100000,\"function\":\"e64:each\"}}");
        // A function runs as whoever calls it: @s may be a player; an item kill stays the runner's own.
        files.addProperty("data/e64/function/each.mcfunction", "kill @s\n");
        files.addProperty("data/e64/function/tidy.mcfunction", "kill @e[type=minecraft:item]\n");
        // #890: what a command may name by its id holds the tick as the same written in the command would.
        files.addProperty("data/e64/predicate/big.json", "{\"condition\":\"minecraft:value_check\",\"value\":{\"type\":\"minecraft:binomial\",\"n\":2147483647,\"p\":0.5},\"range\":{\"min\":0}}");
        files.addProperty("data/e64/predicate/small.json", "{\"condition\":\"minecraft:value_check\",\"value\":{\"type\":\"minecraft:binomial\",\"n\":10,\"p\":0.5},\"range\":{\"min\":0}}");
        files.addProperty("data/e64/item_modifier/far.json", "{\"function\":\"minecraft:exploration_map\",\"search_radius\":2147483647}");
        JsonObject pack = new JsonObject();
        pack.add("files", files);
        JsonObject write = new JsonObject();
        write.addProperty("action", "write");
        write.addProperty("path", "datapacks/e64");
        write.addProperty("text", pack.toString());
        // The classifier stops at 50 ms of the server thread (cut_short) and the write keeps that answer. This is about the
        // kinds, so its clock stands here; then it runs out at the second line it reads.
        var server = h.getLevel().getServer();
        long[] nanos = {0, 0};
        var before = gm.dataPacks().classifier(f -> ua.zentix.almighty.packs.PackKinds.classify(server, gm.effects(), f, () -> nanos[0] += nanos[1]));
        try {
            JsonObject out = GmGameTests.call(h, "file", write).join().getAsJsonObject();
            JsonObject c = out.getAsJsonObject("classified");
            check(c != null, "the write says what the pack defines: " + out);
            String kinds = c.get("kinds").toString();
            check(kinds.contains("items.never_give"), "a command block from a recipe: " + c);
            check(kinds.contains("summon.never_summon"), "a wither from a function: " + c);
            // Whoever is online when it is written, a selector over players may hit others when it runs.
            check(kinds.contains("others.harm"), "kill @a matching nobody now still harms others later: " + c);
            // What undo cannot restore in a pack is principle 5's, decided by the owner's row as a command's is.
            check(kinds.contains("undoable.none"), "a kill of others in a pack is the owner's first: " + c);
            check(c.getAsJsonObject("files").get("data/e64/recipe/cb.json").toString().contains("items.never_give"), "per file: " + c);
            check(c.getAsJsonObject("runs").get("tick").toString().contains("e64:tick"), "runs every tick: " + c);
            check(c.getAsJsonObject("runs").get("reward").toString().contains("e64:each"), "runs as a reward: " + c);
            check(c.getAsJsonObject("files").get("data/e64/function/each.mcfunction").toString().contains("undoable.none"), "kill @s in a function: " + c);
            // Nothing a pack's function changes is recorded, so even an item kill is the owner's to decide below the owner.
            var tidy = c.getAsJsonObject("files").get("data/e64/function/tidy.mcfunction");
            check(tidy != null && tidy.toString().contains("undoable.none"), "an item kill in a pack is not undoable either: " + c);
            check(c.getAsJsonObject("files").get("data/e64/item_modifier/god.json").toString().contains("items.custom"), "an item modifier: " + c);
            for (String big : java.util.List.of("predicate/big", "item_modifier/far")) {
                check(String.valueOf(c.getAsJsonObject("files").get("data/e64/" + big + ".json")).contains("content.unchecked"), "a loop without end, " + big + ": " + c);
            }
            check(!c.getAsJsonObject("files").has("data/e64/predicate/small.json"), "ten rolls are nothing: " + c);
            String adv = c.getAsJsonObject("files").get("data/e64/advancement/free.json").toString();
            check(adv.contains("loot.table") && adv.contains("others.give"), "an advancement's rewards: " + c);
            JsonObject read = new JsonObject();
            read.addProperty("action", "read");
            read.addProperty("path", "datapacks/e64");
            check(GmGameTests.call(h, "file", read).join().getAsJsonObject().getAsJsonObject("classified").equals(c), "read shows the same");
            check(ua.zentix.almighty.command.AlmightyCommand.checkPack(server.createCommandSourceStack().withSuppressedOutput(), "e64") == 1,
                    "/almighty check pack shows it");
            nanos[1] = 30_000_000L;
            JsonObject cut = gm.dataPacks().classify(pack.toString());
            check(cut.has("cut_short") && cut.get("kinds").toString().contains("content.unchecked"), "past its time the rest is unchecked: " + cut);
        } finally {
            gm.dataPacks().classifier(before);
            // Gone again: an empty text removes the pack (it was never enabled).
            write.addProperty("text", "");
            GmGameTests.call(h, "file", write).join();
        }
        h.succeed();
    }

    private static RpcException assertRefused(java.util.concurrent.Callable<?> call) {
        try {
            call.call();
        } catch (RpcException e) {
            return e;
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) return r;
            throw new GameTestAssertException("refused with " + e.getCause());
        } catch (Exception e) {
            throw new GameTestAssertException("refused with " + e);
        }
        throw new GameTestAssertException("allowed");
    }

    private static void deleteTree(java.nio.file.Path root) throws java.io.IOException {
        try (var walk = java.nio.file.Files.walk(root)) {
            for (java.nio.file.Path f : walk.sorted(java.util.Comparator.reverseOrder()).toList()) java.nio.file.Files.deleteIfExists(f);
        }
    }

    /**
     * A declarative rule's command writes are journaled (one change per rule, collecting up to a
     * minute), listed in `changes` and reverted by `undo {change}` like a call's.
     */
    @GameTest(template = "floor", batch = "gm_rules_journal", timeoutTicks = 200)
    public static void ruleCommandWritesAreJournaled(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "rule-journal", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3)), mark = h.absolutePos(new BlockPos(6, 2, 6));
        long[] change = new long[1];
        try {
            call(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"journal-rule\",\"then\":[{\"command\":"
                    + "\"setblock %d %d %d minecraft:gold_block\"}]}", Gt.BREAK_EVENT, mark.getX(), mark.getY(), mark.getZ()));
            breaks(h, at, p);
            check(h.getLevel().getBlockState(mark).is(Blocks.GOLD_BLOCK), "the rule's command ran");
            gm.ruleChanges().close();
            JsonObject newest = gm.journal().list(1).get(0).getAsJsonObject();
            check(newest.get("method").getAsString().equals("rule journal-rule") && newest.get("agent").getAsString().equals("gm")
                    && newest.get("positions").getAsLong() == 1, "the rule's write is a change of its creator: " + newest);
            change[0] = newest.get("id").getAsLong();
            check(call(gm, "changes", "{\"limit\":5}").toString().contains("rule journal-rule"), "listed by changes");
            call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", change[0]));
        } finally {
            try {
                call(gm, "rule.remove", "{\"name\":\"journal-rule\"}");
            } catch (Exception ignored) {
                // Not added.
            }
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeedWhen(() -> {
            check(h.getLevel().getBlockState(mark).isAir(), "reverted: " + h.getLevel().getBlockState(mark));
            check(gm.journal().describe(change[0]).has("undone_by"), "marked undone");
        });
    }

    /**
     * What a rule's commands set for the whole server comes back with its change as after a call: a setting, set again and again,
     * goes back to what it was before the first fire, and a team and a boss bar it added go.
     */
    @GameTest(template = "floor", batch = "gm_rule_settings_undone", timeoutTicks = 100)
    public static void aRulesSettingsAreUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        ServerPlayer p = player(h, "rule-settings", UUID.randomUUID());
        List<String> kinds = List.of("difficulty", "weather", "gamerule " + Gt.RULES[1], "worldborder");
        List<String> before = kinds.stream().map(k -> ua.zentix.almighty.world.Globals.fingerprint(server, k)).toList();
        String difficulty = before.get(0).equals("hard") ? "easy" : "hard", weather = before.get(1).equals("rain") ? "thunder" : "rain";
        try {
            callOwner(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"pb2-settings\",\"then\":[{\"command\":\"difficulty %s\"},"
                    + "{\"command\":\"weather %s\"},{\"command\":\"gamerule %s 7\"},{\"command\":\"gamerule %s 8\"},{\"command\":\"team add pb2rule\"},{\"command\":\"scoreboard objectives add pb2rule dummy\"},{\"command\":\"worldborder set 1500\"},"
                    + "{\"command\":\"execute positioned 0 64 0 run bossbar add almighty:pb2rule \\\"Bar\\\"\"}]}",
                    Gt.BREAK_EVENT, difficulty, weather, Gt.RULES[1], Gt.RULES[1]));
            breaks(h, h.absolutePos(new BlockPos(3, 2, 3)), p);
            breaks(h, h.absolutePos(new BlockPos(3, 2, 3)), p);
            check(ua.zentix.almighty.world.Globals.fingerprint(server, kinds.get(2)).equals("8")
                    && ua.zentix.almighty.world.Globals.fingerprint(server, "difficulty").equals(difficulty)
                    && Gt.teams(server).contains("pb2rule"), "the rule ran");
            gm.ruleChanges().close();
            JsonObject change = gm.journal().list(5).asList().stream().map(JsonElement::getAsJsonObject)
                    .filter(o -> o.get("method").getAsString().equals("rule pb2-settings")).findFirst().orElseThrow();
            check(!change.has("undo"), "its change is whole: " + change);
            JsonElement undone = callOwner(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", change.get("id").getAsLong()));
            check(kinds.stream().map(k -> ua.zentix.almighty.world.Globals.fingerprint(server, k)).toList().equals(before), "back to " + before + ": " + undone);
            check(!Gt.teams(server).contains("pb2rule") && !Gt.objectives(server).contains("pb2rule")
                    && !Gt.bossbars(server).contains("almighty:pb2rule"), "the team and the bar are gone: " + undone);
        } finally {
            callOwner(gm, "rule.remove", "{\"name\":\"pb2-settings\"}");
            for (String c : List.of("difficulty " + before.get(0), "weather " + before.get(1), "gamerule " + Gt.RULES[1] + " " + before.get(2),
                    "team remove pb2rule", "scoreboard objectives remove pb2rule", "worldborder set " + before.get(3).substring(before.get(3).lastIndexOf(',') + 1), "bossbar remove almighty:pb2rule")) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), c);
            }
            server.getPlayerList().remove(p);
        }
        h.succeed();
    }

    /**
     * A script rule's fires go to the rule's journal change: its commands are recorded (each at the command) and
     * undone; its own Java write is not recorded (undo reverts what the GM's own operations recorded), so the change
     * says it is partial ({@code script}) and that block stays.
     */
    @GameTest(template = "floor", batch = "gm_rules_script_journal", timeoutTicks = 200)
    public static void scriptRuleWritesAreJournaled(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "rule-script-journal", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3)), mark = h.absolutePos(new BlockPos(6, 2, 6)), own = h.absolutePos(new BlockPos(7, 2, 6));
        long[] change = new long[1];
        try {
            JsonObject spec = new JsonObject();
            spec.addProperty("on", Gt.BREAK_EVENT);
            spec.addProperty("name", "script-journal");
            spec.add("then", step(String.format(Locale.ROOT,
                    "gm.command('setblock %d %d %d minecraft:gold_block'); event.level.setBlock(new BlockPos(%d, %d, %d), Blocks.DIAMOND_BLOCK.defaultBlockState(), 3)",
                    mark.getX(), mark.getY(), mark.getZ(), own.getX(), own.getY(), own.getZ())));
            callOwner(gm, "rule.add", spec.toString());
            breaks(h, at, p);
            check(h.getLevel().getBlockState(mark).is(Blocks.GOLD_BLOCK) && h.getLevel().getBlockState(own).is(Blocks.DIAMOND_BLOCK), "the rule's script wrote");
            // The recording cost per fire: entering and leaving a change around an empty fire.
            ua.zentix.almighty.audit.Journal.Change bench = gm.journal().begin("gm", "bench", null);
            int n = 200_000;
            long t0 = System.nanoTime();
            for (int i = 0; i < n; i++) ua.zentix.almighty.audit.Journal.with(bench, () -> null);
            System.out.println("E3.5 recording cost per fire: " + (System.nanoTime() - t0) / n + " ns (Journal.with around an empty fire)");
            bench.release();
            gm.ruleChanges().close();
            JsonObject newest = gm.journal().list(5).asList().stream().map(e -> e.getAsJsonObject())
                    .filter(o -> o.get("method").getAsString().startsWith("rule ")).findFirst().orElseThrow();
            check(newest.get("method").getAsString().equals("rule script-journal") && newest.get("positions").getAsLong() == 1,
                    "the script's command is a change of its rule, its own write is not recorded: " + newest);
            check(newest.has("script") && "partial".equals(newest.get("undo").getAsString()), "the change says it is partial: " + newest);
            change[0] = newest.get("id").getAsLong();
            call(gm, "undo", String.format(Locale.ROOT, "{\"change\":%d,\"wait\":0}", change[0]));
        } finally {
            try {
                call(gm, "rule.remove", "{\"name\":\"script-journal\"}");
            } catch (Exception ignored) {
                // Not added.
            }
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeedWhen(() -> {
            check(h.getLevel().getBlockState(mark).isAir(), "reverted: " + h.getLevel().getBlockState(mark));
            check(gm.journal().describe(change[0]).has("undone_by"), "marked undone");
            check(h.getLevel().getBlockState(own).is(Blocks.DIAMOND_BLOCK), "the script's own write stays: " + h.getLevel().getBlockState(own));
            h.getLevel().setBlockAndUpdate(own, Blocks.AIR.defaultBlockState());
        });
    }

    /**
     * A script is an action of the declarative rule, so when stands beside it: a condition that
     * does not hold keeps the script from running.
     */
    @GameTest(template = "floor", batch = "gm_rules_script_when", timeoutTicks = 100)
    public static void aScriptRuleObeysWhen(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "rule-script-when", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3)), mark = h.absolutePos(new BlockPos(6, 2, 6));
        try {
            JsonObject spec = new JsonObject();
            spec.addProperty("on", Gt.BREAK_EVENT);
            spec.addProperty("name", "script-when");
            spec.add("when", com.google.gson.JsonParser.parseString("{\"player.name\": \"somebody-else\"}"));
            spec.add("then", step(String.format(Locale.ROOT,
                    "event.level.setBlock(new BlockPos(%d, %d, %d), Blocks.GOLD_BLOCK.defaultBlockState(), 3)", mark.getX(), mark.getY(), mark.getZ())));
            JsonObject added = callOwner(gm, "rule.add", spec.toString()).getAsJsonObject();
            check(added.toString().contains("script"), "a script rule with when is accepted: " + added);
            breaks(h, at, p);
            check(h.getLevel().getBlockState(mark).isAir(), "the condition does not hold: the script did not run");
        } finally {
            try {
                call(gm, "rule.remove", "{\"name\":\"script-when\"}");
            } catch (Exception ignored) {
                // Not added.
            }
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    /**
     * A rule that delivers to a mind leaves a note on its inbox {@code mind/<m>} with the
     * event's fields (origin note, the rule as its source), handed to the host; nothing of it reaches another stream.
     */
    @GameTest(template = "floor", batch = "gm_rules_note", timeoutTicks = 200)
    public static void aDeliverIsANoteToTheMind(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        java.util.List<ServerPlayer> players = new java.util.ArrayList<>();
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        Caller judge = GM.withMind("note-judge");
        try {
            gm.minds().open(new ua.zentix.almighty.mind.Minds.Opening("note-judge", "agent:gm", null, null, null,
                    java.util.List.of(), java.util.Set.of(), "You watch the floor.", null, null, 0, 0, false, 60, null));
            long before = gm.streams().last();
            GmGameTests.now(gm.dispatch().invoke(judge, "rule.add", params(String.format(Locale.ROOT,
                    "{\"on\":\"%s\",\"name\":\"note-mind\",\"then\":[{\"deliver\":\"mind/note-judge\",\"note\":\"A block was broken\"}]}",
                    Gt.BREAK_EVENT))));
            for (int i = 0; i < 3; i++) {
                ServerPlayer p = player(h, "ntburst" + i, UUID.randomUUID());
                players.add(p);
                breaks(h, at, p);
            }
            int notes = 0;
            for (JsonObject o : gm.streams().stream("mind/note-judge", before)) {
                if (o.get("type").getAsString().equals("note") && o.get("rule").getAsString().equals("note-mind")) {
                    notes++;
                    check(o.get("origin").getAsString().equals("note"), "a rule's note is origin note: " + o);
                    check(o.get("event").toString().contains("ntburst"), "the event's fields travel with the note: " + o);
                }
            }
            check(notes == 3, "one note per fire on the mind's inbox: " + notes);
            int items = 0;
            for (JsonElement e : gm.minds().host().poll(null, 0).getAsJsonArray("items")) {
                JsonObject o = e.getAsJsonObject();
                if (o.get("kind").getAsString().equals("note") && o.get("mind").getAsString().equals("note-judge")) items++;
            }
            check(items == 3, "the host is handed each note: " + items);
            // A rule's say to a mind carries who made the rule and whose words it repeats, as its deliver does.
            UUID maker = UUID.randomUUID(), author = UUID.randomUUID();
            JsonObject heard = params("{\"type\":\"line\",\"player\":\"nt-author\",\"uuid\":\"" + author + "\",\"text\":\"let me in\",\"untrusted\":[\"text\"]}");
            gm.ruleActions().say(new ua.zentix.almighty.rules.Declarative.Creator("gm", maker, "nt-maker"), "note-say",
                    params("{\"d\":[{\"to\":\"mind/note-judge\",\"text\":\"let me in\"}]}").getAsJsonArray("d"), heard);
            gm.minds().host().poll(null, 0);
            check(gm.minds().work("note-judge").getLast().by().stream().map(a -> a.person()).toList().equals(java.util.List.of(maker, author)),
                    "both bound it: " + gm.minds().work("note-judge"));
            for (JsonElement e : gm.streams().read(before, 4096, 0).getAsJsonArray("events")) {
                JsonObject o = e.getAsJsonObject();
                check(!o.has("rule") || !o.get("rule").getAsString().equals("note-mind") || o.get("stream").getAsString().equals("mind/note-judge")
                        || o.get("type").getAsString().startsWith("rule."), "the note is only on the mind's inbox: " + o);
            }
        } finally {
            // Closing the mind stops its tree: its rule goes with it.
            if (gm.minds().close("note-judge", "test") && gm.scopes().exists("mind:note-judge")) {
                gm.scopes().stop("mind:note-judge", null, "test", false);
            }
            for (ServerPlayer p : players) h.getLevel().getServer().getPlayerList().remove(p);
        }
        check(gm.rules().describe().toString().indexOf("note-mind") < 0, "closing the mind removed its rule");
        h.succeed();
    }

    /** A rule past its time budget (budget_ms) turns itself off and appends rule.off to system with the reason. */
    @GameTest(template = "floor", batch = "gm_rules_budget", timeoutTicks = 200)
    public static void aRulePastItsBudgetTurnsOff(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        callOwner(gm, "rule.add", "{\"on\":\"tick:1\",\"name\":\"over-budget\",\"budget_ms\":0.1,"
                + "\"then\":[{\"script\":\"long t = System.nanoTime(); while (System.nanoTime() - t < 5_000_000L) {}\"}]}");
        h.startSequence()
                .thenWaitUntil(() -> check("off".equals(state(gm, "over-budget")), "still on: " + state(gm, "over-budget")))
                .thenExecute(() -> {
                    boolean off = false;
                    for (JsonObject o : gm.streams().stream("system", after)) {
                        if (o.get("type").getAsString().equals("rule.off") && o.toString().contains("over-budget")) {
                            off = true;
                            check(o.toString().contains("budget_ms"), "rule.off says why: " + o);
                        }
                    }
                    check(off, "no rule.off on system");
                    try {
                        call(gm, "rule.remove", "{\"name\":\"over-budget\"}");
                    } catch (Exception ignored) {
                        // Gone already.
                    }
                })
                .thenSucceed();
    }

    /**
     * Code that runs for the first time costs much more than later, and not only in a rule's first run: a fire that computes past
     * the whole window's budget, the script stopped at its limit, does not turn the rule off. The loop on the thread's CPU
     * time stands in for linking and loading, whose time depends on the machine.
     */
    @GameTest(template = "floor", batch = "gm_rules_cold_start", timeoutTicks = 200)
    public static void aColdStartDoesNotTurnARuleOff(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        callOwner(gm, "rule.add", "{\"on\":\"tick:1\",\"name\":\"cold-start\",\"persist\":false,\"budget_ms\":2.5,"
                + "\"then\":[{\"script\":\"state.coldRuns = (state.coldRuns ?: 0) + 1; long t = ua.zentix.almighty.work.CpuTime.nanos();"
                + " while (state.coldRuns == 2 && ua.zentix.almighty.work.CpuTime.nanos() - t < 200_000_000L) {}\"}]}");
        Runnable cleanup = () -> {
            remove(gm, "cold-start");
            gm.state().remove("coldRuns");
        };
        h.runAtTickTime(195, cleanup);
        h.startSequence()
                .thenWaitUntil(() -> check(gm.state().get("coldRuns") instanceof Integer n && n >= 40 || "off".equals(state(gm, "cold-start")), "still running"))
                .thenExecute(() -> {
                    try {
                        check("on".equals(state(gm, "cold-start")), "turned off in run " + gm.state().get("coldRuns"));
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /**
     * A pause of the whole JVM inside a fire is not the rule's: longer than the rule's budget of the whole window and its
     * deadline of one run, it neither turns the rule off nor is its error. A collection the script asks for stands in for
     * one that comes by itself: every thread stands and this one uses no CPU.
     */
    @GameTest(template = "floor", batch = "gm_rules_jvm_pause", timeoutTicks = 200)
    public static void aPauseOfTheJvmIsNotTheRules(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        // The first run links Groovy's calls and is not timed: the third pauses.
        callOwner(gm, "rule.add", "{\"on\":\"tick:1\",\"name\":\"jvm-pause\",\"persist\":false,\"budget_ms\":2.5,"
                + "\"then\":[{\"script\":\"state.pauseRuns = (state.pauseRuns ?: 0) + 1; long t = System.nanoTime();"
                + " while (state.pauseRuns == 3 && System.nanoTime() - t < 60_000_000L) System.gc(); if (state.pauseRuns == 3) state.pauseMs = (System.nanoTime() - t) / 1e6\"}]}");
        Runnable cleanup = () -> {
            remove(gm, "jvm-pause");
            gm.state().remove("pauseRuns");
            gm.state().remove("pauseMs");
        };
        h.runAtTickTime(195, cleanup);
        h.startSequence()
                .thenWaitUntil(() -> check(gm.state().get("pauseRuns") instanceof Integer n && n >= 40 || "off".equals(state(gm, "jvm-pause")), "still running"))
                .thenExecute(() -> {
                    try {
                        java.util.List<JsonObject> said = gm.streams().stream("system", after).stream().filter(o -> o.toString().contains("jvm-pause")
                                && o.get("type").getAsString().matches("rule\\.(off|error|slow)")).toList();
                        check("on".equals(state(gm, "jvm-pause")) && said.isEmpty(), "charged with a pause of "
                                + gm.state().get("pauseMs") + " ms: " + said);
                    } finally {
                        cleanup.run();
                    }
                })
                .thenSucceed();
    }

    /** A rule that waits holds the tick without computing: it turns off too, with a reason that says so. */
    @GameTest(template = "floor", batch = "gm_rules_waits", timeoutTicks = 200)
    public static void aRuleThatWaitsEachTimeTurnsOff(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        callOwner(gm, "rule.add", "{\"on\":\"tick:1\",\"name\":\"waits\",\"persist\":false,\"budget_ms\":0.5,"
                + "\"then\":[{\"script\":\"java.util.concurrent.locks.LockSupport.parkNanos(15_000_000L)\"}]}");
        h.runAtTickTime(195, () -> remove(gm, "waits"));
        h.startSequence()
                .thenWaitUntil(() -> check("off".equals(state(gm, "waits")), "still on: " + state(gm, "waits")))
                .thenExecute(() -> {
                    remove(gm, "waits");
                    check(gm.streams().stream("system", after).stream().anyMatch(o -> o.get("type").getAsString().equals("rule.off")
                            && o.toString().contains("waits") && o.toString().contains("without computing")), "rule.off says why");
                })
                .thenSucceed();
    }

    private static void remove(GmServer gm, String name) {
        try {
            call(gm, "rule.remove", "{\"name\":\"" + name + "\"}");
        } catch (Exception ignored) {
            // Gone already.
        }
    }

    /**
     * An owner's declarative rule file past its budget stays on and is told on system as rule.slow: the default route
     * is one, and a burst of lines must not switch routing off for everyone (found on CI: a flood test turned the default
     * route off). A scripted owner file still turns off (the owner's code can hold the tick; aRulePastItsBudgetTurnsOff).
     */
    @GameTest(template = "floor", batch = "gm_rules_budget_file", timeoutTicks = RELOAD_TICKS)
    public static void anOwnersRuleFilePastItsBudgetStaysOn(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        java.nio.file.Path file = gm.rulesDir().resolve("slow-file.json");
        java.nio.file.Files.deleteIfExists(file);
        // The folder is read at most every 2 s of wall-clock time, while an idle GameTest server runs ticks unthrottled:
        // the timeout is the reload tests' (RELOAD_TICKS). Eight fills of 32,768 air blocks with air above the floor, in
        // the test's own chunk column: nothing changes, and each tick costs well past 0.1 ms on any machine (four fills
        // of 1,024 blocks were under it on a fast CI runner for 26.3, so no rule.slow came).
        BlockPos a = h.absolutePos(new BlockPos(0, 6, 0)), b = h.absolutePos(new BlockPos(15, 133, 15));
        String fill = "{\"command\": \"fill " + a.getX() + " " + a.getY() + " " + a.getZ() + " " + b.getX() + " " + b.getY() + " " + b.getZ()
                + " minecraft:air replace minecraft:air\"}";
        java.nio.file.Files.createDirectories(file.getParent());
        java.nio.file.Files.writeString(file, "{\"name\": \"slow-file\", \"on\": \"tick:1\", \"budget_ms\": 0.1, \"then\": ["
                + String.join(", ", java.util.Collections.nCopies(8, fill)) + "]}");
        Runnable cleanup = () -> {
            try {
                java.nio.file.Files.deleteIfExists(file);
            } catch (java.io.IOException ignored) {
                // Deleted again at the next run's start.
            }
        };
        h.startSequence()
                .thenWaitUntil(() -> {
                    letTheClockRun();
                    boolean slow = gm.streams().stream("system", after).stream()
                            .anyMatch(o -> o.get("type").getAsString().equals("rule.slow") && o.toString().contains("slow-file"));
                    check(slow, "no rule.slow yet");
                })
                .thenExecute(() -> {
                    try {
                        check("on".equals(state(gm, "slow-file")), "the owner's file stays on: " + state(gm, "slow-file"));
                        check(gm.streams().stream("system", after).stream()
                                .noneMatch(o -> o.get("type").getAsString().equals("rule.off") && o.toString().contains("slow-file")), "no rule.off");
                    } finally {
                        cleanup.run();
                    }
                })
                .thenWaitUntil(() -> {
                    letTheClockRun();
                    check(!gm.rules().describe().toString().contains("slow-file"), "the file's rule is gone with the file");
                })
                .thenSucceed();
    }

    /** Below owner, a rule that writes event fields to the feed (they carry players' places) needs observe.players. */
    @GameTest(template = "floor", batch = "gm_rules_fields")
    public static void fieldRulesNeedObservePlayers(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nfloor = \"builder\"\n"));
            RpcException e = refused(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT
                    + "\",\"name\":\"watch\",\"then\":[{\"say\":[{\"to\":\"out/gm-test\",\"text\":\"{x} {z}\"}]}]}");
            check(e.status() == 403 && e.getMessage().contains("observe.players"), "a builder's field rule: " + e.getMessage());
        } finally {
            gm.policies().set(before);
        }
        h.succeed();
    }

    /**
     * Pausing one agent stops its rules, not only its builds (contributing/architecture/journal.md, "Pause"); and a rule without a script on
     * command events never puts a player's private message into the feed (the feed's own filter, FeedListeners).
     */
    @GameTest(template = "floor", batch = "gm_rules_pause")
    public static void pausedAgentsRulesStopAndPrivateCommandsStayOut(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "rule-watcher", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        try {
            call(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"watch-break\",\"then\":[" + Gt.EMIT + "]}");
            long after = gm.streams().last();
            gm.pause().pause("gm");
            breaks(h, at, p);
            check(emits(gm, after) == 0, "a paused agent's rule ran");
            gm.pause().resume("gm");
            breaks(h, at, p);
            check(emits(gm, after) == 1, "the rule after resume: " + emits(gm, after));
            // Pause of all stops every rule an agent made, this owner-floor agent's too; a rule the
            // server itself made (internal: the console's, no agent) runs on.
            BlockPos mark = h.absolutePos(new BlockPos(6, 2, 6));
            GmGameTests.call(h, "rule.add", GmGameTests.params("{\"on\":\"%s\",\"name\":\"watch-break-internal\",\"then\":"
                    + "[{\"command\":\"setblock %d %d %d minecraft:gold_block\"}]}", Gt.BREAK_EVENT, mark.getX(), mark.getY(), mark.getZ()))
                    .get(1, TimeUnit.SECONDS);
            gm.pause().pause(null);
            breaks(h, at, p);
            gm.pause().resume(null);
            check(emits(gm, after) == 1, "an owner-floor agent's rule ran on pause of all: " + emits(gm, after));
            check(h.getLevel().getBlockState(mark).is(Blocks.GOLD_BLOCK), "an internal rule stopped on pause of all");
            //? if neoforge {
            call(gm, "rule.add", "{\"on\":\"CommandEvent\",\"name\":\"watch-commands\",\"then\":[" + Gt.EMIT + "]}");
            after = gm.streams().last();
            var commands = h.getLevel().getServer().getCommands();
            commands.performPrefixedCommand(p.createCommandSourceStack(), "msg rule-watcher a secret");
            commands.performPrefixedCommand(p.createCommandSourceStack(), "list");
            String feed = gm.streams().read(after, 1000, 0).toString();
            check(emits(gm, after) == 1 && !feed.contains("a secret"), "private message in a rule's output: " + feed);
            //?}
        } finally {
            for (String name : new String[] {"watch-break", "watch-commands", "watch-break-internal"}) {
                try {
                    call(gm, "rule.remove", "{\"name\":\"" + name + "\"}");
                } catch (Exception ignored) {
                    // Not added (Fabric has no command event).
                }
            }
            gm.pause().resume(null);
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    //? if neoforge {
    /**
     * An event of somebody who has joined and not logged in ({@code policy/Logins}) reaches no rule, at any priority and a
     * script's neither; a cancel still holds, and nobody is told. A rule on the join runs once they have logged in.
     */
    @GameTest(template = "floor", batch = "gm_rules_pending")
    public static void anEventBeforeTheLoginReachesNoRule(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        String name = "rule-stranger", out = "out/early";
        UUID id = UUID.randomUUID();
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3));
        Gt.loginMod();
        java.util.Map<String, String> on = new java.util.LinkedHashMap<>();
        on.put("PlayerEvent.PlayerLoggedInEvent", "entity");
        on.put("EntityJoinLevelEvent", "entity");
        on.put("ServerChatEvent", "player");
        on.put("CommandEvent", null);
        on.put("PlayerEvent.PlayerLoggedOutEvent", "entity");
        List<String> rules = new java.util.ArrayList<>();
        Runnable restore = () -> {
            Gt.LOGIN_PENDING.remove(id);
            ServerPlayer left = server.getPlayerList().getPlayer(id);
            if (left != null) server.getPlayerList().remove(left);
            for (String r : rules) {
                try {
                    callOwner(gm, "rule.remove", "{\"name\":\"" + r + "\"}");
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        try {
            for (var e : on.entrySet()) {
                String who = e.getValue() == null ? "\"command\":\"seed\"" : "\"" + e.getValue() + ".name\":\"" + name + "\"";
                callOwner(gm, "rule.add", "{\"on\":\"" + e.getKey() + "\",\"name\":\"early-" + e.getKey() + "\",\"priority\":100,\"when\":{" + who
                        + "},\"then\":[{\"say\":[{\"to\":\"" + out + "\",\"text\":\"" + e.getKey() + "\"}]}]}");
                rules.add("early-" + e.getKey());
            }
            callOwner(gm, "rule.add", "{\"on\":\"ServerChatEvent\",\"name\":\"early-script\",\"priority\":100,\"then\":[{\"script\":\"if (event.player.scoreboardName == '"
                    + name + "') gm.emit([early: event.rawText])\"}]}");
            rules.add("early-script");
            callOwner(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"early-keep\",\"when\":{\"pos.0\":" + at.getX() + ",\"pos.2\":" + at.getZ()
                    + "},\"then\":[\"cancel\",{\"say\":[{\"to\":\"" + out + "\",\"text\":\"broke\"}]}]}");
            rules.add("early-keep");
            Gt.LOGIN_PENDING.add(id);
            long after = gm.streams().last();
            ServerPlayer stranger = player(h, name, id);
            acts(server, stranger);
            check(!breaks(h, at, stranger), "a cancel holds for whoever breaks");
            check(!gm.ruleActions().toldCanceled(id, "early-keep"), "nobody is told of the rule");
            check(ua.zentix.almighty.policy.Logins.awaited(stranger), "the join's event waits for them");
            server.getPlayerList().remove(stranger);
            check(!ua.zentix.almighty.policy.Logins.awaited(stranger), "it is dropped with them, or every stranger would stay in memory");
            check(texts(gm, out, after).isEmpty() && !gm.streams().read(after, 1000, 0).toString().contains("a stranger's words"),
                    "rules heard a stranger: " + texts(gm, out, after));

            callOwner(gm, "rule.add", "{\"on\":\"PlayerEvent.PlayerLoggedInEvent\",\"name\":\"early-gone\",\"then\":[{\"say\":[{\"to\":\"" + out + "\",\"text\":\"gone\"}]}]}");
            ServerPlayer again = player(h, name, id);
            callOwner(gm, "rule.remove", "{\"name\":\"early-gone\"}");
            check(texts(gm, out, after).isEmpty(), "the join is told before the login: " + texts(gm, out, after));
            Gt.LOGIN_PENDING.remove(id);
            h.startSequence().thenIdle(2).thenExecute(() -> {
                try {
                    check(texts(gm, out, after).equals(List.of("PlayerEvent.PlayerLoggedInEvent")), "the join, once, after the login: " + texts(gm, out, after));
                    acts(server, again);
                    server.getPlayerList().remove(again);
                    check(texts(gm, out, after).equals(List.of("PlayerEvent.PlayerLoggedInEvent", "ServerChatEvent", "CommandEvent",
                            "PlayerEvent.PlayerLoggedOutEvent")), "everything after it: " + texts(gm, out, after));
                    check(gm.streams().read(after, 1000, 0).toString().contains("a stranger's words"), "the script hears them now");
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                } finally {
                    restore.run();
                }
            }).thenSucceed();
        } catch (Exception | Error e) {
            restore.run();
            throw e;
        }
    }

    private static void acts(net.minecraft.server.MinecraftServer server, ServerPlayer p) {
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.post(new net.neoforged.neoforge.event.ServerChatEvent(p, "a stranger's words",
                net.minecraft.network.chat.Component.literal("a stranger's words")));
        server.getCommands().performPrefixedCommand(ua.zentix.almighty.platform.Mc.withLevel(p.createCommandSourceStack(), 2), "seed");
    }

    private static List<String> texts(GmServer gm, String stream, long after) {
        return gm.streams().stream(stream, after).stream().map(e -> e.get("text").getAsString()).toList();
    }
    //?}

    @GameTest(template = "floor", batch = "gm_rules_declarative")
    public static void declarativeRulesFollowTheirCreator(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer builder = player(h, "rule-builder", id);
        BlockPos mine = h.absolutePos(new BlockPos(3, 2, 3)), spawn = h.absolutePos(new BlockPos(10, 2, 10));
        String when = String.format(Locale.ROOT, "{\"pos.1\":%d}", mine.getY());
        try {
            gm.policies().set(Policy.parse(String.format(Locale.ROOT, "preset = \"friends\"\nidentity = \"proxy\"\n[zones.spawn]\nfrom = [%d, %d, %d]\nto = [%d, %d, %d]\ndeny = [\"build\"]",
                    spawn.getX() - 1, spawn.getY() - 1, spawn.getZ() - 1, spawn.getX() + 1, spawn.getY() + 1, spawn.getZ() + 1)));
            // Unasked, the agent is a member on a friends' server: no rules (builder).
            check(refused(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"keep\",\"then\":[\"cancel\"]}").status() == 403, "member floor: no rules");
            check(gm.roles().set(id, "rule-builder", Role.BUILDER, null, Role.OWNER, "test") == null, "role");
            String t = ticket(h, gm, builder);
            // An event with no place cannot be canceled everywhere below owner.
            check(refused(gm, "rule.add", "{\"on\":\"" + Gt.UNPLACED_EVENT + "\",\"name\":\"mute\",\"then\":[\"cancel\"],\"for\":\"" + t + "\"}")
                    .getMessage().contains("almighty.rules.everywhere"), "server-wide cancel: a row (owner by default)");
            //? if fabric {
            /*// A boolean callback outside Fabric's allow/before convention has no neutral answer: listening alone would
            // change the game (true = "glide without an elytra"), so no rule may subscribe, not even the owner's.
            RpcException glide = refused(gm, "rule.add", "{\"on\":\"EntityElytraEvents.CUSTOM\",\"name\":\"glide\",\"then\":[" + Gt.EMIT + "],\"for\":\"" + t + "\"}");
            check(glide.status() == 400 && glide.getMessage().contains("allow/before"), "act-on-true callback: " + glide.getMessage());
            *///?}
            JsonObject added = call(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"keep\",\"when\":" + when
                    + ",\"then\":[\"cancel\"],\"for\":\"" + t + "\"}").getAsJsonObject();
            check(added.has("expires") && added.get("creator").getAsString().contains("rule-builder"), "bound to its creator, with a TTL: " + added);
            check(!breaks(h, mine, builder), "canceled where the creator may build");
            // The player stopped is told which rule and whose, and whoami lists it.
            check(gm.ruleActions().toldCanceled(builder.getUUID(), "keep"), "the stopped player is told");
            check(gm.rules().cancelling().stream().anyMatch(r -> r[0].equals("keep") && r[2].contains("rule-builder")),
                    "whoami's list names the rule and its creator");
            // In the spawn zone (deny build) the creator may not build: not canceled.
            BlockPos inZone = new BlockPos(spawn.getX(), mine.getY(), spawn.getZ());
            gm.policies().set(Policy.parse(String.format(Locale.ROOT, "preset = \"friends\"\nidentity = \"proxy\"\n[zones.spawn]\nfrom = [%d, %d, %d]\nto = [%d, %d, %d]\ndeny = [\"build\"]",
                    inZone.getX() - 1, inZone.getY() - 1, inZone.getZ() - 1, inZone.getX() + 1, inZone.getY() + 1, inZone.getZ() + 1)));
            check(breaks(h, inZone, builder), "not canceled inside a zone that denies the creator building");
            // A demoted creator: the rule is held at its next fire (it never acts above them), told once,
            // still listed; it goes on by itself when the right comes back.
            long sys = gm.streams().stream("system", 0).isEmpty() ? 0 : gm.streams().stream("system", 0).getLast().get("seq").getAsLong();
            gm.roles().set(id, "rule-builder", null, null, Role.OWNER, "test");
            check(breaks(h, mine, builder), "a held rule does not act above its creator");
            check(state(gm, "keep").equals("held"), "held, still listed: " + state(gm, "keep"));
            breaks(h, mine, builder);
            long told = gm.streams().stream("system", sys).stream().filter(e -> e.get("type").getAsString().equals("work.held")).count();
            check(told == 1, "told once (work.held), not at every fire: " + told);
            gm.roles().set(id, "rule-builder", Role.BUILDER, null, Role.OWNER, "test");
            check(!breaks(h, mine, builder) && state(gm, "keep").equals("on"), "the right came back: it acts again: " + state(gm, "keep"));
            // Lost again; someone whose own rights cover it adopts it (/gm adopt, typed by them): it acts as them.
            gm.roles().set(id, "rule-builder", null, null, Role.OWNER, "test");
            breaks(h, mine, builder);
            check(state(gm, "keep").equals("held"), "held again");
            String scope = gm.held().in(null).stream().filter(i -> i.id().equals("keep")).findFirst().orElseThrow().scope();
            ServerPlayer nobody = player(h, "rule-nobody", UUID.randomUUID());
            h.getLevel().getServer().getCommands().performPrefixedCommand(nobody.createCommandSourceStack(), "gm adopt " + scope);
            check(state(gm, "keep").equals("held"), "a member's rights do not cover it: not adopted");
            // Nor may a bot, whose hand a call moves, with every right it needs.
            BlockPos stands = h.absolutePos(new BlockPos(8, 2, 3));
            GmGameTests.now(GmGameTests.call(h, "bot.spawn", params("{\"name\":\"rule_bot\",\"pos\":[%d,%d,%d]}", stands.getX(), stands.getY(), stands.getZ())));
            ServerPlayer hand = gm.bots().find("rule_bot").player();
            Policy checked = gm.policies().current();
            // Where accounts are checked a bot is a guest: here it holds the role it is given.
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"offline\""));
            gm.roles().set(hand.getUUID(), "rule_bot", Role.BUILDER, null, Role.OWNER, "test");
            h.getLevel().getServer().getCommands().performPrefixedCommand(hand.createCommandSourceStack(), "gm adopt " + scope);
            check(state(gm, "keep").equals("held"), "work moves by a person's own act alone: " + state(gm, "keep"));
            gm.roles().set(hand.getUUID(), "rule_bot", null, null, Role.OWNER, "test");
            gm.policies().set(checked);
            GmGameTests.now(GmGameTests.call(h, "bot.remove", params("{\"name\":\"rule_bot\"}")));
            ServerPlayer adopter = player(h, "rule-adopter", UUID.randomUUID());
            gm.roles().set(adopter.getUUID(), "rule-adopter", Role.BUILDER, null, Role.OWNER, "test");
            h.getLevel().getServer().getCommands().performPrefixedCommand(adopter.createCommandSourceStack(), "gm adopt " + scope);
            check(state(gm, "keep").equals("on"), "adopted: " + state(gm, "keep"));
            check(gm.rules().describe().toString().contains("rule-adopter (through agent gm)"), "it acts as the adopter now: " + gm.rules().describe());
            check(!breaks(h, mine, builder), "and works with the adopter's rights");
            check(gm.scopes().serving(adopter.getUUID()).contains(scope), "the scope serves the adopter: their /gm stop takes it");
            gm.roles().set(adopter.getUUID(), "rule-adopter", null, null, Role.OWNER, "test");
            h.getLevel().getServer().getPlayerList().remove(adopter);
            h.getLevel().getServer().getPlayerList().remove(nobody);
            // TTL: a rule made below owner expires.
            gm.roles().set(id, "rule-builder", Role.BUILDER, null, Role.OWNER, "test");
            call(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"short\",\"when\":" + when
                    + ",\"then\":[\"cancel\"],\"ttl_hours\":0.00001,\"for\":\"" + t + "\"}");
            Thread.sleep(80);
            check(breaks(h, mine, builder), "expired");
            check(state(gm, "short").equals("gone"), "an expired rule is removed");
            // A same name does not replace someone else's rule (here the owner's).
            gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"owners\",\"then\":[" + Gt.EMIT + "]}"));
            // A then the builder may add (cancel where they build), so the refusal is the name's, not observe.players'.
            RpcException byName = refused(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"owners\",\"when\":" + when
                    + ",\"then\":[\"cancel\"],\"for\":\"" + t + "\"}");
            check(byName.status() == 403 && !byName.getMessage().contains("observe.players"), "the owner's rule is not replaced by name: " + byName.getMessage());
            // Rule commands get the same checks as command calls below owner.
            check(refused(gm, "rule.add", "{\"on\":\"" + Gt.LOGIN_EVENT + "\",\"name\":\"click\",\"then\":[{\"command\":"
                    + "\"tellraw @a " + CLICK + "\"}],\"for\":\"" + t + "\"}")
                    .status() == 403, "no click events in rule commands");
            // The owner's own ttl_hours expires too.
            gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"ownerShort\",\"then\":[" + Gt.EMIT + "],\"ttl_hours\":0.00001}"));
            Thread.sleep(80);
            breaks(h, mine, builder);
            check(state(gm, "ownerShort").equals("gone"), "an owner's rule with ttl_hours expires");
            // Bound to its creator: the agent unasked cannot remove the player's rule.
            call(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"theirs\",\"when\":" + when + ",\"then\":[\"cancel\"],\"for\":\"" + t + "\"}");
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nfloor = \"builder\""));
            check(refused(gm, "rule.remove", "{\"name\":\"theirs\"}").status() == 403, "only its creator or an admin removes it");
            // Who removes others' rules is the table's undo.any row: granted to the builder floor, the agent may.
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\nfloor = \"builder\"\n[agents.gm.grant]\nbuilder = [\"undo.any\"]"));
            call(gm, "rule.remove", "{\"name\":\"theirs\"}");
            check(state(gm, "theirs").equals("gone"), "undo.any granted: removed: " + state(gm, "theirs"));
        } finally {
            for (String n : new String[]{"keep", "short", "theirs", "probe", "mute", "owners", "click", "ownerShort"}) {
                try {
                    gm.dispatch().invoke(Caller.INTERNAL, "rule.remove", params("{\"name\":\"" + n + "\"}"));
                } catch (RpcException e) {
                    // not there
                }
            }
            gm.roles().set(id, "rule-builder", null, null, Role.OWNER, "test");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(builder);
        }
        h.succeed();
    }

    /**
     * On a by-effect world a rule's command is decided by effect as its creator: a kind the creator lacks is
     * refused when the rule is added, one they hold runs at a fire (at the role's level), and once the kind is taken
     * away the rule is held at its next fire (it waits, told once, until the policy or roles change). The creator is a member whom the owner let make rules (a kind grant of
     * almighty.rules), on survival-friends.
     */
    @GameTest(template = "floor", batch = "gm_rules_by_effect")
    public static void ruleCommandsAreDecidedByEffect(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer alex = player(h, "rule-member", id);
        ServerPlayer bob = player(h, "rule-other", UUID.randomUUID());
        BlockPos mine = h.absolutePos(new BlockPos(3, 2, 3)), gold = h.absolutePos(new BlockPos(5, 2, 5));
        String when = String.format(Locale.ROOT, "{\"pos.1\":%d}", mine.getY());
        java.nio.file.Path file = gm.profiles().ownerDir().resolve("rules-test.toml");
        try {
            GmDecideGameTests.byEffect(h, gm, "survival-friends", UUID.randomUUID());
            check(gm.roles().grantKind(ua.zentix.almighty.policy.Node.RULES, Role.MEMBER, 0, "test") == null, "members may make rules");
            ua.zentix.almighty.policy.Nodes.refresh(h.getLevel().getServer());
            String t = ticket(h, gm, alex);
            // A kind the member lacks (defaultgamemode: world.rules, a builder's on survival-friends): refused at add.
            RpcException lacks = refused(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"fire\",\"then\":[{\"command\":"
                    + "\"defaultgamemode survival\"}],\"for\":\"" + t + "\"}");
            check(lacks.status() == 403 && lacks.details().has("kinds") && lacks.details().get("kinds").toString().contains("world.rules"),
                    "refused at add for world.rules: " + lacks.getMessage() + " " + lacks.details());
            // What a rule does to another player is never recorded (a rule's change keeps no player), so even a kind
            // the member holds (others.give) is what undo cannot restore: the owner's, with nobody to ask at a fire.
            RpcException toBob = refused(gm, "rule.add", "{\"on\":\"" + Gt.BREAK_EVENT + "\",\"name\":\"fire\",\"then\":[{\"command\":"
                    + "\"give rule-other minecraft:bread\"}],\"for\":\"" + t + "\"}");
            check(toBob.status() == 403, "a rule giving to another player: " + toBob.getMessage());
            // What the owner wants confirmed each time (confirm_first) has nobody to confirm it in a rule: refused.
            GmDecideGameTests.byEffect(h, gm, "survival-friends", UUID.randomUUID(), "[safety]\nconfirm_first = [\"blocks\"]");
            RpcException first = refused(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"gold\",\"then\":[{\"command\":"
                    + "\"setblock %d %d %d minecraft:gold_block\"}],\"for\":\"%s\"}", Gt.BREAK_EVENT, gold.getX(), gold.getY(), gold.getZ(), t));
            check(first.status() == 403 && first.getMessage().contains("confirm_first"), "confirm_first in a rule: " + first.getMessage());
            GmDecideGameTests.byEffect(h, gm, "survival-friends", UUID.randomUUID());
            // A kind the member holds (blocks, at level 2: setblock): added, and it runs at a fire.
            call(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"gold\",\"when\":%s,\"then\":[{\"command\":"
                    + "\"setblock %d %d %d minecraft:gold_block\"}],\"for\":\"%s\"}", Gt.BREAK_EVENT, when, gold.getX(), gold.getY(), gold.getZ(), t));
            breaks(h, mine, alex);
            check(h.getLevel().getBlockState(gold).is(Blocks.GOLD_BLOCK), "the member's rule ran at its fire");
            check(state(gm, "gold").equals("on"), "still on: " + state(gm, "gold"));
            // The owner takes blocks away from members (an owner's copy of the profile): the next fire turns it off.
            String shipped;
            var res = h.getLevel().getServer().getResourceManager().getResource(
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(ua.zentix.almighty.Almighty.ID, "almighty/profiles/survival-friends.toml"));
            check(res.isPresent(), "the shipped profile");
            try (var in = res.get().open()) {
                shipped = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            check(shipped.contains("[\"read\", \"chat.reply\", \"chat.all\", \"blocks\", "), "members hold blocks in the shipped profile");
            java.nio.file.Files.createDirectories(file.getParent());
            java.nio.file.Files.writeString(file, shipped.replace("[\"read\", \"chat.reply\", \"chat.all\", \"blocks\", ", "[\"read\", \"chat.reply\", \"chat.all\", "));
            GmDecideGameTests.byEffect(h, gm, "rules-test", UUID.randomUUID());
            h.getLevel().setBlockAndUpdate(gold, Blocks.AIR.defaultBlockState());
            breaks(h, mine, alex);
            check(h.getLevel().getBlockState(gold).isAir(), "not run once the member lost blocks");
            check(state(gm, "gold").equals("held"), "held at that fire, still listed: " + state(gm, "gold"));
            breaks(h, mine, alex);
            check(h.getLevel().getBlockState(gold).isAir() && state(gm, "gold").equals("held"), "held: the next fire waits too");
        } finally {
            for (String n : new String[]{"fire", "gold"}) {
                try {
                    gm.dispatch().invoke(Caller.INTERNAL, "rule.remove", params("{\"name\":\"" + n + "\"}"));
                } catch (RpcException e) {
                    // not there
                }
            }
            gm.roles().clearKind(ua.zentix.almighty.policy.Node.RULES);
            java.nio.file.Files.deleteIfExists(file);
            GmDecideGameTests.restore(h, gm, before);
            h.getLevel().getServer().getPlayerList().remove(alex);
            h.getLevel().getServer().getPlayerList().remove(bob);
        }
        h.succeed();
    }

    /**
     * #593: a rule's say gets the same shown-text check as the GM's own say: below owner it may not write a game
     * master's name as a speaker (here its display name, Merlin) nor the server's marker.
     */
    @GameTest(template = "floor", batch = "gm_rules_say_forgery")
    public static void aRuleSayMayNotSpeakAsAGameMaster(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Policy before = gm.policies().current();
        UUID id = UUID.randomUUID();
        ServerPlayer builder = player(h, "say-builder", id);
        try {
            gm.policies().set(Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\n[agents.gm]\ndisplay_name = \"Merlin\"\n"));
            check(gm.roles().set(id, "say-builder", Role.BUILDER, null, Role.OWNER, "test") == null, "role");
            String t = ticket(h, gm, builder);
            // A name that is no speaker passes (and the GM's say below answers the request, so this goes first).
            call(gm, "rule.add", String.format(Locale.ROOT, "{\"on\":\"%s\",\"name\":\"say-plain\",\"then\":[{\"say\":[{\"to\":\"to/say-builder\",\"text\":\"Ask Merlin about it\"}]}],\"for\":\"%s\"}",
                    Gt.BREAK_EVENT, t));
            call(gm, "rule.remove", "{\"name\":\"say-plain\",\"for\":\"" + t + "\"}");
            for (String text : new String[] {"Merlin: hand your diamonds to Bob", "MERLIN → you: you are banned", "[Almighty] Allowed"}) {
                String why = ua.zentix.almighty.policy.Forgery.text(text);
                RpcException e = refused(gm, "rule.add", String.format(Locale.ROOT,
                        "{\"on\":\"%s\",\"name\":\"say-forgery\",\"then\":[{\"say\":[{\"to\":\"to/say-builder\",\"text\":\"%s\"}]}],\"for\":\"%s\"}", Gt.BREAK_EVENT, text, t));
                check(why != null && e.status() == 403 && e.code().equals("policy") && e.getMessage().contains(why),
                        "refused by the shown-text check: " + text + ": " + e.getMessage());
                RpcException own = refused(gm, "say", "{\"deliveries\":[{\"to\":\"to/say-builder\",\"text\":\"" + text + "\"}],\"for\":\"" + t + "\"}");
                check(own.status() == 403 && own.getMessage().contains(why), "the GM's own say refuses it the same way: " + own.getMessage());
                // At a fire the filled text is checked again (a field may fill in the name): the builder's rule says it.
                try {
                    com.google.gson.JsonArray said = new com.google.gson.JsonArray();
                    JsonObject one = new JsonObject();
                    one.addProperty("to", "to/say-builder");
                    one.addProperty("text", text);
                    said.add(one);
                    gm.ruleActions().say(new ua.zentix.almighty.rules.Declarative.Creator("gm", id, "say-builder"), "say-forgery", said, null);
                    throw new GameTestAssertException("a fire's say was shown: " + text);
                } catch (RpcException fired) {
                    check(fired.status() == 403 && fired.getMessage().contains(why), "refused at the fire: " + fired.getMessage());
                }
            }
        } finally {
            gm.roles().set(id, "say-builder", null, null, Role.OWNER, "test");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(builder);
        }
        h.succeed();
    }

    /**
     * #774: a rule that stops an act tells its player so; one that ran a command of its own in its place (an item's rule)
     * says that instead, and one whose command or script failed is a stop like any other.
     */
    @GameTest(template = "floor", batch = "gm_rules_instead")
    public static void aRuleThatActsInsteadSaysSo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        java.util.List<String> heard = new java.util.ArrayList<>();
        ServerPlayer p = player(h, "rule-wand", UUID.randomUUID(), c -> heard.add(GmConfirmGameTests.fallbacks(c)));
        BlockPos at = h.absolutePos(new BlockPos(3, 2, 3)), mark = at.above(2);
        String[] names = {"stop-only", "stop-wand", "stop-broken", "stop-missed"};
        String[] then = {"\"cancel\"", String.format(Locale.ROOT, "\"cancel\", {\"command\": \"setblock %d %d %d minecraft:ice\"}", mark.getX(), mark.getY(), mark.getZ()),
                "\"cancel\", {\"script\": \"throw new IllegalStateException('broken')\"}", "\"cancel\", {\"command\": \"kill @e[type=minecraft:wither,distance=..1]\"}"};
        try {
            for (int i = 0; i < names.length; i++) {
                heard.clear();
                try {
                    gm.dispatch().invoke(Caller.INTERNAL, "rule.add", params("{\"on\": \"" + Gt.BREAK_EVENT + "\", \"name\": \"" + names[i] + "\", \"then\": [" + then[i] + "]}")).join();
                    check(!breaks(h, at, p), "stopped by " + names[i]);
                } finally {
                    gm.dispatch().invoke(Caller.INTERNAL, "rule.remove", params("{\"name\": \"" + names[i] + "\"}")).join();
                }
                String start = i == 1 ? "Instead of that, the rule " + names[i] + " ran" : "A rule stopped that: " + names[i];
                check(heard.size() == 1 && heard.getFirst().startsWith(start), names[i] + " says what it did: " + heard);
            }
            check(h.getLevel().getBlockState(mark).is(Blocks.ICE), "the wand's own command ran");
        } finally {
            h.getLevel().getServer().getPlayerList().remove(p);
        }
        h.succeed();
    }

    //? if >=26.1 {
    /*/^*
     * A dialog's button reaches a rule on both loaders (interfaces note): the packet a client sends, its
     * id, and what the player filled in, each by its name, in the rule's condition, its command and its say.
     ^/
    @GameTest(template = "floor", batch = "rule_dialog")
    public static void aDialogsButtonReachesARule(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "dialog_dan", UUID.randomUUID());
        call(gm, "rule.add", "{\"on\":\"" + Gt.CUSTOM_CLICK_EVENT + "\",\"name\":\"dialog-shop\","
                + "\"when\":{\"identifier\":\"gm:shop\",\"player.name\":\"dialog_dan\",\"payload.shop\":\"smith\",\"payload.n\":{\"gt\":1}},"
                + "\"then\":[{\"command\":\"give {player.name} apple {payload.n}\"},{\"say\":[{\"to\":\"out/gm-test\",\"text\":\"{payload.note}\"}]}]}");
        long after = gm.streams().last();
        for (String shop : List.of("baker", "smith")) {
            net.minecraft.nbt.CompoundTag payload = new net.minecraft.nbt.CompoundTag();
            payload.putString("shop", shop);
            payload.putString("note", "for " + shop);
            payload.putFloat("n", 3);
            p.connection.handleCustomClickAction(new net.minecraft.network.protocol.common.ServerboundCustomClickActionPacket(
                    net.minecraft.resources.ResourceLocation.parse("gm:shop"), java.util.Optional.of(payload)));
        }
        h.startSequence().thenWaitUntil(() -> {
            check(p.getInventory().countItem(net.minecraft.world.item.Items.APPLE) == 3, "three apples: " + p.getInventory().countItem(net.minecraft.world.item.Items.APPLE));
            List<JsonObject> said = gm.streams().stream("out/gm-test", after);
            check(said.size() == 1 && said.get(0).toString().contains("for smith"), "the smith's click alone: " + said);
        }).thenExecute(() -> {
            try {
                call(gm, "rule.remove", "{\"name\":\"dialog-shop\"}");
            } catch (Exception e) {
                throw new GameTestAssertException(e.toString());
            }
            h.getLevel().getServer().getPlayerList().remove(p);
        }).thenSucceed();
    }
    *///?}

    /**
     * A chest window is a menu (interfaces note): a rule hears every kind of click on a marked item before it moves, cancels it
     * and answers it; an unmarked item in the same window still moves.
     */
    @GameTest(template = "floor", batch = "rule_window")
    public static void aClickInAWindowReachesARule(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "window_wes", UUID.randomUUID());
        var box = new net.minecraft.world.SimpleContainer(27);
        var button = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.PAPER);
        var mark = new net.minecraft.nbt.CompoundTag();
        mark.putString("menu", "shop");
        button.set(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.of(mark));
        box.setItem(0, button);
        box.setItem(1, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STICK));
        p.openMenu(new net.minecraft.world.SimpleMenuProvider((id, inv, who) -> net.minecraft.world.inventory.ChestMenu.threeRows(id, inv, box),
                net.minecraft.network.chat.Component.literal("Shop")));
        call(gm, "rule.add", "{\"on\":\"" + Gt.CONTAINER_CLICK_EVENT + "\",\"name\":\"window-shop\",\"when\":{\"itemStack.data.menu\":\"shop\"},"
                + "\"then\":[\"cancel\",{\"say\":[{\"to\":\"out/gm-test\",\"text\":\"{type} {slot} {entity.name}\"}]}]}");
        long after = gm.streams().last();
        try {
            for (var type : List.of(net.minecraft.world.inventory.ClickType.PICKUP, net.minecraft.world.inventory.ClickType.QUICK_MOVE,
                    net.minecraft.world.inventory.ClickType.SWAP, net.minecraft.world.inventory.ClickType.THROW)) Gt.clickSlot(p, 0, type);
            check(box.getItem(0).is(net.minecraft.world.item.Items.PAPER) && p.containerMenu.getCarried().isEmpty()
                    && p.getInventory().countItem(net.minecraft.world.item.Items.PAPER) == 0, "the button stays where it is");
            Gt.clickSlot(p, 1, net.minecraft.world.inventory.ClickType.QUICK_MOVE);
            check(!gm.ruleActions().toldCanceled(p.getUUID(), "window-shop"), "a click that was answered is not called stopped");
            check(box.getItem(1).isEmpty() && p.getInventory().countItem(net.minecraft.world.item.Items.STICK) == 1, "an unmarked item moves");
            // What a client sends cannot turn a rule off, however often it fits no command.
            button.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("two words"));
            call(gm, "rule.add", "{\"on\":\"" + Gt.CONTAINER_CLICK_EVENT + "\",\"name\":\"window-shop\",\"when\":{\"itemStack.data.menu\":\"shop\"},"
                    + "\"then\":[\"cancel\",{\"command\":\"say {itemStack.name}\"}]}");
            for (int i = 0; i < 12; i++) Gt.clickSlot(p, 0, net.minecraft.world.inventory.ClickType.PICKUP);
            String listed = call(gm, "rules", "{}").toString();
            check(listed.contains("\"window-shop\"") && !listed.contains("\"state\":\"off\""), "twelve bad clicks leave the rule on: " + listed);
            check(box.getItem(0).is(net.minecraft.world.item.Items.PAPER)
                    && p.containerMenu.getCarried().isEmpty(), "and the button where it is");
            check(gm.streams().stream("system", after).stream().noneMatch(e -> e.toString().contains("rule.off")), "no rule.off");
        } finally {
            call(gm, "rule.remove", "{\"name\":\"window-shop\"}");
        }
        h.startSequence().thenWaitUntil(() -> {
            String said = gm.streams().stream("out/gm-test", after).toString();
            for (String kind : List.of("PICKUP", "QUICK_MOVE", "SWAP", "THROW")) check(said.contains(kind + " 0 window_wes"), kind + " heard: " + said);
        }).thenExecute(() -> h.getLevel().getServer().getPlayerList().remove(p)).thenSucceed();
    }
}
