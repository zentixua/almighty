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
import ua.zentix.almighty.engine.api.pathing.movement.IMovement;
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
import ua.zentix.almighty.engine.pathing.movement.movements.MovementStride;
import ua.zentix.almighty.engine.pathing.path.PathExecutor;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.engine.utils.Body;
import ua.zentix.almighty.engine.utils.Room;
import ua.zentix.almighty.engine.utils.pathing.Favoring;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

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
    /** So near the border of a cell a wide body stands in both. */
    private static final double BORDER = 0.26;
    /** Ticks a body stands aside where there is no way round somebody. */
    private static final int STANDS = 30;
    /** Columns of the copy per tick: at most 0.4 ms once warm. */
    private static final int COLUMNS = 24;
    /** Lost paths, or paths walked to their end, in a row without coming nearer. */
    private static final int LOST = 6, NO_NEARER = 8;
    /** The same for a body that is not a player's: each lost way leaves out the move that did not work, so the next is another. */
    private static final int LOST_OTHERS = 20;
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
    /** Ticks off the ground without coming down. */
    private static final int ALOFT = 100;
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
    /** What the way walked, and the search under way, are for. */
    private Body body;
    private int lost, noNearer, sunkTicks, aside, searches, furthest, stalled, aloft;
    private double falling;
    /** Somebody is in the way: the next search goes round them. Ticks it still stands aside for them. */
    private boolean round;
    private int standing;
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
    /** How near the body, one that is not a player's, came to the next place of the path. */
    private double closest = Double.MAX_VALUE;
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
        // Its cell is where it is: atGoal has asked for that.
        if (!ctx.body().ordinary()) return feet;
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

    /** Where a body that is not a player's starts from; null when it does not fit where it is. */
    private BetterBlockPos roomStart() {
        LivingEntity mover = ctx.mover();
        // Not where another way began.
        ctx.startAt(null);
        Room room = ctx.room(baritone.bsi != null ? baritone.bsi : new BlockStateInterface(ctx));
        BetterBlockPos feet = ctx.playerFeet(), below = feet.below();
        // A swimmer bobs across the border of the topmost cell of the water.
        if (!mover.onGround() && !MovementHelper.isLiquid(ctx, feet) && MovementHelper.isLiquid(ctx, below) && room.place(below.x, below.y, below.z) != null) return below;
        if (room.place(feet.x, feet.y, feet.z) != null) return feet;
        Room.Place here = room.here(mover.getX(), mover.getY(), mover.getZ(), mover.isInWater() ? Room.Hold.WATER : Room.Hold.GROUND);
        ctx.startAt(here == null ? null : new Room.Start(feet, here));
        return here == null ? null : feet;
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
        sunkTicks = aside = aloft = 0;
        highest = Double.NEGATIVE_INFINITY;
        lost = noNearer = 0;
        nearest = Double.MAX_VALUE;
        ctx.avoidNothing();
        ctx.startAt(null);
        ctx.goRound(false);
        round = false;
        standing = 0;
        lostAt = null;
        baritone.getInputOverrideHandler().clearAllKeys();
        baritone.getLookBehavior().target = null;
    }

    /** One tick: null while on the way, an empty text at the goal, else why it goes no further. Server thread. */
    public String tick() {
        baritone.bsi = new BlockStateInterface(ctx);
        baritone.getLookBehavior().target = null;
        baritone.getInputOverrideHandler().setInputForceState(Input.CLICK_RIGHT, false);
        Body now = ctx.measure();
        if (now != body && !now.equals(body)) {
            // Another body, another way: what was found or is searched for is of no use to it.
            if (body != null) drop();
            ctx.avoidNothing();
            body = now;
        }
        String unable = ctx.unable();
        if (unable != null) return unable;
        if (standing > 0) {
            // Without a key it is pushed along, which lets the other one by.
            standing--;
            baritone.getInputOverrideHandler().clearAllKeys();
            return null;
        }
        if (current != null) return walk();
        if (atGoal()) {
            cancel();
            return "";
        }
        return result == null ? prepare() : found();
    }

    /** Somebody holds the body up: the present way is given up for one round them. */
    public void goRound() {
        // One found meanwhile knows nothing of them.
        forget();
        round = true;
    }

    /** Forgets the way and the search, not how the walk has gone so far. */
    private void drop() {
        ctx.startAt(null);
        ctx.goRound(false);
        round = false;
        standing = 0;
        forget();
        current = null;
        baritone.getInputOverrideHandler().clearAllKeys();
    }

    /** The search under way, not the way: that one may be in the middle of its tick. */
    private void forget() {
        if (search != null) search.cancel();
        if (result != null) result.cancel(false);
        search = null;
        result = null;
        copy = null;
    }

    /** "No way found", and for which body when it is not a player's. */
    private String noWay() {
        if (body.ordinary()) return "no way found";
        int tried = ctx.avoidedMoves();
        return "no way found for " + body + (tried == 0 ? "" : ", and " + tried + (tried == 1 ? " move" : " moves") + " on the way did not work");
    }

    /** Also when the body stands on the goal's edge and its middle hangs over the next cell. */
    private boolean atGoal() {
        if (goal.isInGoal(ctx.playerFeet())) return true;
        return ctx.body().ordinary() ? ctx.mover().onGround() && goal.isInGoal(pathStart()) : besideGoal();
    }

    /** A body that is not a player's may stand beside the border of its cell, its middle a hair on the other side. */
    private boolean besideGoal() {
        LivingEntity mover = ctx.mover();
        BetterBlockPos feet = ctx.playerFeet();
        if (!mover.onGround()) return false;
        for (double x : new double[] {-BORDER, BORDER}) for (double z : new double[] {-BORDER, BORDER}) {
            if (goal.isInGoal(Mth.floor(mover.getX() + x), feet.y, Mth.floor(mover.getZ() + z))) return true;
        }
        return false;
    }

    private String walk() {
        context = new CalculationContext(baritone, false);
        boolean safe = current.onTick() && (ctx.mover().onGround() || ctx.mover().isInWater());
        if (current.getPosition() > furthest) {
            furthest = current.getPosition();
            stalled = 0;
            closest = Double.MAX_VALUE;
        } else if (context.room == null || !closer()) stalled++;
        boolean stuck = stalled > STALLED * body.slowness();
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
        if (stuck && context.room != null && current.getPosition() < current.getPath().movements().size()) {
            IMovement held = current.getPath().movements().get(current.getPosition());
            ctx.avoid(held.getSrc(), held.getDest());
        }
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
        if (failed && (lost += stuck ? 2 : 1) >= (context.room == null ? LOST : LOST_OTHERS)) return "stuck: it keeps losing the path here";
        if (!failed && ++noNearer >= NO_NEARER) return noWay();
        return null;
    }

    /**
     * Whether the body still gets nearer to the place after the furthest it has reached: sinking through water takes its
     * time. One that slips back and comes again gets no nearer than it was.
     */
    private boolean closer() {
        List<BetterBlockPos> places = current.getPath().positions();
        if (furthest + 1 >= places.size()) return false;
        BetterBlockPos next = places.get(furthest + 1);
        Vec3 at = ctx.mover().position();
        double left = at.distanceTo(new Vec3(next.x + 0.5, next.y, next.z + 0.5));
        if (left >= closest - MovementStride.NEARER) return false;
        closest = left;
        stalled = 0;
        return true;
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
        double y = ctx.mover().getY();
        if (ctx.mover().onGround() || ctx.mover().isInWater()) {
            aloft = 0;
            if (current == null && copy == null && !body.ordinary() && roomStart() == null) return "the bot does not fit where it stands: it has " + body;
            search();
        } else if (y < falling) aloft = 0;
        // On a ladder it lets itself down; what does not come down at all waits for nothing.
        else if (++aloft > ALOFT) return "the bot does not come down to the ground: " + Body.floats(ctx.mover());
        falling = y;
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
        ctx.goRound(round);
        round = false;
        BetterBlockPos start = body.ordinary() ? pathStart() : roomStart();
        if (start == null) start = ctx.playerFeet();
        CalculationContext searched = new CalculationContext(baritone, true);
        ctx.copy = null;
        copy = null;
        context = searched;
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
            round = ctx.goesRound();
            return null;
        }
        IPath path = done.getPath().orElse(null);
        if (ctx.goesRound()) {
            ctx.goRound(false);
            boolean on = path != null && path.length() > 1 && goal.heuristic(path.getDest()) < goal.heuristic(ctx.playerFeet());
            if (done.getType() != PathCalculationResult.Type.SUCCESS_TO_GOAL && !on) {
                standing = STANDS;
                return null;
            }
        }
        Helper.LOG.debug("Search {}: {}", done.getType(), path);
        BetterBlockPos feet = ctx.playerFeet();
        if (early && (path == null || path.length() < 2 || path.positions().stream().noneMatch(b -> b.distSqr(feet) <= OFF * OFF))) {
            // For where the goal and the bot were: the present way goes on, and the next search starts from here.
            renew = path != null;
            return null;
        }
        if (path == null || path.length() < 2) return noWay();
        // A body pressed against something stays so on a new way.
        if (current == null) stalled = 0;
        current = new PathExecutor(this, path);
        if (early) current.snipsnapifpossible();
        furthest = current.getPosition();
        closest = Double.MAX_VALUE;
        return null;
    }
}
