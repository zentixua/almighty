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
 * Modified for Almighty, 2026-12-22: relocated and changed by scripts/sync_baritone.py from upstream commit
 * 5bb372eff0cf0da68f7c29f3917ed8d4828e5288.
 */

package ua.zentix.almighty.engine.api;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The settings the pathing core reads, with upstream's defaults; ours are set in {@link BaritoneAPI}. */
@SuppressWarnings({"cast", "deprecation", "fallthrough", "overloads", "rawtypes", "removal", "static", "try", "unchecked"})
public final class Settings {
    public final Setting<Boolean> allowBreak = new Setting<>(true);
    public final Setting<List<Block>> allowBreakAnyway = new Setting<>(new ArrayList<>());
    public final Setting<Boolean> allowSprint = new Setting<>(true);
    public final Setting<Boolean> allowPlace = new Setting<>(true);
    public final Setting<Boolean> allowPlaceInFluidsSource = new Setting<>(true);
    public final Setting<Boolean> allowPlaceInFluidsFlow = new Setting<>(true);
    public final Setting<Boolean> assumeExternalAutoTool = new Setting<>(false);
    public final Setting<Boolean> autoTool = new Setting<>(true);
    public final Setting<Double> blockPlacementPenalty = new Setting<>(20D);
    public final Setting<Double> blockBreakAdditionalPenalty = new Setting<>(2D);
    public final Setting<Double> jumpPenalty = new Setting<>(2D);
    public final Setting<Double> walkOnWaterOnePenalty = new Setting<>(3D);
    public final Setting<Boolean> strictLiquidCheck = new Setting<>(false);
    public final Setting<Boolean> allowWaterBucketFall = new Setting<>(true);
    public final Setting<Boolean> assumeWalkOnWater = new Setting<>(false);
    public final Setting<Boolean> assumeWalkOnLava = new Setting<>(false);
    public final Setting<Boolean> assumeStep = new Setting<>(false);
    public final Setting<Boolean> assumeSafeWalk = new Setting<>(false);
    public final Setting<Boolean> allowJumpAtBuildLimit = new Setting<>(false);
    public final Setting<Boolean> allowParkourAscend = new Setting<>(true);
    public final Setting<Boolean> allowDiagonalDescend = new Setting<>(false);
    public final Setting<Boolean> allowDiagonalAscend = new Setting<>(false);
    public final Setting<Boolean> allowDownward = new Setting<>(true);
    public final Setting<List<Block>> blocksToAvoid = new Setting<>(new ArrayList<>(List.of(
            Blocks.TRIPWIRE
    )));
    public final Setting<List<Block>> blocksToDisallowBreaking = new Setting<>(new ArrayList<>(
            // Leave Empty by Default
    ));
    public final Setting<List<Block>> blocksToAvoidBreaking = new Setting<>(new ArrayList<>(Arrays.asList( // TODO can this be a HashSet or ImmutableSet?
            Blocks.CRAFTING_TABLE,
            Blocks.FURNACE,
            Blocks.CHEST,
            Blocks.TRAPPED_CHEST
    )));
    public final Setting<Double> avoidBreakingMultiplier = new Setting<>(.1);
    public final Setting<Boolean> avoidUpdatingFallingBlocks = new Setting<>(true);
    public final Setting<Boolean> allowVines = new Setting<>(false);
    public final Setting<Boolean> allowWalkOnBottomSlab = new Setting<>(true);
    public final Setting<Boolean> allowParkour = new Setting<>(false);
    public final Setting<Boolean> allowParkourPlace = new Setting<>(false);
    public final Setting<Boolean> considerPotionEffects = new Setting<>(true);
    public final Setting<Boolean> sprintAscends = new Setting<>(true);
    public final Setting<Boolean> headHitters = new Setting<>(false);
    public final Setting<Boolean> headHittersDiagonal = new Setting<>(true);
    public final Setting<Boolean> sprintJumping = new Setting<>(false);
    public final Setting<Boolean> sprintJumpingDiagonals = new Setting<>(true);
    public final Setting<Boolean> overshootTraverse = new Setting<>(true);
    public final Setting<Boolean> pauseMiningForFallingBlocks = new Setting<>(true);
    public final Setting<Double> costHeuristic = new Setting<>(3.563);
    public final Setting<Integer> pathingMaxChunkBorderFetch = new Setting<>(50);
    public final Setting<Double> backtrackCostFavoringCoefficient = new Setting<>(0.5);
    public final Setting<Boolean> avoidance = new Setting<>(false);
    public final Setting<Double> mobSpawnerAvoidanceCoefficient = new Setting<>(2.0);
    public final Setting<Integer> mobSpawnerAvoidanceRadius = new Setting<>(16);
    public final Setting<Double> mobAvoidanceCoefficient = new Setting<>(1.5);
    public final Setting<Integer> mobAvoidanceRadius = new Setting<>(8);
    public final Setting<Boolean> minimumImprovementRepropagation = new Setting<>(true);
    public final Setting<Boolean> cutoffAtLoadBoundary = new Setting<>(false);
    public final Setting<Double> maxCostIncrease = new Setting<>(10D);
    public final Setting<Integer> costVerificationLookahead = new Setting<>(5);
    public final Setting<Double> pathCutoffFactor = new Setting<>(0.9);
    public final Setting<Integer> pathCutoffMinimumLength = new Setting<>(30);
    public final Setting<Integer> pathingMapDefaultSize = new Setting<>(1024);
    public final Setting<Float> pathingMapLoadFactor = new Setting<>(0.75f);
    public final Setting<Integer> maxFallHeightNoWater = new Setting<>(3);
    public final Setting<Integer> maxFallHeightBucket = new Setting<>(20);
    public final Setting<Boolean> allowOvershootDiagonalDescend = new Setting<>(true);
    public final Setting<Integer> movementTimeoutTicks = new Setting<>(100);
    public final Setting<Boolean> slowPath = new Setting<>(false);
    public final Setting<Long> slowPathTimeDelayMS = new Setting<>(100L);
    public final Setting<Long> slowPathTimeoutMS = new Setting<>(40000L);
    public final Setting<Boolean> remainWithExistingLookDirection = new Setting<>(true);
    public final Setting<Boolean> sprintInWater = new Setting<>(true);
    public final Setting<Boolean> allowSwimming = new Setting<>(false);
    public final Setting<Boolean> itemSaver = new Setting<>(false);
    public final Setting<Integer> itemSaverThreshold = new Setting<>(10);
    public final Setting<Boolean> preferSilkTouch = new Setting<>(false);
    public final Setting<Boolean> walkWhileBreaking = new Setting<>(true);
    public final Setting<Integer> maxPathHistoryLength = new Setting<>(300);
    public final Setting<Integer> pathHistoryCutoffAmount = new Setting<>(50);
    public final Setting<Boolean> useSwordToMine = new Setting<>(true);
    public final Setting<Boolean> allowWalkOnMagmaBlocks = new Setting<>(false);

    public static final class Setting<T> {
        public T value;

        Setting(T value) {
            this.value = value;
        }
    }
}
