package ua.zentix.almighty.policy;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedArgument;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.List;

/**
 * One command as vanilla parses it, walked part by part with the sources each part runs with (feedback F2/F4): an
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
            String na = ua.zentix.almighty.policy.effect.EffectTable.Entry.argument(box.get(0), args.keySet()),
                    nb = ua.zentix.almighty.policy.effect.EffectTable.Entry.argument(box.get(1), args.keySet());
            ParsedArgument<CommandSourceStack, ?> a = na == null ? null : args.get(na), b = nb == null ? null : args.get(nb);
            if (a == null || b == null || !(a.getResult() instanceof Coordinates ca) || !(b.getResult() instanceof Coordinates cb)) return 0;
            double total = 0;
            for (CommandSourceStack src : sources) {
                net.minecraft.core.BlockPos p = ca.getBlockPos(src), q = cb.getBlockPos(src);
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
     * Walk {@code command} (with or without {@code /}) parsed with {@code source}; null when it is not a whole command
     * (vanilla refuses it when it runs). An execute that would fork past {@link #MAX_FORKS} is refused.
     */
    public static Walked walk(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command, Visitor v)
            throws RpcException {
        return walkParsed(dispatcher, source, command, v);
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

    private static Walked walkParsed(CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command, Visitor v)
            throws RpcException {
        String text = unslash(command);
        ParseResults<CommandSourceStack> parsed = dispatcher.parse(text, source);
        if (!complete(parsed)) return null;
        Literals lits = new Literals();
        List<CommandSourceStack> sources = List.of(source);
        CommandContextBuilder<CommandSourceStack> last = null;
        for (CommandContextBuilder<CommandSourceStack> c = parsed.getContext(); c != null; c = c.getChild()) {
            last = c;
            for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
                if (n.getNode() instanceof LiteralCommandNode<CommandSourceStack> l) {
                    String lit = lits.add(dispatcher, l);
                    v.literal(lit, new Step(lits.inExecute, List.copyOf(lits.list), sources));
                    continue;
                }
                ParsedArgument<CommandSourceStack, ?> a = c.getArguments().get(n.getNode().getName());
                if (a == null) continue;
                Step step = new Step(lits.inExecute, List.copyOf(lits.list), sources);
                v.argument(n.getNode().getName(), a.getResult(), n.getRange(), step);
                if (lits.inExecute) sources = fork(sources, step, a.getResult());
            }
        }
        return new Walked(text, parsed, List.copyOf(lits.list), lits.start, last, sources);
    }

    /** The sources after one execute argument: a fork per matched entity, or each source moved. */
    private static List<CommandSourceStack> fork(List<CommandSourceStack> sources, Step step, Object value) throws RpcException {
        String last = step.last(), before = step.beforeLast();
        if (value instanceof EntitySelector s && last != null && (last.equals("as") || last.equals("at") || last.equals("entity"))) {
            List<CommandSourceStack> out = new ArrayList<>();
            for (CommandSourceStack src : sources) {
                List<? extends Entity> found;
                try {
                    found = s.findEntities(src);
                } catch (CommandSyntaxException e) {
                    found = List.of();
                }
                for (Entity e : found) {
                    if (out.size() >= MAX_FORKS) {
                        throw RpcException.hard("This execute would run its command more than " + MAX_FORKS
                                + " times; below the owner, narrow the selector");
                    }
                    CommandSourceStack next;
                    if (last.equals("as") && "execute".equals(before)) next = src.withEntity(e);
                    else if (last.equals("at")) {
                        next = src.withPosition(e.position()).withRotation(e.getRotationVector());
                        if (e.level() instanceof ServerLevel level) next = next.withLevel(level);
                    } else if (last.equals("as") && "positioned".equals(before)) next = src.withPosition(e.position());
                    else next = src;
                    out.add(next);
                }
            }
            return List.copyOf(out);
        }
        if (value instanceof Coordinates co && "positioned".equals(last)) {
            List<CommandSourceStack> out = new ArrayList<>(sources.size());
            for (CommandSourceStack src : sources) out.add(src.withPosition(co.getPosition(src)));
            return out;
        }
        return sources;
    }

    /** The parse source at level 4 (parse only: a limit holds whatever level the command later runs at). */
    public static CommandSourceStack full(CommandSourceStack source) {
        return Mc.withLevel(source, 4);
    }
}
