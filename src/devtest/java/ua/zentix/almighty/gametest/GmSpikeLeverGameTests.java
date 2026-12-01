package ua.zentix.almighty.gametest;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.rules.Rules;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;

/**
 * SPIKE (vision plan Q2, Q3b): a datapack lever's reload and revert, and script rules journaled as a declarative
 * action. Throwaway: numbers go to the log as "SPIKE ..." lines.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmSpikeLeverGameTests {
    private GmSpikeLeverGameTests() {}

    private static final Logger LOG = LoggerFactory.getLogger("almighty-spike");
    private static final String PACK = "almighty-spike";

    private static void check(boolean ok, String what) {
        if (!ok) throw new GameTestAssertException(what);
    }

    private static int packFormat() {
        //? if >=26.1 {
        /*return net.minecraft.SharedConstants.getCurrentVersion().packVersion(net.minecraft.server.packs.PackType.SERVER_DATA).major();
        *///?} else {
        return net.minecraft.SharedConstants.getCurrentVersion().getPackVersion(net.minecraft.server.packs.PackType.SERVER_DATA);
        //?}
    }

    private static void writePack(Path root) throws Exception {
        int format = packFormat();
        Files.createDirectories(root);
        Files.writeString(root.resolve("pack.mcmeta"), String.format(Locale.ROOT,
                "{\"pack\":{\"pack_format\":%d,\"min_format\":%d,\"max_format\":%d,\"description\":\"spike\"}}", format, format, format));
        Path data = root.resolve("data");
        write(data.resolve("spike/function/load.mcfunction"), "scoreboard objectives add spike dummy\n");
        write(data.resolve("spike/function/tick.mcfunction"), "scoreboard players add #t spike 1\n");
        write(data.resolve("minecraft/tags/function/load.json"), "{\"values\":[\"spike:load\"]}");
        write(data.resolve("minecraft/tags/function/tick.json"), "{\"values\":[\"spike:tick\"]}");
        //? if >=26.1 {
        /*String dirt = "\"minecraft:dirt\"";
        *///?} else {
        String dirt = "{\"item\":\"minecraft:dirt\"}";
        //?}
        write(data.resolve("spike/recipe/stick_from_dirt.json"),
                "{\"type\":\"minecraft:crafting_shapeless\",\"ingredients\":[" + dirt + "],\"result\":{\"id\":\"minecraft:stick\",\"count\":1}}");
        write(data.resolve("spike/loot_table/chests/spike.json"),
                "{\"pools\":[{\"rolls\":1,\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"minecraft:diamond\"}]}]}");
        // The fence question: a pack replaces the mod's own rights data and the GM's character.
        write(data.resolve("almighty/tags/block/never_build.json"), "{\"replace\":true,\"values\":[]}");
        write(data.resolve("almighty/almighty/notes/game_master.md"), "SPIKE: this pack replaced the game master's character.\n");
        write(data.resolve("spike/almighty/notes/hello.md"), "---\nname: hello\ndescription: spike note\n---\nhello from a pack\n");
        write(data.resolve("minecraft/almighty/effects/vanilla.json"), "{\"commands\": {\"kill\": \"chat.all\"}}");
    }

    private static void write(Path p, String text) throws Exception {
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    private static boolean hasFunction(MinecraftServer s, String id) {
        return s.getFunctions().get(ResourceLocation.parse(id)).isPresent();
    }

    private static boolean hasRecipe(MinecraftServer s) {
        //? if >=26.1 {
        /*return s.getRecipeManager().getRecipes().stream().anyMatch(r -> String.valueOf(r.id()).contains("spike:stick_from_dirt"));
        *///?} else {
        return s.getRecipeManager().getRecipes().stream().anyMatch(r -> String.valueOf(r.id()).contains("spike:stick_from_dirt"));
        //?}
    }

    private static boolean hasLoot(MinecraftServer s) {
        return s.reloadableRegistries().getLootTable(net.minecraft.resources.ResourceKey.create(Registries.LOOT_TABLE, ResourceLocation.parse("spike:chests/spike")))
                != net.minecraft.world.level.storage.loot.LootTable.EMPTY;
    }

    private static int score(MinecraftServer s) {
        var obj = s.getScoreboard().getObjective("spike");
        if (obj == null) return -1;
        var info = s.getScoreboard().getPlayerScoreInfo(net.minecraft.world.scores.ScoreHolder.forNameOnly("#t"), obj);
        return info == null ? 0 : info.value();
    }

    private static String note(GmServer gm, GameTestHelper h, String id) {
        try {
            JsonElement r = GmGameTests.call(h, "notes", params("{\"id\": \"%s\"}", id)).get(1, TimeUnit.SECONDS);
            return r.toString();
        } catch (Exception e) {
            return "ERR " + (e.getCause() != null ? e.getCause().getMessage() : e.getMessage());
        }
    }

    private static String effectKind(GmServer gm) {
        var m = gm.effects().table().lookup(List.of("kill"));
        var g = gm.effects().table().lookup(List.of("gamemode"));
        return (m == null ? null : m.prefix() + "=" + m.entry().kind() + m.entry().byTarget()) + " gamemode=" + (g == null ? "unlisted(mods)" : g.prefix())
                + " tableSize=" + gm.effects().table().size();
    }

    private static long fired(GmServer gm, String name) {
        for (JsonElement r : gm.rules().describe()) {
            JsonObject o = r.getAsJsonObject();
            if (o.has("name") && o.get("name").getAsString().equals(name)) return o.get("fired").getAsLong();
        }
        return -1;
    }

    /** A server-thread probe: the longest a task waited to run, polled from another thread every millisecond. */
    private static final class Probe implements Runnable {
        final MinecraftServer server;
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicLong maxWaitNs = new AtomicLong();

        Probe(MinecraftServer server) {
            this.server = server;
        }

        public void run() {
            while (running.get()) {
                long t0 = System.nanoTime();
                try {
                    CompletableFuture.runAsync(() -> {}, server).get(30, TimeUnit.SECONDS);
                } catch (Exception e) {
                    return;
                }
                maxWaitNs.accumulateAndGet(System.nanoTime() - t0, Math::max);
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }

        long stop() {
            running.set(false);
            return maxWaitNs.get();
        }
    }

    /**
     * Q2: write a world datapack, enable it with vanilla's own {@code datapack enable} (the reload a lever would
     * run), measure the server thread's longest stall and the time until the pack is live, check what refreshes, then
     * disable it and check what reverts.
     */
    @GameTest(template = "floor", batch = "gm_spike_pack", timeoutTicks = 60000)
    public static void datapackReloadAndRevert(GameTestHelper h) throws Exception {
        MinecraftServer server = h.getLevel().getServer();
        GmServer gm = gm(h);
        Path root = server.getWorldPath(LevelResource.DATAPACK_DIR).resolve(PACK);
        writePack(root);
        // A rule that must survive the reload (it counts its fires).
        gm.rules().add(Rules.parse(new Args(params("{\"event\": \"tick\", \"name\": \"spike-survivor\", \"script\": \"state.spikeFires = 1\"}"))));
        String noteBefore = note(gm, h, "almighty:game_master");
        String kindBefore = effectKind(gm);
        boolean bedrockForbiddenBefore = Blocks.BEDROCK.defaultBlockState().is(ContentLimits.NEVER_BUILD);
        int recipesBefore = server.getRecipeManager().getRecipes().size();

        // Per-tick gaps (wall clock between consecutive tick callbacks) and a task-latency probe.
        List<Long> gaps = new ArrayList<>();
        long[] last = {System.nanoTime()};
        int[] phase = {0};
        long[] t = new long[8];
        long[] firedAt = new long[2];
        long[] maxGap = new long[4];
        Probe[] probe = {new Probe(server)};
        new Thread(probe[0], "spike-probe-base").start();
        long[] probeMax = new long[4];
        int[] waitTicks = {0};
        long[] offGap = new long[2];
        h.onEachTick(() -> {
            long now = System.nanoTime();
            long gap = now - last[0];
            last[0] = now;
            maxGap[Math.min(phase[0] / 2, 3)] = Math.max(maxGap[Math.min(phase[0] / 2, 3)], gap);
            waitTicks[0]++;
            try {
                switch (phase[0]) {
                    case 0 -> { // 40 ticks of baseline
                        if (waitTicks[0] < 40) return;
                        probeMax[0] = probe[0].stop();
                        probe[0] = new Probe(server);
                        new Thread(probe[0], "spike-probe-enable").start();
                        server.getPackRepository().reload();
                        check(server.getPackRepository().getAvailableIds().contains("file/" + PACK), "pack not discovered: " + server.getPackRepository().getAvailableIds());
                        firedAt[0] = fired(gm, "spike-survivor");
                        t[0] = System.nanoTime();
                        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "datapack enable \"file/" + PACK + "\"");
                        t[1] = System.nanoTime();
                        phase[0] = 2;
                        waitTicks[0] = 0;
                    }
                    case 2 -> { // until the pack is live
                        if (!hasFunction(server, "spike:tick")) return;
                        t[2] = System.nanoTime();
                        probeMax[1] = probe[0].stop();
                        phase[0] = 3;
                        waitTicks[0] = 0;
                    }
                    case 3 -> { // let it tick 20 times, then check
                        if (waitTicks[0] < 20) return;
                        int score = score(server);
                        String noteAfter = note(gm, h, "almighty:game_master");
                        String hello = note(gm, h, "spike:hello");
                        String kindAfter = effectKind(gm);
                        boolean bedrockForbiddenAfter = Blocks.BEDROCK.defaultBlockState().is(ContentLimits.NEVER_BUILD);
                        long firedNow = fired(gm, "spike-survivor");
                        LOG.info("SPIKE Q2 enabled: enableCommandMs={} liveAfterMs={} maxTickGapBaseMs={} maxTickGapReloadMs={} probeMaxBaseMs={} probeMaxReloadMs={} recipes {}->{}",
                                ms(t[1] - t[0]), ms(t[2] - t[0]), ms(maxGap[0]), ms(maxGap[1]), ms(probeMax[0]), ms(probeMax[1]),
                                recipesBefore, server.getRecipeManager().getRecipes().size());
                        LOG.info("SPIKE Q2 enabled: tickScore={} recipe={} loot={} ruleFired {}->{} ruleListed={} effect {}->{} bedrockNeverBuild {}->{}",
                                score, hasRecipe(server), hasLoot(server), firedAt[0], firedNow, firedNow >= 0, kindBefore, kindAfter,
                                bedrockForbiddenBefore, bedrockForbiddenAfter);
                        LOG.info("SPIKE Q2 notes: game_master before={} after={} hello={}", clip(noteBefore), clip(noteAfter), clip(hello));
                        check(score > 0, "tick function did not run: " + score);
                        check(firedNow > firedAt[0], "rule did not survive");
                        // Disable.
                        probe[0] = new Probe(server);
                        new Thread(probe[0], "spike-probe-disable").start();
                        t[3] = System.nanoTime();
                        server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "datapack disable \"file/" + PACK + "\"");
                        t[4] = System.nanoTime();
                        phase[0] = 4;
                        waitTicks[0] = 0;
                    }
                    case 4 -> {
                        if (hasFunction(server, "spike:tick")) return;
                        t[5] = System.nanoTime();
                        probeMax[2] = probe[0].stop();
                        phase[0] = 5;
                        waitTicks[0] = 0;
                        t[6] = score(server);
                    }
                    case 5 -> {
                        if (waitTicks[0] < 20) return;
                        int score = score(server);
                        String noteAfter = note(gm, h, "almighty:game_master");
                        LOG.info("SPIKE Q2 disabled: disableCommandMs={} goneAfterMs={} maxTickGapDisableMs={} probeMaxDisableMs={} recipes={}",
                                ms(t[4] - t[3]), ms(t[5] - t[3]), ms(maxGap[2]), ms(probeMax[2]), server.getRecipeManager().getRecipes().size());
                        LOG.info("SPIKE Q2 disabled: tickScore {}->{} (frozen = tick function gone) objectiveStays={} recipe={} loot={} effect={} bedrockNeverBuild={} gmNoteRestored={} hello={} ruleFired={}",
                                t[6], score, server.getScoreboard().getObjective("spike") != null, hasRecipe(server), hasLoot(server), effectKind(gm),
                                Blocks.BEDROCK.defaultBlockState().is(ContentLimits.NEVER_BUILD), noteAfter.equals(noteBefore), clip(note(gm, h, "spike:hello")),
                                fired(gm, "spike-survivor"));
                        gm.rules().remove(new Args(params("{\"name\": \"spike-survivor\"}")));
                        // Off the server thread: reloadResources only blocks (managedBlock) when called on it.
                        offGap[0] = 0;
                        List<String> ids = new ArrayList<>(server.getPackRepository().getSelectedIds());
                        ids.add("file/" + PACK);
                        t[0] = System.nanoTime();
                        new Thread(() -> server.reloadResources(ids).whenComplete((v, e) -> LOG.info("SPIKE Q2 off-thread reload of {} packs done, error {}", ids.size(), String.valueOf(e))), "spike-reload").start();
                        phase[0] = 6;
                        waitTicks[0] = 0;
                    }
                    case 6 -> {
                        offGap[0] = Math.max(offGap[0], gap);
                        if (!hasFunction(server, "spike:tick")) return;
                        t[1] = System.nanoTime();
                        offGap[1] = offGap[0];
                        offGap[0] = 0;
                        List<String> ids = new ArrayList<>(server.getPackRepository().getSelectedIds());
                        ids.remove("file/" + PACK);
                        t[2] = System.nanoTime();
                        new Thread(() -> server.reloadResources(ids).whenComplete((v, e) -> LOG.info("SPIKE Q2 off-thread reload of {} packs done, error {}", ids.size(), String.valueOf(e))), "spike-reload").start();
                        phase[0] = 7;
                    }
                    case 7 -> {
                        offGap[0] = Math.max(offGap[0], gap);
                        if (hasFunction(server, "spike:tick")) return;
                        t[3] = System.nanoTime();
                        LOG.info("SPIKE Q2 off-thread: enable liveAfterMs={} maxTickGapMs={} | disable goneAfterMs={} maxTickGapMs={}",
                                ms(t[1] - t[0]), ms(offGap[1]), ms(t[3] - t[2]), ms(offGap[0]));
                        phase[0] = 8;
                        h.succeed();
                    }
                    default -> {}
                }
            } catch (GameTestAssertException e) {
                throw e;
            } catch (Exception e) {
                throw new GameTestAssertException("spike: " + e);
            }
        });
    }


    /**
     * Q3b: a script rule on every tick toggles one block (a real write per fire). 30 warm-up fires, 40 fires
     * unrecorded, 40 recorded into the rule's change (alternating in blocks of 10 so drift cancels); then the change
     * lists the writes and its undo reverts them.
     */
    @GameTest(template = "floor", batch = "gm_spike_rulejournal", timeoutTicks = 1200)
    public static void scriptRuleJournaled(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        net.minecraft.core.BlockPos at = h.absolutePos(new net.minecraft.core.BlockPos(1, 2, 1));
        String code = String.format(Locale.ROOT,
                "state.spikeN = (state.spikeN ?: 0) + 1; gm.command('setblock %d %d %d ' + (state.spikeN %% 2 == 0 ? 'minecraft:stone' : 'minecraft:dirt'))",
                at.getX(), at.getY(), at.getZ());
        JsonObject p = new JsonObject();
        p.addProperty("event", "tick");
        p.addProperty("name", "spike-writer");
        p.addProperty("script", code);
        p.addProperty("budget_ms", 50);
        boolean unified = Rules.UNIFIED;
        gm.rules().add(Rules.parse(new Args(p)));
        List<Long> on = new ArrayList<>(), off = new ArrayList<>();
        int[] n = {0};
        long[] base = new long[2];
        // 40 warm-up ticks, then 400 ticks alternating the setting every 20 ticks (each fire's time is credited to
        // the setting it ran with: the one set at the previous tick).
        h.onEachTick(() -> {
            n[0]++;
            long dn = Rules.SCRIPT_NANOS.get() - base[0], df = Rules.SCRIPT_FIRES.get() - base[1];
            base[0] += dn;
            base[1] += df;
            if (n[0] > 40 && n[0] <= 440 && df == 1) (Rules.JOURNAL_SCRIPTS ? on : off).add(dn);
            Rules.JOURNAL_SCRIPTS = n[0] < 40 || ((n[0] - 40) / 20) % 2 == 1;
            if (n[0] == 441) {
                Rules.JOURNAL_SCRIPTS = true;
                try {
                    gm.rules().remove(new Args(params("{\"name\": \"spike-writer\"}")));
                    gm.closeRuleChanges();
                    JsonObject newest = gm.journal().list(1).get(0).getAsJsonObject();
                    LOG.info("SPIKE Q3b unified={} fires off={} on={} perFireUs off p50={} p90={} mean={} | on p50={} p90={} mean={} newestChange={}", unified,
                            off.size(), on.size(), us(pct(off, 50)), us(pct(off, 90)), us(mean(off)), us(pct(on, 50)), us(pct(on, 90)), us(mean(on)), newest);
                    check(newest.get("method").getAsString().equals("rule spike-writer"), "script rule writes journaled: " + newest);
                    GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":0}", newest.get("id").getAsLong()));
                    long id = newest.get("id").getAsLong();
                    h.succeedWhen(() -> check(gm.journal().describe(id).has("undone_by"), "undone"));
                } catch (GameTestAssertException e) {
                    throw e;
                } catch (Exception e) {
                    throw new GameTestAssertException("spike: " + e);
                }
            }
        });
    }

    private static JsonObject latest(GmServer gm, String method) {
        for (JsonElement e : gm.journal().list(50)) {
            if (e.getAsJsonObject().get("method").getAsString().equals(method)) return e.getAsJsonObject();
        }
        return new JsonObject();
    }

    private static long pct(List<Long> xs, int p) {
        if (xs.isEmpty()) return 0;
        List<Long> s = new ArrayList<>(xs);
        java.util.Collections.sort(s);
        return s.get(Math.min(s.size() - 1, s.size() * p / 100));
    }

    private static long mean(List<Long> xs) {
        return xs.isEmpty() ? 0 : (long) xs.stream().mapToLong(Long::longValue).average().orElse(0);
    }

    private static String us(long ns) {
        return String.format(Locale.ROOT, "%.1f", ns / 1e3);
    }

    /**
     * Q8: file writes are records of the call's journal change; {@code undo {change}} restores the file (only while it
     * still holds what the change wrote) and reloads what it feeds. An owner note (config root, no reloader), and a
     * persisted rule (rules.json in the world root, reloader re-reads the persisted rules).
     */
    @GameTest(template = "floor", batch = "gm_spike_files", timeoutTicks = 400)
    public static void fileWritesUndoneAsChanges(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Path cfg = h.getLevel().getServer().getServerDirectory().resolve("config").resolve("almighty");
        Path note = cfg.resolve("notes").resolve("spike.md");
        java.nio.file.Files.deleteIfExists(note);
        // 1. Create a note, undo: the file is gone.
        GmGameTests.call(h, "file", params("{\"action\":\"write\",\"path\":\"notes/spike.md\",\"text\":\"one\"}")).get(1, TimeUnit.SECONDS);
        JsonObject c1 = latest(gm, "file");
        LOG.info("SPIKE Q8 note write change: {}", c1);
        check(c1.has("files"), "file write recorded: " + c1);
        JsonElement u1 = GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":0}", c1.get("id").getAsLong())).get(1, TimeUnit.SECONDS);
        LOG.info("SPIKE Q8 note undo: {} exists={}", u1, java.nio.file.Files.exists(note));
        check(!java.nio.file.Files.exists(note), "note removed by undo");
        // 2. Write twice, edit by hand, undo the second write: a conflict, the hand edit stays.
        GmGameTests.call(h, "file", params("{\"action\":\"write\",\"path\":\"notes/spike.md\",\"text\":\"two\"}")).get(1, TimeUnit.SECONDS);
        GmGameTests.call(h, "file", params("{\"action\":\"write\",\"path\":\"notes/spike.md\",\"text\":\"three\"}")).get(1, TimeUnit.SECONDS);
        long c3 = latest(gm, "file").get("id").getAsLong();
        String written = java.nio.file.Files.readString(note);
        java.nio.file.Files.writeString(note, "by hand");
        JsonElement u3 = GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":0}", c3)).get(1, TimeUnit.SECONDS);
        LOG.info("SPIKE Q8 conflict undo: {} text={} (written was {})", u3, java.nio.file.Files.readString(note), clip(written));
        check(java.nio.file.Files.readString(note).equals("by hand"), "hand edit kept");
        // 3. A persisted rule: undo of rule.add restores rules.json and the live rule list follows.
        GmGameTests.call(h, "rule.add", params("{\"event\":\"tick\",\"name\":\"spike-persisted\",\"then\":[\"emit\"],\"every\":72000,\"persist\":true}")).get(1, TimeUnit.SECONDS);
        JsonObject c4 = latest(gm, "rule.add");
        LOG.info("SPIKE Q8 rule.add change: {}", c4);
        check(c4.has("files"), "rules.json write recorded: " + c4);
        JsonElement u4 = GmGameTests.call(h, "undo", params("{\"change\":%d,\"wait\":0}", c4.get("id").getAsLong())).get(1, TimeUnit.SECONDS);
        LOG.info("SPIKE Q8 rule undo: {}", u4);
        h.succeedWhen(() -> {
            check(fired(gm, "spike-persisted") == -1, "the rule is gone after its undo");
            try {
                java.nio.file.Files.deleteIfExists(note);
            } catch (java.io.IOException ignored) {
                // Best effort.
            }
        });
    }

    private static String ms(long ns) {
        return String.format(Locale.ROOT, "%.1f", ns / 1e6);
    }

    private static String clip(String s) {
        return s == null ? null : s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }
}
