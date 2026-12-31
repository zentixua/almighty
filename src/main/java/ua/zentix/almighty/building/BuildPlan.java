package ua.zentix.almighty.building;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Build plan: operations in order, each yielding one position at a time (building runs in portions between ticks).
 * A block is a string as in {@code /setblock} ({@code oak_stairs[facing=east]}, {@code chest{...}});
 * {@link Resolver} parses strings. The plan is independent of the world (unit tests without the game).
 * <ul>
 * <li>{@code {"op": "fill", "from": [x,y,z], "to": [x,y,z], "block": "...", "mode": "replace|keep|hollow|outline"}}:
 * as in {@code /fill}; keep replaces only air, hollow places a shell with air inside, outline places only the shell;</li>
 * <li>{@code {"op": "set", "pos": [x,y,z], "block": "..."}};</li>
 * <li>{@code {"op": "layers", "origin": [x,y,z], "palette": {"#": "stone", ...}, "layers": [[rows], ...]}}:
 * layers from bottom to top starting at {@code origin}; rows run north to south along z, characters west to east
 * along x; characters absent from the palette (space, dot) leave the position unchanged. A layer can also be
 * an object {@code {"rows": [...], "times": n}} as returned by {@code blocks}: {@code n} layers alike, one above another;</li>
 * <li>{@code {"op": "template", "origin": [x,y,z], "template": "name", "rotation": "clockwise_90", "mirror": "front_back"}}: a
 * structure template laid down with its lowest corner, once mirrored and turned, at {@code origin}; {@code "entities": true}: with those saved in it;</li>
 * <li>{@code {"op": "save", "from": [x,y,z], "to": [x,y,z], "template": "name"}}: the box read into a new structure
 * template, {@code "entities": true}: with those in it but players; it places nothing.</li>
 * </ul>
 * Positions run bottom to top, then north to south and west to east within each layer.
 */
public final class BuildPlan<B> {
    /** The most layers of one operation: the height a world can have at most. */
    private static final int MAX_LAYERS = 4064;

    @FunctionalInterface
    public interface Resolver<B> {
        B resolve(String block) throws RpcException;

        /** The structure template {@code name}, mirrored and then turned as {@code /place template} names it, with its {@code entities} or without. */
        default Cells<B> template(String name, int[] origin, String rotation, String mirror, boolean entities) throws RpcException {
            throw RpcException.notFound("No structure template " + name);
        }

        /** What reads the box {@code lo..hi} into a new structure template {@code name}, with the {@code entities} in it or without. */
        default B save(String name, int[] lo, int[] hi, boolean entities) throws RpcException {
            throw RpcException.badRequest("save: not here");
        }
    }

    /**
     * What a structure template lays down: its size, and per block its position from the lowest corner ({@link #at}) in
     * ascending order, so bottom to top, north to south and west to east as every operation runs.
     */
    public record Cells<B>(int[] size, long[] positions, List<B> blocks) {
        /** Most blocks a template's side may have here: what {@link #at} can hold. */
        static final int MAX_SIDE = 1 << 21;

        /** A position within a template as one number, ordered by height, then z, then x. */
        static long at(int x, int y, int z) {
            return (long) y << 42 | (long) z << 21 | x;
        }
    }

    /** Build position; {@code keep} places only into air. */
    public static final class Placement<B> {
        public int x, y, z;
        public B block;
        public boolean keep;

        void set(int x, int y, int z, B block, boolean keep) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.block = block;
            this.keep = keep;
        }
    }

    private interface Op<B> {
        long size();

        /** Next position in {@code out}; false means the operation has ended. */
        boolean next(Placement<B> out);

        int[] bounds();

        /** What this operation places at one position, or null where it places nothing. */
        Placement<B> at(int x, int y, int z);

        /** Begin again at the first position. */
        void rewind();
    }

    private final List<Op<B>> ops;
    private final long size;
    private final int[] bounds;
    private int current;

    private BuildPlan(List<Op<B>> ops) {
        this.ops = ops;
        long n = 0;
        int[] b = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
        for (Op<B> op : ops) {
            n += op.size();
            int[] o = op.bounds();
            for (int a = 0; a < 3; a++) {
                b[a] = Math.min(b[a], o[a]);
                b[a + 3] = Math.max(b[a + 3], o[a + 3]);
            }
        }
        this.size = n;
        this.bounds = b;
    }

    /** Total number of positions. */
    public long size() {
        return size;
    }

    /** {@code [minX, minY, minZ, maxX, maxY, maxZ]} across all operations. */
    public int[] bounds() {
        return bounds.clone();
    }

    /**
     * What the plan finally places at one position (the last operation covering it wins, as building does), or null:
     * costs one look per operation, never a walk of the plan's positions.
     */
    public Placement<B> finalAt(int x, int y, int z) {
        for (int i = ops.size() - 1; i >= 0; i--) {
            Placement<B> p = ops.get(i).at(x, y, z);
            if (p != null) return p;
        }
        return null;
    }

    /** Whether the operation {@link #next} last answered from places anything at a position. */
    boolean covers(int x, int y, int z) {
        return covers(current, x, y, z);
    }

    /** Whether operation {@code op} ({@link #operation}) places anything at a position. */
    boolean covers(int op, int x, int y, int z) {
        return ops.get(op).at(x, y, z) != null;
    }

    /** The number of the operation {@link #next} last answered from. */
    int operation() {
        return current;
    }

    /** Begin again at the first position (after a walk that only counted). */
    public void rewind() {
        current = 0;
        for (Op<B> op : ops) op.rewind();
    }

    public boolean next(Placement<B> out) {
        while (current < ops.size()) {
            if (ops.get(current).next(out)) return true;
            current++;
        }
        return false;
    }

    /** Parse operations; heights within {@code [minY, maxY]}, at most {@code maxBlocks} positions. How many operations there are is bounded by those positions and by the request. */
    public static <B> BuildPlan<B> parse(JsonArray json, Resolver<B> resolver, int minY, int maxY, long maxBlocks) throws RpcException {
        if (json.isEmpty()) throw RpcException.badRequest("ops: at least one operation");
        List<Op<B>> ops = new ArrayList<>();
        long total = 0;
        for (int i = 0; i < json.size(); i++) {
            JsonElement e = json.get(i);
            if (!e.isJsonObject()) throw RpcException.badRequest("ops[" + i + "]: expected an object");
            Op<B> op;
            try {
                Args a = new Args(e.getAsJsonObject());
                op = op(a, resolver);
                a.nothingElse("", "");
            } catch (RpcException x) {
                // Keep a refusal a refusal (403 policy); only parse errors become 400.
                if (x.status() != 400) {
                    RpcException kept = new RpcException(x.status(), x.code(), "ops[" + i + "]: " + x.getMessage());
                    // A content refusal's kind and any other detail go with it.
                    if (x.details() != null) x.details().entrySet().forEach(d -> kept.detail(d.getKey(), d.getValue()));
                    throw kept;
                }
                throw RpcException.badRequest("ops[" + i + "]: " + x.getMessage());
            }
            int[] b = op.bounds();
            if (op.size() > 0 && (b[1] < minY || b[4] > maxY)) {
                throw RpcException.badRequest("ops[" + i + "]: heights " + b[1] + ".." + b[4] + " are outside the world (" + minY + ".." + maxY + ")");
            }
            total += op.size();
            if (total > maxBlocks) throw RpcException.badRequest("Build larger than " + maxBlocks + " positions, the most one build may have here (work.build_max_blocks, the server owner's setting)");
            if (op.size() > 0) ops.add(op);
        }
        if (ops.isEmpty()) throw RpcException.badRequest("The build covers no positions");
        return new BuildPlan<>(ops);
    }

    private static <B> Op<B> op(Args args, Resolver<B> resolver) throws RpcException {
        String kind = args.string("op");
        return switch (kind) {
            case "fill", "set" -> {
                String mode = args.string("mode", "replace").toLowerCase(Locale.ROOT);
                if (!List.of("replace", "keep", "hollow", "outline").contains(mode)) {
                    throw RpcException.badRequest("mode: replace, keep, hollow or outline");
                }
                B air = mode.equals("hollow") ? resolver.resolve("minecraft:air") : null;
                int[] from = args.ints(kind.equals("set") ? "pos" : "from", 3), to = kind.equals("set") ? from : args.ints("to", 3);
                yield new Fill<>(from, to, resolver.resolve(args.string("block")), mode, air);
            }
            case "layers" -> layers(args, resolver);
            case "template" -> {
                int[] origin = args.ints("origin", 3);
                yield new Template<>(origin, resolver.template(args.string("template"), origin, args.string("rotation", "none"), args.string("mirror", "none"),
                        args.bool("entities", false)));
            }
            case "save" -> {
                int[] a = args.ints("from", 3), b = args.ints("to", 3), lo = new int[3], hi = new int[3];
                for (int i = 0; i < 3; i++) {
                    lo[i] = Math.min(a[i], b[i]);
                    hi[i] = Math.max(a[i], b[i]);
                }
                yield new Fill<>(lo, hi, resolver.save(args.string("template"), lo, hi, args.bool("entities", false)), "save", null);
            }
            default -> throw RpcException.badRequest("op: fill, set, layers, template or save, not " + kind);
        };
    }

    /** Box: bottom to top, north to south, west to east; outline jumps over row interiors. */
    private static final class Fill<B> implements Op<B> {
        private final int minX, minY, minZ, maxX, maxY, maxZ;
        private final B block, air;
        private final String mode;
        private int x, y, z;

        Fill(int[] a, int[] b, B block, String mode, B air) {
            minX = Math.min(a[0], b[0]);
            minY = Math.min(a[1], b[1]);
            minZ = Math.min(a[2], b[2]);
            maxX = Math.max(a[0], b[0]);
            maxY = Math.max(a[1], b[1]);
            maxZ = Math.max(a[2], b[2]);
            this.block = block;
            this.mode = mode;
            this.air = air;
            rewind();
        }

        @Override
        public void rewind() {
            x = minX;
            y = minY;
            z = minZ;
        }

        @Override
        public long size() {
            long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
            if (!mode.equals("outline")) return volume;
            return volume - (long) Math.max(0, maxX - minX - 1) * Math.max(0, maxY - minY - 1) * Math.max(0, maxZ - minZ - 1);
        }

        private boolean shell(int x, int y, int z) {
            return x == minX || x == maxX || y == minY || y == maxY || z == minZ || z == maxZ;
        }

        private void place(Placement<B> out, int x, int y, int z) {
            out.set(x, y, z, mode.equals("hollow") && !shell(x, y, z) ? air : block, mode.equals("keep"));
        }

        @Override
        public boolean next(Placement<B> out) {
            if (y > maxY) return false;
            place(out, x, y, z);
            // outline: in interior rows, jump directly from the west wall to the east wall.
            if (mode.equals("outline") && x == minX && maxX > minX && y > minY && y < maxY && z > minZ && z < maxZ) x = maxX;
            else x++;
            if (x > maxX) {
                x = minX;
                if (++z > maxZ) {
                    z = minZ;
                    y++;
                }
            }
            return true;
        }

        @Override
        public int[] bounds() {
            return new int[] {minX, minY, minZ, maxX, maxY, maxZ};
        }

        @Override
        public Placement<B> at(int px, int py, int pz) {
            if (mode.equals("save") || px < minX || px > maxX || py < minY || py > maxY || pz < minZ || pz > maxZ) return null;
            if (mode.equals("outline") && !shell(px, py, pz)) return null;
            Placement<B> out = new Placement<>();
            place(out, px, py, pz);
            return out;
        }
    }

    /** How many layers alike one of {@code layers} stands for. */
    public static int times(JsonElement layer) throws RpcException {
        return layer.isJsonObject() ? new Args(layer.getAsJsonObject()).integer("times", 1, 1, MAX_LAYERS) : 1;
    }

    private static void known(JsonObject given, String where, String... keys) throws RpcException {
        Args a = new Args(given);
        for (String k : keys) a.has(k);
        a.nothingElse(where, "it is {\"rows\": [...], \"times\": n}");
    }

    private static <B> Op<B> layers(Args args, Resolver<B> resolver) throws RpcException {
        int[] origin = args.ints("origin", 3);
        // A box as view blocks answers it comes back as it is: what only describes it there says nothing here.
        for (String told : List.of("size", "legend", "dimension")) args.has(told);
        JsonObject paletteJson = args.object("palette");
        Map<Character, B> palette = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : paletteJson.entrySet()) {
            if (e.getKey().length() != 1) throw RpcException.badRequest("palette: a key is one character, not \"" + e.getKey() + "\"");
            if (!e.getValue().isJsonPrimitive()) throw RpcException.badRequest("palette." + e.getKey() + ": expected a block string");
            palette.put(e.getKey().charAt(0), resolver.resolve(e.getValue().getAsString()));
        }
        JsonArray layersJson = args.array("layers");
        List<String[]> layers = new ArrayList<>();
        Integer first = null;
        for (int i = 0; i < layersJson.size(); i++) {
            JsonElement layer = layersJson.get(i);
            if (layer.isJsonObject()) known(layer.getAsJsonObject(), "layers[" + i + "]: ", "rows", "times", "y");
            JsonElement rows = layer.isJsonObject() ? layer.getAsJsonObject().get("rows") : layer;
            if (rows == null || !rows.isJsonArray()) throw RpcException.badRequest("layers[" + i + "]: expected an array of strings or {\"rows\": [...]}");
            List<String> list = new ArrayList<>();
            for (JsonElement row : rows.getAsJsonArray()) {
                if (!row.isJsonPrimitive() || !row.getAsJsonPrimitive().isString()) throw RpcException.badRequest("layers[" + i + "]: rows must be strings");
                list.add(row.getAsString());
            }
            if (layer.isJsonObject() && layer.getAsJsonObject().has("y")) {
                // Where a layer stood is told, not asked: one that would not come to stand there is a gap the sender meant.
                int y = new Args(layer.getAsJsonObject()).integer("y", 0, Integer.MIN_VALUE, Integer.MAX_VALUE);
                if (first == null) first = y - layers.size();
                if (y - first != layers.size()) {
                    throw RpcException.badRequest("layers[" + i + "]: y " + y + ", but layers stand one on another from origin up and this one is number "
                            + layers.size() + ": put the layers between in, or make it an op of its own");
                }
            }
            String[] same = list.toArray(String[]::new);
            int times = times(layer);
            if (layers.size() + times > MAX_LAYERS) throw RpcException.badRequest("layers: more than " + MAX_LAYERS + ", the height a world can have");
            for (int n = 0; n < times; n++) layers.add(same);
        }
        return new Layers<>(origin, layers, palette);
    }

    private static final class Layers<B> implements Op<B> {
        private final int[] origin;
        private final List<String[]> layers;
        private final Map<Character, B> palette;
        private final long size;
        private final int[] bounds;
        private int layer, row, col;

        Layers(int[] origin, List<String[]> layers, Map<Character, B> palette) {
            this.origin = origin;
            this.layers = layers;
            this.palette = palette;
            long n = 0, one = 0;
            int maxRow = 0, maxCol = 0;
            String[] last = null;
            for (String[] rows : layers) {
                // Layers alike are one array: read once, however often it stands.
                if (rows == last) {
                    n += one;
                    continue;
                }
                last = rows;
                one = 0;
                maxRow = Math.max(maxRow, rows.length);
                for (String r : rows) {
                    maxCol = Math.max(maxCol, r.length());
                    for (int i = 0; i < r.length(); i++) if (palette.containsKey(r.charAt(i))) one++;
                }
                n += one;
            }
            this.size = n;
            this.bounds = new int[] {origin[0], origin[1], origin[2],
                    origin[0] + Math.max(0, maxCol - 1), origin[1] + Math.max(0, layers.size() - 1), origin[2] + Math.max(0, maxRow - 1)};
        }

        @Override
        public void rewind() {
            layer = row = col = 0;
        }

        @Override
        public long size() {
            return size;
        }

        @Override
        public boolean next(Placement<B> out) {
            while (layer < layers.size()) {
                String[] rows = layers.get(layer);
                if (row >= rows.length) {
                    layer++;
                    row = 0;
                    col = 0;
                    continue;
                }
                String r = rows[row];
                if (col >= r.length()) {
                    row++;
                    col = 0;
                    continue;
                }
                B block = palette.get(r.charAt(col));
                int c = col++;
                if (block != null) {
                    out.set(origin[0] + c, origin[1] + layer, origin[2] + row, block, false);
                    return true;
                }
            }
            return false;
        }

        @Override
        public int[] bounds() {
            return bounds;
        }

        @Override
        public Placement<B> at(int px, int py, int pz) {
            int l = py - origin[1], r = pz - origin[2], c = px - origin[0];
            if (l < 0 || l >= layers.size() || r < 0 || r >= layers.get(l).length || c < 0 || c >= layers.get(l)[r].length()) return null;
            B block = palette.get(layers.get(l)[r].charAt(c));
            if (block == null) return null;
            Placement<B> out = new Placement<>();
            out.set(px, py, pz, block, false);
            return out;
        }
    }

    /** A structure template: only the positions it holds, so what it leaves out (structure voids) stays as it is. */
    private static final class Template<B> implements Op<B> {
        private final int[] origin;
        private final Cells<B> cells;
        private int next;

        Template(int[] origin, Cells<B> cells) {
            this.origin = origin;
            this.cells = cells;
        }

        @Override
        public void rewind() {
            next = 0;
        }

        @Override
        public long size() {
            return cells.positions.length;
        }

        private void put(int i, Placement<B> out) {
            long at = cells.positions[i];
            int mask = Cells.MAX_SIDE - 1;
            out.set(origin[0] + (int) (at & mask), origin[1] + (int) (at >> 42), origin[2] + (int) (at >> 21 & mask), cells.blocks.get(i), false);
        }

        @Override
        public boolean next(Placement<B> out) {
            if (next == cells.positions.length) return false;
            put(next++, out);
            return true;
        }

        @Override
        public int[] bounds() {
            return new int[] {origin[0], origin[1], origin[2], origin[0] + cells.size[0] - 1, origin[1] + cells.size[1] - 1, origin[2] + cells.size[2] - 1};
        }

        @Override
        public Placement<B> at(int px, int py, int pz) {
            int x = px - origin[0], y = py - origin[1], z = pz - origin[2];
            if (x < 0 || x >= cells.size[0] || y < 0 || y >= cells.size[1] || z < 0 || z >= cells.size[2]) return null;
            int i = java.util.Arrays.binarySearch(cells.positions, Cells.at(x, y, z));
            if (i < 0) return null;
            Placement<B> out = new Placement<>();
            put(i, out);
            return out;
        }
    }
}
