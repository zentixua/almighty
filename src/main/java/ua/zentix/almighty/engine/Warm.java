package ua.zentix.almighty.engine;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.engine.pathing.movement.MovementHelper;
import ua.zentix.almighty.engine.utils.Room;

/**
 * Written for Almighty: the engine's classes loaded, and every block state's collision shape asked once, off the server
 * thread before the first walk. On 26.x its item stacks need the registries bound: run it only on a started server.
 */
public final class Warm {
    /** Every top-level class of the engine ({@code EngineSourceTest} keeps the list whole). */
    static final String[] CLASSES = {
            "Baritone",
            "api.BaritoneAPI",
            "api.IBaritone",
            "api.Settings",
            "api.pathing.calc.IPath",
            "api.pathing.calc.IPathFinder",
            "api.pathing.goals.Goal",
            "api.pathing.goals.GoalBlock",
            "api.pathing.goals.GoalXZ",
            "api.pathing.goals.GoalYLevel",
            "api.pathing.movement.ActionCosts",
            "api.pathing.movement.IMovement",
            "api.pathing.movement.MovementStatus",
            "api.pathing.path.IPathExecutor",
            "api.utils.BetterBlockPos",
            "api.utils.Helper",
            "api.utils.IPlayerContext",
            "api.utils.IPlayerController",
            "api.utils.Pair",
            "api.utils.PathCalculationResult",
            "api.utils.RayTraceUtils",
            "api.utils.Rotation",
            "api.utils.RotationUtils",
            "api.utils.SettingsUtil",
            "api.utils.VecUtils",
            "api.utils.input.Input",
            "api.utils.interfaces.IGoalRenderPos",
            "behavior.InventoryBehavior",
            "behavior.LookBehavior",
            "behavior.Lookout",
            "behavior.PathingBehavior",
            "pathing.calc.AStarPathFinder",
            "pathing.calc.AbstractNodeCostSearch",
            "pathing.calc.AirSearch",
            "pathing.calc.Path",
            "pathing.calc.PathNode",
            "pathing.calc.openset.BinaryHeapOpenSet",
            "pathing.calc.openset.IOpenSet",
            "pathing.movement.CalculationContext",
            "pathing.movement.Movement",
            "pathing.movement.MovementHelper",
            "pathing.movement.MovementOption",
            "pathing.movement.MovementState",
            "pathing.movement.Moves",
            "pathing.movement.movements.MovementAscend",
            "pathing.movement.movements.MovementDescend",
            "pathing.movement.movements.MovementDiagonal",
            "pathing.movement.movements.MovementDownward",
            "pathing.movement.movements.MovementFall",
            "pathing.movement.movements.MovementPillar",
            "pathing.movement.movements.MovementStride",
            "pathing.movement.movements.MovementTraverse",
            "pathing.path.CutoffPath",
            "pathing.path.PathExecutor",
            "pathing.precompute.PrecomputedData",
            "pathing.precompute.Ternary",
            "utils.BlockStateInterface",
            "utils.BlockStateInterfaceAccessWrapper",
            "utils.Body",
            "utils.InputOverrideHandler",
            "utils.Room",
            "utils.Sight",
            "utils.Tread",
            "utils.accessor.IBlockStateFlags",
            "utils.pathing.BetterWorldBorder",
            "utils.pathing.Favoring",
            "utils.pathing.MutableMoveResult",
            "utils.pathing.PathBase"};

    private Warm() {}

    public static void run() {
        try {
            for (String name : CLASSES) Class.forName(Warm.class.getPackageName() + "." + name);
            for (BlockState state : Block.BLOCK_STATE_REGISTRY) {
                MovementHelper.canWalkOnBlockState(state);
                MovementHelper.canWalkThroughBlockState(state);
                Room.warm(state);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // Only a head start: the first walk loads what is missing.
            LoggerFactory.getLogger(Warm.class).warn("Bots: the walking engine did not warm up", e);
        }
    }
}
