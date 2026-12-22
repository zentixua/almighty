/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Written for Almighty, 2026-12-22, in the place of upstream's class of the same name; pathStart is upstream's, changed.
 */
package ua.zentix.almighty.engine.behavior;

import ua.zentix.almighty.engine.Baritone;
import ua.zentix.almighty.engine.Warm;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Drives one bot to a goal: copy the blocks around it over some ticks, search on the one worker all bots share, walk what
 * was found, and again from there until the goal. Everything but the search itself runs on the server thread.
 */
public final class PathingBehavior {
    /** One thread of the lowest priority for every bot's searches; a daemon, so it never holds up a stopping server. */
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Almighty bot paths");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private static final AtomicBoolean WARMED = new AtomicBoolean();
    /** A search ends after this many milliseconds with the best way so far, or after the second number without one. */
    private static final long SEARCH_MS = 500, SEARCH_LIMIT_MS = 2000;
    /** Columns of the copy per tick: at most 0.4 ms once warm. */
    private static final int COLUMNS = 24;
    /** Lost paths, or paths walked to their end, in a row without coming nearer. */
    private static final int LOST = 6, NO_NEARER = 8;
    /**
     * Ticks without a further step along the path: the way is not as the search took it. The executor's own time limit
     * starts anew whenever the body slips back a step, so a body pressed against something could stay there for ever.
     */
    private static final int STALLED = 100;
    /** How much the engine's estimate of the way left (in ticks of walking) must fall to count as nearer: about 4 blocks. */
    private static final double NEARER = 20;
    /** Ticks under water without rising: there is a roof. */
    private static final int NOT_RISING = 40;

    public final Baritone baritone;
    public final IPlayerContext ctx;
    private Goal goal;
    private CalculationContext context;
    private BlockStateInterface.Copy copy;
    private AStarPathFinder search;
    private Future<PathCalculationResult> result;
    private PathExecutor current;
    private int lost, noNearer, sunkTicks, searches, furthest, stalled;
    private double nearest = Double.MAX_VALUE, highest = Double.NEGATIVE_INFINITY;

    public PathingBehavior(Baritone baritone) {
        this.baritone = baritone;
        this.ctx = baritone.getPlayerContext();
    }

    /** Loads the engine's classes and block tables on the worker, once a JVM: 36 ms of a tick at the first walk otherwise. */
    public static void warm() {
        if (WARMED.compareAndSet(false, true)) WORKER.execute(Warm::run);
    }

    public void setGoal(Goal goal) {
        this.goal = goal;
    }

    public CalculationContext secretInternalGetCalculationContext() {
        return context;
    }

    /** Asked by the executor, which pauses while a search goes on; here a bot walks or searches, never both. */
    public Optional<AbstractNodeCostSearch> getInProgress() {
        return Optional.empty();
    }

    public PathExecutor getCurrent() {
        return current;
    }

    /** Searches started for this walk (tests and the debug log). */
    public int searches() {
        return searches;
    }

    /** Whether a new search is about to start: the goal may be named anew. */
    public boolean idle() {
        return current == null && copy == null && result == null;
    }

    /**
     * Where a path starts: upstream's rule, and in water always its topmost cell. A floating body bobs across that border,
     * and a path that started in the air above it was lost at once.
     */
    public BetterBlockPos pathStart() {
        BetterBlockPos feet = ctx.playerFeet();
        boolean ground = ctx.player().onGround();
        if (!ground && !MovementHelper.isLiquid(ctx, feet) && MovementHelper.isLiquid(ctx, feet.below())) return feet.below();
        if (MovementHelper.canWalkOn(ctx, feet.below()) || MovementHelper.isLiquid(ctx, feet)) return feet;
        if (!ground) return MovementHelper.canWalkOn(ctx, feet.below().below()) ? feet.below() : feet;
        // On the ground over a cell that holds nobody: standing on the edge of a neighbour.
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

    public void cancel() {
        if (search != null) search.cancel();
        // One still in the queue never runs: the other bots wait for the same worker.
        if (result != null) result.cancel(false);
        search = null;
        result = null;
        copy = null;
        current = null;
        baritone.getInputOverrideHandler().clearAllKeys();
        baritone.getLookBehavior().target = null;
    }

    /** One tick: null while on the way, an empty text at the goal, else why it goes no further. Server thread. */
    public String tick() {
        baritone.bsi = new BlockStateInterface(ctx);
        baritone.getLookBehavior().target = null;
        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
        if (current != null) return walk();
        if (atGoal()) return "";
        return result == null ? prepare() : found();
    }

    /** Also when the body stands on the goal's edge and its middle hangs over the next cell. */
    private boolean atGoal() {
        return goal.isInGoal(ctx.playerFeet()) || ctx.player().onGround() && goal.isInGoal(pathStart());
    }

    private String walk() {
        context = new CalculationContext(baritone, false);
        current.onTick();
        if (current.getPosition() > furthest) {
            furthest = current.getPosition();
            stalled = 0;
        } else stalled++;
        boolean stuck = stalled > STALLED;
        if (!current.failed() && !current.finished() && !stuck) return null;
        // Losing a path is normal; losing it again and again without coming nearer is being stuck.
        double left = goal.heuristic(ctx.playerFeet());
        if (left < nearest - NEARER) {
            nearest = left;
            lost = noNearer = 0;
        }
        boolean failed = current.failed() || stuck;
        current = null;
        baritone.getInputOverrideHandler().clearAllKeys();
        if (atGoal()) return null;
        // Standing still that long counts for two.
        if (failed && (lost += stuck ? 2 : 1) >= LOST) return "stuck: it keeps losing the path here";
        if (!failed && ++noNearer >= NO_NEARER) return "no way found";
        return null;
    }

    /** Up out of the water first (a path starts at its surface), then the copy, then the search. */
    private String prepare() {
        boolean sunk = ctx.player().isUnderWater();
        baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, sunk);
        if (sunk) {
            double y = ctx.player().getY();
            if (y > highest + 0.05) {
                highest = y;
                sunkTicks = 0;
            } else if (++sunkTicks > NOT_RISING) return "under water with no way up";
            return null;
        }
        highest = Double.NEGATIVE_INFINITY;
        sunkTicks = 0;
        if (!ctx.player().onGround() && !ctx.player().isInWater()) return null;
        // Begun elsewhere (a teleport, a pause in the middle of it): anew from here.
        int cx = ctx.player().getBlockX() >> 4, cz = ctx.player().getBlockZ() >> 4;
        if (copy == null || !copy.around(cx, cz)) copy = new BlockStateInterface.Copy(cx, cz, BlockStateInterface.RADIUS);
        if (!copy.step(ctx.level(), COLUMNS)) return null;
        ctx.copy = copy;
        CalculationContext searched = new CalculationContext(baritone, true);
        ctx.copy = null;
        copy = null;
        context = searched;
        BetterBlockPos start = pathStart();
        AStarPathFinder finder = new AStarPathFinder(start, start.x, start.y, start.z, goal, new Favoring(ctx, null, searched), searched);
        search = finder;
        searches++;
        result = WORKER.submit(() -> finder.calculate(SEARCH_MS, SEARCH_LIMIT_MS));
        return null;
    }

    private String found() {
        if (!result.isDone()) return null;
        PathCalculationResult done;
        try {
            done = result.get();
        } catch (InterruptedException | ExecutionException e) {
            Helper.LOG.warn("Path search failed", e);
            return "the search for a way failed";
        } finally {
            result = null;
            search = null;
        }
        if (done.getType() == PathCalculationResult.Type.EXCEPTION) return "the search for a way failed";
        IPath path = done.getPath().orElse(null);
        Helper.LOG.debug("Search {}: {}", done.getType(), path);
        if (path == null || path.length() < 2) return "no way found";
        current = new PathExecutor(this, path);
        furthest = stalled = 0;
        return null;
    }
}
