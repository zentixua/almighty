package ua.zentix.almighty.platform;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import net.minecraft.commands.CommandResultCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.execution.CommandQueueEntry;
import net.minecraft.commands.execution.Frame;
import net.minecraft.commands.execution.tasks.CallFunction;
import net.minecraft.commands.functions.CommandFunction;
import net.minecraft.commands.functions.InstantiatedFunction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.util.List;
import java.util.function.Predicate;

/**
 * The server's command tree across game versions: registering our commands, reading a command's parse, running one.
 * <p>
 * Up to 26.3 the server's Brigadier dispatcher is public, parses with the command source and takes any requirement,
 * argument type and suggestion. From 26.4 vanilla converts the registered tree into two of its own ({@code ParseBox},
 * {@code SuggestionBox}): they parse with a {@code ParseContext} (permissions and registries, no source), refuse to
 * start with a requirement that is not a permission check, an argument type that is not serializable or a plain
 * suggestion provider, and keep the dispatcher to themselves. So on 26.4:
 * <ul>
 * <li>a requirement of ours that asks <b>who typed</b> the command ({@link #asks}) runs when the command does, for every
 * such node on its path; the parse checks only its permission level, which alone never lets the command through;</li>
 * <li>such a command never runs inside a function: up to 26.3 a function with one does not load at the default
 * function level (its lines are parsed for no one), and on 26.4 it does, so its line is refused;</li>
 * <li>what reads a parse ({@code policy/CommandWalk}, the effect tables, the deny list) needs one that carries its
 * source, so {@link #of} converts vanilla's parse tree back into a dispatcher of command sources.</li>
 * </ul>
 */
public final class CommandTree {
    private CommandTree() {}

    /** A requirement of permission level {@code level} alone. */
    public static Predicate<CommandSourceStack> level(int level) {
        //? if >=26.4 {
        /*return check(level);
        *///?} else {
        return s -> Mc.has(s, level);
        //?}
    }

    /**
     * A requirement that asks who typed the command. {@code level}: the permission level {@code who} itself never
     * passes below (0: none), so that from 26.4, where the parse knows only permissions, players under it do not see
     * the command. {@code who} decides on every version and checks the level too where it needs one.
     */
    public static Predicate<CommandSourceStack> asks(int level, Predicate<CommandSourceStack> who) {
        //? if >=26.4 {
        /*var check = check(level);
        WHO.put(check, who);
        return check;
        *///?} else {
        return who;
        //?}
    }

    /**
     * An argument node of one of our commands. Brigadier's own builder, which {@code Commands.argument} is up to 26.3:
     * from 26.4 Fabric API refuses a Brigadier type there, and {@link #register} gives it its serializable twin.
     */
    public static <T> com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, T> argument(String name, ArgumentType<T> type) {
        return com.mojang.brigadier.builder.RequiredArgumentBuilder.argument(name, type);
    }

    /** Registers one of our commands (its nodes' requirements: {@link #level}, {@link #asks} or none). */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, LiteralArgumentBuilder<CommandSourceStack> root) {
        //? if >=26.4 {
        /*dispatcher.getRoot().addChild(converted(root.build(), List.of()));
        *///?} else {
        dispatcher.register(root);
        //?}
    }

    /**
     * The server's tree, to parse a command with its source and read the parse. From 26.4 it is a copy for reading: a
     * node registered on it is not a command of the server, and {@link #run} is what executes.
     */
    public static CommandDispatcher<CommandSourceStack> of(MinecraftServer server) {
        //? if >=26.4 {
        /*Commands commands = server.getCommands();
        Read r = read;
        // A reload replaces the server's Commands, and with it the tree.
        if (r == null || r.of().get() != commands) {
            CommandDispatcher<net.minecraft.commands.ParseContext> vanilla = ((ua.zentix.almighty.mixin.CommandBoxAccess) commands.parseBox()).almighty$dispatcher();
            read = r = new Read(new java.lang.ref.WeakReference<>(commands), new Reader().convert(vanilla));
        }
        return r.tree();
        *///?} else {
        return server.getCommands().getDispatcher();
        //?}
    }

    /** Runs {@code command} (without its slash), whose parse on {@link #of} is {@code parsed}, as {@code source}. */
    public static void run(MinecraftServer server, CommandSourceStack source, com.mojang.brigadier.ParseResults<CommandSourceStack> parsed, String command) {
        run(server, source, parsed, command, null);
    }

    /**
     * As {@link #run(MinecraftServer, CommandSourceStack, com.mojang.brigadier.ParseResults, String)}, with the command the
     * line ends in replaced by what {@code last} gives for it (null: as parsed): vanilla runs everything before it.
     */
    public static void run(MinecraftServer server, CommandSourceStack source, com.mojang.brigadier.ParseResults<CommandSourceStack> parsed, String command,
                           java.util.function.UnaryOperator<com.mojang.brigadier.Command<CommandSourceStack>> last) {
        //? if >=26.4 {
        /*var box = server.getCommands().parseBox().parse(command, net.minecraft.commands.ParseContext.of(source));
        if (last != null) replaceLast(((ua.zentix.almighty.mixin.ParseResultAccess) box).almighty$parse(), last);
        Commands.performCommand(source, box, command);
        *///?} else {
        if (last != null) replaceLast(parsed, last);
        server.getCommands().performCommand(parsed, command);
        //?}
    }

    /** On 26.4 the parse is typed by its {@code ParseContext} while its commands are the registered ones (class comment). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void replaceLast(com.mojang.brigadier.ParseResults<?> parsed,
                                    java.util.function.UnaryOperator<com.mojang.brigadier.Command<CommandSourceStack>> last) {
        com.mojang.brigadier.context.CommandContextBuilder end = parsed.getContext().getLastChild();
        end.withCommand(last.apply(end.getCommand()));
    }

    /** A function of {@code lines} parsed as {@code source}, its macro lines filled from {@code macro}. */
    public static InstantiatedFunction<CommandSourceStack> function(MinecraftServer server, CommandSourceStack source, ResourceLocation id,
                                                                    List<String> lines, CompoundTag macro)
            throws net.minecraft.commands.FunctionInstantiationException {
        //? if >=26.4 {
        /*CommandFunction<CommandSourceStack> function = CommandFunction.fromLines(id, name -> line ->
                server.getCommands().parseBox().parse(line, net.minecraft.commands.ParseContext.of(source)).unpack(), lines);
        return function.instantiate(macro);
        *///?} else {
        CommandFunction<CommandSourceStack> function = CommandFunction.fromLines(id, of(server), source, lines);
        return function.instantiate(macro, of(server));
        //?}
    }

    /**
     * Runs {@code command} as the one line of a function: what {@code return} says there goes to {@code returned}, which
     * hears nothing where no {@code return} was reached. Only a function's frame tells them apart (a command typed on its
     * own returns to nobody). The line must parse.
     */
    public static void line(MinecraftServer server, CommandSourceStack source, ResourceLocation id, String command, CommandResultCallback returned)
            throws net.minecraft.commands.FunctionInstantiationException {
        InstantiatedFunction<CommandSourceStack> line = function(server, source, id, List.of(command), null);
        Commands.executeCommandInContext(source, context -> context.queueNext(new CommandQueueEntry<>(
                new Frame(0, CommandResultCallback.EMPTY, context.frameControlForDepth(0)), new CallFunction<>(line, returned, false).bind(source))));
    }

    /** Whether {@code source} may run this node of {@link #of}: its requirement and, from 26.4, who typed it. */
    public static boolean mayUse(com.mojang.brigadier.tree.CommandNode<CommandSourceStack> node, CommandSourceStack source) {
        //? if >=26.4 {
        /*Predicate<CommandSourceStack> who = WHO.get(node.getRequirement());
        if (who != null && !who.test(source)) return false;
        *///?}
        return node.canUse(source);
    }

    /** An argument node's vanilla type ({@code DimensionArgument}, …), whatever Brigadier type carries it. */
    public static Object type(ArgumentCommandNode<CommandSourceStack, ?> node) {
        ArgumentType<?> type = node.getType();
        //? if >=26.4 {
        /*if (type instanceof net.minecraft.commands.arguments.SerializableArgument.BrigadierWrapper<?> w) return w.argument();
        *///?}
        return type;
    }

    /** Whether an argument node takes {@code true} or {@code false}. */
    public static boolean isBoolean(ArgumentCommandNode<CommandSourceStack, ?> node) {
        Object type = type(node);
        //? if >=26.4 {
        /*if (type instanceof net.minecraft.commands.arguments.BooleanArgument) return true;
        *///?}
        return type instanceof BoolArgumentType;
    }

    /** Whether an argument node takes any text: Brigadier's word, string or the rest of the line, or vanilla's message. */
    public static boolean isText(ArgumentCommandNode<CommandSourceStack, ?> node) {
        Object type = type(node);
        //? if >=26.4 {
        /*if (type instanceof net.minecraft.commands.arguments.StringArgument) return true;
        *///?}
        return type instanceof com.mojang.brigadier.arguments.StringArgumentType || type instanceof net.minecraft.commands.arguments.MessageArgument;
    }

    //? if >=26.4 {
    /*// Vanilla keeps the very check object of a node through its conversions, so what it asks beside the level is found by
    // identity (weak keys compare so).
    private static final java.util.Map<Predicate<?>, Predicate<CommandSourceStack>> WHO = new com.google.common.collect.MapMaker().weakKeys().makeMap();

    // The requirement of a node built without one: Brigadier's own always-true (vanilla recognizes it the same way).
    private static final Predicate<CommandSourceStack> NONE = Commands.literal("none").getRequirement();

    private record Read(java.lang.ref.WeakReference<Commands> of, CommandDispatcher<CommandSourceStack> tree) {}

    private static volatile Read read;

    private static net.minecraft.server.permissions.PermissionProviderCheck<CommandSourceStack> check(int level) {
        return new net.minecraft.server.permissions.PermissionProviderCheck<>(level <= 0
                ? net.minecraft.server.permissions.PermissionCheck.AlwaysPass.INSTANCE
                : new net.minecraft.server.permissions.PermissionCheck.Require(new net.minecraft.server.permissions.Permission.HasCommandLevel(
                        net.minecraft.server.permissions.PermissionLevel.byId(level))));
    }

    // One of our commands behind the questions of its path (who typed it): asked of the source it runs with. Never in a
    // function: nobody typed its lines.
    private record Guarded(com.mojang.brigadier.Command<CommandSourceStack> command, List<Predicate<CommandSourceStack>> who)
            implements net.minecraft.commands.execution.CustomCommandExecutor.CommandAdapter<CommandSourceStack> {
        @Override
        public int run(com.mojang.brigadier.context.CommandContext<CommandSourceStack> context) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
            if (!allowed(who, context.getSource())) throw unknown();
            return command.run(context);
        }

        @Override
        public void run(CommandSourceStack source, com.mojang.brigadier.context.ContextChain<CommandSourceStack> step,
                        net.minecraft.commands.execution.ChainModifiers modifiers,
                        net.minecraft.commands.execution.ExecutionControl<CommandSourceStack> control) {
            CommandSourceStack from = !modifiers.isReturn() ? source : source.withCallback(
                    net.minecraft.commands.CommandResultCallback.chain(source.callback(), control.currentFrame().returnValueConsumer()));
            // Depth 0 is the command as it was typed; a function's lines are deeper, whoever called it.
            if (control.currentFrame().depth() > 0) {
                from.handleError(unknown(), modifiers.isForked(), control.tracer());
                from.callback().onFailure();
                return;
            }
            var context = step.getTopContext();
            control.queueNext(new net.minecraft.commands.execution.tasks.ExecuteCommand<CommandSourceStack>(context.getInput(), modifiers, context).bind(from));
        }
    }

    private static boolean allowed(List<Predicate<CommandSourceStack>> who, CommandSourceStack source) {
        for (var w : who) if (!w.test(source)) return false;
        return true;
    }

    // What vanilla answers to a command its source may not see.
    private static com.mojang.brigadier.exceptions.CommandSyntaxException unknown() {
        return com.mojang.brigadier.exceptions.CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().create();
    }

    // Our node as 26.4 takes it: serializable arguments, server-only suggestions (for whom the command would run only),
    // and its command behind every who-question from the root down to it.
    private static com.mojang.brigadier.tree.CommandNode<CommandSourceStack> converted(com.mojang.brigadier.tree.CommandNode<CommandSourceStack> node,
            List<Predicate<CommandSourceStack>> above) {
        Predicate<CommandSourceStack> requirement = node.getRequirement();
        if (requirement != NONE && !(requirement instanceof net.minecraft.server.permissions.PermissionProviderCheck<?>)) {
            throw new IllegalArgumentException("/" + node.getName() + ": a requirement that is neither CommandTree.level nor asks");
        }
        if (node.getRedirect() != null) throw new IllegalArgumentException("/" + node.getName() + ": a redirect");
        List<Predicate<CommandSourceStack>> asked = new java.util.ArrayList<>(above);
        if (WHO.get(requirement) instanceof Predicate<CommandSourceStack> w) asked.add(w);
        List<Predicate<CommandSourceStack>> who = List.copyOf(asked);
        com.mojang.brigadier.builder.ArgumentBuilder<CommandSourceStack, ?> out;
        if (node instanceof ArgumentCommandNode<CommandSourceStack, ?> a) {
            var argument = Commands.argument(a.getName(), serializable(a.getType()));
            var ours = a.getCustomSuggestions();
            if (ours != null) argument.suggests(net.minecraft.commands.suggestions.SuggestionProviders.serverOnly((server, context, builder) -> {
                if (!(context.getSource().entity() instanceof net.minecraft.server.level.ServerPlayer p)) return builder.buildFuture();
                CommandSourceStack source = p.createCommandSourceStack();
                return allowed(who, source) ? ours.getSuggestions(asking(context, source), builder) : builder.buildFuture();
            }));
            out = argument;
        } else {
            out = Commands.literal(node.getName());
        }
        out.requires(requirement);
        if (node.getCommand() != null) out.executes(who.isEmpty() ? node.getCommand() : new Guarded(node.getCommand(), who));
        for (var child : node.getChildren()) out.then(converted(child, who));
        return out.build();
    }

    // The suggestion's context with a command source. Only the source is ours to use: the arguments were parsed for another.
    private static com.mojang.brigadier.context.CommandContext<CommandSourceStack> asking(com.mojang.brigadier.context.CommandContext<?> context, CommandSourceStack source) {
        return new com.mojang.brigadier.context.CommandContext<>(source, context.getInput(), java.util.Map.of(), null, null, List.of(), context.getRange(), null, null, false);
    }

    // The Brigadier types our commands use, by their serializable twins.
    private static ArgumentType<?> serializable(ArgumentType<?> type) {
        return switch (type) {
            case net.minecraft.commands.arguments.SerializableArgument.BrigadierWrapper<?> w -> w;
            case com.mojang.brigadier.arguments.StringArgumentType s -> switch (s.getType()) {
                case SINGLE_WORD -> net.minecraft.commands.arguments.StringArgument.word();
                case QUOTABLE_PHRASE -> net.minecraft.commands.arguments.StringArgument.string();
                case GREEDY_PHRASE -> net.minecraft.commands.arguments.StringArgument.greedyString();
            };
            case com.mojang.brigadier.arguments.IntegerArgumentType i -> net.minecraft.commands.arguments.IntegerArgument.integer(i.getMinimum(), i.getMaximum());
            case com.mojang.brigadier.arguments.LongArgumentType l -> net.minecraft.commands.arguments.LongArgument.longArg(l.getMinimum(), l.getMaximum());
            default -> throw new IllegalArgumentException("no serializable form of " + type);
        };
    }

    // A vanilla argument parsed with a command source: vanilla's own takes only the context it would build from it.
    private record WithSource<T>(net.minecraft.commands.arguments.SerializableArgument<T> argument)
            implements net.minecraft.commands.arguments.SerializableArgument.BrigadierWrapper<T> {
        @Override
        public T parse(com.mojang.brigadier.StringReader reader) {
            throw new UnsupportedOperationException("a parse needs its source");
        }

        @Override
        public <S> T parse(com.mojang.brigadier.StringReader reader, S source) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
            return argument.parse(reader, net.minecraft.commands.ParseContext.of((CommandSourceStack) source));
        }
    }

    // Vanilla's parse tree back into one of command sources. Its commands
    // and redirects are the registered ones, which vanilla passed through an unchecked cast.
    private static final class Reader extends net.minecraft.commands.CommandBox.NodeConverter<net.minecraft.commands.ParseContext, CommandSourceStack> {
        @Override
        protected Predicate<CommandSourceStack> convert(Predicate<net.minecraft.commands.ParseContext> requirement) {
            // The level only, as vanilla parses: a line whose last command fails its who-question still runs its execute part
            // there (summon, store), so the policy has to read it whole. The check object stays the same (mayUse).
            return requirement instanceof net.minecraft.server.permissions.PermissionProviderCheck<?> check
                    ? check.cast() : s -> requirement.test(net.minecraft.commands.ParseContext.of(s));
        }

        @SuppressWarnings("unchecked")
        @Override
        protected com.mojang.brigadier.Command<CommandSourceStack> convert(com.mojang.brigadier.Command<net.minecraft.commands.ParseContext> command) {
            return (com.mojang.brigadier.Command<CommandSourceStack>) loosen(command);
        }

        @SuppressWarnings("unchecked")
        @Override
        protected com.mojang.brigadier.RedirectModifier<CommandSourceStack> convert(com.mojang.brigadier.RedirectModifier<net.minecraft.commands.ParseContext> modifier) {
            return (com.mojang.brigadier.RedirectModifier<CommandSourceStack>) loosen(modifier);
        }

        @Override
        protected com.mojang.brigadier.suggestion.SuggestionProvider<CommandSourceStack> convert(
                com.mojang.brigadier.suggestion.SuggestionProvider<net.minecraft.commands.ParseContext> suggestions) {
            return null;
        }

        @Override
        protected ArgumentType<?> convert(ArgumentType<?> type) {
            var argument = net.minecraft.commands.arguments.SerializableArgument.unwrapOrThrow(type);
            return argument instanceof net.minecraft.commands.arguments.SerializableArgument.ContextFree<?> ? type : new WithSource<>(argument);
        }
    }
    *///?}
}
