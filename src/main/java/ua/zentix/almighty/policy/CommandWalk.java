package ua.zentix.almighty.policy;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.RedirectModifier;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedArgument;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.effect.EffectTable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * One command as vanilla parses it, walked part by part with the sources each part runs with: an
 * {@code execute as|at|positioned as|rotated as|facing entity <selector>} forks the rest once per matched entity,
 * resolved from the source of that step (so {@code @s} and {@code distance} mean what they will mean when it runs),
 * {@code positioned <pos>} moves each source. The walk is the one place content limits ({@link ContentLimits}) and the
 * effect reader read a command's arguments; neither matches text. Server thread (selectors are resolved).
 */
public final class CommandWalk {
    /** Vanilla's {@code maxCommandForkCount} default: an execute that forks past it is refused below owner. */
    public static final int MAX_FORKS = 65_536;

    private CommandWalk() {}

    /** One part of the command, in order: a literal or an argument, with the sources it runs with. */
    public interface Visitor {
        default void literal(String literal, Step at) throws RpcException {}

        default void argument(String name, Object value, StringRange range, Step at) throws RpcException {}
    }

    /**
     * Where a part is: inside {@code execute} (before its {@code run}), the literals so far, and the sources this part
     * runs with (one per fork).
     */
    public record Step(boolean inExecute, List<String> literals, List<CommandSourceStack> sources) {
        public String last() {
            return literals.isEmpty() ? null : literals.get(literals.size() - 1);
        }

        public String beforeLast() {
            return literals.size() < 2 ? null : literals.get(literals.size() - 2);
        }
    }

    /** The walk's outcome: the parse, every literal, the final command's arguments and its sources. */
    public record Walked(String text, ParseResults<CommandSourceStack> parsed, List<String> literals, int start,
                         CommandContextBuilder<CommandSourceStack> last, List<CommandSourceStack> sources) {
        /**
         * The root literal of the command that finally runs: after the last literal that redirects to the dispatcher's
         * root ({@code execute … run}, {@code return run}); for a bare execute, {@code execute} itself.
         */
        public String root() {
            return start < literals.size() ? literals.get(start) : null;
        }

        /** The literals of the command that finally runs. */
        public List<String> path() {
            return literals.subList(start, literals.size());
        }

        /**
         * Positions the box between two coordinate arguments covers ({@code box}: their names, an effect-table entry's
         * {@code box}; a destination corner after them is a copy of the same size and not counted), summed over every
         * fork, each corner read with that fork's source; 0 without both.
         */
        public long volume(List<String> box) {
            if (box == null || last == null) return 0;
            var args = last.getArguments();
            String na = EffectTable.Entry.argument(box.get(0), args.keySet()),
                    nb = EffectTable.Entry.argument(box.get(1), args.keySet());
            ParsedArgument<CommandSourceStack, ?> a = na == null ? null : args.get(na), b = nb == null ? null : args.get(nb);
            if (a == null || b == null || !(a.getResult() instanceof Coordinates ca) || !(b.getResult() instanceof Coordinates cb)) return 0;
            double total = 0;
            for (CommandSourceStack src : sources) {
                BlockPos p = ca.getBlockPos(src), q = cb.getBlockPos(src);
                total += (double) (Math.abs(p.getX() - q.getX()) + 1) * (Math.abs(p.getY() - q.getY()) + 1) * (Math.abs(p.getZ() - q.getZ()) + 1);
            }
            return (long) Math.min(total, 1e15);
        }
    }

    /**
     * A command line without its one leading {@code /}, as vanilla reads typed and function lines
     * ({@code Commands.performPrefixedCommand} does the same inline; there is no shared vanilla helper).
     */
    public static String unslash(String command) {
        return command.startsWith("/") ? command.substring(1) : command;
    }

    /** Whether a parse is a whole command that runs (the command sits on the last redirect's context). */
    public static boolean complete(ParseResults<CommandSourceStack> parsed) {
        if (!parsed.getExceptions().isEmpty() || parsed.getReader().canRead()) return false;
        CommandContextBuilder<CommandSourceStack> c = parsed.getContext();
        while (c.getChild() != null) c = c.getChild();
        return c.getCommand() != null;
    }

    /**
     * {@code command} (with or without {@code /}) parsed with {@code source} raised to level 4: what the checks read. A
     * line is parsed once for all of them, and once more by whoever runs it, with the source it runs with.
     */
    public static ParseResults<CommandSourceStack> parse(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command) {
        return dispatcher.parse(unslash(command), full(source));
    }

    /**
     * The lowest permission level at which {@code parsed} ({@link #parse}) parses whole, 0 when it does at none (a typo:
     * it runs and fails as typed). A level at which its source may not use one of the command's nodes is not parsed again.
     */
    public static int level(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed) {
        if (!complete(parsed)) return 0;
        CommandSourceStack source = parsed.getContext().getSource();
        for (int level = 0; level < 4; level++) {
            CommandSourceStack at = Mc.withLevel(source, level);
            if (usable(parsed, at) && complete(dispatcher.parse(parsed.getReader().getString(), at))) return level;
        }
        return 4;
    }

    private static boolean usable(ParseResults<CommandSourceStack> parsed, CommandSourceStack source) {
        for (CommandContextBuilder<CommandSourceStack> c = parsed.getContext(); c != null; c = c.getChild()) {
            for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) if (!n.getNode().canUse(source)) return false;
        }
        return true;
    }

    /** The literals of a parse in order: aliases named by the command they redirect to, and where the command that runs starts. */
    private static final class Literals {
        final List<String> list = new ArrayList<>();
        boolean inExecute;
        int start;

        String add(CommandDispatcher<CommandSourceStack> dispatcher, LiteralCommandNode<CommandSourceStack> l) {
            String lit = l.getLiteral();
            // An alias (tp → teleport, xp → experience, tell → msg) names the command it redirects to.
            if (l.getRedirect() instanceof LiteralCommandNode<CommandSourceStack> to && !inExecute) lit = to.getLiteral();
            boolean restart = l.getRedirect() == dispatcher.getRoot();
            if (lit.equals("execute") && list.size() == start) inExecute = true;
            else if (restart) inExecute = false;
            list.add(lit);
            // A literal that redirects to the root (execute … run, return run) starts the command that runs.
            if (restart) start = list.size();
            return lit;
        }
    }

    /** One part of a parse read without resolving anything ({@link #read}): nothing runs, no selector is matched. */
    public interface Reader {
        /** A literal (aliases named by their target); {@code restarts}: the command that runs begins after it. */
        default void literal(String literal, boolean inExecute, boolean restarts) {}

        /** An argument as vanilla parsed it; {@code range} indexes the parsed text ({@code parsed.getReader().getString()}). */
        default void argument(String name, Object value, StringRange range, boolean inExecute) {}
    }

    /**
     * Read a parse part by part in order, resolving nothing: for checks that hold whoever runs the command and wherever
     * (the deny list, the forgery guard), cheap enough for every GM command at run time.
     */
    public static void read(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed, Reader r) {
        Literals lits = new Literals();
        for (CommandContextBuilder<CommandSourceStack> c = parsed.getContext(); c != null; c = c.getChild()) {
            for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
                if (n.getNode() instanceof LiteralCommandNode<CommandSourceStack> l) {
                    String lit = lits.add(dispatcher, l);
                    r.literal(lit, lits.inExecute, l.getRedirect() == dispatcher.getRoot());
                    continue;
                }
                ParsedArgument<CommandSourceStack, ?> a = c.getArguments().get(n.getNode().getName());
                if (a != null) r.argument(n.getNode().getName(), a.getResult(), n.getRange(), lits.inExecute);
            }
        }
    }

    /**
     * Every literal of a parse in order, {@code execute}'s modifiers included (aliases named by their target), resolving
     * nothing; for an incomplete parse, those vanilla read before it stopped.
     */
    public static List<String> literals(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed) {
        List<String> out = new ArrayList<>();
        read(dispatcher, parsed, new Reader() {
            @Override
            public void literal(String literal, boolean inExecute, boolean restarts) {
                out.add(literal);
            }
        });
        return out;
    }

    /**
     * The roots of the commands a parse runs: its first literal and each one after a redirect to the root ({@code
     * execute … run msg}), aliases named by their target ({@code tell}, {@code w}: {@code msg}).
     */
    public static List<String> roots(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed) {
        List<String> out = new ArrayList<>();
        boolean[] next = {true};
        read(dispatcher, parsed, new Reader() {
            @Override
            public void literal(String literal, boolean inExecute, boolean restarts) {
                if (next[0]) out.add(literal);
                next[0] = restarts;
            }
        });
        return out;
    }

    /**
     * "The same command with the same values", from the parse (#591): its literals and each argument's parsed value
     * (numbers, booleans, names as the game read them; the argument's own text for values without a plain form), so
     * {@code time set 1000} and {@code /minecraft:time  set 1000} are one, and nothing is read as text. Null when vanilla
     * does not parse it whole.
     */
    public static String signature(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed) {
        if (!complete(parsed)) return null;
        String text = parsed.getReader().getString();
        StringBuilder out = new StringBuilder();
        read(dispatcher, parsed, new Reader() {
            @Override
            public void literal(String literal, boolean inExecute, boolean restarts) {
                out.append(literal).append(' ');
            }

            @Override
            public void argument(String name, Object value, StringRange range, boolean inExecute) {
                Object v = value instanceof Number || value instanceof Boolean || value instanceof Enum<?> || value instanceof String
                        ? value : range.get(text);
                out.append(name).append('=').append(v).append(' ');
            }
        });
        return out.toString().strip();
    }

    /**
     * A whole command ({@link #complete}) as it was typed, with the name of each free-text argument in place of its text:
     * {@code login <password>}. Free text ({@link CommandTree#isText}) is a home's name or a kick's
     * reason as well as a password: nothing tells them apart. Everything a typed argument read (a player, a position, an item, a number) stays.
     */
    public static String withoutText(ParseResults<CommandSourceStack> parsed) {
        String text = parsed.getReader().getString();
        StringBuilder out = new StringBuilder();
        int from = 0;
        for (CommandContextBuilder<CommandSourceStack> c = parsed.getContext(); c != null; c = c.getChild()) {
            for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
                if (!(n.getNode() instanceof ArgumentCommandNode<CommandSourceStack, ?> a) || !CommandTree.isText(a)) continue;
                out.append(text, from, n.getRange().getStart()).append('<').append(a.getName()).append('>');
                from = n.getRange().getEnd();
            }
        }
        return out.append(text, from, text.length()).toString();
    }

    /** The literals of the command that finally runs in a parse ({@link Walked#path}), without resolving anything. */
    public static List<String> path(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed) {
        List<String> out = new ArrayList<>();
        read(dispatcher, parsed, new Reader() {
            @Override
            public void literal(String literal, boolean inExecute, boolean restarts) {
                out.add(literal);
                if (restarts) out.clear();
            }
        });
        return out;
    }

    /**
     * Walk {@code parsed} ({@link #parse}), each part shown to every one of {@code visitors} in turn; null when it is not a
     * whole command (vanilla refuses it when it runs). An execute that would fork past {@link #MAX_FORKS} is refused.
     */
    public static Walked walk(CommandDispatcher<CommandSourceStack> dispatcher, ParseResults<CommandSourceStack> parsed, Visitor... visitors)
            throws RpcException {
        if (!complete(parsed)) return null;
        String text = parsed.getReader().getString();
        Literals lits = new Literals();
        List<CommandSourceStack> sources = List.of(parsed.getContext().getSource());
        CommandContextBuilder<CommandSourceStack> last = null;
        boolean standIns = false;
        for (CommandContextBuilder<CommandSourceStack> c = parsed.getContext(); c != null; c = c.getChild()) {
            last = c;
            String sub = null;
            for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
                if (n.getNode() instanceof LiteralCommandNode<CommandSourceStack> l) {
                    String lit = lits.add(dispatcher, l);
                    if (sub == null && lits.inExecute && !lit.equals("execute")) sub = lit;
                    Step step = new Step(lits.inExecute, List.copyOf(lits.list), sources);
                    for (Visitor v : visitors) v.literal(lit, step);
                    continue;
                }
                ParsedArgument<CommandSourceStack, ?> a = c.getArguments().get(n.getNode().getName());
                if (a == null) continue;
                Step step = new Step(lits.inExecute, List.copyOf(lits.list), sources);
                for (Visitor v : visitors) v.argument(n.getNode().getName(), a.getResult(), n.getRange(), step);
            }
            if (sub == null || !lits.inExecute || c.getChild() == null) continue;
            if (sub.equals("summon")) {
                sources = summoned(c, sources);
                standIns = true;
            }
            else if (literalIn(c, "over")) sources = over(c, sources);
            else if (SOURCE_ONLY.contains(sub)) {
                List<CommandSourceStack> next = redirect(c, text, sources);
                // A new mob may come with a rider or a mount its stand-in does not have: what follows is still read.
                if (!standIns || !next.isEmpty() || !sub.equals("on")) sources = next;
            }
        }
        return new Walked(text, parsed, List.copyOf(lits.list), lits.start, last, sources);
    }

    /**
     * Execute subcommands that only move, turn or switch the source (or read an entity's relation): the walk applies
     * vanilla's own redirect modifier for them, so the forks are exactly the sources the command would run with
     * ({@code execute at @s as @a}, {@code positioned ~ ~ ~ as @a}, {@code on attacker}). Conditions ({@code if},
     * {@code unless}) keep the sources (a condition never adds a target; the effect reader reads its selector), and {@code store} or
     * {@code if function} are never applied: they would act.
     */
    private static final Set<String> SOURCE_ONLY = Set.of("as", "at", "positioned", "rotated", "facing", "on",
            "anchored", "align", "in");

    private static boolean literalIn(CommandContextBuilder<CommandSourceStack> c, String literal) {
        for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
            if (n.getNode() instanceof LiteralCommandNode<CommandSourceStack> l && l.getLiteral().equals(literal)) return true;
        }
        return false;
    }

    /** What an argument of {@code c} of this {@code type} was parsed into; null without one. */
    private static <T> T argument(CommandContextBuilder<CommandSourceStack> c, Class<T> type) {
        for (ParsedArgument<CommandSourceStack, ?> a : c.getArguments().values()) if (type.isInstance(a.getResult())) return type.cast(a.getResult());
        return null;
    }

    /**
     * This many forks of an {@code execute summon}, the first and the last, get a stand-in of their own: the reader looks at
     * no more places (claims are asked about the first, a fall about the last). The others share one. Measured, 1.21.1: 4 µs a pig.
     */
    private static final int STAND_INS = 256;

    /**
     * After {@code execute summon <type>} the rest runs as the new mob (#609): each fork's stand-in is one of its type
     * where it would appear, made but never put into the world.
     */
    private static List<CommandSourceStack> summoned(CommandContextBuilder<CommandSourceStack> c, List<CommandSourceStack> sources) {
        if (!(argument(c, Holder.class) instanceof Holder<?> h) || !(h.value() instanceof EntityType<?> type)) return sources;
        List<CommandSourceStack> out = new ArrayList<>(sources.size());
        Entity mob = null;
        for (CommandSourceStack src : sources) {
            if (out.size() < STAND_INS || out.size() >= sources.size() - STAND_INS) {
                //? if >=26.1 {
                /*mob = type.create(src.getLevel(), net.minecraft.world.entity.EntitySpawnReason.COMMAND);
                *///?} else {
                mob = type.create(src.getLevel());
                //?}
                if (mob == null) return sources;
                mob.setPos(src.getPosition());
            }
            out.add(src.withEntity(mob));
        }
        return List.copyOf(out);
    }

    /** {@code positioned over <heightmap>} as vanilla moves each source (#609), read through loaded chunks only: over an unloaded one it stays. */
    private static List<CommandSourceStack> over(CommandContextBuilder<CommandSourceStack> c, List<CommandSourceStack> sources) {
        Heightmap.Types map = argument(c, Heightmap.Types.class);
        if (map == null) return sources;
        return sources.stream().map(src -> {
            Vec3 at = src.getPosition();
            int x = Mth.floor(at.x), z = Mth.floor(at.z);
            LevelChunk chunk = src.getLevel().getChunkSource().getChunkNow(x >> 4, z >> 4);
            return chunk == null ? src : src.withPosition(new Vec3(at.x, chunk.getHeight(map, x, z) + 1, at.z));
        }).toList();
    }

    /** The sources after one execute subcommand, by vanilla's own modifier; past {@link #MAX_FORKS} refused. */
    private static List<CommandSourceStack> redirect(CommandContextBuilder<CommandSourceStack> c, String text, List<CommandSourceStack> sources)
            throws RpcException {
        CommandContext<CommandSourceStack> ctx = c.build(text);
        RedirectModifier<CommandSourceStack> modifier = ctx.getRedirectModifier();
        if (modifier == null) return sources;
        List<CommandSourceStack> out = new ArrayList<>();
        for (CommandSourceStack src : sources) {
            Collection<CommandSourceStack> next;
            try {
                next = modifier.apply(ctx.copyFor(src));
                // as|at @s without an entity (#693: its player is away) runs nothing: what follows is still read, as what
                // it would do, so a check never takes it for nothing.
                if (next.isEmpty() && src.getEntity() == null && c.getArguments().values().stream()
                        .anyMatch(a -> a.getResult() instanceof EntitySelector s && s.isSelfSelector())) next = List.of(src);
            } catch (CommandSyntaxException e) {
                next = List.of(); // vanilla drops a source its subcommand fails for (no entity, an unloaded position)
            }
            if (out.size() + next.size() > MAX_FORKS) {
                throw RpcException.hard("This execute would run its command more than " + MAX_FORKS
                        + " times; below the owner, narrow the selector");
            }
            out.addAll(next);
        }
        return List.copyOf(out);
    }

    /** The parse source at level 4 (parse only: a limit holds whatever level the command later runs at). */
    public static CommandSourceStack full(CommandSourceStack source) {
        return Mc.withLevel(source, 4);
    }
}
