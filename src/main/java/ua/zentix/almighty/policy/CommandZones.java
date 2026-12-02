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
import ua.zentix.almighty.world.Dims;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Zones for commands (plan 4.7): a command below owner is checked where it runs and at every coordinate it names,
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
    /**
     * Commands whose box holds blocks for a request (VISION V22, {@code world/Holds}): what writes block states. Not
     * summon or loot (entities and items), nor fillbiome (biomes, which the journal does not record).
     */
    static final Set<String> BLOCK_EDITS = Set.of("fill", "setblock", "clone", "place");
    /** Commands that run other commands unseen (a datapack function's lines): refused while places are protected. */
    static final Set<String> UNSEEN = Set.of("function", "schedule");
    static final Set<String> WRITES = Set.of("modify", "merge", "remove", "replace", "insert", "store");
    /** How far {@code place} may reach from its position (jigsaw structures spread up to 128 blocks). */
    static final int PLACE_REACH = 128;

    /**
     * One command as vanilla's dispatcher parses it with its source: the literal path (execute's included), whether an
     * execute modifier moves where it runs, the box it edits blocks in ({@code lo}/{@code hi}, null if it edits none),
     * every coordinate it names, and the global setting it changes ({@link #global}: null if none). Null as a whole if
     * the command does not parse (vanilla refuses it when it runs).
     */
    public record Shape(List<String> literals, boolean moved, String dim, int[] here, List<int[]> points, int[] lo, int[] hi, String global,
                        String lane, boolean holdable) {
        /**
         * Whether the command holds a box known before it runs: its kind is one the effect tables name in {@code holds}
         * (E8.6, ADR-12; without a table, the vanilla commands that write blocks, {@link #BLOCK_EDITS}), and no execute
         * modifier moves it first. The box holds for its request.
         */
        public boolean boxKnown() {
            return lo != null && !moved && holdable;
        }
    }

    /** As {@link #shape(CommandDispatcher, CommandSourceStack, String, EffectTable)} without the effect tables. */
    public static Shape shape(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command) {
        return shape(dispatcher, source, command, null);
    }

    /**
     * {@code table} (null: vanilla's own command lists) decides, from the kind of the command that runs (what
     * {@code execute … run} runs), whether it holds the places it names and whether it is a shared setting in the
     * global lane ({@link Shape#lane}): E8.6, ADR-12, so a mod's or datapack's commands join by their table entries.
     */
    public static Shape shape(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command,
                              ua.zentix.almighty.policy.effect.EffectTable table) {
        String text = command.startsWith("/") ? command.substring(1) : command;
        Vec3 at = source.getPosition();
        int[] here = {(int) Math.floor(at.x), (int) Math.floor(at.y), (int) Math.floor(at.z)};
        ParseResults<CommandSourceStack> parsed = dispatcher.parse(text, source);
        if (!parsed.getExceptions().isEmpty() || parsed.getReader().canRead()) return null;
        List<String> literals = new ArrayList<>();
        List<int[]> points = new ArrayList<>();
        boolean inExecute = false, moved = false;
        CommandContextBuilder<CommandSourceStack> last = parsed.getContext();
        for (CommandContextBuilder<CommandSourceStack> c = parsed.getContext(); c != null; c = c.getChild()) {
            last = c;
            for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
                if (!(n.getNode() instanceof LiteralCommandNode<CommandSourceStack> l)) continue;
                String lit = l.getLiteral();
                if (lit.equals("execute")) inExecute = true;
                else if (lit.equals("run")) inExecute = false;
                else if (inExecute && MOVES.contains(lit)) moved = true;
                literals.add(lit);
            }
            for (ParsedArgument<CommandSourceStack, ?> a : c.getArguments().values()) {
                if (a.getResult() instanceof Coordinates co) {
                    Vec3 p = co.getPosition(source);
                    points.add(new int[]{(int) Math.floor(p.x), (int) Math.floor(p.y), (int) Math.floor(p.z)});
                }
            }
        }
        int run = literals.lastIndexOf("run");
        List<String> runs = literals.subList(run >= 0 ? run + 1 : 0, literals.size());
        var match = table == null || runs.isEmpty() ? null
                : table.lookup(runs.stream().map(x -> x.toLowerCase(java.util.Locale.ROOT)).toList());
        String kind = match == null ? null : match.entry().kind(ua.zentix.almighty.policy.effect.EffectTable.Target.NONE);
        boolean holdable = table != null ? table.holds(kind) : runs.stream().anyMatch(BLOCK_EDITS::contains);
        int[] lo = null, hi = null;
        boolean edits = literals.stream().anyMatch(EDITS::contains)
                || literals.contains("block") && literals.stream().anyMatch(WRITES::contains)
                || holdable && !points.isEmpty();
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
        String global = global(last, text);
        // The lane: vanilla's shared settings by their own key (what the journal restores, E3.2; a query is none); any
        // other command whose table entry says global, by the entry's path.
        String root = runs.isEmpty() ? null : runs.get(0);
        String lane = root != null && GLOBAL.contains(root) ? global : match != null && match.entry().global() ? match.prefix() : null;
        return new Shape(List.copyOf(literals), moved, Dims.id(source.getLevel()), here, points, lo, hi, global, lane, holdable);
    }

    /** Settings the whole server shares, by the command that sets them (the global lane, VISION V22). */
    static final Set<String> GLOBAL = Set.of("time", "weather", "gamerule", "difficulty", "worldborder");

    /**
     * The global setting the command (its last context: what {@code execute … run} runs) changes, or null: {@code time}
     * (set, add), {@code weather}, {@code gamerule <rule>} (with a value), {@code difficulty} (with a value),
     * {@code worldborder} (anything but get). Queries change nothing.
     */
    static String global(CommandContextBuilder<CommandSourceStack> c, String text) {
        List<ParsedCommandNode<CommandSourceStack>> nodes = c.getNodes();
        if (nodes.isEmpty() || !(nodes.get(0).getNode() instanceof LiteralCommandNode<CommandSourceStack> root)) return null;
        String name = root.getLiteral();
        if (!GLOBAL.contains(name)) return null;
        String second = nodes.size() > 1 ? nodes.get(1).getRange().get(text) : null;
        return switch (name) {
            case "time" -> "set".equals(second) || "add".equals(second) ? "time" : null;
            case "weather" -> "weather";
            case "gamerule" -> nodes.size() > 2 ? "gamerule " + second : null;
            case "difficulty" -> nodes.size() > 1 ? "difficulty" : null;
            case "worldborder" -> second == null || second.equals("get") ? null : "worldborder";
            default -> null;
        };
    }

    /** Check one command (with or without {@code /}). Unparseable commands pass: vanilla refuses them when they run. */
    public static void check(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command, Check check)
            throws RpcException {
        Shape shape = shape(dispatcher, source, command);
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
        if (t.startsWith("$")) return "a macro line ($...) cannot be checked against zones or claims before it runs";
        if (t.endsWith("\\")) return "a continued line (\\) cannot be checked against zones or claims line by line";
        return null;
    }
}
