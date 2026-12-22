package ua.zentix.almighty.engine.behavior;
import ua.zentix.almighty.engine.Baritone;
import ua.zentix.almighty.engine.api.pathing.calc.IPath;
import ua.zentix.almighty.engine.api.pathing.goals.Goal;
import ua.zentix.almighty.engine.api.utils.BetterBlockPos;
import ua.zentix.almighty.engine.api.utils.Helper;
import ua.zentix.almighty.engine.api.utils.IPlayerContext;
import ua.zentix.almighty.engine.api.utils.PathCalculationResult;
import ua.zentix.almighty.engine.api.utils.input.Input;
import ua.zentix.almighty.engine.pathing.calc.AStarPathFinder;
import ua.zentix.almighty.engine.pathing.calc.AbstractNodeCostSearch;
import ua.zentix.almighty.engine.pathing.movement.CalculationContext;
import ua.zentix.almighty.engine.pathing.movement.MovementHelper;
import ua.zentix.almighty.engine.pathing.path.PathExecutor;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.engine.utils.pathing.Favoring;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
/** Our driver in the place of upstream's: search on one worker over a copy, walk the segment, search the next. Server thread. */
public final class PathingBehavior {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Almighty bot paths");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    public final Baritone baritone;
    public final IPlayerContext ctx;
    public Goal goal;
    private CalculationContext context;
    private AStarPathFinder search;
    private Future<PathCalculationResult> result;
    private PathExecutor current;
    private BlockStateInterface.Copy copying;
    private int failures;
    private double nearest = Double.MAX_VALUE;
    private boolean replan;
    private double top = -1e9; private int still;
    // Measurements of the spike.
    public int searches, nodes, segments;
    public long searchNanosMax, tickNanosMax, tickNanosSum, ticks;
    private volatile long searchNanos;
    public String state = "";
    public PathingBehavior(Baritone b) { baritone = b; ctx = b.getPlayerContext(); }
    public CalculationContext secretInternalGetCalculationContext() { return context; }
    public Optional<AbstractNodeCostSearch> getInProgress() { return Optional.empty(); }
    public PathExecutor getCurrent() { return current; }
    /** Upstream's pathStart, and in the water always the topmost water cell: a floating body bobs across that border. */
    public BetterBlockPos pathStart() {
        BetterBlockPos feet = ctx.playerFeet();
        if (!MovementHelper.isLiquid(ctx, feet) && MovementHelper.isLiquid(ctx, feet.below()) && !ctx.player().onGround()) return feet.below();
        if (MovementHelper.canWalkOn(ctx, feet.below()) || MovementHelper.isLiquid(ctx, feet)) return feet;
        if (!ctx.player().onGround()) return MovementHelper.canWalkOn(ctx, feet.below().below()) ? feet.below() : feet;
        double x = ctx.player().getX(), z = ctx.player().getZ();
        List<BetterBlockPos> near = new ArrayList<>();
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) near.add(new BetterBlockPos(feet.x + dx, feet.y, feet.z + dz));
        near.sort(Comparator.comparingDouble(b -> (b.x + 0.5 - x) * (b.x + 0.5 - x) + (b.z + 0.5 - z) * (b.z + 0.5 - z)));
        for (BetterBlockPos b : near.subList(0, 4)) {
            if (Math.abs(b.x + 0.5 - x) > 0.8 && Math.abs(b.z + 0.5 - z) > 0.8) continue;
            if (MovementHelper.canWalkOn(ctx, b.below()) && MovementHelper.canWalkThrough(ctx, b) && MovementHelper.canWalkThrough(ctx, b.above())) return b;
        }
        return feet;
    }
    /** The target moved: the present segment goes on until a safe point, then a new search starts from there. */
    public void moved(Goal to) { goal = to; replan = true; failures = 0; nearest = Double.MAX_VALUE; }
    public void cancel() {
        if (search != null) search.cancel();
        search = null; result = null; current = null;
        baritone.getInputOverrideHandler().clearAllKeys();
    }
    /** One bot tick: null while going, "" at the goal, else why it stopped. */
    public String tick() {
        long t0 = System.nanoTime();
        try { return tick0(); } finally {
            long d = System.nanoTime() - t0;
            ticks++; tickNanosSum += d; tickNanosMax = Math.max(tickNanosMax, d);
        }
    }
    private String tick0() {
        baritone.bsi = new BlockStateInterface(ctx);
        baritone.getLookBehavior().target = null;
        baritone.getInputOverrideHandler().down.remove(Input.CLICK_RIGHT);
        if (current == null && goal.isInGoal(ctx.playerFeet())) return "";
        if (current != null) {
            context = new CalculationContext(baritone, false);
            boolean safe = current.onTick();
            if (replan && safe && !current.finished()) { replan = false; current = null; baritone.getInputOverrideHandler().clearAllKeys(); return null; }
            if (current.failed() || current.finished()) {
                // Losing a path is normal; losing it again and again without coming nearer is being stuck.
                double left = goal.heuristic(ctx.playerFeet());
                if (left < nearest - 20) { nearest = left; failures = 0; }
                if (current.failed() && ++failures > 5) return "lost the path " + failures + " times";
                current = null;
                baritone.getInputOverrideHandler().clearAllKeys();
            }
            return null;
        }
        if (result == null) {
            // Below the surface: up first, a path starts at the top of the water.
            boolean sunk = ctx.player().isUnderWater();
            baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, sunk);
            if (sunk) { double y = ctx.player().getY(); if (y > top + 0.05) { top = y; still = 0; } else if (++still > 40) return "under water with no way up"; }
            if (sunk || !ctx.player().onGround() && !ctx.player().isInWater()) return null;
            if (Boolean.getBoolean("critic.split")) {
                if (copying == null) copying = new BlockStateInterface.Copy(ctx.player().getBlockX() >> 4, ctx.player().getBlockZ() >> 4);
                long cs = System.nanoTime();
                boolean whole = copying.step(ctx.level(), 24);
                ua.zentix.almighty.bot.Probe.add("copy step", System.nanoTime() - cs);
                if (!whole) return null;
                BlockStateInterface.ready = copying; copying = null;
            }
            BetterBlockPos s = pathStart();
            CalculationContext c = new CalculationContext(baritone, true);
            BlockStateInterface.ready = null;
            context = c;
            ua.zentix.almighty.bot.Probe.add("copy for search (server)", BlockStateInterface.lastCopyNanos);
            AStarPathFinder f = new AStarPathFinder(s, s.x, s.y, s.z, goal, new Favoring(ctx, null, c), c);
            search = f;
            searches++;
            replan = false;
            result = WORKER.submit(() -> {
                long t = System.nanoTime();
                try { return f.calculate(500, 2000); } finally { searchNanos = System.nanoTime() - t; ua.zentix.almighty.bot.Probe.add("search (worker)", searchNanos); }
            });
            return null;
        }
        if (!result.isDone()) return null;
        PathCalculationResult r;
        try { r = result.get(); } catch (Exception e) { Helper.LOG.warn("search failed", e); return "search error: " + e; } finally { result = null; search = null; }
        searchNanosMax = Math.max(searchNanosMax, searchNanos);
        IPath path = r.getPath().orElse(null);
        state = r.getType() + (path == null ? "" : " " + path.getNumNodesConsidered() + " nodes, " + path.length() + " steps");
        Helper.LOG.info("[engine] search {} in {} us; copy {} sections in {} us", state, searchNanos / 1000,
                BlockStateInterface.lastCopySections, BlockStateInterface.lastCopyNanos / 1000);
        if (path == null || path.length() < 2) return "no way found";
        nodes += path.getNumNodesConsidered();
        segments++;
        current = new PathExecutor(this, path);
        return null;
    }
}
