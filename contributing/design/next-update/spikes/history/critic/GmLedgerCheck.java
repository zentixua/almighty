package ua.zentix.almighty.gametest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import ua.zentix.almighty.world.WorldHistory;
@GameTestHolder("almighty")
@PrefixGameTestTemplate(false)
public final class GmLedgerCheck {
    private GmLedgerCheck() {}
    @GameTest(template = "floor", batch = "ledger_real", timeoutTicks = 12000)
    public static void real(GameTestHelper h) {
        var log = com.mojang.logging.LogUtils.getLogger();
        var s = ua.zentix.almighty.compat.Compat.history();
        log.info("[critic] source {} noSave {}", s == null ? null : s.name(), h.getLevel().noSave);
        BlockPos rel = new BlockPos(2, 2, 2), p = h.absolutePos(rel);
        var t0 = java.time.Instant.now().minusSeconds(5);
        h.setBlock(rel, Blocks.OAK_PLANKS);
        var src = h.getLevel().getServer();
        src.getCommands().performPrefixedCommand(src.createCommandSourceStack(), "setblock " + p.getX() + " " + p.getY() + " " + p.getZ() + " gold_block");
        var q = new WorldHistory.Query("minecraft:overworld", p, p, t0, null, null, null);
        Object[] got = {null, null};
        h.startSequence().thenIdle(4000).thenExecute(() -> s.read(q, 1).whenComplete((r, e) -> { got[0] = e != null ? e : r.rows(); log.info("[critic] read {}", got[0]); })).thenWaitUntil(() -> { if (got[0] == null) h.assertBlockPresent(Blocks.BEDROCK, rel); })
            .thenExecute(() -> s.take(q).whenComplete((r, e) -> { got[1] = e != null ? e : r; log.info("[critic] take {}", got[1]); })).thenWaitUntil(() -> { if (got[1] == null) h.assertBlockPresent(Blocks.BEDROCK, rel); })
            .thenExecute(() -> { log.info("[critic] end read={} take={}", got[0], got[1]); if (!(got[0] instanceof java.util.List<?> l) || l.isEmpty() || !(got[1] instanceof WorldHistory.Taken)) throw new IllegalStateException("no"); }).thenSucceed();
    }
}
