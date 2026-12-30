package ua.zentix.almighty.policy;

import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.effect.EffectTable;
import ua.zentix.almighty.world.Dims;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Zones for commands: a command below owner is checked where it runs and at every coordinate it names,
 * parsed by vanilla's own dispatcher with the source it will run with. A command that changes blocks there
 * ({@code fill}, {@code setblock}, {@code clone}, {@code place}, {@code fillbiome}, block data and loot, {@code execute
 * store … block}) is checked as {@code build} over its whole box. A command that moves where it runs ({@code execute
 * as|at|positioned|in|…}) cannot be placed before it runs, so it is refused while any zone denies {@code build} or
 * {@code command}. Entity selectors are not checked (documented in the policy template and README).
 */
public final class CommandZones {
    private CommandZones() {}

    /** A zone check for one box ({@link Gate#zone} with the call's caller and parameters). */
    public interface Check {
        void zone(Node node, String dim, int[] lo, int[] hi) throws RpcException;
    }

    /** {@code execute} subcommands that change the source's position, dimension or entity. */
    static final Set<String> MOVES = Set.of("as", "at", "positioned", "in", "align", "anchored", "rotated", "facing", "on", "summon");
    static final Set<String> EDITS = Set.of("fill", "setblock", "clone", "place", "fillbiome", "summon", "loot");
    /** Commands that run other commands unseen (a datapack function's lines): refused while places are protected. */
    static final Set<String> UNSEEN = Set.of("function", "schedule");
    static final Set<String> WRITES = Set.of("modify", "merge", "remove", "replace", "fill", "override", "insert", "store");
    /** How far {@code place} may reach from its position (jigsaw structures spread up to 128 blocks). */
    static final int PLACE_REACH = 128;

    /**
     * One command as vanilla's dispatcher parses it with its source: its literals (execute's included) and those of the command that
     * finally runs, whatever runs it ({@code path}: past execute and return run, aliases named by what they stand for), whether an
     * execute modifier moves where it runs, the box it edits blocks in ({@code lo}/{@code hi}, null if it edits none),
     * every coordinate it names, the global setting it changes ({@code global}: null if none) and the box it holds for
     * its request ({@code hold}: null if none), both read from the effect tables. Null as a whole if the
     * command does not parse (vanilla refuses it when it runs).
     */
    public record Shape(List<String> literals, List<String> path, boolean moved, String dim, int[] here, List<int[]> points, int[] lo, int[] hi, String global,
                        int[][] hold) {
        /**
         * Whether the command holds a box known before it runs: its kind holds ({@code "holds"} in the effect tables:
         * blocks and explosions, a mod's command by its own table) and no execute modifier moves it first.
         */
        public boolean boxKnown() {
            return hold != null && !moved;
        }

        public int[] holdLo() {
            return hold[0];
        }

        public int[] holdHi() {
            return hold[1];
        }
    }

    /**
     * A parsed command's shape, from where its source stands; {@code table} decides what it holds and whether it is a shared
     * setting (an empty table: neither).
     */
    public static Shape shape(ParseResults<CommandSourceStack> parsed, EffectTable table) {
        if (!parsed.getExceptions().isEmpty() || parsed.getReader().canRead()) return null;
        CommandSourceStack source = parsed.getContext().getSource();
        int[] here = block(source.getPosition());
        List<String> literals = new ArrayList<>();
        List<int[]> points = new ArrayList<>();
        // The command that finally runs (after execute … run) and the text of each of its nodes: a setting command names
        // the value it sets.
        List<String> path = new ArrayList<>();
        List<String> runText = new ArrayList<>();
        boolean moved = false;
        for (CommandWalk.Part p : CommandWalk.parts(parsed)) {
            if (p.literal()) literals.add(p.name());
            else if (p.value() instanceof Coordinates co) points.add(block(co.getPosition(source)));
            if (p.restarts()) {
                path.clear();
                runText.clear();
                continue;
            }
            runText.add(p.text());
            if (!p.literal()) continue;
            path.add(p.name());
            moved |= p.inExecute() && MOVES.contains(p.name());
        }
        int[] lo = null, hi = null;
        // item fill is no fill: it edits a block only where it names one, as item's other words do.
        boolean item = !path.isEmpty() && path.get(0).equals("item");
        boolean edits = literals.stream().anyMatch(l -> EDITS.contains(l) && !(item && l.equals("fill")))
                || literals.contains("block") && literals.stream().anyMatch(WRITES::contains);
        if (edits) {
            List<int[]> box = points.isEmpty() ? List.of(here) : points;
            lo = box.get(0).clone();
            hi = box.get(0).clone();
            for (int[] p : box) grow(lo, hi, p);
            if (literals.contains("clone") && points.size() >= 3) {
                int[] a = points.get(0), b = points.get(1), d = points.get(2);
                grow(lo, hi, new int[]{d[0] + Math.abs(b[0] - a[0]), d[1] + Math.abs(b[1] - a[1]), d[2] + Math.abs(b[2] - a[2])});
            }
            if (literals.contains("place")) {
                for (int i = 0; i < 3; i++) {
                    lo[i] -= PLACE_REACH;
                    hi[i] += PLACE_REACH;
                }
            }
        }
        var conflicts = table.conflicts(path);
        // A shared setting (the global lane): a command of a lane kind that names a value beyond the
        // setting's own nodes (gamerule <rule> alone, difficulty alone are queries; queries the tables call read). The
        // setting is named by the text of those nodes, as typed: a rule is a literal on 1.21.1, an argument on 26.x.
        int depth = conflicts.laneDepth();
        String global = depth > 0 && runText.size() > depth ? String.join(" ", runText.subList(0, depth)) : null;
        int[][] hold = null;
        if (conflicts.holds()) {
            // What it writes (fill/clone/place extents), else the hull of the coordinates it names, else where it runs;
            // widened by its table's reach (a mod's strike).
            List<int[]> box = lo != null ? List.of(lo, hi) : points.isEmpty() ? List.of(here) : points;
            int[] hl = box.get(0).clone(), hh = box.get(0).clone();
            for (int[] p : box) grow(hl, hh, p);
            for (int i = 0; i < 3; i++) {
                hl[i] -= conflicts.reach();
                hh[i] += conflicts.reach();
            }
            hold = new int[][]{hl, hh};
        }
        return new Shape(List.copyOf(literals), List.copyOf(path), moved, Dims.id(source.getLevel()), here, points, lo, hi, global, hold);
    }

    /** Check one line ({@link CommandWalk#parse}). One that does not parse passes: vanilla refuses it when it runs. */
    public static void check(ParseResults<CommandSourceStack> parsed, Check check) throws RpcException {
        CommandSourceStack source = parsed.getContext().getSource();
        String dim = Dims.id(source.getLevel());
        int[] here = block(source.getPosition());
        check.zone(Node.COMMAND, dim, here, here);
        Shape shape = shape(parsed, EffectTable.EMPTY);
        if (shape == null) return;
        boolean first = true, cloning = false;
        for (CommandWalk.Part p : CommandWalk.parts(parsed)) {
            if (!p.literal()) {
                first |= p.restarts();
                continue;
            }
            String lit = p.name();
            if (p.inExecute() && MOVES.contains(lit)) {
                throw new RpcException(403, "policy", "Not run: execute " + lit + " moves where the command runs, and zones "
                        + "or claims protect places on this server; run it without execute " + lit);
            }
            // The command itself, or execute's condition (execute if function).
            if ((first || p.inExecute()) && UNSEEN.contains(lit)) {
                throw new RpcException(403, "policy", "Not run: " + lit + " runs commands that cannot be checked first, and zones or"
                        + " claims protect places on this server");
            }
            // clone from/to another dimension writes where this check does not look.
            if (lit.equals("clone")) cloning = true;
            else if (cloning && (lit.equals("from") || lit.equals("to"))) {
                throw new RpcException(403, "policy", "Not run: clone across dimensions, while zones or claims protect places on this server");
            }
            first = p.restarts();
        }
        for (int[] p : shape.points()) check.zone(Node.COMMAND, dim, p, p);
        if (shape.lo() != null) check.zone(Node.BUILD, dim, shape.lo(), shape.hi());
    }

    private static int[] block(Vec3 at) {
        return new int[]{(int) Math.floor(at.x), (int) Math.floor(at.y), (int) Math.floor(at.z)};
    }

    private static void grow(int[] lo, int[] hi, int[] p) {
        for (int i = 0; i < 3; i++) {
            lo[i] = Math.min(lo[i], p[i]);
            hi[i] = Math.max(hi[i], p[i]);
        }
    }

    /** Function lines that cannot be checked before they run: macro lines and continued lines. Null if fine. */
    public static String unchecked(String line) {
        String t = line.strip();
        if (FunctionLines.macro(t)) return "a macro line ($...) cannot be checked against zones or claims before it runs";
        if (t.endsWith("\\")) return "a continued line (\\) cannot be checked against zones or claims line by line";
        return null;
    }
}
