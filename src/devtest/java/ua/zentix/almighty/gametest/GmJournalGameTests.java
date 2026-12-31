package ua.zentix.almighty.gametest;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.work.Ticks;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.audit.JournalFiles;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;

import java.util.List;
import java.util.Map;

import static ua.zentix.almighty.gametest.GmGameTests.gm;
import static ua.zentix.almighty.gametest.GmGameTests.params;
import static ua.zentix.almighty.gametest.GmGameTests.within;
import static ua.zentix.almighty.gametest.GmGameTests.check;
import static ua.zentix.almighty.gametest.GmGameTests.newest;
import static ua.zentix.almighty.gametest.GmDecideGameTests.ticket;

/**
 * The change journal (plan step 8): block writes of any GM call — a command, a script — are recorded on disk as
 * they happen; undo of a change restores only positions that still hold what the change put there.
 */
@GameTestHolder(Almighty.ID)
@PrefixGameTestTemplate(false)
public final class GmJournalGameTests {
    private GmJournalGameTests() {}

    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test");

    /** The server's journal as the next start finds it, had the server died now: opened on a copy, since opening clears the folder. */
    static Journal reopened(GmServer gm) {
        gm.journal().written();
        try (var files = java.nio.file.Files.newDirectoryStream(gm.server().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("almighty").resolve("changes"), "*.*")) {
            java.nio.file.Path copy = java.nio.file.Files.createTempDirectory("almighty-journal-reopened");
            for (java.nio.file.Path f : files) java.nio.file.Files.copy(f, copy.resolve(f.getFileName()));
            return new Journal(copy);
        } catch (java.io.IOException e) {
            throw new GameTestAssertException("the journal's folder: " + e);
        }
    }

    /** Two players' requests each set a block (owners, so they apply at once); returns {ticket a, ticket b}. */
    private static String[] twoRequests(GameTestHelper h, GmServer gm, net.minecraft.server.level.ServerPlayer a,
            net.minecraft.server.level.ServerPlayer b, BlockPos pa, BlockPos pb) throws Exception {
        // One the agent makes unasked (GameTest's policy is private: the agent acts as the owner).
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\"]}", pb.getX(), pb.getY() + 1, pb.getZ())).join();
        gm.policies().set(ua.zentix.almighty.policy.Policy.parse("preset = \"friends\"\nidentity = \"proxy\"\nowners = [\""
                + a.getUUID() + "\", \"" + b.getUUID() + "\"]"));
        String ta = ticket(h, gm, a, "gold here"), tb = ticket(h, gm, b, "diamond there");
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:gold_block\"],\"for\":\"%s\"}",
                pa.getX(), pa.getY(), pa.getZ(), ta)).join();
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:diamond_block\"],\"for\":\"%s\"}",
                pb.getX(), pb.getY(), pb.getZ(), tb)).join();
        return new String[] {ta, tb};
    }

    /** Under a ticket, changes {mine: true} lists only the changes made for that player's requests. */
    @GameTest(template = "floor", batch = "gm_journal_mine", timeoutTicks = 200)
    public static void ticketListsOnlyOwnChanges(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var before = gm.policies().current();
        var a = GmGameTests.player(h, "mine-a", java.util.UUID.randomUUID());
        var b = GmGameTests.player(h, "mine-b", java.util.UUID.randomUUID());
        try {
            String[] t = twoRequests(h, gm, a, b, h.absolutePos(new BlockPos(1, 2, 1)), h.absolutePos(new BlockPos(3, 2, 3)));
            com.google.gson.JsonArray mine = gm.dispatch().invoke(GM, "changes", params("{\"mine\":true,\"for\":\"%s\"}", t[0])).join().getAsJsonArray();
            check(mine.size() == 1 && mine.get(0).getAsJsonObject().get("requester").getAsString().equals(a.getUUID().toString()),
                    "only mine-a's change: " + mine);
            com.google.gson.JsonArray own = gm.dispatch().invoke(GM, "changes", params("{\"mine\":true}")).join().getAsJsonArray();
            check(own.size() >= 1 && own.asList().stream().noneMatch(e -> e.getAsJsonObject().has("requester")),
                    "unasked, mine is the agent's own unasked changes: " + own);
            com.google.gson.JsonArray all = gm.dispatch().invoke(GM, "changes", params("{\"for\":\"%s\"}", t[0])).join().getAsJsonArray();
            check(all.size() >= 3, "without mine, the list is unchanged: " + all.size());
        } finally {
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(a);
            h.getLevel().getServer().getPlayerList().remove(b);
        }
        h.succeed();
    }

    /** Undo {change: "latest"} under a ticket reverts that player's latest change, not a newer one of someone else's. */
    @GameTest(template = "floor", batch = "gm_journal_latest", timeoutTicks = 200)
    public static void ticketUndoesOwnLatest(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var before = gm.policies().current();
        var a = GmGameTests.player(h, "latest-a", java.util.UUID.randomUUID());
        var b = GmGameTests.player(h, "latest-b", java.util.UUID.randomUUID());
        BlockPos pa = h.absolutePos(new BlockPos(1, 2, 1)), pb = h.absolutePos(new BlockPos(3, 2, 3));
        try {
            String[] t = twoRequests(h, gm, a, b, pa, pb);
            try {
                gm.dispatch().invoke(GM, "undo", params("{\"change\":\"latest\",\"wait\":0}"));
                throw new GameTestAssertException("latest without a ticket was accepted");
            } catch (RpcException e) {
                check(e.status() == 400, "latest needs for: " + e.getMessage());
            }
            gm.dispatch().invoke(GM, "undo", params("{\"change\":\"latest\",\"wait\":0,\"for\":\"%s\"}", t[0]));
        } catch (Exception e) {
            gm.policies().set(before);
            throw e;
        }
        h.succeedWhen(() -> {
            check(h.getLevel().getBlockState(pa).isAir(), "latest-a's gold went back: " + h.getLevel().getBlockState(pa));
            check(h.getLevel().getBlockState(pb).is(Blocks.DIAMOND_BLOCK), "latest-b's newer change stays");
            gm.policies().set(before);
            h.getLevel().getServer().getPlayerList().remove(a);
            h.getLevel().getServer().getPlayerList().remove(b);
        });
    }

    @UndoCase(kind = "blocks", command = "fill ~ ~ ~ ~2 ~ ~2 minecraft:stone")
    @GameTest(template = "floor", batch = "gm_journal_1", timeoutTicks = 200)
    public static void commandWritesRevertConflictAware(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos a = h.absolutePos(new BlockPos(1, 2, 1)), b = h.absolutePos(new BlockPos(3, 2, 3));
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"fill %d %d %d %d %d %d minecraft:stone\"]}",
                a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ())).join();
        long id = newest(gm);
        JsonObject meta = gm.journal().describe(id);
        check(meta.get("method").getAsString().equals("command") && meta.get("positions").getAsLong() == 9, "the fill was recorded: " + meta);
        var blocks = h.getLevel().registryAccess().lookupOrThrow(Registries.BLOCK);
        JournalFiles.Records r = gm.journal().read(id, tag -> NbtUtils.readBlockState(blocks, tag));
        check(r.size() == 9 && r.after()[0].is(Blocks.STONE) && r.before()[0].isAir(), "on disk, before and after: " + r.size());
        // Someone else changes one of those positions afterwards: the revert leaves it.
        h.getLevel().setBlockAndUpdate(a, Blocks.GOLD_BLOCK.defaultBlockState());
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id));
        h.succeedWhen(() -> {
            check(h.getLevel().getBlockState(a).is(Blocks.GOLD_BLOCK), "a position changed since stays as it is");
            check(h.getLevel().getBlockState(b).isAir(), "the others go back: " + h.getLevel().getBlockState(b));
            check(gm.journal().describe(id).has("undone_by"), "marked undone");
        });
    }

    /**
     * The calls a script makes (gm.command, gm.call) join the script's one change and are undone with
     * it; what the owner's gm.sync block writes directly is not recorded (undo reverts what the GM's own operations
     * recorded): the result and the index say the change is partial, and that block stays.
     */
    @GameTest(template = "floor", batch = "gm_journal_2", timeoutTicks = 4000)
    public static void scriptWritesAreRecorded(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos p = h.absolutePos(new BlockPos(5, 2, 5)), q = h.absolutePos(new BlockPos(6, 2, 5)), s = h.absolutePos(new BlockPos(7, 2, 5));
        var f = gm.dispatch().invoke(Caller.INTERNAL, "script", params("{\"code\":\"gm.command('setblock %d %d %d minecraft:gold_block'); "
                        + "gm.call('command', [commands: ['setblock %d %d %d minecraft:stone']]); "
                        + "gm.sync { server -> server.overworld().setBlockAndUpdate(new BlockPos(%d, %d, %d), Blocks.DIAMOND_BLOCK.defaultBlockState()) }; 1\",\"sync_ms\":1000}",
                q.getX(), q.getY(), q.getZ(), s.getX(), s.getY(), s.getZ(), p.getX(), p.getY(), p.getZ()));
        long[] undone = {0};
        h.succeedWhen(() -> {
            check(f.isDone(), "the script is still running");
            JsonObject r = f.join().getAsJsonObject();
            if (undone[0] == 0) {
                check(r.get("ok").getAsBoolean() && h.getLevel().getBlockState(p).is(Blocks.DIAMOND_BLOCK) && h.getLevel().getBlockState(q).is(Blocks.GOLD_BLOCK)
                        && h.getLevel().getBlockState(s).is(Blocks.STONE), "script ran: " + r);
                check(r.has("undo_partial") && r.get("undo_partial").getAsString().contains("script"), "the result says its own edits are not undone: " + r);
                long id = r.get("change").getAsLong(); // its own change
                JsonObject d = gm.journal().describe(id);
                check(d.get("method").getAsString().equals("script") && d.get("positions").getAsLong() == 2 && d.has("script"),
                        "both calls' writes are in the script's one change, which says why it is partial: " + d);
                undone[0] = id;
                try {
                    gm.dispatch().invoke(Caller.INTERNAL, "undo", params("{\"change\":%d,\"wait\":0}", id));
                } catch (ua.zentix.almighty.bridge.RpcException e) {
                    throw new GameTestAssertException("undo: " + e.getMessage());
                }
            }
            check(h.getLevel().getBlockState(q).isAir() && h.getLevel().getBlockState(s).isAir(), "the calls' writes reverted");
            check(h.getLevel().getBlockState(p).is(Blocks.DIAMOND_BLOCK), "the sync block's own write stays");
            h.getLevel().setBlockAndUpdate(p, Blocks.AIR.defaultBlockState());
        });
    }

    /**
     * A script's commands that change global settings are recorded as a call's: its change is whole and its undo puts them back.
     */
    @GameTest(template = "floor", batch = "gm_journal_script_global", timeoutTicks = 4000)
    public static void aScriptsGlobalSettingIsUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos p = h.absolutePos(new BlockPos(5, 2, 5));
        var f = gm.dispatch().invoke(Caller.INTERNAL, "script", params("{\"code\":\"gm.command('setblock %d %d %d minecraft:stone'); gm.command('time set 6000'); gm.command('worldborder set 1234'); 1\"}",
                p.getX(), p.getY(), p.getZ()));
        String border = ua.zentix.almighty.world.Globals.fingerprint(h.getLevel().getServer(), "worldborder");
        JsonObject[] undone = {null};
        h.succeedWhen(() -> {
            check(f.isDone(), "the script is still running");
            JsonObject r = f.join().getAsJsonObject();
            check(r.get("ok").getAsBoolean() && h.getLevel().getBlockState(p).is(Blocks.STONE), "script ran: " + r);
            check(!r.has("undo_partial"), "the result says nothing is lost to undo: " + r);
            JsonObject d = gm.journal().describe(r.get("change").getAsLong());
            check(d.get("method").getAsString().equals("script") && !d.has("unrecorded") && !d.has("script"), "the change is whole: " + d);
            if (undone[0] == null) check(h.getLevel().getWorldBorder().getLerpTarget() == 1234, "the border was set");
            try {
                if (undone[0] == null) undone[0] = GmGameTests.now(gm.undo().revert(r.get("change").getAsLong(), null, new JsonObject(), 0)).getAsJsonObject();
            } catch (RpcException e) {
                throw new GameTestAssertException("undo: " + e.getMessage());
            }
            check(ua.zentix.almighty.world.Globals.fingerprint(h.getLevel().getServer(), "worldborder").equals(border)
                    && undone[0].getAsJsonObject("globals").toString().contains("time"), "both are back: " + undone[0]);
        });
    }

    /**
     * A command whose effect undo does not bring back (fillbiome: undoable none) leaves its change partial, so the
     * result and the receipt say so beside [Undo]; a plain block write beside a chat line stays whole.
     */
    @GameTest(template = "floor", batch = "gm_journal_g59", timeoutTicks = 200)
    public static void anUnrestorableEffectLeavesItsChangePartial(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos p = h.absolutePos(new BlockPos(5, 2, 5)), q = h.absolutePos(new BlockPos(6, 2, 5));
        com.google.gson.JsonElement plain = gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\",\"say done\"]}",
                q.getX(), q.getY(), q.getZ())).join();
        check(!gm.journal().describe(newest(gm)).has("unrestorable"), "blocks and chat: whole: " + plain);
        com.google.gson.JsonElement r = gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\",\"fillbiome %d %d %d %d %d %d minecraft:mushroom_fields\"]}",
                p.getX(), p.getY(), p.getZ(), p.getX() - 4, p.getY() - 4, p.getZ() - 4, p.getX() + 4, p.getY() + 4, p.getZ() + 4)).join();
        JsonObject d = gm.journal().describe(newest(gm));
        check(d.has("unrestorable") && "partial".equals(d.has("undo") ? d.get("undo").getAsString() : null), "the change is partial: " + d + " / " + r);
        h.succeed();
    }

    /** Redstone wire updates its own position while placed: the revert must still be exact (no false conflict). */
    @GameTest(template = "floor", batch = "gm_journal_3", timeoutTicks = 200)
    public static void selfRewritingBlocksRevertExactly(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos block = h.absolutePos(new BlockPos(6, 2, 1)), wire = block.east();
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:redstone_block\",\"setblock %d %d %d minecraft:redstone_wire\"]}",
                block.getX(), block.getY(), block.getZ(), wire.getX(), wire.getY(), wire.getZ())).join();
        long id = newest(gm);
        long[] job = new long[1];
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id))
                .thenAccept(o -> job[0] = o.getAsJsonObject().getAsJsonArray("jobs").get(0).getAsLong());
        h.succeedWhen(() -> {
            check(job[0] > 0 && gm.jobs().get(job[0]).state() == ua.zentix.almighty.work.Job.State.DONE, "revert done");
            JsonObject d = gm.jobs().get(job[0]).describe();
            check(!d.has("conflicts"), "no false conflict: " + d);
            check(h.getLevel().getBlockState(wire).isAir() && h.getLevel().getBlockState(block).isAir(), "both reverted: job " + d
                    + " (" + gm.jobs().get(job[0]).state() + "), wire " + h.getLevel().getBlockState(wire) + ", block " + h.getLevel().getBlockState(block)
                    + ", change " + gm.journal().describe(id) + ", areas " + gm.areas().describe());
        });
    }

    /**
     * The same pair on a region edge (x = 128k + 127 and 128k + 128) with a far write between the block and the
     * wire, so the change splits into pieces (block | far | wire): the pieces run one after another from the last
     * writes back, so the wire is undone before the block, and nothing conflicts.
     */
    @GameTest(template = "floor", batch = "gm_journal_edge", timeoutTicks = 200)
    public static void selfRewritingBlocksRevertAcrossPieces(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos origin = h.absolutePos(new BlockPos(6, 20, 1));
        int x = ((origin.getX() >> 7) << 7) + 127;
        BlockPos block = new BlockPos(x, origin.getY(), origin.getZ()), wire = block.east(), far = block.offset(300, 0, 0);
        for (BlockPos at : new BlockPos[] {block, wire, far}) {
            for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) h.getLevel().getChunk((at.getX() >> 4) + i, (at.getZ() >> 4) + j);
        }
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"fill %d %d %d %d %d %d minecraft:stone\",\"setblock %d %d %d minecraft:redstone_block\","
                        + "\"setblock %d %d %d minecraft:stone\",\"setblock %d %d %d minecraft:redstone_wire\"]}",
                block.getX(), block.getY() - 1, block.getZ(), wire.getX(), wire.getY() - 1, wire.getZ(),
                block.getX(), block.getY(), block.getZ(), far.getX(), far.getY(), far.getZ(), wire.getX(), wire.getY(), wire.getZ())).join();
        long id = newest(gm);
        JsonObject[] out = new JsonObject[1];
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).thenAccept(o -> out[0] = o.getAsJsonObject());
        h.succeedWhen(() -> {
            check(out[0] != null && out[0].getAsJsonArray("jobs").size() == 3, "three pieces (block | far | wire): " + out[0]);
            long conflicts = 0;
            for (var j : out[0].getAsJsonArray("jobs")) {
                var job = gm.jobs().get(j.getAsLong());
                check(job.state() == ua.zentix.almighty.work.Job.State.DONE, "piece " + job.describe());
                JsonObject d = job.describe();
                if (d.has("conflicts")) conflicts += d.get("conflicts").getAsLong();
            }
            check(conflicts == 0, "no false conflict across pieces: " + conflicts);
            check(h.getLevel().getBlockState(wire).isAir() && h.getLevel().getBlockState(block).isAir() && h.getLevel().getBlockState(far).isAir()
                    && h.getLevel().getBlockState(block.below()).isAir() && h.getLevel().getBlockState(wire.below()).isAir(),
                    "all reverted: wire " + h.getLevel().getBlockState(wire) + ", block " + h.getLevel().getBlockState(block));
        });
    }

    /** Writes alternating between two far places (100 runs): the pieces stay bounded (one per region), all reverted. */
    @GameTest(template = "floor", batch = "gm_journal_alternating", timeoutTicks = 200)
    public static void alternatingWritesRevertInFewPieces(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos a = h.absolutePos(new BlockPos(1, 20, 1)), b = a.offset(300, 0, 0);
        // Each row (10 × 5 blocks) and its ring of neighbour chunks, loaded now: the revert's leases wait for the ring.
        for (BlockPos at : new BlockPos[] {a, b}) {
            for (int cx = (at.getX() >> 4) - 1; cx <= ((at.getX() + 9) >> 4) + 1; cx++) {
                for (int cz = (at.getZ() >> 4) - 1; cz <= ((at.getZ() + 4) >> 4) + 1; cz++) h.getLevel().getChunk(cx, cz);
            }
        }
        com.google.gson.JsonArray commands = new com.google.gson.JsonArray();
        for (int i = 0; i < 50; i++) {
            commands.add(String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:stone", a.getX() + (i % 10), a.getY(), a.getZ() + i / 10));
            commands.add(String.format(java.util.Locale.ROOT, "setblock %d %d %d minecraft:stone", b.getX() + (i % 10), b.getY(), b.getZ() + i / 10));
        }
        java.util.Set<String> regions = new java.util.HashSet<>();
        for (int i = 0; i < 50; i++) {
            for (BlockPos at : new BlockPos[] {a.offset(i % 10, 0, i / 10), b.offset(i % 10, 0, i / 10)}) {
                regions.add((at.getX() >> 7) + "/" + (at.getZ() >> 7));
            }
        }
        JsonObject call = new JsonObject();
        call.add("commands", commands);
        gm.dispatch().invoke(GM, "command", call).join();
        long id = newest(gm);
        JsonObject[] out = new JsonObject[1];
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).thenAccept(o -> out[0] = o.getAsJsonObject());
        h.succeedWhen(() -> {
            check(out[0] != null && out[0].getAsJsonArray("jobs").size() == regions.size(), "one piece per region (" + regions.size() + "), not per run: " + out[0]);
            for (var j : out[0].getAsJsonArray("jobs")) {
                check(gm.jobs().get(j.getAsLong()).state() == ua.zentix.almighty.work.Job.State.DONE, "piece " + gm.jobs().get(j.getAsLong()).describe());
            }
            for (int i = 0; i < 50; i++) {
                check(h.getLevel().getBlockState(a.offset(i % 10, 0, i / 10)).isAir() && h.getLevel().getBlockState(b.offset(i % 10, 0, i / 10)).isAir(), "reverted " + i);
            }
        });
    }

    /** One command writing in two places far apart: the revert splits by region instead of leasing everything between. */
    @GameTest(template = "floor", batch = "gm_journal_4", timeoutTicks = 300)
    public static void spreadOutChangesRevert(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos near = h.absolutePos(new BlockPos(7, 2, 7)), far = near.offset(400, 0, 0);
        // GameTest loads the far place and its neighbour ring itself (background loading cannot keep up with test ticks;
        // the revert's lease waits for the ring).
        for (int i = -1; i <= 1; i++) for (int j = -1; j <= 1; j++) h.getLevel().getChunk((far.getX() >> 4) + i, (far.getZ() >> 4) + j);
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\",\"setblock %d %d %d minecraft:stone\"]}",
                near.getX(), near.getY(), near.getZ(), far.getX(), far.getY(), far.getZ())).join();
        long id = newest(gm);
        JsonObject[] out = new JsonObject[1];
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id)).thenAccept(o -> out[0] = o.getAsJsonObject());
        h.succeedWhen(() -> {
            check(out[0] != null && out[0].getAsJsonArray("jobs").size() == 2, "one job per region: " + out[0]);
            check(h.getLevel().getBlockState(near).isAir() && h.getLevel().getBlockState(far).isAir(), "both places reverted");
        });
    }

    /**
     * A receipt's [Undo] answers in the player's language, says "Undoing" only once it started, and a
     * second click on the same link says once, plainly, that it is already undone (no "change 42" words).
     */
    @GameTest(template = "floor", batch = "gm_journal_undo_words", timeoutTicks = 10000)
    public static void undoRepliesInThePlayersLanguageAndOnce(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos a = h.absolutePos(new BlockPos(2, 2, 2));
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\"]}", a.getX(), a.getY(), a.getZ())).join();
        long id = newest(gm);
        java.util.List<String> said = new java.util.concurrent.CopyOnWriteArrayList<>();
        net.minecraft.commands.CommandSource out = new net.minecraft.commands.CommandSource() {
            @Override
            public void sendSystemMessage(net.minecraft.network.chat.Component message) {
                said.add(GmConfirmGameTests.fallbacks(message));
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
        var source = ua.zentix.almighty.platform.Mc.source(out, net.minecraft.world.phys.Vec3.atCenterOf(a), net.minecraft.world.phys.Vec2.ZERO,
                h.getLevel(), 4, "Owner", net.minecraft.network.chat.Component.literal("Owner"), h.getLevel().getServer(), null);
        ua.zentix.almighty.command.UndoCommands.undo(source, (int) id, "ru_ru");
        h.startSequence()
                // "Undoing" is queued with server.execute when the revert starts; its job can finish before that task
                // runs, so wait for the line too, not only for the undo.
                .thenWaitUntil(() -> GmGameTests.inRealTime(gm.journal().describe(id).has("undone_by") && h.getLevel().getBlockState(a).isAir()
                        && !said.isEmpty(), "undone and told"))
                .thenExecute(() -> {
                    check(said.size() == 1 && said.get(0).equals("[Almighty] Отменяю. Блоки, изменённые после этого, остаются как есть."), "one Russian line once it started, no internal id: " + said);
                    said.clear();
                    ua.zentix.almighty.command.UndoCommands.undo(source, (int) id, "ru_ru");
                })
                .thenWaitUntil(() -> GmGameTests.inRealTime(!said.isEmpty(), "the second click answers"))
                .thenExecute(() -> check(said.size() == 1 && said.get(0).equals("[Almighty] Это уже отменено."),
                        "the second click says once that it is already undone: " + said))
                .thenSucceed();
    }

    /**
     * Lead's N9 within what undo records: a lantern hanging from a ceiling an undo removes, hung there by someone else and
     * so not in the change, comes off as an item: nothing records it, so nothing would bring it back beside its drop.
     */
    @GameTest(template = "floor", batch = "gm_journal_hanging", timeoutTicks = 300)
    public static void aHangingLanternNotInTheChangeDropsOnUndo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos ceiling = h.absolutePos(new BlockPos(4, 5, 4)), lantern = ceiling.below();
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\"]}",
                ceiling.getX(), ceiling.getY(), ceiling.getZ())).join();
        long id = newest(gm);
        h.getLevel().setBlockAndUpdate(lantern, Blocks.LANTERN.defaultBlockState().setValue(net.minecraft.world.level.block.LanternBlock.HANGING, true));
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id));
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(lantern).inflate(3);
        h.succeedWhen(() -> {
            check(gm.journal().describe(id).has("undone_by") && h.getLevel().getBlockState(ceiling).isAir(), "the ceiling is undone");
            check(!h.getLevel().getBlockState(lantern).is(Blocks.LANTERN), "the lantern lost its ceiling");
            check(h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box).stream()
                    .anyMatch(i -> i.getItem().is(net.minecraft.world.item.Items.LANTERN)), "the lantern is the player's item again");
        });
    }

    /**
     * A torch a recorded command's own box holds, broken by that command's knock-on update, drops nothing,
     * and the undo brings back the torch with its block: never both an item and a block.
     */
    @GameTest(template = "floor", batch = "gm_journal_hanging", timeoutTicks = 300)
    public static void aTorchInTheBoxDropsNothingAndComesBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos base = h.absolutePos(new BlockPos(4, 2, 4)), torch = base.above();
        h.getLevel().setBlockAndUpdate(base, Blocks.STONE.defaultBlockState());
        h.getLevel().setBlockAndUpdate(torch, Blocks.TORCH.defaultBlockState());
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"fill %d %d %d %d %d %d minecraft:air\"]}",
                base.getX(), base.getY(), base.getZ(), torch.getX(), torch.getY(), torch.getZ())).join();
        long id = newest(gm);
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(torch).inflate(3);
        check(!h.getLevel().getBlockState(torch).is(Blocks.TORCH), "the torch lost its block");
        check(h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box).isEmpty(), "no torch item dropped");
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id));
        h.succeedWhen(() -> {
            check(h.getLevel().getBlockState(base).is(Blocks.STONE) && h.getLevel().getBlockState(torch).is(Blocks.TORCH), "both come back");
            check(h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box).isEmpty(), "still no torch item");
        });
    }

    /**
     * #587: a rail and redstone wire in a recorded command's own box pop off in {@code neighborChanged} (through
     * {@code Block.dropResources}, not {@code destroyBlock}) when the command removes their support. They drop nothing,
     * and the undo brings both back with their blocks: never an item beside a block the undo restored.
     */
    @GameTest(template = "floor", batch = "gm_journal_pop_off", timeoutTicks = 300)
    public static void railsAndRedstoneThatPopOffAreNotDuplicatedByUndo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos railBase = h.absolutePos(new BlockPos(4, 2, 4)), wireBase = railBase.east(2);
        BlockPos rail = railBase.above(), wire = wireBase.above();
        h.getLevel().setBlockAndUpdate(railBase, Blocks.STONE.defaultBlockState());
        h.getLevel().setBlockAndUpdate(wireBase, Blocks.STONE.defaultBlockState());
        h.getLevel().setBlockAndUpdate(rail, Blocks.RAIL.defaultBlockState());
        h.getLevel().setBlockAndUpdate(wire, Blocks.REDSTONE_WIRE.defaultBlockState());
        // Only the stone is replaced; the rail and the wire are in the box and pop off by their own neighbour checks.
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"fill %d %d %d %d %d %d minecraft:air replace minecraft:stone\"]}",
                railBase.getX(), railBase.getY(), railBase.getZ(), wire.getX(), wire.getY(), wire.getZ())).join();
        long id = newest(gm);
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(railBase).minmax(new net.minecraft.world.phys.AABB(wire)).inflate(3);
        java.util.function.Supplier<java.util.List<String>> items = () -> h.getLevel()
                .getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box).stream()
                .map(i -> i.getItem().toString()).toList();
        check(!h.getLevel().getBlockState(rail).is(Blocks.RAIL) && !h.getLevel().getBlockState(wire).is(Blocks.REDSTONE_WIRE),
                "the rail and the wire popped off");
        check(items.get().isEmpty(), "nothing dropped where undo restores: " + items.get());
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id));
        long[] undo = new long[1];
        h.startSequence()
                .thenWaitUntil(() -> check(gm.journal().describe(id).has("undone_by"), "undone"))
                .thenExecute(() -> {
                    check(h.getLevel().getBlockState(railBase).is(Blocks.STONE) && h.getLevel().getBlockState(rail).is(Blocks.RAIL)
                            && h.getLevel().getBlockState(wireBase).is(Blocks.STONE) && h.getLevel().getBlockState(wire).is(Blocks.REDSTONE_WIRE),
                            "the stone, the rail and the wire come back: " + h.getLevel().getBlockState(railBase) + " " + h.getLevel().getBlockState(rail)
                                    + " " + h.getLevel().getBlockState(wireBase) + " " + h.getLevel().getBlockState(wire));
                    check(items.get().isEmpty(), "no rail or redstone item beside them: " + items.get());
                    // Undoing the undo removes the stone again, bottom up: the rail and the wire pop off before their
                    // own turn and still drop nothing (their write ends them as air anyway).
                    undo[0] = gm.journal().describe(id).get("undone_by").getAsLong();
                    try {
                        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", undo[0]));
                    } catch (RpcException e) {
                        throw new GameTestAssertException("undo of the undo: " + e.getMessage());
                    }
                })
                .thenWaitUntil(() -> check(gm.journal().describe(undo[0]).has("undone_by"), "the undo undone"))
                .thenExecute(() -> {
                    check(h.getLevel().getBlockState(railBase).isAir() && h.getLevel().getBlockState(rail).isAir()
                            && h.getLevel().getBlockState(wireBase).isAir() && h.getLevel().getBlockState(wire).isAir(), "all gone again");
                    check(items.get().isEmpty(), "still no item: " + items.get());
                })
                .thenSucceed();
    }

    /**
     * #587, review of #600: an undo that takes a GM build away runs bottom up too, so the floor goes before what stands
     * on it. A torch, a rail and a door the same change placed on that floor stand until their own turn (#817) and drop
     * nothing: their own write ends them as air, so an item there would come from nothing.
     */
    @GameTest(template = "floor", batch = "gm_journal_pop_off_removal", timeoutTicks = 300)
    public static void undoingAFloorWithThingsOnItDropsNothing(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos a = h.absolutePos(new BlockPos(3, 2, 4)), b = a.east(2), c = a.east(4);
        String[] cmds = {
                "setblock %d %d %d minecraft:stone".formatted(a.getX(), a.getY(), a.getZ()),
                "setblock %d %d %d minecraft:stone".formatted(b.getX(), b.getY(), b.getZ()),
                "setblock %d %d %d minecraft:stone".formatted(c.getX(), c.getY(), c.getZ()),
                "setblock %d %d %d minecraft:torch".formatted(a.getX(), a.getY() + 1, a.getZ()),
                "setblock %d %d %d minecraft:rail".formatted(b.getX(), b.getY() + 1, b.getZ()),
                "setblock %d %d %d minecraft:oak_door[half=lower]".formatted(c.getX(), c.getY() + 1, c.getZ()),
                "setblock %d %d %d minecraft:oak_door[half=upper]".formatted(c.getX(), c.getY() + 2, c.getZ())};
        JsonObject call = new JsonObject();
        com.google.gson.JsonArray list = new com.google.gson.JsonArray();
        for (String cmd : cmds) list.add(cmd);
        call.add("commands", list);
        gm.dispatch().invoke(GM, "command", call).join();
        long id = newest(gm);
        check(h.getLevel().getBlockState(a.above()).is(Blocks.TORCH) && h.getLevel().getBlockState(b.above()).is(Blocks.RAIL)
                && h.getLevel().getBlockState(c.above()).is(Blocks.OAK_DOOR) && h.getLevel().getBlockState(c.above(2)).is(Blocks.OAK_DOOR), "built");
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(a).minmax(new net.minecraft.world.phys.AABB(c.above(2))).inflate(3);
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id));
        h.succeedWhen(() -> {
            check(gm.journal().describe(id).has("undone_by"), "undone");
            for (BlockPos p : new BlockPos[] {a, b, c, a.above(), b.above(), c.above(), c.above(2)}) {
                check(h.getLevel().getBlockState(p).isAir(), "air again at " + p.toShortString() + ": " + h.getLevel().getBlockState(p));
            }
            java.util.List<String> dropped = h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, box).stream()
                    .map(i -> i.getItem().toString()).toList();
            check(dropped.isEmpty(), "no item from nothing: " + dropped);
        });
    }

    /**
     * #817: one change that cleared a player's door and lantern and put others there wrote each place twice. Taking it
     * back passes through the air in between, which must break nothing that is already back.
     */
    @GameTest(template = "floor", batch = "gm_journal_twice", timeoutTicks = 300)
    public static void whatAChangeClearedAndPlacedAgainComesBackWhole(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos door = h.absolutePos(new BlockPos(3, 2, 3)), lantern = h.absolutePos(new BlockPos(6, 3, 3)), ceiling = lantern.above();
        var lower = Blocks.OAK_DOOR.defaultBlockState();
        var upper = lower.setValue(net.minecraft.world.level.block.DoorBlock.HALF, net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER);
        var hanging = Blocks.LANTERN.defaultBlockState().setValue(net.minecraft.world.level.block.LanternBlock.HANGING, true);
        h.getLevel().setBlock(door, lower, 2);
        h.getLevel().setBlock(door.above(), upper, 2);
        h.getLevel().setBlock(ceiling, Blocks.OAK_PLANKS.defaultBlockState(), 2);
        h.getLevel().setBlock(lantern, hanging, 2);
        String d = door.getX() + " " + door.getY() + " " + door.getZ(), u = door.getX() + " " + (door.getY() + 1) + " " + door.getZ();
        String l = lantern.getX() + " " + lantern.getY() + " " + lantern.getZ(), c = ceiling.getX() + " " + ceiling.getY() + " " + ceiling.getZ();
        gm.dispatch().invoke(GM, "command", params(("{\"commands\":[\"fill " + d + " " + u + " minecraft:air\",\"fill " + l + " " + c + " minecraft:air\","
                + "\"setblock " + d + " minecraft:iron_door[half=lower]\",\"setblock " + u + " minecraft:iron_door[half=upper]\","
                + "\"setblock " + c + " minecraft:stone\",\"setblock " + l + " minecraft:soul_lantern[hanging=true]\"]}").replace("%", "%%"))).join();
        long id = newest(gm);
        check(h.getLevel().getBlockState(door).is(Blocks.IRON_DOOR) && h.getLevel().getBlockState(door.above()).is(Blocks.IRON_DOOR)
                && h.getLevel().getBlockState(lantern).is(Blocks.SOUL_LANTERN), "replaced");
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id));
        h.succeedWhen(() -> {
            check(gm.journal().describe(id).has("undone_by"), "undone");
            check(h.getLevel().getBlockState(door) == lower && h.getLevel().getBlockState(door.above()) == upper,
                    "the whole door: " + h.getLevel().getBlockState(door) + " " + h.getLevel().getBlockState(door.above()));
            check(h.getLevel().getBlockState(ceiling).is(Blocks.OAK_PLANKS) && h.getLevel().getBlockState(lantern) == hanging,
                    "the lantern under its ceiling: " + h.getLevel().getBlockState(lantern));
        });
    }

    /**
     * #859: what an undo has put back stays while the rest comes back: a vine beside a wall and a rail on a slope hang on
     * blocks at their own height, and on either side, so whichever way a layer is written one of each is back before what
     * holds it. Where what holds it does not come back, since somebody built there, it comes off as it would for anyone.
     */
    @GameTest(template = "floor", batch = "gm_journal_support_later", timeoutTicks = 300)
    public static void whatAnUndoPutBackWaitsForWhatHoldsIt(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var level = h.getLevel();
        BlockPos lo = h.absolutePos(new BlockPos(2, 2, 2)), wall = h.absolutePos(new BlockPos(4, 2, 4)), lost = h.absolutePos(new BlockPos(9, 2, 4)),
                slope = h.absolutePos(new BlockPos(6, 3, 8)), hi = h.absolutePos(new BlockPos(12, 5, 10));
        var stone = Blocks.STONE.defaultBlockState();
        for (BlockPos w : new BlockPos[] {wall, lost}) {
            level.setBlock(w, stone, 2);
            for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                var vine = Blocks.VINE.defaultBlockState().setValue(net.minecraft.world.level.block.VineBlock.getPropertyForFace(side.getOpposite()), true);
                level.setBlock(w.relative(side), vine, 2);
                // Beside each vine, so that it hears of a block on either side of it.
                level.setBlock(w.relative(side).relative(side.getClockWise()), stone, 2);
            }
        }
        // A powered rail looks for its support as it is placed, a plain one when a neighbour changes.
        java.util.function.Function<net.minecraft.core.Direction, net.minecraft.world.level.block.Block> rail = side ->
                side.getAxis() == net.minecraft.core.Direction.Axis.X ? Blocks.POWERED_RAIL : Blocks.RAIL;
        java.util.function.Function<net.minecraft.core.Direction, net.minecraft.world.level.block.state.properties.EnumProperty<net.minecraft.world.level.block.state.properties.RailShape>> shape = side ->
                side.getAxis() == net.minecraft.core.Direction.Axis.X ? net.minecraft.world.level.block.PoweredRailBlock.SHAPE : net.minecraft.world.level.block.RailBlock.SHAPE;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) level.setBlock(slope.offset(dx, -1, dz), stone, 2);
        level.setBlock(slope, stone, 2);
        level.setBlock(slope.above(), Blocks.POWERED_RAIL.defaultBlockState(), 2);
        for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL) level.setBlock(slope.relative(side), rail.apply(side).defaultBlockState()
                .setValue(shape.apply(side), switch (side) {
                    case EAST -> net.minecraft.world.level.block.state.properties.RailShape.ASCENDING_WEST;
                    case WEST -> net.minecraft.world.level.block.state.properties.RailShape.ASCENDING_EAST;
                    case SOUTH -> net.minecraft.world.level.block.state.properties.RailShape.ASCENDING_NORTH;
                    default -> net.minecraft.world.level.block.state.properties.RailShape.ASCENDING_SOUTH;
                }), 2);
        java.util.function.Supplier<java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState>> place = () -> {
            java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> out = new java.util.LinkedHashMap<>();
            for (BlockPos p : BlockPos.betweenClosed(lo, hi)) out.put(p.immutable(), level.getBlockState(p));
            return out;
        };
        var before = place.get();
        for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            check(before.get(wall.relative(side)).is(Blocks.VINE) && before.get(lost.relative(side)).is(Blocks.VINE), "the vines hang");
            check(before.get(slope.relative(side)).getValue(shape.apply(side)).getSerializedName().startsWith("ascending"), "the rails climb: " + before.get(slope.relative(side)));
        }
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"fill %d %d %d %d %d %d minecraft:air\"]}",
                lo.getX(), lo.getY(), lo.getZ(), hi.getX(), hi.getY(), hi.getZ())).join();
        long id = newest(gm);
        check(place.get().values().stream().allMatch(net.minecraft.world.level.block.state.BlockState::isAir), "cleared");
        level.setBlock(lost, Blocks.OAK_FENCE.defaultBlockState(), 2);
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id));
        h.succeedWhen(() -> {
            check(gm.journal().describe(id).has("undone_by"), "undone");
            var now = place.get();
            for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                check(now.remove(lost.relative(side)).isAir() && before.get(lost.relative(side)).is(Blocks.VINE), "no vine hangs on a fence");
            }
            check(now.remove(lost).is(Blocks.OAK_FENCE), "what was built since stays");
            now.forEach((p, s) -> check(s.getBlock() == before.get(p).getBlock(), "back at " + p.toShortString() + ": " + s + ", was " + before.get(p)));
            for (var side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos vine = wall.relative(side);
                check(now.get(vine) == before.get(vine), "the vine as it hung: " + now.get(vine));
            }
            var dropped = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                    new net.minecraft.world.phys.AABB(lo).minmax(new net.minecraft.world.phys.AABB(hi)).inflate(3));
            check(dropped.isEmpty(), "nothing dropped: " + dropped);
        });
    }

    /**
     * A piston that is back before the redstone block beside it hears of the power at the end, and goes out at its own
     * position, whatever is told after it.
     */
    @GameTest(template = "floor", batch = "gm_journal_piston_back", timeoutTicks = 300)
    public static void aPistonHearsThePowerThatCameBackAfterIt(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        // At one height an undo writes the later positions first: the piston, the power, the stone.
        BlockPos lo = h.absolutePos(new BlockPos(4, 2, 4)), power = lo.east(), piston = power.east(), hi = piston.above();
        for (BlockPos p : BlockPos.betweenClosed(lo, hi)) h.getLevel().setBlock(p, Blocks.STONE.defaultBlockState(), 2);
        h.getLevel().setBlock(piston, Blocks.PISTON.defaultBlockState().setValue(net.minecraft.world.level.block.DirectionalBlock.FACING, net.minecraft.core.Direction.NORTH), 2);
        h.getLevel().setBlock(power, Blocks.REDSTONE_BLOCK.defaultBlockState(), 2);
        var extended = net.minecraft.world.level.block.piston.PistonBaseBlock.EXTENDED;
        check(!h.getLevel().getBlockState(piston).getValue(extended), "nobody told it of the power");
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"fill %d %d %d %d %d %d minecraft:air\"]}",
                lo.getX(), lo.getY(), lo.getZ(), hi.getX(), hi.getY(), hi.getZ())).join();
        long id = newest(gm);
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id));
        h.succeedWhen(() -> {
            check(gm.journal().describe(id).has("undone_by"), "undone");
            var now = h.getLevel().getBlockState(piston);
            check(now.is(Blocks.PISTON) && now.getValue(extended), "the piston is out: " + now);
        });
    }

    /**
     * #817: a place an undo has still to write hears no neighbour change, but one it then leaves (a hopper a player put
     * something in) hears what it missed: the redstone block that held it still is gone, so it works again.
     */
    @GameTest(template = "floor", batch = "gm_journal_kept_hears", timeoutTicks = 300)
    public static void aPlaceTheUndoLeavesHearsWhatChangedBesideIt(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos power = h.absolutePos(new BlockPos(4, 2, 4)), hopper = power.above();
        gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:redstone_block\",\"setblock %d %d %d minecraft:hopper\"]}",
                power.getX(), power.getY(), power.getZ(), hopper.getX(), hopper.getY(), hopper.getZ())).join();
        long id = newest(gm);
        var enabled = net.minecraft.world.level.block.HopperBlock.ENABLED;
        check(!h.getLevel().getBlockState(hopper).getValue(enabled), "held still by the redstone block");
        var box = (net.minecraft.world.Container) h.getLevel().getBlockEntity(hopper);
        box.setItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 3));
        gm.dispatch().invoke(GM, "undo", params("{\"change\":%d,\"wait\":0}", id));
        h.succeedWhen(() -> {
            check(gm.journal().describe(id).has("undone_by") && h.getLevel().getBlockState(power).isAir(), "undone");
            check(h.getLevel().getBlockState(hopper).is(Blocks.HOPPER) && box.getItem(0).getCount() == 3, "the player's diamonds stay");
            check(h.getLevel().getBlockState(hopper).getValue(enabled), "the hopper works again");
        });
    }

    /**
     * A crash mid-build leaves an undoable journal: while a slow build still runs, what it wrote is already on disk,
     * and a journal opened afresh on the same directory (a restart) lists the change as interrupted and reads it.
     */
    @GameTest(template = "floor", batch = "gm_journal_crash", timeoutTicks = 300)
    public static void crashMidBuildLeavesAnUndoableJournal(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        // 16×4×16 positions: at most a few 32-position portions per tick (clock below), so the build runs for well over
        // ten ticks and the checks see it mid-way whatever the order of the server's and the test's tick work.
        BlockPos a = h.absolutePos(new BlockPos(0, 2, 0)), b = h.absolutePos(new BlockPos(15, 5, 15));
        int total = 16 * 4 * 16;
        // The build and its neighbour ring ready now (as other build tests): writes start within the ticks below even
        // when this is the first batch on a fresh world.
        for (int x = (a.getX() >> 4) - 1; x <= (b.getX() >> 4) + 1; x++) for (int z = (a.getZ() >> 4) - 1; z <= (b.getZ() >> 4) + 1; z++) h.getLevel().getChunk(x, z);
        var blocks = h.getLevel().registryAccess().lookupOrThrow(Registries.BLOCK);
        java.util.concurrent.atomic.AtomicReference<JournalFiles.Records> seen = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicLong id = new java.util.concurrent.atomic.AtomicLong();
        java.util.Set<String> reasons = java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<>());
        h.startSequence()
                .thenExecute(() -> {
                    // 1 ms per call (as other job tests): a few portions per tick, not the whole build at once.
                    Ticks.testClock(true);
                    try {
                        gm.dispatch().invoke(GM, "build", params("{\"ops\":[{\"op\":\"fill\",\"from\":[%d,%d,%d],\"to\":[%d,%d,%d],\"block\":\"minecraft:stone\"}],\"wait\":0}",
                                a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ()));
                    } catch (RpcException e) {
                        throw new GameTestAssertException("build: " + e.getMessage());
                    }
                    id.set(newest(gm));
                })
                // Mid-build, once its first writes reached the disk: a journal reopened on the directory, as after a
                // crash, lists the change as interrupted and reads those writes.
                .thenWaitUntil(() -> {
                    try {
                        JsonObject live = gm.journal().describe(id.get());
                        check(live != null && live.has("open"), "the build is no longer running: " + live + "; until then: " + reasons
                                + ", jobs " + gm.jobs().describe());
                        try {
                            Journal restarted = reopened(gm);
                            JsonObject meta = restarted.describe(id.get());
                            check(meta != null, "the change is not on disk yet");
                            check(meta.has("interrupted"), "after a restart the change is listed as interrupted: " + meta);
                            JournalFiles.Records r = restarted.read(id.get(), tag -> NbtUtils.readBlockState(blocks, tag));
                            check(r.size() > 0, "no write on disk yet");
                            seen.set(r);
                        } catch (java.io.IOException | RuntimeException e) {
                            // Each distinct reason, for the message if the build ends before the checks pass.
                            reasons.add(e.getClass().getSimpleName() + ": " + e.getMessage());
                            throw e;
                        }
                    } catch (java.io.IOException e) {
                        throw new GameTestAssertException(e.toString());
                    }
                })
                .thenExecute(() -> {
                    Ticks.testClock(false);
                    check(seen.get().size() < total, "what was written so far is on disk, and only that: " + seen.get().size());
                })
                .thenSucceed();
    }

    private static final Agents SINCE = Agents.of(Map.of("since-a", "a".repeat(32), "since-b", "c".repeat(32)));

    private static void set(GmServer gm, Caller c, BlockPos at, String block) throws Exception {
        gm.dispatch().invoke(c, "command", params("{\"commands\":[\"setblock %d %d %d %s\"]}", at.getX(), at.getY(), at.getZ(), block))
                .get(1, java.util.concurrent.TimeUnit.SECONDS);
    }

    /**
     * Hard rule 2 at incident scale: `/almighty undo since <time> <agent>` reverts every change of that agent
     * since then, newest first (a block one change wrote over another's returns all the way), leaves another agent's
     * work, and reports what changed since as conflicts.
     */
    @GameTest(template = "floor", batch = "gm_journal_since", timeoutTicks = 4000)
    public static void undoSinceRevertsOnlyThatAgentNewestFirst(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Caller a = new Caller(SINCE.get("since-a"), "test"), b = new Caller(SINCE.get("since-b"), "test");
        BlockPos p = h.absolutePos(new BlockPos(3, 2, 3)), q = h.absolutePos(new BlockPos(5, 2, 5)), other = h.absolutePos(new BlockPos(7, 2, 7));
        long since = System.currentTimeMillis() - 1;
        set(gm, a, p, "minecraft:stone");
        set(gm, b, other, "minecraft:emerald_block");
        set(gm, a, p, "minecraft:gold_block");
        set(gm, a, q, "minecraft:diamond_block");
        // Someone changes the agent's block afterwards: a conflict, left as it is.
        h.getLevel().setBlockAndUpdate(q, Blocks.LAPIS_BLOCK.defaultBlockState());
        // The owner's command parses a duration, a time of day with a dot or quoted with a colon, and force without an agent.
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(h.getLevel().getServer());
        for (String typed : new String[] {"almighty undo since 1h30m since-a", "almighty undo since 12.30 all force",
                "almighty undo since \"12:30\" since-a", "almighty undo since 1m force"}) {
            var parse = dispatcher.parse(typed, h.getLevel().getServer().createCommandSourceStack());
            check(!parse.getReader().canRead() && parse.getExceptions().isEmpty() && parse.getContext().getCommand() != null, "does not parse: " + typed);
        }
        java.util.concurrent.CompletableFuture<JsonObject> undone = gm.undo().undoSince(since, "since-a", false);
        h.succeedWhen(() -> {
            GmGameTests.inRealTime(undone.isDone(), "still undoing");
            JsonObject r = undone.join();
            check(r.getAsJsonArray("changes").size() == 3 && r.getAsJsonArray("reverted").size() == 3, "summary: " + r);
            check(r.get("conflicts").getAsLong() == 1, "the changed position is a conflict: " + r);
            check(h.getLevel().getBlockState(p).isAir(), "newest first: gold, then stone, back to air: " + h.getLevel().getBlockState(p));
            check(h.getLevel().getBlockState(q).is(Blocks.LAPIS_BLOCK), "the later edit stays");
            check(h.getLevel().getBlockState(other).is(Blocks.EMERALD_BLOCK), "another agent's work stays");
        });
    }

    /**
     * The GM's own undo calls are its work too: agent since-a undoes since-b's block, and the owner's undo since
     * of since-a brings that block back.
     */
    @GameTest(template = "floor", batch = "gm_journal_since_undo", timeoutTicks = 4000)
    public static void undoSinceWalksBackTheGmsOwnUndo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Caller a = new Caller(SINCE.get("since-a"), "test"), b = new Caller(SINCE.get("since-b"), "test");
        BlockPos p = h.absolutePos(new BlockPos(6, 2, 3));
        // since-b's build is inside the window too (tenth audit): only a target the undo since itself reverts cancels.
        long since = System.currentTimeMillis() - 1;
        set(gm, b, p, "minecraft:emerald_block");
        long built = gm.journal().list(1, e -> e.get("agent").getAsString().equals("since-b")).get(0).getAsJsonObject().get("id").getAsLong();
        gm.dispatch().invoke(a, "undo", params("{\"change\":%d,\"wait\":0}", built)).get(1, java.util.concurrent.TimeUnit.SECONDS);
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<JsonObject>> undone = new java.util.concurrent.atomic.AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(h.getLevel().getBlockState(p).isAir(), "since-a's undo took the block: " + h.getLevel().getBlockState(p)))
                .thenExecute(() -> undone.set(gm.undo().undoSince(since, "since-a", false)))
                .thenWaitUntil(() -> {
                    GmGameTests.inRealTime(undone.get().isDone(), "still undoing");
                    check(undone.get().join().getAsJsonArray("reverted").size() >= 1, "the GM's undo is reverted: " + undone.get().join());
                    check(h.getLevel().getBlockState(p).is(Blocks.EMERALD_BLOCK), "the block is back: " + h.getLevel().getBlockState(p));
                })
                .thenSucceed();
    }

    /**
     * An agent's build and its own undo of it, both in the window, cancel out: undo since leaves the place
     * empty (reverting the undo alone would redo the build).
     */
    @GameTest(template = "floor", batch = "gm_journal_since_pair", timeoutTicks = 4000)
    public static void undoSinceLeavesABuildAndItsUndoCancelled(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        Caller a = new Caller(SINCE.get("since-a"), "test");
        BlockPos p = h.absolutePos(new BlockPos(6, 2, 6));
        long since = System.currentTimeMillis() - 1;
        set(gm, a, p, "minecraft:gold_block");
        long built = gm.journal().list(1, e -> e.get("agent").getAsString().equals("since-a")).get(0).getAsJsonObject().get("id").getAsLong();
        gm.dispatch().invoke(a, "undo", params("{\"change\":%d,\"wait\":0}", built)).get(1, java.util.concurrent.TimeUnit.SECONDS);
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<JsonObject>> undone = new java.util.concurrent.atomic.AtomicReference<>();
        h.startSequence()
                .thenWaitUntil(() -> GmGameTests.inRealTime(h.getLevel().getBlockState(p).isAir(), "the agent's own undo took its block"))
                .thenExecute(() -> undone.set(gm.undo().undoSince(since, "since-a", false)))
                .thenWaitUntil(() -> {
                    GmGameTests.inRealTime(undone.get().isDone(), "still undoing");
                    check(undone.get().join().getAsJsonArray("changes").isEmpty(), "the pair cancels out: " + undone.get().join());
                    check(h.getLevel().getBlockState(p).isAir(), "the build is not redone: " + h.getLevel().getBlockState(p));
                })
                .thenSucceed();
    }

    /**
     * Undo since closes the open minute-changes first (a rule's here; GM datapacks' alike), so what they
     * wrote so far is reverted, not silently skipped.
     */
    @GameTest(template = "floor", batch = "gm_journal_since_open", timeoutTicks = 4000)
    public static void undoSinceRevertsAnOpenMinuteChange(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos p = h.absolutePos(new BlockPos(4, 2, 4));
        long since = System.currentTimeMillis() - 1;
        var change = gm.ruleChanges().of(new ua.zentix.almighty.rules.Declarative.Creator("since-c", null, null), "since-rule");
        within(h, change, "setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " minecraft:gold_block");
        check(gm.journal().describe(change.id) instanceof JsonObject d && d.has("open"), "the rule's change is open");
        java.util.concurrent.CompletableFuture<JsonObject> undone = gm.undo().undoSince(since, "since-c", false);
        h.succeedWhen(() -> {
            GmGameTests.inRealTime(undone.isDone(), "still undoing");
            JsonObject r = undone.join();
            check(r.getAsJsonArray("reverted").size() == 1 && !r.has("open"), "the open change was closed and reverted: " + r);
            check(h.getLevel().getBlockState(p).isAir(), "the rule's block is gone");
        });
    }

    /**
     * Hole 8: a change holding a block whose mod is gone reverts its other positions and names the skipped
     * ones (missing_mod) instead of refusing the whole revert. The change file's palette is edited here to a block no
     * registry has (same length, so the file stays well-formed).
     */
    @GameTest(template = "floor", batch = "gm_journal_missing_mod", timeoutTicks = 200)
    public static void aMissingModsBlockIsSkippedTheRestReverts(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos gold = h.absolutePos(new BlockPos(3, 2, 3)), diamond = h.absolutePos(new BlockPos(5, 2, 5));
        GmGameTests.call(h, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:gold_block\",\"setblock %d %d %d minecraft:diamond_block\"]}",
                gold.getX(), gold.getY(), gold.getZ(), diamond.getX(), diamond.getY(), diamond.getZ())).get(1, java.util.concurrent.TimeUnit.SECONDS);
        long change = newest(gm);
        java.nio.file.Path file = h.getLevel().getServer().getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("almighty").resolve("changes").resolve(change + ".bin");
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<com.google.gson.JsonElement>> reverted = new java.util.concurrent.atomic.AtomicReference<>();
        h.runAfterDelay(3, () -> {
            try {
                gm.journal().written();
                byte[] bytes = java.nio.file.Files.readAllBytes(file);
                byte[] from = "minecraft:diamond_block".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                byte[] to = "vanishedmod:gizmo_block".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                int at = -1;
                for (int i = 0; at < 0 && i + from.length <= bytes.length; i++) {
                    if (java.util.Arrays.equals(bytes, i, i + from.length, from, 0, from.length)) at = i;
                }
                check(at >= 0, "the change file names the diamond block");
                System.arraycopy(to, 0, bytes, at, to.length);
                java.nio.file.Files.write(file, bytes);
                reverted.set(gm.undo().revert(change, null, new JsonObject(), 0));
            } catch (java.io.IOException | RpcException e) {
                throw new GameTestAssertException("revert: " + e);
            }
        });
        h.succeedWhen(() -> {
            check(reverted.get() != null && reverted.get().isDone(), "not started");
            JsonObject r = reverted.get().join().getAsJsonObject();
            check(r.has("missing_mod") && r.getAsJsonObject("missing_mod").get("vanishedmod:gizmo_block").getAsInt() == 1, "named: " + r);
            check(h.getLevel().getBlockState(gold).isAir(), "the other position reverted: " + h.getLevel().getBlockState(gold));
            check(h.getLevel().getBlockState(diamond).is(Blocks.DIAMOND_BLOCK), "the skipped position untouched");
            // Partly reverted: not marked undone, so the owner can still force it or revert again once the mod is back.
            check(!gm.journal().describe(change).has("undone_by"), "a change with skipped blocks was marked undone");
        });
    }

    /**
     * A change that alone outgrows the journal's position budget is kept, truncated and marked (undo: partial),
     * never deleted; a change whose file cannot be written is kept and marked failed; the receipt says it is not fully
     * undoable. On a journal of its own with a small budget: the server's journal is every test's.
     */
    @GameTest(template = "floor", batch = "gm_journal_truncated")
    public static void anOversizedChangeIsKeptTruncatedAndAFailedOneMarked(GameTestHelper h) throws Exception {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("almighty-journal-test");
        BlockPos base = h.absolutePos(new BlockPos(2, 2, 2));
        try {
            Journal j = new Journal(dir);
            // A change stops recording at half the budget (4 of 8).
            j.budget(8);
            Journal.Change big = j.begin("gm", "command", null);
            // A newer change ends while the big one still records (a long build overlaps later calls): the big one, ending
            // after it, is kept though the two together exceed the budget.
            for (int k = 0; k < 2; k++) {
                int row = 4 + 2 * k;
                Journal.Change newer = j.begin("gm", "command", null);
                BlockPos from = base.offset(0, 0, row), to = base.offset(3, 0, row);
                within(h, newer, "fill " + from.getX() + " " + from.getY() + " " + from.getZ() + " " + to.getX() + " " + to.getY() + " " + to.getZ()
                        + " minecraft:dirt");
                newer.release();
            }
            BlockPos to = base.offset(9, 0, 0);
            within(h, big, "fill " + base.getX() + " " + base.getY() + " " + base.getZ() + " " + to.getX() + " " + to.getY() + " " + to.getZ()
                    + " minecraft:stone");
            check("truncated".equals(big.partial()), "over the budget: " + big.partial());
            big.release();
            JsonObject meta = j.describe(big.id);
            check(meta != null, "the change ending now was dropped by the budget");
            check(meta.has("truncated") && meta.get("undo").getAsString().equals("partial") && meta.get("positions").getAsLong() == 4, "marked: " + meta);
            check(j.pressure().get("partial").getAsLong() == 1, "status counts it: " + j.pressure());
            Journal.Change broken = j.begin("gm", "command", null);
            // Its file cannot be opened (a directory stands where it goes): the write fails.
            java.nio.file.Files.createDirectories(dir.resolve(broken.id + ".bin"));
            BlockPos gold = base.offset(0, 0, 2);
            within(h, broken, "setblock " + gold.getX() + " " + gold.getY() + " " + gold.getZ() + " minecraft:gold_block");
            broken.release();
            j.written();
            check("failed".equals(broken.partial()), "an IO failure: " + broken.partial());
            JsonObject failed = j.describe(broken.id);
            check(failed != null && failed.has("failed") && failed.get("undo").getAsString().equals("partial"), "kept and marked failed: " + failed);
            String line = ua.zentix.almighty.policy.Prompts.receipt("a wall", java.util.List.of(), "fill", 5L, true, "en_us").getString();
            check(line.contains("not fully undoable"), "the receipt says it: " + line);
            check(!ua.zentix.almighty.policy.Prompts.receipt("a wall", java.util.List.of(), "fill", 5L, "en_us").getString().contains("not fully"),
                    "a whole change's receipt says nothing");
        } finally {
            for (int x = 0; x < 10; x++) {
                h.getLevel().setBlockAndUpdate(base.offset(x, 0, 0), Blocks.AIR.defaultBlockState());
                h.getLevel().setBlockAndUpdate(base.offset(x, 0, 4), Blocks.AIR.defaultBlockState());
                h.getLevel().setBlockAndUpdate(base.offset(x, 0, 6), Blocks.AIR.defaultBlockState());
            }
            h.getLevel().setBlockAndUpdate(base.offset(0, 0, 2), Blocks.AIR.defaultBlockState());
            try (var walk = java.nio.file.Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
            }
        }
        h.succeed();
    }

    private static java.util.List<net.minecraft.world.entity.LivingEntity> tagged(GameTestHelper h, BlockPos at, String tag) {
        return h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, new net.minecraft.world.phys.AABB(at).inflate(8),
                e -> ua.zentix.almighty.platform.Mc.tags(e).contains(tag) && e.isAlive());
    }

    /**
     * One call sets the time, the weather, three game rules, the difficulty, the world border and adds an
     * objective; `undo {change}` puts every one back and reports `globals.restored`. All in this one call on the server
     * thread: the revert of globals needs no tick.
     */
    @UndoCase(kind = "world.shared", command = "time set 13000")
    @UndoCase(kind = "world.rules", command = "difficulty hard")
    @UndoCase(kind = "world.rules", command = "team add e32team")
    @UndoCase(kind = "chat.all", command = "bossbar add almighty:e32bar \"Undo\"")
    @GameTest(template = "floor", batch = "gm_journal_globals")
    public static void undoRestoresGlobalSettings(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        java.util.List<String> kinds = new java.util.ArrayList<>(java.util.List.of("time", "weather", "difficulty", "worldborder"));
        for (String rule : Gt.RULES) kinds.add("gamerule " + rule);
        java.util.Map<String, String> before = new java.util.LinkedHashMap<>();
        for (String k : kinds) before.put(k, ua.zentix.almighty.world.Globals.fingerprint(server, k));
        String objective = "e32undo";
        check(!Gt.objectives(server).contains(objective), "the objective exists already");
        String weather = before.get("weather").equals("thunder") ? "clear" : "thunder";
        String difficulty = server.getWorldData().getDifficulty().getSerializedName().equals("hard") ? "easy" : "hard";
        boolean keep = ua.zentix.almighty.world.Globals.fingerprint(server, "gamerule " + Gt.RULES[0]).equals("1");
        JsonObject p = params("{\"commands\":[\"time set 13000\",\"weather %s\",\"gamerule %s %s\",\"gamerule %s 7\",\"gamerule %s 31\","
                + "\"difficulty %s\",\"worldborder center 5 5\",\"worldborder set 1000\",\"scoreboard objectives add %s dummy\","
                + "\"team add e32team\",\"bossbar add almighty:e32bar \\\"Undo\\\"\"]}",
                weather, Gt.RULES[0], !keep, Gt.RULES[1], Gt.RULES[2], difficulty, objective);
        check(!Gt.teams(server).contains("e32team")
                && !Gt.bossbars(server).contains("almighty:e32bar"), "the team or boss bar exists already");
        JsonObject result;
        long change;
        try {
            GmGameTests.call(h, "command", p).get(1, java.util.concurrent.TimeUnit.SECONDS);
            change = newest(gm);
            for (String k : kinds) check(!ua.zentix.almighty.world.Globals.fingerprint(server, k).equals(before.get(k)) || k.equals("time"), "not set: " + k);
            result = gm.undo().revert(change, null, new JsonObject(), 0).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
        } finally {
            // Whatever happened, the world goes back now (the tests after this one share it).
            for (String k : kinds) {
                if (!ua.zentix.almighty.world.Globals.fingerprint(server, k).equals(before.get(k)) && !k.equals("time")) {
                    server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), restoreLine(k, before.get(k)));
                }
            }
            if (Gt.objectives(server).contains(objective)) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "scoreboard objectives remove " + objective);
            }
            if (Gt.teams(server).contains("e32team")) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "team remove e32team");
            }
            if (Gt.bossbars(server).contains("almighty:e32bar")) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "bossbar remove almighty:e32bar");
            }
        }
        JsonObject g = result.getAsJsonObject("globals");
        check(g != null && !g.has("conflicts") && g.getAsJsonArray("restored").size() == 10,
                "globals.restored (time, weather, 3 rules, difficulty, border, objective, team, boss bar): " + result);
        for (String k : kinds) {
            if (k.equals("time")) continue;
            check(ua.zentix.almighty.world.Globals.fingerprint(server, k).equals(before.get(k)), k + " not restored: "
                    + ua.zentix.almighty.world.Globals.fingerprint(server, k) + " vs " + before.get(k));
        }
        check(!Gt.objectives(server).contains(objective), "the objective is still there");
        check(!Gt.teams(server).contains("e32team"), "the team is still there (G17)");
        check(!Gt.bossbars(server).contains("almighty:e32bar"), "the boss bar is still there (G17)");
        String time = ua.zentix.almighty.world.Globals.fingerprint(server, "time"), was = before.get("time");
        check(time.substring(0, time.indexOf('/')).equals(was.substring(0, was.indexOf('/'))), "time: " + time + " vs " + was);
        h.succeed();
    }

    /**
     * Whatever a server shares goes back as it was, whichever command changed it: each value by itself, a thing that was removed
     * with all it had, and what somebody else set since stays.
     */
    @UndoCase(kind = "world.rules", command = "setworldspawn 3 70 3")
    @UndoCase(kind = "chat.all", command = "bossbar set almighty:shbar value 3")
    @GameTest(template = "floor", batch = "gm_journal_shared", timeoutTicks = 200)
    public static void whateverIsSharedGoesBack(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        java.util.function.Consumer<String> somebody = c -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), c);
        java.util.function.Supplier<String> all = () -> {
            var fields = new java.util.LinkedHashSet<ua.zentix.almighty.world.SharedSettings.Field>();
            var named = ua.zentix.almighty.world.SharedSettings.Named.storage(java.util.stream.Stream.of(Gt.teams(server), Gt.objectives(server), Gt.bossbars(server), List.of("almighty:sh")).flatMap(java.util.Collection::stream).toArray(String[]::new));
            for (String c : List.of("setworldspawn", "defaultgamemode", "tick rate", "tick freeze", "worldborder damage", "team", "scoreboard objectives", "bossbar", "data merge storage")) {
                fields.addAll(ua.zentix.almighty.world.SharedSettings.of(List.of(c.split(" "))));
            }
            check(fields.size() == 9, "every field is asked: " + fields.size());
            return ua.zentix.almighty.world.SharedSettings.read(server, fields, named).values().stream()
                    .map(r -> r.kind() + "=" + r.after()).sorted().collect(java.util.stream.Collectors.joining("\n"));
        };
        String begin = all.get();
        var alex = GmGameTests.player(h, "sh-alex", java.util.UUID.randomUUID());
        try {
            for (String c : List.of("team add shred \"Reds\"", "team modify shred color red", "team modify shred prefix {\"text\":\"[R] \",\"bold\":true}", "team modify shred collisionRule never", "team join shred sh-alex", "team join shred #fake",
                    "team add shblue", "scoreboard objectives add shpts dummy \"Points\"", "scoreboard objectives setdisplay sidebar shpts", "scoreboard players set sh-alex shpts 7", "scoreboard players set #fake shpts -3",
                    "scoreboard objectives add shtrig trigger", "scoreboard players enable sh-alex shtrig", "scoreboard objectives modify shpts numberformat fixed \"many\"",
                    "bossbar add almighty:shbar \"Boss\"", "bossbar set almighty:shbar color blue", "bossbar set almighty:shbar max 50", "bossbar set almighty:shbar value 40", "bossbar set almighty:shbar style notched_10",
                    "bossbar set almighty:shbar players sh-alex", "data merge storage almighty:sh {round:1,\"odd key\":[1,2],names:{a:\"x \\\"y\\\"\"}}")) somebody.accept(c);
            String set = all.get();
            java.util.function.Supplier<String> scores = () -> server.getScoreboard().getObjectives().stream().filter(o -> o.getName().startsWith("sh"))
                    .flatMap(o -> server.getScoreboard().listPlayerScores(o).stream().map(s -> o.getName() + " " + s.owner() + "=" + s.value())).sorted().toList().toString();
            String held = scores.get();
            check(held.contains("shpts #fake=-3"), "scores to keep: " + held);
            for (List<String> commands : List.of(
                    List.of("setworldspawn 3 70 3", "defaultgamemode adventure", "tick rate 25", "worldborder damage amount 3.5", "worldborder damage buffer 9", "worldborder warning distance 17", "worldborder warning time 21"),
                    List.of("tick freeze"),
                    List.of("team modify shred color blue", "team modify shred displayName \"Others\"", "team modify shred friendlyFire false", "team modify shred suffix \"!\"", "team leave #fake", "team join shblue sh-alex"),
                    List.of("team remove shred", "team add shgreen", "team join shgreen sh-alex"),
                    List.of("team empty shred", "team remove shblue"),
                    List.of("scoreboard objectives modify shpts displayname \"Kills\"", "scoreboard objectives modify shpts rendertype hearts", "scoreboard objectives modify shpts numberformat", "scoreboard objectives setdisplay sidebar", "scoreboard objectives setdisplay list shpts"),
                    List.of("scoreboard objectives remove shpts", "scoreboard objectives remove shtrig"),
                    List.of("bossbar set almighty:shbar value 3", "bossbar set almighty:shbar max 5", "bossbar set almighty:shbar name \"New\"", "bossbar set almighty:shbar visible false", "bossbar set almighty:shbar players"),
                    List.of("bossbar remove almighty:shbar"),
                    List.of("data modify storage almighty:sh round set value 2", "data remove storage almighty:sh names.a", "data modify storage almighty:sh new set value {deep:[1b]}", "data remove storage almighty:sh \"odd key\""))) {
                JsonObject p = new JsonObject();
                p.add("commands", ua.zentix.almighty.script.Json.from(commands));
                var ran = GmGameTests.call(h, "command", p).get(1, java.util.concurrent.TimeUnit.SECONDS);
                check(!ran.toString().contains("\"ok\":false"), "all ran: " + ran);
                check(!all.get().equals(set), "nothing changed: " + commands);
                long change = newest(gm);
                JsonObject r = GmGameTests.call(h, "undo", params("{\"change\":%d}", change)).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
                check(scores.get().equals(held), "the scores: " + held + " / " + scores.get());
                check(all.get().equals(set), commands + " not undone: " + r + "\n" + differ(set, all.get()));
                check(!r.getAsJsonObject("globals").has("conflicts"), "nothing is in the way: " + r);
                // Undoing the undo does it again, and that is undone too.
                GmGameTests.call(h, "undo", params("{\"change\":%d}", newest(gm))).get(1, java.util.concurrent.TimeUnit.SECONDS);
                check(!all.get().equals(set), "done again: " + commands);
                GmGameTests.call(h, "undo", params("{\"change\":%d}", newest(gm))).get(1, java.util.concurrent.TimeUnit.SECONDS);
                check(all.get().equals(set), commands + " not undone a second time:\n" + differ(set, all.get()));
            }
            // Somebody else's since stays, what is beside it goes back.
            GmGameTests.call(h, "command", params("{\"commands\":[\"team modify shred color green\",\"team modify shred friendlyFire false\",\"data modify storage almighty:sh round set value 5\",\"data modify storage almighty:sh mine set value 1\",\"scoreboard objectives add shnew dummy\"]}"))
                    .get(1, java.util.concurrent.TimeUnit.SECONDS);
            long change = newest(gm);
            for (String c : List.of("team modify shred color gold", "data modify storage almighty:sh round set value 9", "scoreboard players set #other shnew 1")) somebody.accept(c);
            JsonObject r = GmGameTests.call(h, "undo", params("{\"change\":%d}", change)).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
            String now = all.get(), conflicts = r.getAsJsonObject("globals").get("conflicts").toString();
            check(now.contains("team shred color=gold") && now.contains("team shred friendlyFire=true") && now.contains("storage almighty:sh round=9") && !now.contains("storage almighty:sh mine") && now.contains("objective shnew="),
                    "what others set stays: " + r + "\n" + differ(set, now));
            check(conflicts.contains("team shred color") && conflicts.contains("storage almighty:sh round") && conflicts.contains("objective shnew"), "and is said: " + r);
        } finally {
            for (String c : List.of("team remove shred", "team remove shblue", "team remove shgreen", "scoreboard objectives remove shpts", "scoreboard objectives remove shtrig", "scoreboard objectives remove shnew", "bossbar remove almighty:shbar",
                    "data remove storage almighty:sh round", "data remove storage almighty:sh names", "data remove storage almighty:sh \"odd key\"", "data remove storage almighty:sh new", "tick unfreeze", "tick rate 20")) somebody.accept(c);
            server.getPlayerList().remove(alex);
        }
        check(all.get().equals(begin), "left as it was found:\n" + differ(begin, all.get()));
        h.succeed();
    }

    /**
     * A change that touches a thing and what is in or on it, made or taken away on the way, goes back to what was before, one
     * command after another and as one function: the undo walks back through it in order. A new one somebody made since in the place
     * of one that went stays, and nobody is put into it.
     */
    @GameTest(template = "floor", batch = "gm_journal_shared_order", timeoutTicks = 200)
    public static void whatCameAndWentGoesBackInOrder(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        java.util.function.Consumer<String> somebody = c -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), c);
        java.util.function.Supplier<String> now = () -> {
            var fields = new java.util.LinkedHashSet<ua.zentix.almighty.world.SharedSettings.Field>();
            for (String c : List.of("team", "scoreboard objectives", "bossbar", "data merge storage")) fields.addAll(ua.zentix.almighty.world.SharedSettings.of(List.of(c.split(" "))));
            return ua.zentix.almighty.world.SharedSettings.read(server, fields, ua.zentix.almighty.world.SharedSettings.Named.storage("sored", "soblue", "sonew", "somoney", "sokills", "almighty:sobar", "almighty:so")).values().stream()
                    .map(r -> r.kind() + "=" + r.after()).filter(l -> l.contains("so")).sorted().collect(java.util.stream.Collectors.joining("\n"));
        };
        List<String> clean = List.of("team remove sored", "team remove soblue", "team remove sonew", "scoreboard objectives remove somoney", "scoreboard objectives remove sokills",
                "bossbar remove almighty:sobar", "data remove storage almighty:so v", "data remove storage almighty:so db");
        try {
            for (String c : List.of("team add sored", "team add soblue", "team join soblue #so-steve", "team modify sored color red", "scoreboard objectives add somoney dummy", "scoreboard objectives setdisplay sidebar somoney",
                    "scoreboard players set #so-steve somoney 50", "bossbar add almighty:sobar \"Bar\"", "bossbar set almighty:sobar value 9", "data modify storage almighty:so v set value 3")) somebody.accept(c);
            String set = now.get();
            check(set.contains("display sidebar=somoney") && set.contains("#so-steve 50") && set.contains("member #so-steve=soblue"), "set up: " + set);
            for (List<String> commands : List.of(
                    List.of("scoreboard objectives add sokills dummy", "scoreboard objectives setdisplay sidebar sokills", "scoreboard players set #so-steve sokills 3"),
                    List.of("scoreboard objectives add sokills dummy", "scoreboard objectives setdisplay sidebar sokills", "scoreboard objectives remove sokills"),
                    List.of("scoreboard players set #so-steve somoney 0", "scoreboard players set #so-steve somoney 1", "scoreboard objectives remove somoney"),
                    List.of("scoreboard objectives remove somoney", "scoreboard objectives add somoney dummy", "scoreboard players set #so-steve somoney 4"),
                    // Nobody in it is named.
                    List.of("scoreboard objectives remove somoney", "scoreboard objectives add somoney dummy"),
                    List.of("team add sonew", "team join sonew #so-steve"),
                    List.of("team join sored #so-steve", "team remove sored"),
                    List.of("team remove soblue", "team add sonew", "team join sonew #so-steve", "team modify sonew color blue"),
                    List.of("bossbar set almighty:sobar value 5", "bossbar set almighty:sobar value 7", "bossbar set almighty:sobar value 8", "bossbar remove almighty:sobar"),
                    List.of("execute store result storage almighty:so v int 1 run scoreboard players get #so-steve somoney", "execute store result bossbar almighty:sobar value run scoreboard players get #so-steve somoney"))) {
                for (String method : List.of("command", "function")) {
                    JsonObject p = new JsonObject();
                    p.add(method.equals("command") ? "commands" : "lines", ua.zentix.almighty.script.Json.from(commands));
                    var ran = GmGameTests.call(h, method, p).get(1, java.util.concurrent.TimeUnit.SECONDS);
                    check(!now.get().equals(set) || commands.size() == 3 && commands.get(2).endsWith("remove sokills"), "nothing changed: " + method + " " + commands + ran);
                    long change = newest(gm);
                    check(!gm.journal().describe(change).has("undo"), "whole: " + method + " " + commands + gm.journal().describe(change));
                    JsonObject r = GmGameTests.call(h, "undo", params("{\"change\":%d}", change)).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
                    check(now.get().equals(set), method + " " + commands + " not undone: " + r + "\n" + differ(set, now.get()));
                    check(!r.getAsJsonObject("globals").has("conflicts") && !r.getAsJsonObject("globals").has("missing"), "nothing is in the way: " + method + " " + commands + r);
                }
            }
            GmGameTests.call(h, "command", params("{\"commands\":[\"team remove soblue\",\"scoreboard objectives remove somoney\"]}")).get(1, java.util.concurrent.TimeUnit.SECONDS);
            long change = newest(gm);
            for (String c : List.of("team add soblue", "scoreboard objectives add somoney dummy")) somebody.accept(c);
            JsonObject r = GmGameTests.call(h, "undo", params("{\"change\":%d}", change)).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
            check(!now.get().contains("member #so-steve") && !now.get().contains("display sidebar=somoney") && r.getAsJsonObject("globals").getAsJsonArray("conflicts").size() == 4, "theirs is left as they made it: " + r + "\n" + now.get());
        } finally {
            clean.forEach(somebody);
        }
        h.succeed();
    }

    /**
     * What undo could not set back is said before the command runs, so that it asks first: a storage value or an objective too large to
     * keep. What a command costs does not grow with what else the server has. Logs the costs.
     */
    @GameTest(template = "floor", batch = "gm_journal_shared_cost", timeoutTicks = 400)
    public static void whatIsTooLargeToKeepAsksFirst(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        var log = com.mojang.logging.LogUtils.getLogger();
        java.util.function.Consumer<String> somebody = c -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), c);
        java.util.function.Function<String, String> undoable = c -> gm.effects().read(server.createCommandSourceStack(), List.of(c), java.util.UUID.randomUUID()).get(0).undoable();
        java.util.function.BiFunction<String, Integer, Double> each = (command, times) -> {
            JsonObject p = new JsonObject();
            p.add("commands", ua.zentix.almighty.script.Json.from(java.util.Collections.nCopies(times, command)));
            long start = System.nanoTime();
            GmGameTests.call(h, "command", p).join();
            return (System.nanoTime() - start) / 1_000_000.0 / times;
        };
        var storage = server.getCommandStorage();
        var id = net.minecraft.resources.ResourceLocation.parse("almighty:so");
        try {
            somebody.accept("scoreboard objectives add sobig dummy");
            for (int o = 0; o < 100; o++) {
                somebody.accept("scoreboard objectives add sobig" + o + " dummy");
                for (int k = 0; k < 500; k++) server.getScoreboard().getOrCreatePlayerScore(net.minecraft.world.scores.ScoreHolder.forNameOnly("#so" + k), server.getScoreboard().getObjective("sobig" + o)).set(1);
            }
            each.apply("scoreboard objectives setdisplay list sobig1", 5);
            double shown = each.apply("scoreboard objectives modify sobig1 displayname \"X\"", 20);
            for (int k = 0; k < 2000; k++) somebody.accept("scoreboard players set #so" + k + " sobig 1");
            check(undoable.apply("scoreboard objectives remove sobig").equals("journal"), "2000 scores come back");
            double removed = each.apply("scoreboard objectives remove sobig", 1);
            long start = System.nanoTime();
            GmGameTests.call(h, "undo", params("{\"change\":%d}", newest(gm))).join();
            double undone = (System.nanoTime() - start) / 1_000_000.0;
            check(server.getScoreboard().listPlayerScores(server.getScoreboard().getObjective("sobig")).size() == 2000, "all of them");
            somebody.accept("scoreboard players set #so2000 sobig 1");
            check(undoable.apply("scoreboard objectives remove sobig").equals("none"), "one more does not");
            check(undoable.apply("scoreboard objectives modify sobig displayname \"Y\"").equals("journal"), "its settings do");

            var list = new net.minecraft.nbt.ListTag();
            for (int k = 0; k < 10_000; k++) {
                var row = new net.minecraft.nbt.CompoundTag();
                row.putInt("n", k);
                row.putString("name", "player number " + k);
                list.add(row);
            }
            var all = new net.minecraft.nbt.CompoundTag();
            all.put("db", list);
            all.putInt("v", 1);
            storage.set(id, all);
            each.apply("execute store result storage almighty:so v int 1 run seed", 20);
            double beside = each.apply("execute store result storage almighty:so v int 1 run seed", 50);
            var row = List.of("data modify storage almighty:so db[7].n set value 1", "data modify storage almighty:so db[7].n set value 2", "data modify storage almighty:so db[7].n set value 3", "data modify storage almighty:so db[7].n set value 4");
            JsonObject p = new JsonObject();
            p.add("commands", ua.zentix.almighty.script.Json.from(row));
            String before = storage.get(id).toString();
            start = System.nanoTime();
            GmGameTests.call(h, "command", p).join();
            double inside = (System.nanoTime() - start) / 1_000_000.0 / row.size();
            check(undoable.apply(row.getFirst()).equals("journal"), "a database of a megabyte comes back");
            start = System.nanoTime();
            GmGameTests.call(h, "undo", params("{\"change\":%d}", newest(gm))).join();
            check(storage.get(id).toString().equals(before), "as it was");
            log.info("shared settings: an objective's name beside 100 objectives of 500 scores {} ms, an objective of 2000 scores removed {} ms, undone {} ms; storage beside a value of {} bytes {} ms, inside it {} ms, undone {} ms",
                    shown, removed, undone, list.sizeInBytes(), beside, inside, (System.nanoTime() - start) / 1_000_000.0);
            all = new net.minecraft.nbt.CompoundTag();
            all.put("db", new net.minecraft.nbt.LongArrayTag(new long[1 << 20 | 1]));
            storage.set(id, all);
            for (String c : List.of("data remove storage almighty:so db", "execute store result storage almighty:so db int 1 run seed", "execute store result storage almighty:so db int 1 run clone 0 64 0 1 65 1 10 64 10", "data merge storage almighty:so {db:1}", "data modify storage almighty:so {} merge value {db:1}")) {
                check(undoable.apply(c).equals("none"), "too large to keep: " + c + ": " + undoable.apply(c));
            }
            for (String c : List.of("data modify storage almighty:so v set value 1", "execute store result storage almighty:so v int 1 run seed")) check(undoable.apply(c).equals("journal"), "what is beside it is not: " + c);
        } finally {
            storage.set(id, new net.minecraft.nbt.CompoundTag());
            for (String o : List.copyOf(Gt.objectives(server))) if (o.startsWith("sobig")) somebody.accept("scoreboard objectives remove " + o);
            // Whoever ever had a score is one of "*" for the tests after.
            for (int k = 0; k <= 2000; k++) somebody.accept("scoreboard players reset #so" + k);
        }
        h.succeed();
    }

    private static String differ(String a, String b) {
        var was = new java.util.TreeSet<>(List.of(a.split("\n")));
        var is = new java.util.TreeSet<>(List.of(b.split("\n")));
        var gone = new java.util.TreeSet<>(was);
        gone.removeAll(is);
        is.removeAll(was);
        return "gone: " + gone + "\ncame: " + is;
    }

    /** A team someone joined since the change added it is a conflict the undo leaves, never removes. */
    @GameTest(template = "floor", batch = "gm_journal_team_kept")
    public static void aTeamJoinedSinceIsKeptByTheUndo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        JsonObject result;
        try {
            GmGameTests.call(h, "command", params("{\"commands\":[\"team add g17kept\"]}")).get(1, java.util.concurrent.TimeUnit.SECONDS);
            long change = newest(gm);
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "team join g17kept G17Someone");
            result = gm.undo().revert(change, null, new JsonObject(), 0).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
            check(Gt.teams(server).contains("g17kept"), "a team joined since stays: " + result);
            check(result.getAsJsonObject("globals").has("conflicts"), "said as a conflict: " + result);
        } finally {
            server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "team remove g17kept");
        }
        h.succeed();
    }

    /** So are a team and a boss bar somebody set up since, whichever setting they changed. */
    @GameTest(template = "floor", batch = "gm_journal_team_set_up")
    public static void aTeamOrBossBarSetUpSinceIsKeptByTheUndo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        java.util.function.Consumer<String> somebody = c -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), c);
        java.util.Map<String, List<String>> later = java.util.Map.of(
                "team add pb2kept", List.of("collisionRule never", "nametagVisibility never", "deathMessageVisibility never",
                        "seeFriendlyInvisibles false", "friendlyFire false", "color red", "prefix {\"text\":\"\",\"color\":\"red\"}"),
                "bossbar add almighty:pb2kept \"Bar\"", List.of("color red", "style notched_6", "visible false", "name \"Mine\"", "max 200"));
        try {
            for (var e : later.entrySet()) {
                boolean team = e.getKey().startsWith("team");
                String name = team ? "pb2kept" : "almighty:pb2kept";
                for (String set : e.getValue()) {
                    var all = params("{}");
                    all.add("commands", ua.zentix.almighty.script.Json.from(List.of(e.getKey())));
                    GmGameTests.call(h, "command", all).get(1, java.util.concurrent.TimeUnit.SECONDS);
                    long change = newest(gm);
                    somebody.accept((team ? "team modify " : "bossbar set ") + name + " " + set);
                    JsonObject result = gm.undo().revert(change, null, new JsonObject(), 0).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
                    check((team ? Gt.teams(server) : Gt.bossbars(server)).contains(name),
                            name + " stays after " + set + ": " + result);
                    check(result.getAsJsonObject("globals").has("conflicts"), "said as a conflict: " + result);
                    somebody.accept((team ? "team" : "bossbar") + " remove " + name);
                }
            }
        } finally {
            somebody.accept("team remove pb2kept");
            somebody.accept("bossbar remove almighty:pb2kept");
        }
        h.succeed();
    }

    /**
     * What a line adds is undone whatever runs it ({@code execute … run}, {@code return run}), also beside lines that run
     * nothing, in a command call and in a function; a line that is only a slash fails by itself and takes no other with it.
     */
    @GameTest(template = "floor", batch = "gm_journal_team_run_by")
    public static void whatALineAddsIsUndoneWhateverRunsIt(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        List<String> teams = List.of("pw_a", "pw_b", "pw_c", "pw_d");
        java.util.function.Supplier<List<String>> others = () -> java.util.stream.Stream.concat(Gt.objectives(server).stream(),
                Gt.bossbars(server).stream()).filter(n -> n.contains("pw_")).toList();
        // A mod's command whose own last word is "run": not execute's.
        var mods = new com.mojang.brigadier.CommandDispatcher<net.minecraft.commands.CommandSourceStack>();
        mods.register(net.minecraft.commands.Commands.literal("arena").then(net.minecraft.commands.Commands.literal("run").executes(c -> 1)));
        var arena = ua.zentix.almighty.policy.CommandZones.shape(mods.parse("arena run", server.createCommandSourceStack()), gm.effects().table());
        check(arena.path().equals(List.of("arena", "run")), "the command itself: " + arena.path());
        try {
            JsonObject all = params("{\"commands\":[\"/\",\"return run team add pw_a\",\"execute positioned 0 64 0 run return run team add pw_b\",\"team add pw_c\","
                    + "\"return run scoreboard objectives add pw_o dummy\",\"return run bossbar add almighty:pw_bar \\\"Bar\\\"\"]}");
            var ran = GmGameTests.call(h, "command", all).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonArray();
            check(ran.size() == 6 && !ran.get(0).getAsJsonObject().get("ok").getAsBoolean(), "the slash fails, the others run: " + ran);
            check(Gt.teams(server).containsAll(teams.subList(0, 3)) && others.get().size() == 2, "added: " + ran);
            gm.undo().revert(newest(gm), null, new JsonObject(), 0).get(1, java.util.concurrent.TimeUnit.SECONDS);
            check(teams.stream().noneMatch(Gt.teams(server)::contains) && others.get().isEmpty(),
                    "all gone: " + Gt.teams(server) + " " + others.get());
            GmGameTests.call(h, "function", params("{\"lines\":[\"# a note\",\"\",\"execute positioned 0 64 0 run return run team add pw_d\"]}")).get(1, java.util.concurrent.TimeUnit.SECONDS);
            check(Gt.teams(server).contains("pw_d"), "the function added its team");
            gm.undo().revert(newest(gm), null, new JsonObject(), 0).get(1, java.util.concurrent.TimeUnit.SECONDS);
            check(!Gt.teams(server).contains("pw_d"), "a function's too, past its comment");
        } finally {
            for (String t : teams) if (Gt.teams(server).contains(t)) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "team remove " + t);
            }
            for (String n : others.get()) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), (n.contains(":") ? "bossbar remove " : "scoreboard objectives remove ") + n);
            }
        }
        h.succeed();
    }

    /** A setting stepped more than once that somebody set since stays, though it is now what the change's first step left. */
    @GameTest(template = "floor", batch = "gm_journal_setting_kept")
    public static void aSettingSomebodySetSinceStays(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        String kind = "gamerule " + Gt.RULES[1], before = ua.zentix.almighty.world.Globals.fingerprint(server, kind);
        java.util.function.Consumer<String> set = v -> server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), kind + " " + v);
        try {
            GmGameTests.call(h, "command", params("{\"commands\":[\"%s 7\",\"%s 8\"]}", kind, kind)).get(1, java.util.concurrent.TimeUnit.SECONDS);
            long change = newest(gm);
            set.accept("7");
            JsonObject g = gm.undo().revert(change, null, new JsonObject(), 0).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject().getAsJsonObject("globals");
            check(ua.zentix.almighty.world.Globals.fingerprint(server, kind).equals("7"), "theirs stays: " + g);
            check(g.getAsJsonArray("restored").isEmpty() && g.getAsJsonArray("conflicts").size() == 1, "said once, as kept: " + g);
        } finally {
            set.accept(before);
        }
        h.succeed();
    }

    /** A function's global settings go into its change too (the whole function runs in one go). */
    @GameTest(template = "floor", batch = "gm_journal_globals_function")
    public static void undoRestoresAFunctionsGlobalSettings(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        String before = ua.zentix.almighty.world.Globals.fingerprint(server, "difficulty");
        String difficulty = before.equals("hard") ? "easy" : "hard";
        JsonObject result;
        try {
            GmGameTests.call(h, "function", params("{\"lines\":[\"difficulty %s\"]}", difficulty)).get(1, java.util.concurrent.TimeUnit.SECONDS);
            check(ua.zentix.almighty.world.Globals.fingerprint(server, "difficulty").equals(difficulty), "the function set the difficulty");
            result = gm.undo().revert(newest(gm), null, new JsonObject(), 0).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
        } finally {
            if (!ua.zentix.almighty.world.Globals.fingerprint(server, "difficulty").equals(before)) {
                server.getCommands().performPrefixedCommand(server.createCommandSourceStack(), "difficulty " + before);
            }
        }
        check(result.getAsJsonObject("globals").getAsJsonArray("restored").toString().contains("difficulty"), "restored: " + result);
        check(ua.zentix.almighty.world.Globals.fingerprint(server, "difficulty").equals(before), "the difficulty is back");
        h.succeed();
    }

    /** A fallback for the test's cleanup only: the command that sets {@code kind} back to a fingerprint. */
    private static String restoreLine(String kind, String fingerprint) {
        return switch (kind) {
            case "weather" -> "weather " + fingerprint;
            case "difficulty" -> "difficulty " + fingerprint;
            case "worldborder" -> "worldborder set " + fingerprint.substring(fingerprint.lastIndexOf(',') + 1);
            default -> "gamerule " + kind.substring("gamerule ".length()) + " " + (kind.endsWith(Gt.RULES[0]) ? String.valueOf(fingerprint.equals("1")) : fingerprint);
        };
    }

    /**
     * A chest's slot ({@code item replace block}), its name ({@code data merge block}) and a barrel's loot
     * ({@code loot insert}) edited by commands are recorded by the command's box copy (its table entry names the block)
     * and undone by replacing the block entity, so the name the change added does not survive a merge; a chest changed
     * since is a conflict and nothing is duplicated.
     */
    @GameTest(template = "floor", batch = "gm_journal_block_entities")
    public static void blockEntityEditsAreUndone(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4)), barrelAt = h.absolutePos(new BlockPos(6, 2, 4));
        h.getLevel().setBlockAndUpdate(at, Blocks.CHEST.defaultBlockState());
        h.getLevel().setBlockAndUpdate(barrelAt, Blocks.BARREL.defaultBlockState());
        var chest = (net.minecraft.world.level.block.entity.ChestBlockEntity) h.getLevel().getBlockEntity(at);
        chest.setItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 4));
        GmGameTests.call(h, "command", params("{\"commands\":[\"item replace block %d %d %d container.0 with minecraft:emerald 5\","
                + "\"data merge block %d %d %d {CustomName:'\\\"Box\\\"'}\",\"loot insert %d %d %d loot minecraft:chests/simple_dungeon\"]}",
                at.getX(), at.getY(), at.getZ(), at.getX(), at.getY(), at.getZ(), barrelAt.getX(), barrelAt.getY(), barrelAt.getZ()))
                .get(1, java.util.concurrent.TimeUnit.SECONDS);
        var edited = (net.minecraft.world.level.block.entity.ChestBlockEntity) h.getLevel().getBlockEntity(at);
        var barrel = (net.minecraft.world.level.block.entity.BarrelBlockEntity) h.getLevel().getBlockEntity(barrelAt);
        check(edited.getItem(0).is(net.minecraft.world.item.Items.EMERALD) && edited.getCustomName() != null && !barrel.isEmpty(),
                "edited: " + edited.getItem(0) + " " + edited.getCustomName() + ", barrel empty " + barrel.isEmpty());
        long change = newest(gm);
        JsonObject result = gm.undo().revert(change, null, new JsonObject(), 0).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
        var back = (net.minecraft.world.level.block.entity.ChestBlockEntity) h.getLevel().getBlockEntity(at);
        check(result.getAsJsonObject("block_entities").get("restored").getAsInt() == 2, "restored: " + result);
        check(back.getItem(0).is(net.minecraft.world.item.Items.DIAMOND) && back.getItem(0).getCount() == 4, "contents: " + back.getItem(0));
        check(back.getCustomName() == null, "the name the change added survived: " + back.getCustomName());
        check(((net.minecraft.world.level.block.entity.BarrelBlockEntity) h.getLevel().getBlockEntity(barrelAt)).isEmpty(), "the loot is taken back");
        // Taken out since (a player, a hopper): the undo must not put the diamonds back beside them (no duplicate).
        GmGameTests.call(h, "command", params("{\"commands\":[\"item replace block %d %d %d container.0 with minecraft:emerald 5\"]}",
                at.getX(), at.getY(), at.getZ())).get(1, java.util.concurrent.TimeUnit.SECONDS);
        long second = newest(gm);
        ((net.minecraft.world.level.block.entity.ChestBlockEntity) h.getLevel().getBlockEntity(at)).setItem(0, net.minecraft.world.item.ItemStack.EMPTY);
        JsonObject refused = gm.undo().revert(second, null, new JsonObject(), 0).get(1, java.util.concurrent.TimeUnit.SECONDS).getAsJsonObject();
        check(refused.getAsJsonObject("block_entities").get("conflicts").getAsInt() == 1, "a changed chest is a conflict: " + refused);
        check(((net.minecraft.world.level.block.entity.ChestBlockEntity) h.getLevel().getBlockEntity(at)).getItem(0).isEmpty(),
                "the diamonds came back beside the taken emeralds");
        h.getLevel().setBlockAndUpdate(barrelAt, Blocks.AIR.defaultBlockState());
        h.getLevel().setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
        h.succeed();
    }

    /**
     * The one undo takes a block in any state of it as the change's, except where the state carries what a player
     * put in a block entity that is no container: a lectern the GM placed and a player then put a book on stays, book
     * and all (the clear before the write would destroy it).
     */
    @GameTest(template = "floor", batch = "gm_journal_lectern", timeoutTicks = 200)
    public static void aLecternAPlayerPutABookOnStaysOnUndo(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        GmGameTests.call(h, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:lectern\"]}", at.getX(), at.getY(), at.getZ()))
                .get(1, java.util.concurrent.TimeUnit.SECONDS);
        long change = newest(gm);
        // A player's book (outside any GM call: not recorded).
        h.getLevel().setBlockAndUpdate(at, Blocks.LECTERN.defaultBlockState().setValue(net.minecraft.world.level.block.LecternBlock.HAS_BOOK, true));
        if (h.getLevel().getBlockEntity(at) instanceof net.minecraft.world.level.block.entity.LecternBlockEntity lectern) {
            lectern.setBook(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WRITABLE_BOOK));
        }
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<com.google.gson.JsonElement>> reverted = new java.util.concurrent.atomic.AtomicReference<>();
        h.runAfterDelay(2, () -> {
            try {
                reverted.set(gm.undo().revert(change, null, new JsonObject(), 0));
            } catch (RpcException e) {
                throw new GameTestAssertException("revert: " + e);
            }
        });
        h.succeedWhen(() -> {
            check(reverted.get() != null && reverted.get().isDone(), "not started");
            long job = reverted.get().join().getAsJsonObject().getAsJsonArray("jobs").get(0).getAsLong();
            check(gm.jobs().get(job).state().finished(), "the revert still runs");
            check(gm.jobs().get(job).describe().get("conflicts").getAsLong() == 1, "a conflict: " + gm.jobs().get(job).describe());
            check(h.getLevel().getBlockEntity(at) instanceof net.minecraft.world.level.block.entity.LecternBlockEntity l && !l.getBook().isEmpty(),
                    "the player's book is gone");
            h.getLevel().setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
        });
    }

    /**
     * {@code setblock|fill … destroy} is not undoable (undo reverts only what the GM's own operations recorded): the block
     * drops its loot, which anyone may pick up, so its break is never recorded (its table entry reads {@code undoable:
     * none}: no box copy) and the undo never puts a chest back full while its diamonds lie on the ground. The call's
     * change is partial, and its other writes still revert.
     */
    @GameTest(template = "floor", batch = "gm_journal_destroy", timeoutTicks = 200)
    public static void aDestroyedChestIsNotUndoneAndDuplicatesNothing(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos chest = h.absolutePos(new BlockPos(4, 2, 4)), marker = h.absolutePos(new BlockPos(0, 2, 0));
        h.getLevel().setBlockAndUpdate(chest, Blocks.CHEST.defaultBlockState());
        ((net.minecraft.world.level.block.entity.ChestBlockEntity) h.getLevel().getBlockEntity(chest))
                .setItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 4));
        // An agent's call: its effects are read, so the none of destroy marks its change partial.
        var ran = gm.dispatch().invoke(GM, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\",\"setblock %d %d %d minecraft:air destroy\"]}",
                marker.getX(), marker.getY(), marker.getZ(), chest.getX(), chest.getY(), chest.getZ())).get(1, java.util.concurrent.TimeUnit.SECONDS);
        long change = newest(gm);
        check(h.getLevel().getBlockState(chest).isAir(), "the chest was destroyed: " + ran);
        check(gm.journal().describe(change).has("undo") && "partial".equals(gm.journal().describe(change).get("undo").getAsString()),
                "the change is partial: " + gm.journal().describe(change));
        var area = new net.minecraft.world.phys.AABB(chest).inflate(4);
        java.util.function.IntSupplier diamonds = () -> {
            int n = 0;
            for (var e : h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area)) {
                if (e.getItem().is(net.minecraft.world.item.Items.DIAMOND)) n += e.getItem().getCount();
            }
            if (h.getLevel().getBlockEntity(chest) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity c) {
                for (int i = 0; i < c.getContainerSize(); i++) if (c.getItem(i).is(net.minecraft.world.item.Items.DIAMOND)) n += c.getItem(i).getCount();
            }
            return n;
        };
        check(diamonds.getAsInt() == 4, "the diamonds dropped: " + diamonds.getAsInt());
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<com.google.gson.JsonElement>> reverted = new java.util.concurrent.atomic.AtomicReference<>();
        h.runAfterDelay(2, () -> {
            try {
                reverted.set(gm.undo().revert(change, null, new JsonObject(), 0));
            } catch (RpcException e) {
                throw new GameTestAssertException("revert: " + e);
            }
        });
        h.succeedWhen(() -> {
            check(reverted.get() != null && reverted.get().isDone(), "not started");
            for (var j : reverted.get().join().getAsJsonObject().getAsJsonArray("jobs")) check(gm.jobs().get(j.getAsLong()).state().finished(), "the revert still runs");
            check(h.getLevel().getBlockState(marker).isAir(), "the call's own write reverted");
            check(!h.getLevel().getBlockState(chest).is(Blocks.CHEST), "the destroy is not undone: no chest came back");
            check(diamonds.getAsInt() == 4, "no diamond duplicated: " + diamonds.getAsInt());
            for (var e : h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area)) e.discard();
        });
    }

    /**
     * Explosions are not undoable: an end crystal a GM command damages blows up a full chest inside the call, and the
     * blast's writes are not recorded (no operation records them: {@code damage} is {@code undoable: none}, no box copy),
     * so the undo never puts the chest back full while its diamonds lie on the ground: no item is duplicated.
     */
    @GameTest(template = "floor", batch = "gm_journal_blast", timeoutTicks = 200)
    public static void aBlastInsideACallIsNotUndoneAndDuplicatesNothing(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        var server = h.getLevel().getServer();
        BlockPos chest = h.absolutePos(new BlockPos(4, 2, 4)), crystal = h.absolutePos(new BlockPos(5, 2, 4)),
                marker = h.absolutePos(new BlockPos(0, 2, 0));
        h.getLevel().setBlockAndUpdate(chest, Blocks.CHEST.defaultBlockState());
        ((net.minecraft.world.level.block.entity.ChestBlockEntity) h.getLevel().getBlockEntity(chest))
                .setItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 4));
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), String.format(java.util.Locale.ROOT,
                "summon minecraft:end_crystal %d %d %d {Tags:[\"gm-blast\"],ShowBottom:0b}", crystal.getX(), crystal.getY(), crystal.getZ()));
        // The call writes a marker of its own (so it is a change with records), then sets the crystal off.
        int crystals = h.getLevel().getEntities((net.minecraft.world.entity.Entity) null, new net.minecraft.world.phys.AABB(crystal).inflate(2),
                e -> ua.zentix.almighty.platform.Mc.tags(e).contains("gm-blast")).size();
        var ran = GmGameTests.call(h, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:stone\",\"damage @e[type=minecraft:end_crystal,tag=gm-blast,limit=1] 1\"]}",
                marker.getX(), marker.getY(), marker.getZ())).get(1, java.util.concurrent.TimeUnit.SECONDS);
        long change = newest(gm);
        check(!h.getLevel().getBlockState(chest).is(Blocks.CHEST), "the blast took the chest (" + crystals + " crystal): " + ran);
        var area = new net.minecraft.world.phys.AABB(chest).inflate(12);
        java.util.function.IntSupplier diamonds = () -> {
            int n = 0;
            for (var e : h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area)) {
                if (e.getItem().is(net.minecraft.world.item.Items.DIAMOND)) n += e.getItem().getCount();
            }
            if (h.getLevel().getBlockEntity(chest) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity c) {
                for (int i = 0; i < c.getContainerSize(); i++) if (c.getItem(i).is(net.minecraft.world.item.Items.DIAMOND)) n += c.getItem(i).getCount();
            }
            return n;
        };
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<com.google.gson.JsonElement>> reverted = new java.util.concurrent.atomic.AtomicReference<>();
        h.runAfterDelay(2, () -> {
            try {
                reverted.set(gm.undo().revert(change, null, new JsonObject(), 0));
            } catch (RpcException e) {
                throw new GameTestAssertException("revert: " + e);
            }
        });
        h.succeedWhen(() -> {
            check(reverted.get() != null && reverted.get().isDone(), "not started");
            for (var j : reverted.get().join().getAsJsonObject().getAsJsonArray("jobs")) check(gm.jobs().get(j.getAsLong()).state().finished(), "the revert still runs");
            check(!h.getLevel().getBlockState(chest).is(Blocks.CHEST), "the blast is not undone: no chest came back");
            check(diamonds.getAsInt() <= 4, "no diamond duplicated: " + diamonds.getAsInt());
            for (var e : h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, area)) e.discard();
        });
    }

    /**
     * A falling block is ordinary building: sand a command places in the air falls on a later tick, outside the call.
     * The undo takes back what the command wrote while it still stands there; the sand where it landed is kept (a
     * conflict), never duplicated.
     */
    @GameTest(template = "floor", batch = "gm_journal_falling", timeoutTicks = 200)
    public static void fallenSandIsKeptAndNothingDuplicated(GameTestHelper h) throws Exception {
        GmServer gm = gm(h);
        BlockPos high = h.absolutePos(new BlockPos(4, 6, 4)), landed = h.absolutePos(new BlockPos(4, 2, 4));
        GmGameTests.call(h, "command", params("{\"commands\":[\"setblock %d %d %d minecraft:sand\"]}", high.getX(), high.getY(), high.getZ()))
                .get(1, java.util.concurrent.TimeUnit.SECONDS);
        long change = newest(gm);
        java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<com.google.gson.JsonElement>> reverted = new java.util.concurrent.atomic.AtomicReference<>();
        h.succeedWhen(() -> {
            if (reverted.get() == null) {
                check(h.getLevel().getBlockState(landed).is(Blocks.SAND), "the sand has not landed yet");
                try {
                    reverted.set(gm.undo().revert(change, null, new JsonObject(), 0));
                } catch (RpcException e) {
                    throw new GameTestAssertException("revert: " + e);
                }
                check(false, "reverting");
            }
            check(reverted.get().isDone(), "not started");
            for (var j : reverted.get().join().getAsJsonObject().getAsJsonArray("jobs")) check(gm.jobs().get(j.getAsLong()).state().finished(), "the revert still runs");
            check(h.getLevel().getBlockState(landed).is(Blocks.SAND), "the landed sand is kept");
            check(h.getLevel().getBlockState(high).isAir(), "no sand put back where it was placed");
            int sand = h.getLevel().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new net.minecraft.world.phys.AABB(landed).inflate(4),
                    e -> e.getItem().is(net.minecraft.world.item.Items.SAND)).size();
            check(sand == 0, "no sand dropped as an item: " + sand);
            h.getLevel().setBlockAndUpdate(landed, Blocks.AIR.defaultBlockState());
        });
    }
}
