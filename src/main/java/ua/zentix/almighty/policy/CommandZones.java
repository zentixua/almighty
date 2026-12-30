package ua.zentix.almighty.policy;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedArgument;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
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
     * The command's shape; {@code table} decides what it holds and whether it is a shared setting (an empty table: neither).
     */
    public static Shape shape(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command,
                              EffectTable table) {
        return shape(dispatcher, dispatcher.parse(CommandWalk.unslash(command), source), table);
    }

    /** As above of a line already parsed, from where its source stands. */
    public static Shape shape(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed,
                              EffectTable table) {
        CommandSourceStack source = parsed.getContext().getSource();
        String text = parsed.getReader().getString();
        Vec3 at = source.getPosition();
        int[] here = {(int) Math.floor(at.x), (int) Math.floor(at.y), (int) Math.floor(at.z)};
        if (!parsed.getExceptions().isEmpty() || parsed.getReader().canRead()) return null;
        List<String> literals = new ArrayList<>();
        List<int[]> points = new ArrayList<>();
        // The command that finally runs (after execute … run), aliases named by what they redirect to, as the effect
        // reader names it (CommandWalk), and how many nodes it has: a setting command names the value it sets.
        List<String> path = new ArrayList<>();
        List<String> runText = new ArrayList<>();
        boolean inExecute = false, moved = false;
        for (CommandContextBuilder<CommandSourceStack> c = parsed.getContext(); c != null; c = c.getChild()) {
            for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
                runText.add(n.getRange().get(text));
                if (!(n.getNode() instanceof LiteralCommandNode<CommandSourceStack> l)) continue;
                String lit = l.getLiteral();
                if (lit.equals("execute")) inExecute = true;
                else if (lit.equals("run")) inExecute = false;
                else if (inExecute && MOVES.contains(lit)) moved = true;
                literals.add(lit);
                if (l.getRedirect() == dispatcher.getRoot()) {
                    path.clear();
                    runText.clear();
                } else {
                    path.add(l.getRedirect() instanceof LiteralCommandNode<CommandSourceStack> to && !inExecute ? to.getLiteral() : lit);
                }
            }
            for (ParsedArgument<CommandSourceStack, ?> a : c.getArguments().values()) {
                if (a.getResult() instanceof Coordinates co) {
                    Vec3 p = co.getPosition(source);
                    points.add(new int[]{(int) Math.floor(p.x), (int) Math.floor(p.y), (int) Math.floor(p.z)});
                }
            }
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
        // A shared setting (the global lane, VISION V22): a command of a lane kind that names a value beyond the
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
    public static void check(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed, Check check)
            throws RpcException {
        CommandSourceStack source = parsed.getContext().getSource();
        Shape shape = shape(dispatcher, parsed, EffectTable.EMPTY);
        String dim = Dims.id(source.getLevel());
        Vec3 at = source.getPosition();
        int[] here = {(int) Math.floor(at.x), (int) Math.floor(at.y), (int) Math.floor(at.z)};
        check.zone(Node.COMMAND, dim, here, here);
        if (shape == null) return;
        List<String> literals = new ArrayList<>();
        boolean inExecute = false, cloning = false;
        for (String lit : shape.literals()) {
            if (lit.equals("execute")) inExecute = true;
            else if (lit.equals("run")) inExecute = false;
            else if (inExecute && MOVES.contains(lit)) {
                throw new RpcException(403, "policy", "Not run: execute " + lit + " moves where the command runs, and zones "
                        + "or claims protect places on this server; run it without execute " + lit);
            }
            if (literals.isEmpty() && UNSEEN.contains(lit)) {
                throw new RpcException(403, "policy", "Not run: " + lit + " runs commands that cannot be checked first, and zones or"
                        + " claims protect places on this server");
            }
            // clone from/to another dimension writes where this check does not look.
            if (lit.equals("clone")) cloning = true;
            else if (cloning && (lit.equals("from") || lit.equals("to"))) {
                throw new RpcException(403, "policy", "Not run: clone across dimensions, while zones or claims protect places on this server");
            }
            if (!literals.isEmpty() && UNSEEN.contains(lit) && literals.get(literals.size() - 1).equals("run")) {
                throw new RpcException(403, "policy", "Not run: " + lit + " runs commands that cannot be checked first, and zones or"
                        + " claims protect places on this server");
            }
            literals.add(lit);
        }
        for (int[] p : shape.points()) check.zone(Node.COMMAND, dim, p, p);
        if (shape.lo() != null) check.zone(Node.BUILD, dim, shape.lo(), shape.hi());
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
