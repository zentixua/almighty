package ua.zentix.almighty.gametest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.effect.Effect;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.player;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.newest;
import static ua.zentix.almighty.gametest.GmGameTests.count;

/**
 * {@code undoable} in the effect tables is tested data. Every kind some entry or default marks
 * {@code journal} has a GameTest that performs a command of that kind and reverts it ({@link UndoCase} on the test;
 * the kinds the older undo tests already cover are marked there), and {@link #everyJournalKindHasATest} fails when one
 * is missing or a marked command is not that kind. The tests here cover the kinds no older test did. Each runs its
 * command as the GM (the undo is the same whoever asked); the kind is read for the player's own request by the coverage
 * test. Every revert result says what it restored, kept and missed ({@code report}).
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmUndoKindGameTests {
    private GmUndoKindGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    /** The test classes whose methods may carry {@link UndoCase}. */
    private static final List<Class<?>> CLASSES = List.of(GmUndoKindGameTests.class, GmUndoGameTests.class, GmJournalGameTests.class,
            GmPlayerUndoGameTests.class);

    /** A GM command call, run at once on the server thread: its result and its change id. */
    private static JsonArray command(GmServer gm, String... commands) throws Exception {
        JsonArray a = new JsonArray();
        for (String c : commands) a.add(c);
        JsonObject p = new JsonObject();
        p.add("commands", a);
        JsonArray r = gm.dispatch().invoke(GM, "command", p).join().getAsJsonArray();
        for (JsonElement e : r) check(e.getAsJsonObject().get("ok").getAsBoolean(), "the command ran: " + r);
        return r;
    }

    private static JsonObject undo(GmServer gm, long id) throws Exception {
        JsonObject r = gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).join().getAsJsonObject();
        check(r.has("report"), "the revert says what it restored, kept and missed: " + r);
        return r;
    }

    private static void leave(GameTestHelper h, ServerPlayer... players) {
        for (ServerPlayer p : players) h.getLevel().getServer().getPlayerList().remove(p);
    }

    private static long restoredParts(JsonObject undo) {
        JsonObject restored = undo.getAsJsonObject("report").getAsJsonObject("restored");
        return restored.has("player_parts") ? restored.get("player_parts").getAsLong() : 0;
    }

    /**
     * The check CI runs: every kind the live effect tables mark journal (but {@code read}, which changes
     * nothing) has a marked GameTest, and every marked command is read as its kind with {@code undoable: journal}.
     */
    @GameTest(template = "floor", batch = "gm_undo_kinds_covered")
    public static void everyJournalKindHasATest(GameTestHelper h) {
        GmServer gm = gm(h);
        Set<String> journal = new TreeSet<>(gm.effects().table().journalKinds().keySet());
        journal.remove(Effect.READ);
        journal.remove("others.observe");   // a read of another player: nothing to undo
        check(journal.contains("blocks") && journal.size() > 5, "the shipped table marks kinds journal: " + journal);
        String name = "e38cover";
        ServerPlayer p = player(h, name, UUID.randomUUID());
        Map<String, List<String>> covered = new TreeMap<>();
        try {
            BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
            CommandSourceStack source = h.getLevel().getServer().createCommandSourceStack().withLevel(h.getLevel()).withPosition(Vec3.atBottomCenterOf(at));
            for (Class<?> c : CLASSES) {
                for (Method m : c.getDeclaredMethods()) {
                    UndoCase[] cases = m.getAnnotationsByType(UndoCase.class);
                    if (cases.length == 0) continue;
                    check(m.isAnnotationPresent(GameTest.class), c.getSimpleName() + "." + m.getName() + " is marked but is not a GameTest");
                    for (UndoCase u : cases) {
                        String cmd = u.command().replace("{p}", name);
                        Effect e = gm.effects().read(source, List.of(cmd), u.self() ? p.getUUID() : null).get(0);
                        String where = c.getSimpleName() + "." + m.getName() + ": " + cmd + " → " + e.plain();
                        check(e.kinds().contains(u.kind()), where + " is not " + u.kind());
                        check("journal".equals(e.undoable()), where + " is not journal: " + e.undoable());
                        covered.computeIfAbsent(u.kind(), k -> new java.util.ArrayList<>()).add(c.getSimpleName() + "." + m.getName());
                    }
                }
            }
        } finally {
            leave(h, p);
        }
        Set<String> missing = new TreeSet<>(journal);
        missing.removeAll(covered.keySet());
        check(missing.isEmpty(), "kinds marked journal with no GameTest that performs and reverts them: " + missing
                + " (where: " + gm.effects().table().journalKinds() + "); add one marked @UndoCase or mark the kind partial or none");
        h.succeed();
    }

    /**
     * What does not come back whole is never called journal: a player moved or put in another mode (partial), a harmful
     * effect on a player,  a border setting other than its center and size.
     */
    @GameTest(template = "floor", batch = "gm_undo_kinds_not_journal")
    public static void whatTheJournalCannotRestoreIsNotJournal(GameTestHelper h) {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "e38not", UUID.randomUUID());
        net.minecraft.world.entity.Entity pig = h.spawn(Gt.PIG, new BlockPos(3, 2, 3));
        pig.addTag("e38rex");
        try {
            BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
            CommandSourceStack source = h.getLevel().getServer().createCommandSourceStack().withLevel(h.getLevel()).withPosition(Vec3.atBottomCenterOf(at));
            Map<String, String> expected = new java.util.LinkedHashMap<>();
            expected.put("tp e38not ~ ~ ~", "partial");
            // A mob moved goes back while it is still there; what it did meanwhile stays.
            expected.put("tp @e[tag=e38rex] ~ ~ ~", "partial");
            // 26.3's item command takes a slot source, which the reader does not resolve: partial there.
            //? if >=26.3 {
            /*expected.put("item replace entity e38not hotbar.0 with minecraft:stone", "partial");
            *///?} else {
            expected.put("item replace entity e38not hotbar.0 with minecraft:stone", "journal");
            expected.put("item replace entity e38not enderchest.0 with minecraft:stone", "journal");
            //?}
            expected.put("effect give e38not minecraft:slowness 10", "none");
            expected.put("gamemode creative e38not", "partial");
            expected.put("effect clear e38not", "none");
            expected.put("xp add e38not 7 levels", "journal");
            expected.put("effect give e38not minecraft:speed 10", "none");
            expected.put("effect give @e[tag=e38rex] minecraft:speed 10", "journal");
            expected.put("give e38not minecraft:diamond", "journal");
            expected.put("effect give e38not minecraft:wither 60 2", "none");
            expected.put("worldborder damage amount 5", "none");
            expected.put("worldborder set 59999000", "journal"); // no player outside it, whatever other tests have online
            for (var e : expected.entrySet()) {
                Effect read = gm.effects().read(source, List.of(e.getKey()), null).get(0);
                check(e.getValue().equals(read.undoable()), e.getKey() + " → " + read.plain() + ", expected undo: " + e.getValue());
                // What comes back in part and is no move, mode or hurt runs unasked.
                if (e.getKey().contains("player.cursor")) check(!read.unrestorable(), e.getKey() + " asks an owner");
            }
        } finally {
            pig.discard();
            leave(h, p);
        }
        h.succeed();
    }

    /** A pig standing still, tagged, placed by the test (no GM change made it). */
    private static net.minecraft.world.entity.Entity pig(GameTestHelper h, BlockPos at, String tag) {
        var pig = h.spawn(Gt.PIG, at);
        pig.setNoAi(true);
        pig.addTag(tag);
        return pig;
    }

    /**
     * A mob it moved, tagged or rewrote is put back ({@code audit/CreatureState}; {@code GmCreatureUndoGameTests} has whom a later hand
     * has), one it killed is not, and its commands read so; below the owner none of that asks the owner (the world's mobs are the GM's to
     * play with; only others' things and the world are). Another player's pet or a named mob, being someone's, asks the owner whatever of it an
     * undo gives back; so does another player moved (they come back only while they are still there).
     */
    @GameTest(template = "floor", batch = "gm_undo_kind_entities", timeoutTicks = 60_000)
    public static void movedAndRewrittenMobsGoBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var a = pig(h, new BlockPos(2, 2, 2), "g53a");
        BlockPos to = h.absolutePos(new BlockPos(9, 2, 2)), from = a.blockPosition();
        long change;
        try {
            CommandSourceStack source = h.getLevel().getServer().createCommandSourceStack().withLevel(h.getLevel()).withPosition(Vec3.atBottomCenterOf(h.absolutePos(new BlockPos(4, 2, 4))));
            for (var c : java.util.Map.of("tp @e[tag=g53a] ~ ~ ~", "partial", "data merge entity @e[tag=g53a,limit=1] {Silent:1b}", "partial", "tag @e[tag=g53a] add x", "journal",
                    "kill @e[tag=g53a]", "none", "effect give @e[tag=g53a] minecraft:slowness 10", "journal", "ride @e[tag=g53a,limit=1] dismount", "none").entrySet()) {
                Effect e = gm.effects().read(source, List.of(c.getKey()), null).get(0);
                check(c.getValue().equals(e.undoable()) && !e.unrestorable(), c.getKey() + " → " + e.plain() + ": undoable " + e.undoable()
                        + ", owner asked " + e.unrestorable());
            }
            // Someone's entity (another player's tamed wolf, a named mob) is theirs: below the owner that asks the owner. So
            // does another player moved: that comes back only in part.
            ServerPlayer bob = player(h, "g53bob", UUID.randomUUID());
            var server = h.getLevel().getServer();
            BlockPos wolfAt = h.absolutePos(new BlockPos(6, 2, 6));
            var named = pig(h, new BlockPos(4, 2, 6), "g53named");
            try {
                named.setCustomName(net.minecraft.network.chat.Component.literal("g53rex"));
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                        String.format(Locale.ROOT, "summon minecraft:wolf %d %d %d {NoAI:1b,Tags:[\"g53wolf\"]}", wolfAt.getX(), wolfAt.getY(), wolfAt.getZ()));
                var wolves = h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(wolfAt).inflate(2),
                        x -> x instanceof net.minecraft.world.entity.TamableAnimal && Mc.tags(x).contains("g53wolf"));
                check(wolves.size() == 1, "one wolf");
                ((net.minecraft.world.entity.TamableAnimal) wolves.get(0)).tame(bob);
                for (String c : List.of("tp @e[type=minecraft:pig,name=g53rex] ~ ~ ~", "effect give @e[tag=g53wolf] minecraft:speed 10",
                        "tp @e[tag=g53wolf] ~ ~ ~", "tag @e[tag=g53wolf] add x", "kill @e[tag=g53wolf]")) {
                    Effect e = gm.effects().read(source, List.of(c), null).get(0);
                    check(e.target() == ua.zentix.almighty.policy.effect.EffectTable.Target.OTHERS && e.undoable().equals(c.startsWith("kill") || c.startsWith("effect") ? "none" : c.startsWith("tp") ? "partial" : "journal")
                            && e.unrestorable(), c + " → " + e.plain() + ": undoable " + e.undoable() + ", owner asked " + e.unrestorable());
                }
                Effect moved = gm.effects().read(source.withPosition(Vec3.atBottomCenterOf(h.absolutePos(new BlockPos(4, 2, 4)))),
                        List.of("tp g53bob ~ ~ ~"), null).get(0);
                check("partial".equals(moved.undoable()) && moved.unrestorable(), "another player moved is undoable in part and asks the owner: "
                        + moved.undoable() + " " + moved.unrestorable());
            } finally {
                named.discard();
                for (var w : h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(wolfAt).inflate(4),
                        x -> Mc.tags(x).contains("g53wolf"))) w.discard();
                leave(h, bob);
            }
            // Its own agent: the newest change overall may be a rule's, not this one.
            Caller own = new Caller(Agents.of(Map.of("g53own", "h".repeat(32))).get("g53own"), "test");
            JsonObject p = params("{\"commands\":[\"tp @e[tag=g53a] %d %d %d\",\"tag @e[tag=g53a] add g53x\"]}", to.getX(), to.getY(), to.getZ());
            for (JsonElement r : gm.dispatch().invoke(own, "command", p).join().getAsJsonArray()) {
                check(r.getAsJsonObject().get("ok").getAsBoolean(), "the command ran: " + r);
            }
            check(a.blockPosition().equals(to) && Mc.tags(a).contains("g53x"), "moved and tagged: " + a.blockPosition());
            JsonObject listed = gm.journal().list(1, e -> e.get("agent").getAsString().equals("g53own")).get(0).getAsJsonObject();
            check(listed.get("creatures").getAsInt() == 1, "one mob changed: " + listed);
            change = listed.get("id").getAsLong();
            gm.dispatch().invoke(own, "undo", params("{\"change\":%d,\"wait\":0}", change));
        } catch (Exception | Error e) {
            a.discard();
            throw e;
        }
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(gm.journal().describe(change).has("undone_by"), "undone"))
                .thenExecute(() -> {
                    BlockPos now = a.blockPosition();
                    boolean tagged = Mc.tags(a).contains("g53x");
                    a.discard();
                    check(now.equals(from) && !tagged, "back where it stood, without the tag: " + now);
                })
                .thenSucceed();
    }

    /** self.items: items for oneself are taken back, the player's own stay. */
    @UndoCase(kind = "self.items", command = "give {p} minecraft:diamond 3", self = true)
    @GameTest(template = "floor", batch = "gm_undo_kind_self_items", timeoutTicks = 100)
    public static void selfItemsUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "e38items", UUID.randomUUID());
        try {
            p.getInventory().setItem(5, new ItemStack(Items.DIAMOND, 1));
            command(gm, "give e38items minecraft:diamond 3");
            check(count(p, Items.DIAMOND) == 4, "given");
            JsonObject r = undo(gm, newest(gm));
            check(count(p, Items.DIAMOND) == 1, "the gift went back, the own diamond stays: " + count(p, Items.DIAMOND) + " " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /** others.take: what was cleared from another player comes back. */
    @UndoCase(kind = "others.take", command = "clear {p} minecraft:bread")
    @GameTest(template = "floor", batch = "gm_undo_kind_others_take", timeoutTicks = 100)
    public static void othersTakeUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        ServerPlayer p = player(h, "e38take", UUID.randomUUID());
        try {
            p.getInventory().setItem(2, new ItemStack(Items.BREAD, 7));
            command(gm, "clear e38take minecraft:bread");
            check(count(p, Items.BREAD) == 0, "taken");
            JsonObject r = undo(gm, newest(gm));
            check(count(p, Items.BREAD) == 7 && p.getInventory().getItem(2).is(Items.BREAD), "back in its slot: " + r);
            check(restoredParts(r) >= 1, "reported restored: " + r);
        } finally {
            leave(h, p);
        }
        h.succeed();
    }

    /**
     * Results say it: each command's result names its {@code undoable}, and a revert's {@code report} counts what
     * it put back, what it left because it changed since ({@code kept}), and blocks still {@code pending} at wait 0.
     */
    @GameTest(template = "floor", batch = "gm_undo_kind_report", timeoutTicks = 200)
    public static void resultsSayWhatUndoCanAndDid(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos a = h.absolutePos(new BlockPos(2, 2, 2)), b = h.absolutePos(new BlockPos(3, 2, 2));
        JsonArray ran = command(gm, String.format(Locale.ROOT, "fill %d %d %d %d %d %d minecraft:stone", a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ()),
                "say hello");
        check(ran.get(0).getAsJsonObject().get("undoable").getAsString().equals("journal"), "a fill is journal: " + ran);
        check(ran.get(1).getAsJsonObject().get("undoable").getAsString().equals("none"), "a line said is none: " + ran);
        long id = newest(gm);
        // Someone builds over one of the two positions since: the revert keeps it and says so.
        h.getLevel().setBlockAndUpdate(b, Blocks.GOLD_BLOCK.defaultBlockState());
        JsonObject r = undo(gm, id);
        JsonObject report = r.getAsJsonObject("report");
        check(report.has("pending") || report.getAsJsonObject("restored").has("blocks"), "blocks pending or restored at wait 0: " + r);
        h.succeedWhen(() -> {
            check(h.getLevel().getBlockState(a).isAir() && h.getLevel().getBlockState(b).is(Blocks.GOLD_BLOCK), "reverted, the gold stays");
            JsonObject again;
            try {
                // The finished revert's jobs, described as a later wait would report them.
                JsonArray jobs = r.getAsJsonArray("jobs");
                List<JsonObject> ds = new java.util.ArrayList<>();
                for (JsonElement j : jobs) ds.add(gm.jobs().get(j.getAsLong()).describe());
                again = ua.zentix.almighty.audit.RevertReport.of(r, ds, null);
            } catch (RuntimeException e) {
                throw new GameTestAssertException(e.toString());
            }
            check(again.getAsJsonObject("restored").get("blocks").getAsInt() == 1 && again.getAsJsonObject("kept").get("blocks").getAsInt() == 1,
                    "one restored, one kept: " + again);
        });
    }

    /**
     * forceload add, the safe way (world/ForcedChunks): sent as its own command line it loads nothing on the server
     * thread (the chunk is neither forced nor full when the call returns), a job forces the box once it loaded in the
     * background, and an undo unforces only what this call newly forced: a chunk someone else forced before stays.
     */
    @UndoCase(kind = "world.rules", command = "forceload add 0 0")
    @GameTest(template = "floor", batch = "gm_undo_kind_forceload", timeoutTicks = 2400)
    public static void forceloadLoadsFirstAndUndoRemovesOnlyItsOwn(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var level = h.getLevel();
        // Far from every test and player: nothing has loaded these chunks.
        int x = 1_200_000, z = 1_200_000 + (int) (System.nanoTime() & 0xFFF) * 16;
        int cx = x >> 4, cz = z >> 4;
        level.setChunkForced(cx + 1, cz, true);
        try {
            check(level.getChunkSource().getChunkNow(cx, cz) == null, "the chunk was loaded before the call");
            JsonArray r = GmGameTests.call(h, "command", params("{\"commands\":[\"forceload add %d %d %d %d\"]}", x, z, x + 16, z))
                    .get(5, java.util.concurrent.TimeUnit.SECONDS).getAsJsonArray();
            JsonObject line = r.get(0).getAsJsonObject();
            check(line.get("ok").getAsBoolean() && line.has("job"), "a job loads the box first: " + r);
            check(!Mc.forcedChunks(level).contains(Mc.chunkKey(cx, cz)), "forced before it loaded");
            check(level.getChunkSource().getChunkNow(cx, cz) == null, "the call loaded the chunk on the server thread");
            long job = line.get("job").getAsLong();
            long change = gm.jobs().get(job).changeId();
            check(change > 0, "the job writes into the call's change");
            // Background loading cannot keep up with GameTest ticks (tests.md): the test loads the box and its ring itself.
            for (int i = cx - 1; i <= cx + 2; i++) for (int j = cz - 1; j <= cz + 1; j++) level.getChunk(i, j);
            java.util.concurrent.atomic.AtomicBoolean undone = new java.util.concurrent.atomic.AtomicBoolean();
            h.succeedWhen(() -> {
                var j = gm.jobs().get(job);
                check(j != null && j.state() == ua.zentix.almighty.work.Job.State.DONE, "the job forced the box: " + (j == null ? null : j.describe()));
                if (undone.compareAndSet(false, true)) {
                    check(Mc.forcedChunks(level).contains(Mc.chunkKey(cx, cz)), "forced once loaded");
                    try {
                        JsonObject u = gm.undo().revert(change, null, new JsonObject(), 0).get(5, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
                        check(u.toString().contains("forceload"), "the undo names the forced chunk: " + u);
                    } catch (Exception e) {
                        throw new GameTestAssertException("undo: " + e);
                    }
                }
                check(!Mc.forcedChunks(level).contains(Mc.chunkKey(cx, cz)), "the undo unforced the chunk this call forced");
                check(Mc.forcedChunks(level).contains(Mc.chunkKey(cx + 1, cz)), "the chunk someone else forced stays forced");
                level.setChunkForced(cx + 1, cz, false);
            });
        } catch (RuntimeException | Error e) {
            level.setChunkForced(cx, cz, false);
            level.setChunkForced(cx + 1, cz, false);
            throw e;
        }
    }
}
