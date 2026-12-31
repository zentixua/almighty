package ua.zentix.almighty.view;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.work.Budget;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.Observe;
import ua.zentix.almighty.world.Rays;

import java.util.Locale;

/**
 * Top-down map, like a vanilla map ({@code MapItem.update}): top block with map color, water depth, shading from
 * the height difference with the northern neighbor. North is up, east is right. Only loaded chunks
 * ({@code getChunkNow}); others are a checkerboard. {@code below} looks under a ceiling: columns start at that
 * height (caves, Nether, floors). Without its picture it is told in numbers: each cell's height and top block. Players, bots among them, are colored squares, listed in the legend.
 */
public final class MapView extends View {
    public static final int MAX_SIDE = 1024;
    static final int MAX_PIXELS = 512;
    /** Cells a side of a map in numbers. */
    static final int MAX_NUMBERS = 64;
    /** Columns per portion. */
    static final int UNIT = 64;
    private static final int[] MARKERS = {0xFF2020, 0xFF40FF, 0x20FFFF, 0xFFFF20, 0xFFFFFF, 0xFF9020, 0x40FF40, 0x4080FF};

    private final ServerLevel level;
    private final int x0, z0, step, width, height;
    private final Integer below;
    private final Png png;
    private final double[] north;
    private int row = -1, col;
    /** In numbers: each row's heights and top blocks; null: as a picture. */
    private final JsonArray heights, tops;
    private StringBuilder rowHeights = new StringBuilder(), rowTops = new StringBuilder();
    private final java.util.Map<String, Character> symbols = new java.util.LinkedHashMap<>();
    private final BlockText.Signs signs = new BlockText.Signs();

    /** Which players get a marker (the caller's observe.players; else bots only). */
    private java.util.function.Predicate<ServerPlayer> players = p -> true;

    public MapView players(java.util.function.Predicate<ServerPlayer> which) {
        this.players = which;
        return this;
    }

    /** Blocks {@code [x0, x0 + sizeX) x [z0, z0 + sizeZ)}. */
    public MapView(ServerLevel level, int x0, int z0, int sizeX, int sizeZ, Integer below, boolean numbers) {
        super("map");
        this.level = level;
        this.x0 = x0;
        this.z0 = z0;
        int most = numbers ? MAX_NUMBERS : MAX_PIXELS;
        this.step = (Math.max(sizeX, sizeZ) + most - 1) / most;
        this.heights = numbers ? new JsonArray() : null;
        this.tops = numbers ? new JsonArray() : null;
        this.width = (sizeX + step - 1) / step;
        this.height = (sizeZ + step - 1) / step;
        this.below = below;
        this.png = new Png(width, height);
        this.north = new double[width];
    }

    @Override
    protected void step(Budget budget) {
        running();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        Rays.Chunks chunks = new Rays.Chunks(level, 1);
        do {
            // Row -1 contains northern neighbors for shading the first row; a portion is up to UNIT columns.
            int z = z0 + row * step;
            for (int end = Math.min(width, col + UNIT); col < end; col++) {
                int color = column(chunks.at(x0 + col * step, z), x0 + col * step, z, pos, col);
                if (row >= 0) png.set(col, row, color);
            }
            if (col < width) continue;
            col = 0;
            if (heights != null && row >= 0) {
                heights.add(rowHeights.toString().stripTrailing());
                tops.add(rowTops.toString());
                rowHeights = new StringBuilder();
                rowTops = new StringBuilder();
            }
            if (++row == height) {
                complete();
                return;
            }
        } while (budget.left());
    }

    /** Column color; height goes in {@code north[px]} for the next row (NaN means an unloaded chunk). */
    private int column(LevelChunk chunk, int x, int z, BlockPos.MutableBlockPos pos, int px) {
        int py = Math.max(row, 0);
        if (chunk == null) {
            north[px] = Double.NaN;
            number("?", '?');
            return ((px / 4 + py / 4) & 1) == 0 ? 0x303030 : 0x484848;
        }
        int min = Mc.minBuildHeight(level);
        int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15) + 1;
        if (below != null) y = Math.min(y, below + 1);
        BlockState state;
        int depth = 0;
        if (y <= min + 1) {
            state = Blocks.BEDROCK.defaultBlockState();
        } else {
            do {
                pos.set(x, --y, z);
                state = chunk.getBlockState(pos);
            } while (state.getMapColor(chunk, pos) == MapColor.NONE && y > min);
            if (y > min && !state.getFluidState().isEmpty()) {
                int yy = y - 1;
                BlockState under;
                do {
                    under = chunk.getBlockState(new BlockPos(x, yy--, z));
                    depth++;
                } while (yy > min && !under.getFluidState().isEmpty());
                state = fluidSurface(chunk, state, pos);
            }
        }
        if (heights != null && row >= 0) number(chunk, x, z, pos);
        MapColor color = state.getMapColor(chunk, pos);
        double previous = north[px];
        north[px] = y;
        if (color == MapColor.NONE) return 0x000000;
        MapColor.Brightness brightness;
        if (color == MapColor.WATER) {
            double d = depth * 0.1 + ((px + py) & 1) * 0.2;
            brightness = d < 0.5 ? MapColor.Brightness.HIGH : d > 0.9 ? MapColor.Brightness.LOW : MapColor.Brightness.NORMAL;
        } else {
            double d = (Double.isNaN(previous) ? 0 : (y - previous) * 4.0 / (step + 4)) + (((px + py) & 1) - 0.5) * 0.4;
            brightness = d > 0.6 ? MapColor.Brightness.HIGH : d < -0.6 ? MapColor.Brightness.LOW : MapColor.Brightness.NORMAL;
        }
        return Png.shade(color.col, brightness.modifier / 255.0);
    }

    /** A column as it is: a map draws the void as bedrock, numbers say that nothing is there. */
    private void number(LevelChunk chunk, int x, int z, BlockPos.MutableBlockPos pos) {
        int min = Mc.minBuildHeight(level), y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
        if (below != null) y = Math.min(y, below);
        for (; y >= min; y--) {
            BlockState state = chunk.getBlockState(pos.set(x, y, z));
            if (state.getMapColor(chunk, pos) == MapColor.NONE) continue;
            number(String.valueOf(y), symbols.computeIfAbsent(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString(), signs::next));
            return;
        }
        number("-", '.');
    }

    private void number(String height, char top) {
        if (heights == null || row < 0) return;
        rowHeights.append(height).append(' ');
        rowTops.append(top);
    }

    /** Like {@code MapItem.getCorrectStateForFluidBlock}: water over a block without a solid top is water. */
    private static BlockState fluidSurface(LevelChunk chunk, BlockState state, BlockPos pos) {
        FluidState fluid = state.getFluidState();
        return !fluid.isEmpty() && !state.isFaceSturdy(chunk, pos, Direction.UP) ? fluid.createLegacyBlock() : state;
    }

    private void complete() {
        legend.addProperty("dimension", Dims.id(level));
        legend.add("top_left_block", Observe.ints(x0, z0));
        legend.addProperty("blocks_per_cell", step);
        legend.addProperty("cells", width + "×" + height);
        legend.addProperty("axes", "north up, east right; cell (i, j) is block x = x0 + i·blocks_per_cell, z = z0 + j·blocks_per_cell");
        legend.addProperty("unloaded", (heights == null ? "grey checkerboard" : "?") + ": chunk not loaded (area.prepare loads it)");
        if (heights != null) {
            legend.add("heights", heights);
            legend.add("top_blocks", tops);
            JsonObject palette = new JsonObject();
            symbols.forEach((name, c) -> palette.addProperty(String.valueOf(c), name));
            legend.add("palette", palette);
            legend.addProperty("numbers", "rows from north to south, west to east: the y of the topmost block a map shows (of water its surface) and that block; '-' and '.' nothing at all"
                    + (step == 1 ? "" : "; one column of each cell, its north-west one"));
        }
        if (below != null) legend.addProperty("below", below);
        JsonArray markers = new JsonArray();
        int n = 0;
        for (ServerPlayer p : level.players()) {
            if (!players.test(p) || !ua.zentix.almighty.policy.Logins.here(p)) continue;
            if (marker(Mc.name(p.getGameProfile()), p.getBlockX(), p.getBlockZ(), MARKERS[n % MARKERS.length], markers)) n++;
        }
        legend.add("markers", markers);
        image(png, step == 1 ? 16 : 0, Math.floorMod(x0, 16), Math.floorMod(z0, 16));
        if (step == 1 && upscale() >= 3) legend.addProperty("grid", "lines: chunk borders");
        finish();
    }

    /** A 3x3-cell square with a black border; omitted outside the map. */
    private boolean marker(String label, int x, int z, int color, JsonArray out) {
        int px = Math.floorDiv(x - x0, step), py = Math.floorDiv(z - z0, step);
        if (px < 0 || py < 0 || px >= width || py >= height) return false;
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -2; dx <= 2; dx++) {
                int ix = px + dx, iy = py + dy;
                if (ix < 0 || iy < 0 || ix >= width || iy >= height) continue;
                boolean edge = Math.abs(dx) == 2 || Math.abs(dy) == 2;
                png.set(ix, iy, edge ? 0x000000 : color);
            }
        }
        JsonObject m = new JsonObject();
        m.addProperty("kind", "player");
        m.addProperty("label", label);
        m.addProperty("color", String.format(Locale.ROOT, "#%06X", color));
        m.addProperty("x", x);
        m.addProperty("z", z);
        out.add(m);
        return true;
    }

    @Override
    protected void details(JsonObject out) {
        out.addProperty("rows_done", Math.max(row, 0));
        out.addProperty("rows", height);
    }
}
