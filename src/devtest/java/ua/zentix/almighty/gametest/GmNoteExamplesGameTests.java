package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.mcp.Tools;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.stream.Streams;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static ua.zentix.almighty.gametest.GmGameTests.call;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.inRealTime;
import static ua.zentix.almighty.gametest.GmGameTests.player;

/**
 * The manual's examples of what needs no script, run as the notes print them, through the tools' own routing: a model copies
 * them. Only places are moved to the test's own, and a rule's half minute is not waited for.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmNoteExamplesGameTests {
    private GmNoteExamplesGameTests() {}

    private record Example(String tool, JsonObject args) {}

    private static final Pattern FENCED = Pattern.compile("(?ms)^```\\n(.*?)^```$");
    private static final Pattern CALL = Pattern.compile("(?ms)^([a-z]+) (\\{.*?)(?=^[a-z]+ \\{|\\z)");
    private static final Pattern PLACE = Pattern.compile("(?<= )(-?\\d+) (-?\\d+) (-?\\d+)(?= )");

    /** The calls of {@code tool} a note prints that hold {@code mark}, at least one. */
    private static List<Example> examples(String note, String tool, String mark) {
        String text;
        try (var in = GmServer.class.getResourceAsStream("/data/almighty/almighty/notes/" + note + ".md")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        List<Example> out = new ArrayList<>();
        for (Matcher block = FENCED.matcher(text); block.find(); ) {
            for (Matcher m = CALL.matcher(block.group(1)); m.find(); ) {
                if (m.group(1).equals(tool) && m.group(2).contains(mark)) out.add(new Example(tool, JsonParser.parseString(m.group(2)).getAsJsonObject()));
            }
        }
        check(!out.isEmpty(), note + " prints no " + tool + " with " + mark);
        return out;
    }

    private static Example example(String note, String tool, String mark) {
        List<Example> all = examples(note, tool, mark);
        check(all.size() == 1, note + ": " + all.size() + " examples of " + tool + " with " + mark);
        return all.getFirst();
    }

    /** The same call with every place moved: {@code from}, a place the example names, lies at {@code to} of the test. */
    private static Example at(GameTestHelper h, Example e, BlockPos from, BlockPos to) {
        return new Example(e.tool(), moved(e.args(), h.absolutePos(to).subtract(from)).getAsJsonObject());
    }

    private static JsonElement moved(JsonElement e, BlockPos by) {
        if (e instanceof JsonObject o) {
            JsonObject out = new JsonObject();
            o.entrySet().forEach(x -> out.add(x.getKey(), moved(x.getValue(), by)));
            return out;
        }
        if (e instanceof JsonArray a) {
            JsonArray out = new JsonArray();
            boolean place = a.size() == 3 && a.asList().stream().allMatch(x -> x instanceof JsonPrimitive p && p.isNumber());
            for (int i = 0; i < a.size(); i++) out.add(place ? new JsonPrimitive(a.get(i).getAsInt() + (i == 0 ? by.getX() : i == 1 ? by.getY() : by.getZ())) : moved(a.get(i), by));
            return out;
        }
        if (e instanceof JsonPrimitive p && p.isString()) {
            return new JsonPrimitive(PLACE.matcher(p.getAsString()).replaceAll(m -> (Integer.parseInt(m.group(1)) + by.getX()) + " "
                    + (Integer.parseInt(m.group(2)) + by.getY()) + " " + (Integer.parseInt(m.group(3)) + by.getZ())));
        }
        return e;
    }

    private static CompletableFuture<JsonElement> run(GameTestHelper h, Example e) {
        try {
            Tools.Call c = Tools.route(e.tool(), e.args().deepCopy());
            return call(h, c.method(), c.params());
        } catch (Tools.ToolError x) {
            throw new GameTestAssertException(e.tool() + ": " + x.getMessage());
        }
    }

    private static JsonObject answer(CompletableFuture<JsonElement> f) {
        inRealTime(f.isDone(), "no answer yet");
        return f.join().getAsJsonObject();
    }

    private static void remove(GameTestHelper h, String rule) {
        call(h, "rule.remove", GmGameTests.params("{\"name\":\"%s\"}", rule)).join();
    }

    private static List<String> errors(GmServer gm, String rule, long after) {
        return gm.streams().stream("system", after).stream().filter(e -> rule.equals(JsonFields.string(e, "name")) && e.has("error")).map(JsonObject::toString).toList();
    }

    @GameTest(template = "floor", batch = "gm_notes_entities", timeoutTicks = 4000)
    public static void entitiesAreFoundByTheirFields(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        List<PrimedTnt> tnt = new ArrayList<>();
        for (int fuse : new int[] {150, 30_000}) {
            Vec3 v = h.absoluteVec(new Vec3(4.5 + tnt.size() * 4, 2, 4.5));
            PrimedTnt t = new PrimedTnt(level, v.x, v.y, v.z, null);
            t.setFuse(fuse);
            level.addFreshEntity(t);
            tnt.add(t);
        }
        var board = level.getScoreboard();
        var team = board.getPlayerTeam("red") == null ? board.addPlayerTeam("red") : board.getPlayerTeam("red");
        ServerPlayer armed = player(h, "notes-armed", UUID.randomUUID()), bare = player(h, "notes-bare", UUID.randomUUID()), other = player(h, "notes-other", UUID.randomUUID());
        armed.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
        for (ServerPlayer p : List.of(armed, bare)) board.addPlayerToTeam(p.getScoreboardName(), team);
        CompletableFuture<JsonElement> lit = run(h, example("scripts_and_rules", "entities", "data.fuse")), unarmed = run(h, example("scripts_and_rules", "entities", "equipment"));
        h.startSequence().thenWaitUntil(() -> {
            answer(lit);
            answer(unarmed);
        }).thenExecute(() -> {
            tnt.forEach(Entity::discard);
            for (ServerPlayer p : List.of(armed, bare, other)) level.getServer().getPlayerList().remove(p);
            board.removePlayerTeam(team);
            JsonArray near = answer(lit).getAsJsonArray("found"), who = answer(unarmed).getAsJsonArray("found");
            check(near.size() == 1 && near.get(0).getAsJsonObject().get("data.fuse").getAsInt() <= 150 && near.get(0).getAsJsonObject().has("pos"), "the TNT about to blow: " + near);
            check(who.size() == 1 && who.get(0).getAsJsonObject().get("name").getAsString().equals("notes-bare") && who.get(0).getAsJsonObject().has("health"), "red without a sword: " + who);
        }).thenSucceed();
    }

    @GameTest(template = "floor", batch = "gm_notes_file", timeoutTicks = 4000)
    public static void aPartOfAFileIsChanged(GameTestHelper h) {
        Example set = example("scripts_and_rules", "file", "\"set\""), passage = example("scripts_and_rules", "file", "\"old\"");
        String state = set.args().get("path").getAsString(), plan = passage.args().get("path").getAsString();
        BiWrite write = (path, text) -> {
            JsonObject a = GmGameTests.params("{\"action\":\"write\",\"path\":\"%s\"}", path);
            a.addProperty("text", text);
            return run(h, new Example("file", a));
        };
        java.util.function.Function<String, CompletableFuture<JsonElement>> read = path -> run(h, new Example("file", GmGameTests.params("{\"action\":\"read\",\"path\":\"%s\"}", path)));
        List<CompletableFuture<JsonElement>> f = new ArrayList<>(List.of(write.to(state, "{\"teams\":{\"red\":{\"score\":1},\"blue\":{\"score\":2}},\"log\":[\"begun\"]}"),
                write.to(plan, "A raid of three waves at noon.")));
        h.startSequence().thenWaitUntil(() -> f.forEach(GmNoteExamplesGameTests::answer)).thenExecute(() -> f.addAll(List.of(run(h, set), run(h, passage))))
                .thenWaitUntil(() -> f.forEach(GmNoteExamplesGameTests::answer)).thenExecute(() -> f.addAll(List.of(read.apply(state), read.apply(plan))))
                .thenWaitUntil(() -> f.forEach(GmNoteExamplesGameTests::answer)).thenExecute(() -> {
                    JsonObject now = JsonParser.parseString(answer(f.get(4)).get("text").getAsString()).getAsJsonObject();
                    for (String path : List.of(state, plan)) write.to(path, "");
                    check(now.equals(JsonParser.parseString("{\"teams\":{\"red\":{\"score\":5},\"blue\":{\"score\":2}},\"log\":[\"begun\",\"Rin took the gate\"]}")), "one field and one entry: " + now);
                    check(answer(f.get(5)).get("text").getAsString().equals("A raid of five waves at noon."), "one passage: " + answer(f.get(5)));
                }).thenSucceed();
    }

    private interface BiWrite {
        CompletableFuture<JsonElement> to(String path, String text);
    }

    /** Four stand at the gate in the end, never a fifth; one that is gone is replaced. */
    @GameTest(template = "floor", batch = "gm_notes_guards", timeoutTicks = 20_000)
    public static void aRuleLooksAndDecides(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        Example e = at(h, example("scripts_and_rules", "rule", "gate-guards"), new BlockPos(40, 64, 40), new BlockPos(8, 2, 8));
        run(h, e).join();
        e.args().addProperty("on", "tick:5");
        run(h, e).join();
        java.util.function.Supplier<List<Mob>> guards = () -> h.getLevel().getEntitiesOfClass(Mob.class,
                new net.minecraft.world.phys.AABB(h.absolutePos(new BlockPos(8, 2, 8))).inflate(24), g -> Mc.tags(g).contains("gate-guard"));
        h.onEachTick(() -> check(guards.get().size() <= 4, "a fifth came"));
        h.startSequence().thenWaitUntil(() -> inRealTime(guards.get().size() == 4, "guards: " + guards.get().size() + errors(gm, "gate-guards", after)))
                .thenIdle(60).thenExecute(() -> guards.get().getFirst().discard())
                .thenWaitUntil(() -> inRealTime(guards.get().size() == 4, "one is missing: " + errors(gm, "gate-guards", after)))
                .thenExecute(() -> {
                    remove(h, "gate-guards");
                    guards.get().forEach(Entity::discard);
                    check(errors(gm, "gate-guards", after).isEmpty(), "errors: " + errors(gm, "gate-guards", after));
                }).thenSucceed();
    }

    /** The grille opens to the word, stays open while somebody stands there and shuts behind them. */
    @GameTest(template = "floor", batch = "gm_notes_grille", timeoutTicks = 20_000)
    public static void aRuleOpensAndWaits(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        BlockPos grille = new BlockPos(8, 2, 8);
        h.setBlock(grille, Blocks.IRON_BARS);
        ServerPlayer p = player(h, "notes-ali", UUID.randomUUID());
        Vec3 there = h.absoluteVec(new Vec3(8.5, 2, 7.5)), away = h.absoluteVec(new Vec3(2.5, 2, 2.5));
        p.setPos(there);
        run(h, at(h, example("scripts_and_rules", "rule", "sesame"), new BlockPos(10, 64, 4), grille)).join();
        gm.streams().append("player/notes-ali", Streams.Source.player("notes-ali"), GmGameTests.params("{\"type\":\"line\",\"text\":\"open sesame\"}"));
        h.startSequence().thenWaitUntil(() -> inRealTime(h.getBlockState(grille).isAir(), "shut: " + errors(gm, "sesame", after))).thenExecuteAfter(150, () -> {
            check(h.getBlockState(grille).isAir(), "it shut on whoever stands there");
            p.setPos(away);
        }).thenWaitUntil(() -> inRealTime(h.getBlockState(grille).is(Blocks.IRON_BARS), "still open: " + errors(gm, "sesame", after))).thenExecute(() -> {
            remove(h, "sesame");
            h.getLevel().getServer().getPlayerList().remove(p);
            check(errors(gm, "sesame", after).isEmpty(), "errors: " + errors(gm, "sesame", after));
        }).thenSucceed();
    }

    /** The place saved stands again mirrored beside it and turned behind it, each block where the note says it lies. */
    @SuppressWarnings("deprecation")   // NeoForge would have a place with a turn; a template turns its blocks without
    @GameTest(template = "floor", batch = "gm_notes_places", timeoutTicks = 30_000, skyAccess = true)
    public static void aPlaceIsMirroredAndTurned(GameTestHelper h) {
        BlockPos lo = new BlockPos(2, 2, 1), size = new BlockPos(4, 3, 6);
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) h.getLevel().getChunk((h.absolutePos(lo).getX() >> 4) + x, (h.absolutePos(lo).getZ() >> 4) + z);
        h.setBlock(lo, Blocks.GOLD_BLOCK);
        h.setBlock(lo.offset(1, 0, 5), Blocks.DIAMOND_BLOCK);
        h.setBlock(lo.offset(3, 2, 2), Blocks.EMERALD_BLOCK);
        h.setBlock(lo.offset(2, 0, 3), Blocks.OAK_STAIRS.defaultBlockState().setValue(net.minecraft.world.level.block.StairBlock.FACING, net.minecraft.core.Direction.EAST));
        List<Example> steps = examples("building", "build", "arena_west").stream().map(e -> at(h, e, new BlockPos(0, 64, 0), lo)).toList();
        check(steps.size() == 3, "save, mirror, turn: " + steps.size());
        List<CompletableFuture<JsonElement>> f = new ArrayList<>();
        var seq = h.startSequence();
        for (Example e : steps) seq = seq.thenExecute(() -> f.add(run(h, e))).thenWaitUntil(() -> {
            JsonObject r = answer(f.getLast());
            check(r.get("state").getAsString().equals("done"), "build: " + r);
        });
        seq.thenExecute(() -> {
            int blocks = 0;
            for (BlockPos b : BlockPos.betweenClosed(BlockPos.ZERO, size.offset(-1, -1, -1))) {
                BlockState was = h.getBlockState(lo.offset(b));
                BlockState mirrored = h.getBlockState(lo.offset(4 + 3 - b.getX(), b.getY(), b.getZ())), turned = h.getBlockState(lo.offset(5 - b.getZ(), b.getY(), 8 + b.getX()));
                check(mirrored.equals(was.mirror(Mirror.FRONT_BACK)), "mirrored at " + b + ": " + mirrored + " of " + was);
                check(turned.equals(was.rotate(Rotation.CLOCKWISE_90)), "turned at " + b + ": " + turned + " of " + was);
                if (!was.isAir()) blocks++;
            }
            check(blocks == 4, "what was saved: " + blocks);
            String name = answer(f.getFirst()).getAsJsonArray("saved").get(0).getAsJsonObject().get("template").getAsString();
            ResourceLocation id = ResourceLocation.parse(name);
            try {
                java.nio.file.Files.deleteIfExists(Mc.templateFile(h.getLevel().getServer(), id));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            Mc.templates(h.getLevel().getServer()).remove(id);
        }).thenSucceed();
    }

    /** Bar, sound and particles reach the one with the tag and nobody else; at the end the tag and the bar are gone. */
    @GameTest(template = "floor", batch = "gm_notes_audience", timeoutTicks = 4000)
    public static void aGameIsShownToItsTagAlone(GameTestHelper h) {
        ServerPlayer in = player(h, "notes-petya", UUID.randomUUID()), out = player(h, "notes-rin", UUID.randomUUID());
        BlockPos at = h.absolutePos(new BlockPos(8, 2, 8));
        for (ServerPlayer p : List.of(in, out)) p.setPos(Vec3.atBottomCenterOf(at));
        List<Example> steps = examples("compose_a_mode", "command", "tag=war").stream().map(e -> new Example(e.tool(), JsonParser.parseString(e.args().toString()
                .replace("Petya", "notes-petya").replace("10 64 4", at.getX() + " " + at.getY() + " " + at.getZ())).getAsJsonObject())).toList();
        check(steps.size() == 2, "the start and the end: " + steps.size());
        var bars = h.getLevel().getServer().getCustomBossEvents();
        ResourceLocation war = ResourceLocation.withDefaultNamespace("war");
        List<CompletableFuture<JsonElement>> f = new ArrayList<>(List.of(run(h, steps.getFirst())));
        h.startSequence().thenWaitUntil(() -> inRealTime(f.getFirst().isDone(), "no answer yet")).thenExecute(() -> {
            JsonArray r = f.getFirst().join().getAsJsonArray();
            for (JsonElement e : r) check(e.getAsJsonObject().get("ok").getAsBoolean(), "refused: " + r);
            for (int i = 2; i < 5; i++) check(r.get(i).getAsJsonObject().get("result").getAsInt() == 1, "one player, not both: " + r);
            check(List.copyOf(bars.get(war).getPlayers()).equals(List.of(in)), "the bar: " + bars.get(war).getPlayers());
            f.add(run(h, steps.getLast()));
        }).thenWaitUntil(() -> inRealTime(f.getLast().isDone(), "no answer yet")).thenExecute(() -> {
            JsonArray r = f.getLast().join().getAsJsonArray();
            boolean gone = bars.get(war) == null && !Mc.tags(in).contains("war");
            for (ServerPlayer p : List.of(in, out)) h.getLevel().getServer().getPlayerList().remove(p);
            for (JsonElement e : r) check(e.getAsJsonObject().get("ok").getAsBoolean(), "refused: " + r);
            check(gone, "something stays");
        }).thenSucceed();
    }

    /** What the saved raid counts by: the game's own count of each player's kills. */
    @GameTest(template = "floor", batch = "gm_notes_raid", timeoutTicks = 4000)
    public static void theRaidCountsItsKills(GameTestHelper h) {
        String raid = example("compose_a_mode", "file", "skills/raid.md").args().toString();
        Matcher add = Pattern.compile("(scoreboard objectives add raid \\S+<mob>)").matcher(raid);
        check(add.find() && raid.contains("scoreboard objectives remove raid"), "its count is not told: " + raid);
        ServerPlayer p = player(h, "notes-raider", UUID.randomUUID());
        Mob zombie = h.spawn(Gt.ZOMBIE, new Vec3(8.5, 2, 8.5));
        var server = h.getLevel().getServer();
        for (String c : List.of(add.group(1).replace("<mob>", "zombie"), "damage " + zombie.getStringUUID() + " 1000 minecraft:player_attack by notes-raider")) {
            JsonObject a = new JsonObject();
            JsonArray lines = new JsonArray();
            lines.add(c);
            a.add("commands", lines);
            JsonObject r = run(h, new Example("command", a)).join().getAsJsonArray().get(0).getAsJsonObject();
            check(r.get("ok").getAsBoolean(), c + ": " + r);
        }
        var board = server.getScoreboard();
        var kills = board.getObjective("raid");
        int score = board.getOrCreatePlayerScore(p, kills).get();
        board.removeObjective(kills);
        server.getPlayerList().remove(p);
        zombie.discard();
        check(score == 1, "kills: " + score);
        h.succeed();
    }

    private static Bot spawn(GameTestHelper h, String name, double x, double z) {
        Vec3 v = h.absoluteVec(new Vec3(x, 2, z));
        call(h, "bot.spawn", GmGameTests.params("{\"name\":\"%s\",\"pos\":[%.3f,%.3f,%.3f],\"gamemode\":\"survival\"}", name, v.x, v.y, v.z)).join();
        return gm(h).bots().find(name);
    }

    /** The fight goes on by itself: it eats what it was given when hurt, and kills what comes. */
    @GameTest(template = "field", batch = "gm_notes_fight", timeoutTicks = 3000, skyAccess = true)
    public static void aBotFightsOnOneCall(GameTestHelper h) {
        Bot bot = spawn(h, "Guard", 30.5, 30.5);
        ServerPlayer p = bot.player();
        p.getInventory().setItem(0, new ItemStack(Items.IRON_SWORD));
        p.getInventory().setItem(20, new ItemStack(Items.BREAD, 16));
        p.getFoodData().setFoodLevel(10);
        p.setHealth(6);
        CompletableFuture<JsonElement> act = run(h, example("bots", "bot", "\"Guard\""));
        Mob[] foe = {null};
        h.startSequence().thenWaitUntil(() -> answer(act)).thenWaitUntil(() -> check(p.getInventory().countItem(Items.BREAD) < 16, "it has not eaten")).thenExecute(() -> {
            p.setHealth(20);
            foe[0] = h.spawn(Gt.ZOMBIE, new Vec3(38.5, 2, 30.5));
            foe[0].setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
        }).thenWaitUntil(() -> check(!foe[0].isAlive(), "it lives: " + foe[0].getHealth())).thenExecute(() -> {
            boolean on = bot.describe(0).has("program");
            call(h, "bot.remove", GmGameTests.params("{\"name\":\"Guard\"}")).join();
            check(on, "and it goes on");
        }).thenSucceed();
    }

    /** The patrol walks its two points until something comes, says what, and is done. */
    @GameTest(template = "field", batch = "gm_notes_patrol", timeoutTicks = 4000, skyAccess = true)
    public static void aBotPatrolsUntilItMeetsSomebody(GameTestHelper h) {
        GmServer gm = gm(h);
        long after = gm.streams().last();
        Bot bot = spawn(h, "Watch", 30.5, 28.5);
        CompletableFuture<JsonElement> act = run(h, at(h, example("bots", "bot", "\"Watch\""), new BlockPos(10, 64, 4), new BlockPos(30, 2, 26)));
        double south = h.absoluteVec(new Vec3(0, 0, 33)).z;
        Mob[] foe = {null};
        h.startSequence().thenWaitUntil(() -> answer(act)).thenWaitUntil(() -> check(bot.player().getZ() > south, "on its way: " + bot.player().position())).thenExecute(() -> {
            foe[0] = h.spawn(Gt.ZOMBIE, new Vec3(30.5, 2, 40.5));
            foe[0].setNoAi(true);
            foe[0].setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
        }).thenWaitUntil(() -> check(!bot.describe(0).has("program"), "still walking")).thenExecute(() -> {
            JsonObject last = bot.describe(0).getAsJsonObject("last_program");
            foe[0].discard();
            call(h, "bot.remove", GmGameTests.params("{\"name\":\"Watch\"}")).join();
            check(last.get("state").getAsString().equals("done"), "the program: " + last);
            check(gm.streams().stream("chat", after).stream().anyMatch(e -> e.toString().contains("A minecraft:zombie at the gate!")), "it said nothing: " + last);
        }).thenSucceed();
    }
}
