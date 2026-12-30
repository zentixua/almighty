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
import ua.zentix.almighty.engine.api.utils.Rotation;
import ua.zentix.almighty.engine.api.utils.input.Input;
import ua.zentix.almighty.engine.pathing.calc.AStarPathFinder;
import ua.zentix.almighty.engine.pathing.calc.AbstractNodeCostSearch;
import ua.zentix.almighty.engine.pathing.movement.CalculationContext;
import ua.zentix.almighty.engine.pathing.movement.MovementHelper;
import ua.zentix.almighty.engine.pathing.path.PathExecutor;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.engine.utils.pathing.Favoring;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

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
    /** Chunks each way of the copy for a near goal: 25 columns, at least 32 blocks each way. */
    private static final int CLOSE = 2;
    /** Steps before the end of a way at which it counts as ending. */
    private static final int ENDING = 5;
    /** Lost paths this many blocks apart are not one place that holds the bot, when its goal moves. */
    private static final int ELSEWHERE = 8;
    /** A way found while walking is of use from at most this many blocks off. */
    private static final int OFF = 2;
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
    /** Blocks each way in which open water is looked for by a body that does not rise. */
    private static final int SIDEWAYS = 4;
    /** Ticks of swimming there in one go under water. */
    private static final int ASIDE = 120;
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
    private int lost, noNearer, sunkTicks, aside, searches, furthest, stalled;
    /** The goal moved: search again while walking on. */
    private boolean renew;
    /** The goal is near: a small copy will do, unless the way out of it is longer ({@link #wide}). */
    private boolean close, wide, small;
    /** The search under way began while the bot walked, for a goal and a place it may have left since. */
    private boolean early;
    /** The goal moved since the last lost path. */
    private boolean moved;
    private Goal aimed;
    private BetterBlockPos lostAt;
    private double nearest = Double.MAX_VALUE, highest = Double.NEGATIVE_INFINITY;

    public PathingBehavior(Baritone baritone) {
        this.baritone = baritone;
        this.ctx = baritone.getPlayerContext();
    }

    /** Loads the engine's classes and block tables on the worker, once a JVM: 36 ms of a tick at the first walk otherwise. */
    public static void warm() {
        if (WARMED.compareAndSet(false, true)) WORKER.execute(Warm::run);
    }

    /** Returns once every search asked for so far has ended (GameTest: its ticks run without pauses and would outrun one). */
    public static void awaitSearches() {
        try {
            WORKER.submit(() -> { }).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    public void setGoal(Goal goal, boolean close) {
        this.goal = goal;
        this.close = close;
    }

    /**
     * The goal went elsewhere, so no nearer to it says nothing about the way.
     *
     * @param again search anew: walking on meanwhile, the new way is taken once found, where the body stands safely
     */
    public void moveGoal(Goal goal, boolean close, boolean again) {
        setGoal(goal, close);
        renew |= again;
        nearest = goal.heuristic(ctx.playerFeet());
        noNearer = 0;
        moved = true;
    }

    /** The goal of the last search: where the way walked now leads. Null before the first. */
    public Goal searched() {
        return aimed;
    }

    /** The way walked now is about to end. */
    public boolean ending() {
        return current != null && current.getPosition() >= current.getPath().length() - ENDING;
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
        renew = wide = moved = false;
        sunkTicks = aside = 0;
        highest = Double.NEGATIVE_INFINITY;
        lost = noNearer = 0;
        nearest = Double.MAX_VALUE;
        lostAt = null;
        baritone.getInputOverrideHandler().clearAllKeys();
        baritone.getLookBehavior().target = null;
    }

    /** One tick: null while on the way, an empty text at the goal, else why it goes no further. Server thread. */
    public String tick() {
        baritone.bsi = new BlockStateInterface(ctx);
        baritone.getLookBehavior().target = null;
        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
        if (current != null) return walk();
        if (atGoal()) {
            cancel();
            return "";
        }
        return result == null ? prepare() : found();
    }

    /** Also when the body stands on the goal's edge and its middle hangs over the next cell. */
    private boolean atGoal() {
        return goal.isInGoal(ctx.playerFeet()) || ctx.player().onGround() && goal.isInGoal(pathStart());
    }

    private String walk() {
        context = new CalculationContext(baritone, false);
        boolean safe = current.onTick() && (ctx.player().onGround() || ctx.player().isInWater());
        if (current.getPosition() > furthest) {
            furthest = current.getPosition();
            stalled = 0;
        } else stalled++;
        boolean stuck = stalled > STALLED;
        if (!current.failed() && !current.finished() && !stuck) {
            if (renew || copy != null || result != null) renew(safe);
            return null;
        }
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
        if (failed) {
            BetterBlockPos feet = ctx.playerFeet();
            // After someone who never stops, the bot may come no nearer for minutes and still be getting on.
            if (moved && (lostAt == null || lostAt.distSqr(feet) > ELSEWHERE * ELSEWHERE)) lost = 0;
            lostAt = feet;
            moved = false;
        }
        // Standing still that long counts for two.
        if (failed && (lost += stuck ? 2 : 1) >= LOST) return "stuck: it keeps losing the path here";
        if (!failed && ++noNearer >= NO_NEARER) return "no way found";
        return null;
    }

    /** The next way is copied and searched for while the bot walks the old one, or it would stand still each time. */
    private void renew(boolean safe) {
        if (safe && atGoal()) {
            cancel();
        } else if (result == null) {
            if (ctx.player().onGround() || ctx.player().isInWater()) search();
        } else if (safe && result.isDone()) {
            PathExecutor old = current;
            // None: the old way is walked to its end, and the search from there says why.
            if (found() != null || current == old) return;
            baritone.getInputOverrideHandler().clearAllKeys();
        }
    }

    /** Up out of the water first (a path starts at its surface), then the copy, then the search. */
    private String prepare() {
        boolean sunk = ctx.player().isUnderWater();
        baritone.getInputOverrideHandler().setInputForceState(Input.JUMP, sunk);
        baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_FORWARD, false);
        if (sunk) {
            double y = ctx.player().getY();
            // Over magma the water pulls down faster than a swimmer rises, and a ledge does not let up: out sideways first.
            Rotation out = sunkTicks > NOT_RISING / 4 || BlockStateInterface.getBlock(ctx, ctx.playerFeet()) == Blocks.BUBBLE_COLUMN ? openWater() : null;
            if (out != null && ++aside <= ASIDE) {
                baritone.getLookBehavior().target = out;
                baritone.getInputOverrideHandler().setInputForceState(Input.MOVE_FORWARD, true);
                // It rises from there.
                highest = y;
            } else if (y > highest + 0.05) {
                highest = y;
                sunkTicks = 0;
            } else if (++sunkTicks > NOT_RISING) return "under water with no way up";
            return null;
        }
        highest = Double.NEGATIVE_INFINITY;
        sunkTicks = aside = 0;
        if (ctx.player().onGround() || ctx.player().isInWater()) search();
        return null;
    }

    /** The way to the nearest still water open to the air, straight and near; null without one. */
    private Rotation openWater() {
        BetterBlockPos feet = ctx.playerFeet();
        if (opens(feet)) return null;
        BetterBlockPos best = null;
        for (int dx = -SIDEWAYS; dx <= SIDEWAYS; dx++) for (int dz = -SIDEWAYS; dz <= SIDEWAYS; dz++) {
            BetterBlockPos to = new BetterBlockPos(feet.x + dx, feet.y, feet.z + dz);
            if (to.equals(feet) || best != null && best.distSqr(feet) <= to.distSqr(feet) || !opens(to)) continue;
            int steps = Math.max(Math.abs(dx), Math.abs(dz));
            boolean straight = true;
            for (int i = 1; i < steps && straight; i++) {
                straight = MovementHelper.isWater(BlockStateInterface.get(ctx, feet.offset(Math.round((float) dx * i / steps), 0, Math.round((float) dz * i / steps))));
            }
            if (straight) best = to;
        }
        if (best == null) return null;
        double x = best.x + 0.5 - ctx.player().getX(), z = best.z + 0.5 - ctx.player().getZ();
        return new Rotation((float) Math.toDegrees(Math.atan2(z, x)) - 90, 0);
    }

    /** Still water from here up to the air. */
    private boolean opens(BetterBlockPos cell) {
        BlockState at = BlockStateInterface.get(ctx, cell);
        if (!MovementHelper.isWater(at)) return false;
        while (MovementHelper.isWater(at) && at.getBlock() != Blocks.BUBBLE_COLUMN) at = BlockStateInterface.get(ctx, cell = cell.above());
        return at.isAir();
    }

    /** Some more of the copy; the search once it is whole. */
    private void search() {
        // Begun elsewhere (a teleport, a pause in the middle of it): anew from here.
        int cx = ctx.player().getBlockX() >> 4, cz = ctx.player().getBlockZ() >> 4;
        if (copy == null || !copy.around(cx, cz)) {
            small = close && !wide;
            copy = new BlockStateInterface.Copy(cx, cz, small ? CLOSE : BlockStateInterface.RADIUS);
        }
        if (!copy.step(ctx.level(), COLUMNS)) return;
        renew = false;
        early = current != null;
        aimed = goal;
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
        if (small && done.getType() != PathCalculationResult.Type.SUCCESS_TO_GOAL) {
            wide = renew = true;
            return null;
        }
        IPath path = done.getPath().orElse(null);
        Helper.LOG.debug("Search {}: {}", done.getType(), path);
        BetterBlockPos feet = ctx.playerFeet();
        if (early && (path == null || path.length() < 2 || path.positions().stream().noneMatch(b -> b.distSqr(feet) <= OFF * OFF))) {
            // For where the goal and the bot were: the present way goes on, and the next search starts from here.
            renew = path != null;
            return null;
        }
        if (path == null || path.length() < 2) return "no way found";
        // A body pressed against something stays so on a new way.
        if (current == null) stalled = 0;
        current = new PathExecutor(this, path);
        if (early) current.snipsnapifpossible();
        furthest = current.getPosition();
        return null;
    }
}
