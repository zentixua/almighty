#!/usr/bin/env python3
"""The bots' walking engine: take the pathing core of Baritone (LGPL-3.0) into src/main, relocated and changed for a server.

    git clone https://github.com/cabaletta/baritone <checkout> && git -C <checkout> checkout <COMMIT below>
    python3 scripts/sync_baritone.py <checkout>           write the vendored files
    python3 scripts/sync_baritone.py <checkout> --check   fail if the committed files are not what this script writes

Every change to an upstream file is made here, as text, and nowhere else: edit this script, never a vendored file. A
change that no longer finds its place in a newer upstream stops the script. The other files of the package (no "part of
Baritone" header, or one that says "written for Almighty") are ours: they stand where upstream has client classes.

What it writes is the 1.21.1 form, as all of src/ is. Upstream's branch is for 26.3; the names that differ are plain
replacements in stonecutter.gradle, run here backwards, and the few other differences are Stonecutter conditions below.
"""
import re
import sys
from pathlib import Path

COMMIT = "5bb372eff0cf0da68f7c29f3917ed8d4828e5288"  # branch 26.3, 22.11.2026, version 1.20.0
MODIFIED = "2026-12-22"
# Files changed further since then (the licence asks for the date of a change).
MODIFIED_SINCE = {"pathing/movement/" + name + ".java": "2026-12-30" for name in (
    "Movement", "MovementHelper", "movements/MovementAscend", "movements/MovementDescend", "movements/MovementDiagonal", "movements/MovementTraverse")}
MODIFIED_SINCE |= dict.fromkeys(("api/Settings.java", "pathing/path/PathExecutor.java", "utils/pathing/Favoring.java"), "2026-12-30")
MODIFIED_SINCE |= {"pathing/" + name + ".java": "2026-12-31" for name in (
    "movement/CalculationContext", "movement/Moves", "calc/AStarPathFinder", "calc/Path")}
REPO = Path(__file__).resolve().parent.parent
PACKAGE = "ua.zentix.almighty.engine"
OUT = REPO / "src/main/java" / PACKAGE.replace(".", "/")
API, MAIN = "src/api/java/baritone/api/", "src/main/java/baritone/"
TAKE = [API + p for p in (
    "pathing/calc/*.java", "pathing/goals/Goal.java", "pathing/goals/GoalBlock.java", 
    "pathing/goals/GoalXZ.java", "pathing/goals/GoalYLevel.java", "pathing/movement/*.java", "pathing/path/*.java",
    "utils/BetterBlockPos.java", "utils/PathCalculationResult.java", "utils/Rotation.java", "utils/RotationUtils.java",
    "utils/VecUtils.java", "utils/Pair.java", "utils/input/Input.java", "utils/interfaces/IGoalRenderPos.java")]
TAKE += [MAIN + p for p in (
    "pathing/calc/**/*.java", "pathing/movement/**/*.java", "pathing/path/*.java", "pathing/precompute/*.java",
    "utils/BlockStateInterfaceAccessWrapper.java", "utils/pathing/*.java",
    "utils/accessor/IBlockStateFlags.java")]
SKIP = {"IPathingControlManager.java", "PathingCommandContext.java",
        # An open set upstream itself no longer uses, and the block kinds of its chunk cache, which is not taken.
        "LinkedListOpenSet.java", "PathingBlockType.java",
        # Joins a next path to the present one; our PathingBehavior takes the new path instead.
        "SplicedPath.java",
        # Ways round mobs and spawners: the avoidance setting is off.
        "Avoidance.java",
        # Jumps over gaps: the allowParkour setting is off.
        "MovementParkour.java",
        # Jumping while running: the sprintJumping setting is off.
        "SprintJump.java"}

# 26.x names (upstream) and the 1.21.1 names of the committed source: the same pairs as in stonecutter.gradle.
NAMES = [("getUnitVec3i", "getNormal"),
         ("LilyPadBlock", "WaterlilyBlock")]

BSI = PACKAGE + ".utils.BlockStateInterface"
# Level.getBlockState loads a missing chunk on the spot: every block read goes through BlockStateInterface (getChunkNow).
READS = [("ctx.world().getFluidState(ctx.playerFeet())", BSI + ".get(ctx, ctx.playerFeet()).getFluidState()"),
         ("ctx.world().getBlockState(", BSI + ".get(ctx, "),
         ("entity.level().getBlockState(", BSI + ".ready(entity.level(), "),
         ("= world.getBlockState(", "= " + BSI + ".ready(world, ")]
RAW_READ = re.compile(r"(world\(\)|level\(\)|\bworld|\blevel)\s*\.\s*(getBlockState|getFluidState|getChunk|getChunkAt|getBlockEntity)\(")

# The core's moves know a player's body by heart, each in the cells it asks for and the way it steers. Any other body has one
# move of its own (MovementStride) that asks Room, eight ways and three heights, and up and down a ladder: which of the two
# sets a search uses is decided once, by the body its context was made for.
STRIDES = ",\n".join("    " + ", ".join(f"{way}_{name}({dx}, {dz}, MovementStride.Way.{way})" for name, dx, dz in (
    ("NORTH", 0, -1), ("SOUTH", 0, 1), ("EAST", 1, 0), ("WEST", -1, 0), ("NORTHEAST", 1, -1), ("NORTHWEST", -1, -1),
    ("SOUTHEAST", 1, 1), ("SOUTHWEST", -1, 1), ("STAY", 0, 0)) if (way, name) != ("HIGH", "STAY")) for way in ("LEVEL", "UP", "HIGH"))

# Changes of one file: (old, new, how many times it is there). "…" in old stands for whatever is between its two ends.
FILES = {
    "pathing/path/PathExecutor.java": [
        # Each tick upstream measured the distance to every step of the path: only a body off its present step can be off the path.
        ("= closestPathPos(path);", "= movement.getValidPositions().contains(whereAmI) ? new Pair<>(0.0, whereAmI) : closestPathPos(path);", 1),
        # What is to be broken and placed was worked out twice a tick for twenty steps, for a client to draw: a bot draws
        # nothing, and only these steps are asked about.
        ("        for (int i = pathPosition - 10; …Recalculating break and place took …}*/\n",
         """        for (int i = pathPosition; i < Math.min(pathPosition + 3, path.movements().size()); i++) {
            Movement m = (Movement) path.movements().get(i);
            m.resetBlockCache();
            m.toBreak(bsi);
            m.toPlace(bsi);
        }
""", 1),
        ("    private boolean recalcBP = true;…toWalkInto = new HashSet<>();\n", "", 1),
        ("    public Set<BlockPos> toBreak() {…(toWalkInto);\n    }\n\n", "", 1),
        # SprintJump is not taken.
        ("    private SprintJump flight;\n", "", 1),
        ("        if (flight != null && fly()) {…}\n", "", 1),
        ("return canCancel && flight == null;", "return canCancel;", 1),
        ("        if (Baritone.settings().sprintJumping.value…            return true;\n        }\n\n", "", 1),
        ("    /**\n     * @return true if we're still in the air and this tick…setInputForceState(Input.JUMP, takeoff);\n    }\n\n", "", 1),
        # Jumping under a low ceiling is not taken: the headHitters setting is off.
        ("            if (Baritone.settings().headHitters.value) {…}\n", "", 1),
        ("    /**\n     * Sprint jump into a low ceiling…    private Pair<Vec3, BlockPos> overrideFall(", "    private Pair<Vec3, BlockPos> overrideFall(", 1),
        # MovementParkour is not taken.
        (" || next instanceof MovementParkour)", ")", 1),
        ("                        boolean couldPlaceInstead =…react fast enough\n", "", 1),
        ("sameFlatDirection && !couldPlaceInstead", "sameFlatDirection", 1),
        # The callers of SplicedPath, which is not taken.
        ("    public PathExecutor trySplice(…        return this;\n    }\n\n", "", 1),
    ],
    # MovementParkour is not taken.
    "pathing/movement/Moves.java": [
        ("    },\n\n    PARKOUR_NORTH(…Direction.WEST, result);\n        }\n    };\n", "    },\n\n" + STRIDES + """;

    private static final Moves[] PLAYER = java.util.Arrays.stream(values()).filter(m -> m.way == null).toArray(Moves[]::new);
    private static final Moves[] ANY = java.util.Arrays.stream(values()).filter(m -> m.way != null).toArray(Moves[]::new);

    /** The moves of the body a search is for. */
    public static Moves[] of(CalculationContext context) {
        return context.room == null ? PLAYER : ANY;
    }

    /** Of a body that is not a player's; null for the core's own moves. */
    private final MovementStride.Way way;
""", 1),
        ("    Moves(int x, int y, int z, boolean dynamicXZ, boolean dynamicY) {\n", """    Moves(int x, int z, MovementStride.Way way) {
        this(x, 0, z, false, true, way);
    }

    Moves(int x, int y, int z, boolean dynamicXZ, boolean dynamicY) {
        this(x, y, z, dynamicXZ, dynamicY, null);
    }

    Moves(int x, int y, int z, boolean dynamicXZ, boolean dynamicY, MovementStride.Way way) {
        this.way = way;
""", 1),
        ("    public abstract Movement apply0(CalculationContext context, BetterBlockPos src);\n",
         """    public Movement apply0(CalculationContext context, BetterBlockPos src) {
        return MovementStride.of(context, src, xOffset, zOffset, way);
    }
""", 1),
        ("    public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {\n        if (dynamicXZ || dynamicY) {",
         """    public void apply(CalculationContext context, int x, int y, int z, MutableMoveResult result) {
        if (way != null) {
            MovementStride.cost(context, x, y, z, xOffset, zOffset, way, result);
            return;
        }
        if (dynamicXZ || dynamicY) {""", 1),
    ],
    "pathing/calc/AStarPathFinder.java": [("Moves.values()", "Moves.of(calcContext)", 1)],
    "pathing/calc/Path.java": [("Moves.values()", "Moves.of(context)", 1)],
    "pathing/movement/CalculationContext.java": [
        ("    public final BlockStateInterface bsi;\n",
         "    public final BlockStateInterface bsi;\n    /** What the body this is for gets through; null for a player's, which the core's own moves know. */\n"
         "    public final ua.zentix.almighty.engine.utils.Room room;\n", 1),
        ("        this.bsi = bsi;\n", "        this.bsi = bsi;\n        this.room = baritone.getPlayerContext().room(bsi);\n", 1),
        ("    public final boolean allowParkour;\n    public final boolean allowParkourPlace;\n", "", 1),
        ("    public final boolean allowParkourAscend;\n", "", 1),
        ("        this.allowParkour = …;\n        this.allowParkourPlace = …;\n", "", 1),
        ("        this.allowParkourAscend = …;\n", "", 1),
        # A server has no cache of explored terrain.
        ("import " + PACKAGE + ".cache.WorldData;\n", "", 1),
        ("    public final WorldData worldData;\n", "", 1),
        ("                (WorldData) baritone.getPlayerContext().worldData(),\n", "", 1),
        ("Level world, WorldData worldData, ", "Level world, ", 1),
        ("        this.worldData = worldData;\n", "", 1),
        # Nor is ToolSet, or what a broken block costs: a bot breaks nothing.
        ("import " + PACKAGE + ".utils.ToolSet;\n", "", 1),
        ("    public final ToolSet toolSet;\n", "", 1),
        ("                new ToolSet(baritone.getPlayerContext().player()),\n", "", 1),
        ("BlockStateInterface bsi, ToolSet toolSet, boolean", "BlockStateInterface bsi, boolean", 1),
        ("        this.toolSet = toolSet;\n", "", 1),
        ("    public final boolean allowBreak;\n    public final List<Block> allowBreakAnyway;\n", "", 1),
        ("        this.allowBreak = …;\n        this.allowBreakAnyway = …;\n", "", 1),
        ("    public final double breakBlockAdditionalCost;\n", "", 1),
        ("        this.breakBlockAdditionalCost = …;\n", "", 1),
        ("    public double breakCostMultiplierAt(…        return 1;\n    }\n\n", "", 1)],
    "pathing/movement/Movement.java": [
        ("            ctx.getSelectedBlock().ifPresent(pos -> MovementHelper.switchToBestToolFor(…));\n", "", 1),
        ("                MovementHelper.switchToBestToolFor(…));\n", "", 1)],
    "pathing/movement/MovementHelper.java": [
        # A bot breaks nothing: a block is passed through as it is, or not at all.
        ("import " + PACKAGE + ".utils.ToolSet;\n", "", 1),
        ("    static boolean avoidBreaking(CalculationContext context…    static boolean canWalkThrough(IPlayerContext ctx, BetterBlockPos pos) {",
         "    static boolean canWalkThrough(IPlayerContext ctx, BetterBlockPos pos) {", 1),
        ("BlockState state, boolean includeFalling) {\n        Block block = state.getBlock();…so don't check fallings above\n",
         "BlockState state, boolean includeFalling) {\n        return canWalkThrough(context, x, y, z, state) ? 0 : COST_INF;\n", 1),
        ("    /**\n     * AutoTool for a specific block\n…ts.getBestSlot(…        }\n    }\n\n", "", 1),
        # Fluids: 26.4 has one object for a fluid where 1.21.1 to 26.3 have a source and a flowing one.
        ("return f == Fluids.WATER || f == Fluids.FLOWING_WATER;", "//? if >=26.4 {\n        /*return f == Fluids.WATER;\n        *///?} else\n        return f.isSame(Fluids.WATER);", 1),
        ("return f == Fluids.LAVA || f == Fluids.FLOWING_LAVA;", "//? if >=26.4 {\n        /*return f == Fluids.LAVA;\n        *///?} else\n        return f.isSame(Fluids.LAVA);", 1),
        ("upState.getFluidState().getType() == Fluids.FLOWING_WATER",
         "(isWater(upState) && !upState.getFluidState().isSource())", 1),
        ("FrostedIceBlock.meltsInto()", "Blocks.WATER.defaultBlockState()", 2),
        # Portals: not to be brushed on a diagonal either.
        ("                || block == Blocks.END_PORTAL\n                || block == Blocks.COBWEB\n",
         "                || block == Blocks.END_PORTAL\n                || block == Blocks.END_GATEWAY\n"
         "                || block == Blocks.NETHER_PORTAL\n                || block == Blocks.COBWEB\n", 1),
        # A modded block the engine does not know by class, whose isPathfindable is vanilla's "not a full cube", is not
        # free ground when it is higher than a step.
        ("""        if (state.isPathfindable(PathComputationType.LAND)) {
            return YES;""", """        if (!BlockStateInterface.tall(state) && state.isPathfindable(PathComputationType.LAND)) {
            return YES;""", 2),
        # Upstream's own fix since then (551877f2): a waterlogged slab is a slab, not water to swim on.
        ("if (isWater(state) && !isWaterloggedSolidTop(state)) {\n            return MAYBE;",
         "if (isWater(state) && !isWaterloggedSolidTop(state) && !(block instanceof SlabBlock)) {\n            return MAYBE;", 1),
        # A mod's shape may ask the world, and logs an error for each state when there is none.
        ("state.getCollisionShape(null, null)", "state.getCollisionShape(net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO)", 1),
        # Any other block is stood on where its collision shape holds a body, not only the ones known by class.
        ("""            return YES;
        }
        return NO;
    }

    static boolean canWalkOnPosition(""", """            return YES;
        }
        return BlockStateInterface.footing(state).ground() ? YES : NO;
    }

    static boolean canWalkOnPosition(""", 1),
    ],
    # Upstream's rules for a bottom slab, by the height of whatever is stood on; and up onto a block too narrow to be
    # ground, to hop over it.
    "pathing/movement/movements/MovementAscend.java": [
        ("        if (!MovementHelper.canWalkOn(context, destX, y, destZ, toPlace)) {",
         "        if (!MovementHelper.canWalkOn(context, destX, y, destZ, toPlace) && !BlockStateInterface.holds(toPlace)) {", 1),
        ("""        boolean jumpingFromBottomSlab = MovementHelper.isBottomSlab(srcDown);
        boolean jumpingToBottomSlab = MovementHelper.isBottomSlab(toPlace);
        if (jumpingFromBottomSlab && !jumpingToBottomSlab) {
            return COST_INF;// the only thing we can ascend onto from a bottom slab is another bottom slab
        }
        double walk;
        if (jumpingToBottomSlab) {
            if (jumpingFromBottomSlab) {
                walk = Math.max(JUMP_ONE_BLOCK_COST, WALK_ONE_BLOCK_COST); // we hit space immediately on entering this action
                walk += context.jumpPenalty;
            } else {
                walk = WALK_ONE_BLOCK_COST; // we don't hit space we just walk into the slab
            }
        } else {
            // jumpingFromBottomSlab must be false
""", """        if (BlockStateInterface.tooHigh(srcDown, toPlace, 1)) {
            return COST_INF;
        }
        double walk;
        if (!BlockStateInterface.needsJump(srcDown, toPlace, 1)) {
            walk = WALK_ONE_BLOCK_COST; // we don't hit space we just walk into the slab
        } else {
""", 1),
        ("        if (!MovementHelper.canWalkOn(ctx, positionToPlace, jumpingOnto)) {",
         "        if (!MovementHelper.canWalkOn(ctx, positionToPlace, jumpingOnto) && !BlockStateInterface.holds(jumpingOnto)) {", 1),
        ("        if (MovementHelper.isBottomSlab(jumpingOnto) && !MovementHelper.isBottomSlab(BlockStateInterface.get(ctx, src.below()))) {",
         "        if (!BlockStateInterface.needsJump(BlockStateInterface.get(ctx, src.below()), jumpingOnto, 1)) {", 1),
    ],
    "pathing/movement/movements/MovementTraverse.java": [
        ("""            MovementHelper.moveTowards(ctx, state, positionsToBreak[0]);
            return state;
        } else {""", """            if (BlockStateInterface.needsJump(BlockStateInterface.get(ctx, src.below()), destDown, 0) && ctx.player().onGround()) {
                state.setInput(Input.JUMP, true);
            }
            MovementHelper.moveTowards(ctx, state, positionsToBreak[0]);
            return state;
        } else {""", 1),
    ],
    "pathing/movement/movements/MovementDiagonal.java": [
        # Out of a dip straight: the blocks at the corners are in the way too.
        ("        if (MovementHelper.isClimbable(fromDownBlock)) {\n",
         "        if (MovementHelper.isClimbable(fromDownBlock) || BlockStateInterface.sunken(fromDown)) {\n", 1),
    ],
    "pathing/movement/movements/MovementDescend.java": [
        ("            if (MovementHelper.isBottomSlab(ontoBlock)) {", "            if (BlockStateInterface.low(ontoBlock)) {", 1),
    ],
    "pathing/calc/AbstractNodeCostSearch.java": [
        # Cancelled by the server thread, perhaps before it began.
        ("protected boolean cancelRequested;", "protected volatile boolean cancelRequested;", 1),
        ("        cancelRequested = false;\n", "", 1),
        ("            Helper.HELPER.logDirect(\"Pathing exception: \" + e);\n            e.printStackTrace();\n",
         "            Helper.LOG.warn(\"Path search failed\", e);\n", 1)],
    "utils/pathing/Favoring.java": [
        ("        for (Avoidance avoid : Avoidance.create(ctx)) {\n            avoid.applySpherical(favorings);\n        }\n", "", 1)],
    "utils/BlockStateInterfaceAccessWrapper.java": [
        ("    public int getMinY() {\n        return bsi.world.getMinY();",
         "    //? if >=26.1 {\n    /*public int getMinY() {\n    *///?} else {\n    public int getMinBuildHeight() {\n    //?}\n"
         "        return ua.zentix.almighty.platform.Mc.minBuildHeight(bsi.world);", 1)],
}
SELECT = re.compile(r"ctx\.player\(\)\.getInventory\(\)\.setSelectedSlot\((.*)\);")
# Upstream smooths the aim through a global lookup of the player's engine; here the aim is exact.
AIM = "BaritoneAPI.getProvider().getBaritoneForPlayer(ctx.player()).getLookBehavior().getAimProcessor().peekRotation(rotation)"
HEADER = "/*\n * This file is part of Baritone.\n"
NOTE = (" *\n * Modified for Almighty, {date}: relocated and changed by scripts/sync_baritone.py from upstream commit\n"
        " * " + COMMIT + ".\n */")


MATCHED: set[str] = set()


def everywhere(s: str, old: str, new: str) -> str:
    """A change for whichever files have the text; main() stops if none had it."""
    if old in s:
        MATCHED.add(old)
    return s.replace(old, new)


def convert(rel: str, s: str) -> str:
    """One upstream file as it is committed."""
    if not s.startswith(HEADER):
        raise SystemExit(f"{rel}: upstream's licence header is not where it was")
    end = s.index("\n */")
    s = s[:end + 1] + NOTE.format(date=MODIFIED_SINCE.get(rel, MODIFIED)) + s[end + 4:]
    s = re.sub(r"^(package |import static |import )baritone\b", r"\g<1>" + PACKAGE, s, flags=re.M)
    s = s.replace("net.minecraft.client.player.LocalPlayer", "net.minecraft.server.level.ServerPlayer")
    s = re.sub(r"\bLocalPlayer\b", "ServerPlayer", s)
    # Upstream prints to the console.
    s = re.sub(r"^(\s*)System\.out\.println\(", r"\1" + PACKAGE + ".api.utils.Helper.quiet(", s, flags=re.M)
    # Not on Fabric's classpath, and only markers.
    s = re.sub(r"^import javax\.annotation\.\w+;\n", "", s, flags=re.M)
    s = re.sub(r"@(Nonnull|Nullable)\b\s*", "", s)
    s = everywhere(s, AIM, "rotation")
    for old, new in READS:
        s = everywhere(s, old, new)
    for old, new, times in FILES.get(rel, []):
        pattern = re.compile(".*?".join(map(re.escape, old.split("…"))), re.S)
        found = len(pattern.findall(s))
        if found != times:
            raise SystemExit(f"{rel}: expected {times} of {old!r}, found {found}")
        s = pattern.sub(lambda _: new, s)
    s = SELECT.sub(r"ua.zentix.almighty.platform.Mc.selectSlot(ctx.player().getInventory(), \1);", s)
    for new, old in NAMES:
        s = everywhere(s, new, old)
    if RAW_READ.search(s):
        raise SystemExit(f"{rel}: reads a block from the level directly: {RAW_READ.search(s).group(0)}")
    if "net.minecraft.client" in s or "com.mojang.blaze3d" in s:
        raise SystemExit(f"{rel}: names a client class")
    return suppress(s)


# Upstream compiles without -Xlint; what it trips over is kept as it is.
LINT = '@SuppressWarnings({"cast", "deprecation", "fallthrough", "overloads", "rawtypes", "removal", "static", "try", "unchecked"})\n'


def suppress(s: str) -> str:
    return re.sub(r"^(?:@SuppressWarnings\(.*\)\n)?((?:public |final |abstract |sealed |non-sealed )*(?:class|interface|enum|record) )", LINT + r"\1", s, count=1, flags=re.M)


def settings(source: str, used: set[str]) -> str:
    """Upstream's Settings with only the fields the core reads."""
    header = source[:source.index("\n */") + 4]
    source = re.sub(r"/\*.*?\*/", "", source, flags=re.S)
    fields = [m for m in re.finditer(r"public final Setting<.*?> (\w+) = new Setting<>\(.*?\);", source, flags=re.S) if m.group(1) in used]
    missing = used - {m.group(1) for m in fields}
    if missing:
        raise SystemExit(f"settings not found upstream: {sorted(missing)}")
    return (header + "\n\npackage baritone.api;\n\nimport net.minecraft.world.level.block.Block;\nimport net.minecraft.world.level.block.Blocks;\n\n"
            "import java.util.ArrayList;\nimport java.util.Arrays;\nimport java.util.List;\n\n"
            "/** The settings the pathing core reads, with upstream's defaults; ours are set in {@link BaritoneAPI}. */\n"
            "public final class Settings {\n" + "\n".join("    " + m.group(0) for m in fields)
            + "\n\n    public static final class Setting<T> {\n        public T value;\n\n        Setting(T value) {\n            this.value = value;\n        }\n    }\n}\n")


def generate(upstream: Path) -> dict[str, str]:
    out, used = {}, set()
    for pattern in TAKE:
        found = [f for f in sorted(upstream.glob(pattern)) if f.name not in SKIP]
        if not found:
            raise SystemExit(f"nothing upstream at {pattern}")
        for f in found:
            rel = str(f.relative_to(upstream)).replace("src/api/java/baritone/", "").replace("src/main/java/baritone/", "")
            out[rel] = convert(rel, f.read_text(encoding="utf-8"))
            used |= set(re.findall(r"ettings\(\)\s*\.(\w+)", out[rel]))
    out["api/Settings.java"] = convert("api/Settings.java", settings((upstream / (API + "Settings.java")).read_text(encoding="utf-8"), used))
    return out


def main() -> None:
    args = [a for a in sys.argv[1:] if a != "--check"]
    if len(args) != 1:
        raise SystemExit(__doc__)
    upstream = Path(args[0])
    head = (upstream / ".git/HEAD")
    if head.exists() and head.read_text().strip() != COMMIT:
        raise SystemExit(f"{upstream} is not at {COMMIT}")
    files = generate(upstream)
    lost = {AIM, *(old for old, _ in READS), *(new for new, _ in NAMES)} - MATCHED
    if lost:
        raise SystemExit("no longer anywhere upstream: " + "; ".join(sorted(lost)))
    vendored = {str(p.relative_to(OUT)) for p in OUT.rglob("*.java") if "scripts/sync_baritone.py from upstream" in p.read_text(encoding="utf-8")}
    if "--check" in sys.argv:
        stale = sorted(vendored - files.keys()) + [r for r, s in files.items() if not (OUT / r).exists() or (OUT / r).read_text(encoding="utf-8") != s]
        if stale:
            raise SystemExit("not what this script writes: " + ", ".join(stale))
    else:
        for rel in vendored - files.keys():
            (OUT / rel).unlink()
        for rel, s in files.items():
            (OUT / rel).parent.mkdir(parents=True, exist_ok=True)
            (OUT / rel).write_text(s, encoding="utf-8")
    print(f"{len(files)} files, {sum(s.count(chr(10)) for s in files.values())} lines")


if __name__ == "__main__":
    main()
