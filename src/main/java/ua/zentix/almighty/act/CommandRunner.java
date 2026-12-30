package ua.zentix.almighty.act;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandResultCallback;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.FunctionInstantiationException;
import net.minecraft.commands.execution.ExecutionContext;
import net.minecraft.commands.functions.InstantiatedFunction;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.DenyList;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.world.Dims;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Commands and functions as the game master: a source with permission level 4, no entity, at world spawn
 * (or {@code dimension}/{@code pos}); command output is collected and returned, never sent to operators' chat.
 * Each command is logged at INFO. A function is {@code .mcfunction} lines without a file or {@code /reload}:
 * vanilla parsing ({@code CommandFunction.fromLines}) and the same execution order as {@code /function};
 * {@code $(...)} macros use the {@code args} parameter.
 */
public final class CommandRunner {
    private static final Logger LOG = LogUtils.getLogger();
    /**
     * Ongoing command execution on this thread ({@code Commands.CURRENT_EXECUTION_CONTEXT}): a command submitted
     * inside it (a rule on an event triggered by a command or function) would only enter its queue, without a result
     * and run after the rule exits. The game master runs its commands immediately in a separate execution.
     */
    private static final ThreadLocal<Object> CURRENT_EXECUTION = currentExecution();
    public static final int MAX_COMMANDS = 100;
    public static final int MAX_LINES = 10_000;
    private static final TextColor RED = TextColor.fromLegacyFormat(ChatFormatting.RED);

    private CommandRunner() {}

    /** Output of one command or function. */
    static final class Capture implements CommandSource {
        final List<String> output = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        Boolean success;
        int result;

        @Override
        public void sendSystemMessage(Component message) {
            // CommandSourceStack.sendFailure colors the error red at the message root.
            (RED.equals(message.getStyle().getColor()) ? errors : output).add(message.getString());
        }

        @Override
        public boolean acceptsSuccess() {
            return true;
        }

        @Override
        public boolean acceptsFailure() {
            return true;
        }

        @Override
        public boolean shouldInformAdmins() {
            return false;
        }

        CommandResultCallback callback() {
            return (ok, value) -> {
                success = ok;
                result = value;
            };
        }

        JsonObject describe(String key, String what) {
            return describe(key, what, false);
        }

        /** {@code mayRunNothing}: the parse is an {@code execute} whose branch is not a function (see the call site). */
        JsonObject describe(String key, String what, boolean mayRunNothing) {
            JsonObject out = new JsonObject();
            out.addProperty(key, what);
            // A function without return reports no result: success means execution without errors.
            out.addProperty("ok", !Boolean.FALSE.equals(success) && errors.isEmpty());
            out.addProperty("result", result);
            // No result came back and nothing failed in an execute (read on its parse, #591): its condition matched nothing
            // and no branch ran (the global lane skips it). A function or return reports no result although it ran
            // (FunctionCommand calls the callback only on a return), so a branch into one never says "ran: false".
            if (success == null && errors.isEmpty() && mayRunNothing) {
                out.addProperty("ran", false);
            }
            if (!output.isEmpty()) out.add("output", strings(output));
            if (!errors.isEmpty()) out.add("errors", strings(errors));
            return out;
        }
    }

    /**
     * Who a GM command runs as (plan 4.3): the GM itself at a permission level (unasked: the agent's trust floor), or
     * the requesting player's own command source at their level capped by the agent's ceiling, so vanilla's
     * permission checks and any permission mod decide exactly as if the player had typed it. {@code away}: that player
     * left, and what they asked for goes on without their entity ({@link Absent}).
     */
    public record As(int level, net.minecraft.server.level.ServerPlayer player, Absent.Player away) {
        public static final As GM = new As(4, null);

        public As(int level, net.minecraft.server.level.ServerPlayer player) {
            this(level, player, null);
        }

        /** The same one at another level. */
        public As at(int level) {
            return new As(level, player, away);
        }
    }

    /** As the GM at level 4: scripts, rules, in-process calls. */
    public static JsonElement commands(MinecraftServer server, Args args) throws RpcException {
        return commands(server, args, As.GM);
    }

    /** {@code commands}: a string or list (with or without {@code /}); {@code dimension}, {@code pos}: the source location. */
    public static JsonElement commands(MinecraftServer server, Args args, As as) throws RpcException {
        return commands(server, args, as, null);
    }

    /** {@code searches}: takes the searches off the tick for a call that waits for them ({@link Searches}); null: they are refused. */
    public static JsonElement commands(MinecraftServer server, Args args, As as, Searches.Call searches) throws RpcException {
        List<String> commands = args.strings("commands");
        if (commands.isEmpty() || commands.size() > MAX_COMMANDS) {
            throw RpcException.badRequest("commands: 1 to " + MAX_COMMANDS + " commands");
        }
        ServerLevel level = Dims.level(server, args);
        // The caller records each line's global setting (GlobalChanges.runRecorded): not marked here.
        return run(server, level, origin(level, args), null, commands, false, as, true, true, searches, null);
    }

    /**
     * Commands in order, with output for each. The source is the game master at {@code level}/{@code pos}, or, if
     * {@code as} is set, the entity: {@code @s}, its position, rotation and dimension (permission level remains 4).
     * {@code quiet} logs at DEBUG instead of INFO: a rule may call a command every tick.
     */
    public static JsonArray run(MinecraftServer server, ServerLevel level, Vec3 pos, Entity as, List<String> commands, boolean quiet) {
        return run(server, level, pos, as, commands, quiet, null);
    }

    /** As above for a script: {@code rests} says, before a line that had to wait ({@link ProfileNames#later}) runs, why the script may do no more. */
    public static JsonArray run(MinecraftServer server, ServerLevel level, Vec3 pos, Entity as, List<String> commands, boolean quiet,
                                java.util.function.Supplier<String> rests) {
        return run(server, level, pos, as, commands, quiet, As.GM, false, true, null, rests);
    }

    /** The lowest permission level above {@code at} at which the command parses completely; 0 if none does (a real typo). */
    static int levelNeeded(MinecraftServer server, CommandSourceStack source, String command, int at) {
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(server);
        if (complete(dispatcher.parse(command, source))) return 0;
        for (int l = at + 1; l <= 4; l++) {
            if (complete(dispatcher.parse(command, Mc.withLevel(source, l)))) return l;
        }
        return 0;
    }

    /**
     * The permission level {@code command} needs beyond what {@code who} runs at (0 if it parses at their level), as
     * the command would run (lead's F1: a request is not sent for confirmation when it would fail anyway).
     */
    public static int levelNeeded(MinecraftServer server, Args args, As who, String command) throws RpcException {
        String text = ua.zentix.almighty.policy.CommandWalk.unslash(command);
        return levelNeeded(server, sourceFor(server, args, who), text, who.level());
    }

    /** An {@code execute} whose last command is not {@code function}/{@code return}: no result back means no branch ran. */
    public static boolean mayRunNothing(MinecraftServer server, com.mojang.brigadier.ParseResults<CommandSourceStack> parsed) {
        java.util.List<String> roots = ua.zentix.almighty.policy.CommandWalk.roots(ua.zentix.almighty.platform.CommandTree.of(server), parsed);
        if (roots.isEmpty() || !roots.get(0).equals("execute")) return false;
        String last = roots.get(roots.size() - 1);
        return !last.equals("function") && !last.equals("return");
    }

    private static boolean complete(com.mojang.brigadier.ParseResults<CommandSourceStack> parse) {
        return !parse.getReader().canRead() && parse.getExceptions().isEmpty() && parse.getContext().getCommand() != null;
    }

    /** G13: whose hold a guarded change's command (its parsed box) meets, as a refusal line, or null; set by the server. */
    public interface HoldCheck {
        String apply(ua.zentix.almighty.audit.Journal.Change change, CommandSourceStack source, String command);
    }

    private static volatile HoldCheck holdCheck;

    public static void holdCheck(HoldCheck check) {
        holdCheck = check;
    }

    /**
     * G51: whether a command changes what only the global lane records (time, weather, a game rule, difficulty, the world
     * border, objectives, teams, boss bars: {@code GlobalChanges.unrecordedGlobal}); set by the server.
     */
    public interface GlobalCheck {
        boolean changesGlobal(CommandSourceStack source, String command);
    }

    private static volatile GlobalCheck globalCheck;

    /**
     * The journal's record of one command (undo reverts what the GM's own operations recorded, {@code audit/CommandRecord}):
     * asked with the parse that then runs, before it runs, while a change records on this thread; set by the server.
     */
    public interface Recorder {
        /** What to record of this command once it ran; null: nothing. */
        Recording before(com.mojang.brigadier.ParseResults<CommandSourceStack> parsed);
    }

    /**
     * One command's recording: {@code ran} whether it ran without an error, {@code answered} whether any branch of it gave a
     * result, a failure too ({@code execute store} writes with it).
     */
    public interface Recording {
        void after(boolean ran, boolean answered);
    }

    private static volatile Recorder recorder;

    public static void recorder(Recorder r) {
        recorder = r;
    }

    public static void globalCheck(GlobalCheck check) {
        globalCheck = check;
    }

    /**
     * {@code laneRecords}: the caller records each line's global setting into its change (an agent's {@code command}
     * call, the journal's own restores). Otherwise (scripts, rules) a global setting a command changes inside a change
     * is not recorded, so that change's undo is partial (G51: never a receipt claiming a full undo).
     */
    private static JsonArray run(MinecraftServer server, ServerLevel level, Vec3 pos, Entity as, List<String> commands, boolean quiet, As who,
                                 boolean laneRecords, boolean records, Searches.Call searches, java.util.function.Supplier<String> rests) {
        JsonArray results = new JsonArray();
        for (String command : commands) {
            // E6.1: a stop line of its own runs through the restart wrapper: countdown, vanilla stop, the supervisor's exit
            // code. A rule's command was decided as kind server.restart before it got here (decideRule below the owner);
            // a rule script's gm.command comes straight from ScriptApi, whose only gate is engine (code in the server).
            if (DenyList.plainStop(command) && ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm) {
                LOG.info("GM: /stop (through the restart wrapper)");
                JsonObject stopping;
                try {
                    stopping = gm.stopServer();
                } catch (RpcException e) {
                    throw new IllegalArgumentException(e.getMessage());
                }
                stopping.addProperty("command", "stop");
                stopping.addProperty("ok", true);
                results.add(stopping);
                continue;
            }
            // E6.2: reload and datapack enable|disable run off the server thread (Reloads), never vanilla's blocking way.
            CommandSourceStack asking = source(server, level, pos, new Capture(), who);
            Reloads.Change change = Reloads.asked(server, asking, command);
            if (change != null && !(ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer)) {
                throw new IllegalArgumentException("denied: reload and datapack enable|disable run only through the game master's own reload");
            }
            if (change != null && ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm) {
                LOG.info("GM: /{} (off the tick)", ua.zentix.almighty.policy.CommandWalk.unslash(command));
                gm.reloads().request(change);
                JsonObject started = new JsonObject();
                started.addProperty("command", ua.zentix.almighty.policy.CommandWalk.unslash(command));
                started.addProperty("ok", true);
                started.addProperty("reload", "started");
                JsonArray out = new JsonArray();
                out.add("Reloading off the tick; the reload event in the feed says when it applied and in how many ms.");
                started.add("output", out);
                results.add(started);
                continue;
            }
            // Hard-limits proposal: forceload add loads its chunks in the background first, never vanilla's synchronous way.
            ua.zentix.almighty.world.ForcedChunks.Box box = ua.zentix.almighty.world.ForcedChunks.asked(ua.zentix.almighty.platform.CommandTree.of(server), asking, command);
            if (box != null) {
                if (!(ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm)) {
                    throw new IllegalArgumentException("denied: forceload add runs only through the game master's own forceload");
                }
                results.add(gm.forced().add(gm, box, command));
                continue;
            }
            Capture capture = new Capture();
            String text = ua.zentix.almighty.policy.CommandWalk.unslash(command);
            CommandSourceStack source = source(server, level, pos, capture, who);
            if (as != null && as.level() instanceof ServerLevel own) {
                source = source.withEntity(as).withLevel(own).withPosition(as.position()).withRotation(as.getRotationVector());
            }
            // Scripts and rules reach here without the bridge's per-call check: the deny list applies to every GM command,
            // read on its parse with the source it runs with.
            boolean search = searches != null && Searches.asked(ua.zentix.almighty.platform.CommandTree.of(server), source, text);
            String denied = search ? null : DenyList.command(ua.zentix.almighty.platform.CommandTree.of(server), source, command);
            if (denied != null) {
                LOG.warn("GM: refused /{}: {}", text, denied);
                throw new IllegalArgumentException("denied: " + denied);
            }
            // G13: a script's or rule's command below the owner whose box meets another request's hold does not run,
            // decided from its parse before it writes anything (never a write cut halfway: drops, cleared chests).
            ua.zentix.almighty.audit.Journal.Change guarded = ua.zentix.almighty.audit.Journal.current();
            if (guarded != null && guarded.guarded && holdCheck != null) {
                String held = holdCheck.apply(guarded, source, text);
                if (held != null) {
                    guarded.heldOff(held);
                    JsonObject busy = new JsonObject();
                    busy.addProperty("command", command);
                    busy.addProperty("ok", false);
                    busy.addProperty("busy", held);
                    results.add(busy);
                    continue;
                }
            }
            CommandSourceStack from = source.withCallback(capture.callback());
            // Parsed once: the journal's recorder reads this parse before it runs (where it writes, whom it gives to).
            var parsed = ua.zentix.almighty.platform.CommandTree.of(server).parse(text, from);
            // A player name the server would have to ask Mojang for: a call or a rule's command has it by now, a script on the server thread may not.
            java.util.Set<String> names = ProfileNames.unknown(server, parsed);
            if (!names.isEmpty() && ua.zentix.almighty.GmServer.of(server) instanceof ua.zentix.almighty.GmServer gm) {
                LOG.info("GM: /{} (looking up {} first)", text, names);
                results.add(ProfileNames.later(gm, command, names, rests,
                        () -> run(server, level, pos, as, List.of(command), quiet, who, false, records, null, rests).get(0)));
                continue;
            }
            if (quiet) LOG.debug("GM: /{}", text);
            else LOG.info("GM: /{}", text);
            Recorder rec = recorder;
            Recording recording = records && rec != null && ua.zentix.almighty.audit.Journal.current() != null ? rec.before(parsed) : null;
            JsonObject result;
            Searches.Line line = search ? new Searches.Line(command, capture) : null;
            try {
                outsideCurrentExecution(() -> ua.zentix.almighty.platform.CommandTree.run(server, from, parsed, text, line == null ? null : line::instead));
            } finally {
                result = capture.describe("command", command, mayRunNothing(server, parsed));
                if (recording != null) recording.after(result.get("ok").getAsBoolean() && !result.has("ran"), capture.success != null);
            }
            if (line != null && line.reached()) {
                results.add(searches.add(line));
                continue;
            }
            if (!laneRecords && guarded != null && globalCheck != null && result.get("ok").getAsBoolean() && !result.has("ran")
                    && globalCheck.changesGlobal(source, text)) {
                guarded.unrecorded();
            }
            if (who.away() != null && (!result.get("ok").getAsBoolean() || result.has("ran"))) {
                result.addProperty("hint", who.away().name() + " is offline: @s and a target left out are nobody. If this meant them, name the target or wait until they are back.");
            }
            if (!result.get("ok").getAsBoolean() && who.level() < 4) {
                // Vanilla hides a command the source may not use ("Unknown or incomplete command"): say that it is a
                // permission level, not a typo, so the agent asks the right person instead of retrying the syntax.
                int needs = levelNeeded(server, source, text, who.level());
                if (needs > 0) {
                    result.addProperty("needs_level", needs);
                    result.addProperty("hint", "This command needs permission level " + needs + "; this call runs at level "
                            + who.level() + ". Unasked, the agent acts at its trust floor (policy.toml); a player's request"
                            + " runs at that player's level.");
                }
            }
            results.add(result);
        }
        return results;
    }

    /**
     * {@code lines}: function lines; {@code args}: an object (numbers without a fractional part are integers)
     * or an SNBT string for {@code $(...)} macros.
     */
    public static JsonElement function(MinecraftServer server, Args args) throws RpcException {
        return function(server, args, As.GM);
    }

    public static JsonElement function(MinecraftServer server, Args args, As who) throws RpcException {
        List<String> lines = args.strings("lines");
        if (lines.size() > MAX_LINES) throw RpcException.badRequest("lines: at most " + MAX_LINES + " lines");
        CompoundTag macro = args.has("args") ? macroArgs(args.raw().get("args")) : null;
        ServerLevel level = Dims.level(server, args);
        Vec3 pos = origin(level, args);
        Capture capture = new Capture();
        CommandSourceStack source = source(server, level, pos, capture, who);
        // Vanilla runs the whole function: the deny list reads each line first (continued lines joined, macros filled),
        // whoever calls (the bridge's check before anyone is asked may have timed out).
        DenyList.commands(ua.zentix.almighty.platform.CommandTree.of(server), source, "function", args.raw());
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(Almighty.ID, "inline");
        InstantiatedFunction<CommandSourceStack> instance;
        try {
            instance = ua.zentix.almighty.platform.CommandTree.function(server, source, id, lines, macro);
        } catch (IllegalArgumentException e) {
            throw RpcException.badRequest("Function failed to parse: " + e.getMessage());
        } catch (FunctionInstantiationException e) {
            throw RpcException.badRequest("Macro substitution failed: " + e.messageComponent().getString());
        }
        LOG.info("GM: function of {} lines", lines.size());
        outsideCurrentExecution(() -> Commands.executeCommandInContext(source,
                context -> ExecutionContext.queueInitialFunctionCall(context, instance, source, capture.callback())));
        return capture.describe("function", lines.size() + " lines");
    }

    private static void outsideCurrentExecution(Runnable run) {
        Object outer = CURRENT_EXECUTION == null ? null : CURRENT_EXECUTION.get();
        if (outer == null) {
            run.run();
            return;
        }
        CURRENT_EXECUTION.remove();
        try {
            run.run();
        } finally {
            CURRENT_EXECUTION.set(outer);
        }
    }

    @SuppressWarnings("unchecked")
    private static ThreadLocal<Object> currentExecution() {
        try {
            return (ThreadLocal<Object>) ua.zentix.almighty.platform.Reflect.field(Commands.class, "CURRENT_EXECUTION_CONTEXT").get(null);
        } catch (RuntimeException | IllegalAccessException e) {
            LOG.error("GM: Commands.CURRENT_EXECUTION_CONTEXT not found; commands of a rule that runs inside another command will join that command's queue", e);
            return null;
        }
    }

    private static CommandSourceStack source(MinecraftServer server, ServerLevel level, Vec3 pos, CommandSource capture, As who) {
        if (who.player() != null) {
            // The requester's own source: their entity, position and name, at their level (output still captured).
            return Mc.withLevel(who.player().createCommandSourceStack().withSource(capture), who.level());
        }
        if (who.away() != null) {
            Absent.Player p = who.away();
            return Mc.source(capture, p.pos(), p.rotation(), p.level(), who.level(), p.name(), Component.literal(p.name()), server, null);
        }
        String name = GmConfig.name();
        return Mc.source(capture, pos, Vec2.ZERO, level, who.level(), name, Component.literal(name), server, null);
    }

    /** Commands as {@code who} at a place (declarative rules: as the rule's creator), logged at DEBUG. */
    public static JsonArray runAs(MinecraftServer server, ServerLevel level, Vec3 pos, List<String> commands, As who) {
        return run(server, level, pos, null, commands, true, who, false, true, null, null);
    }

    /**
     * The journal's and the lane's own commands as the GM (restores, reads), logged at DEBUG: never marked (G51) nor
     * recorded (the undo's own record of a setting is the lane's).
     */
    public static JsonArray runInternal(MinecraftServer server, ServerLevel level, Vec3 pos, List<String> commands) {
        return run(server, level, pos, null, commands, true, As.GM, true, false, null, null);
    }

    /** The source {@link #runAs} uses (zone checks before running). */
    public static CommandSourceStack sourceFor(MinecraftServer server, ServerLevel level, Vec3 pos, As who) {
        return source(server, level, pos, new Capture(), who);
    }

    /** The source a {@code command} or {@code function} call will run with (for zone checks before it runs). */
    public static CommandSourceStack sourceFor(MinecraftServer server, Args args, As who) throws RpcException {
        ServerLevel level = Dims.level(server, args);
        return source(server, level, origin(level, args), new Capture(), who);
    }

    private static Vec3 origin(ServerLevel level, Args args) throws RpcException {
        if (!args.has("pos")) return Vec3.atBottomCenterOf(Mc.spawnPos(level));
        int[] p = args.ints("pos", 3);
        return new Vec3(p[0] + 0.5, p[1], p[2] + 0.5);
    }

    static CompoundTag macroArgs(JsonElement json) throws RpcException {
        if (json.isJsonPrimitive() && json.getAsJsonPrimitive().isString()) {
            try {
                return Mc.parseCompound(json.getAsString());
            } catch (CommandSyntaxException e) {
                throw RpcException.badRequest("args: " + e.getMessage());
            }
        }
        if (!json.isJsonObject()) throw RpcException.badRequest("args: expected an object or an SNBT string");
        return (CompoundTag) tag(json);
    }

    /** JSON to NBT for macros: integers remain integers ({@code 5}, rather than {@code 5.0} in substitutions). */
    private static Tag tag(JsonElement json) throws RpcException {
        if (json.isJsonObject()) {
            CompoundTag out = new CompoundTag();
            for (Map.Entry<String, JsonElement> e : json.getAsJsonObject().entrySet()) out.put(e.getKey(), tag(e.getValue()));
            return out;
        }
        if (json.isJsonArray()) {
            ListTag out = new ListTag();
            for (JsonElement e : json.getAsJsonArray()) {
                //? if >=26.1 {
                /*// 26.x lists may mix types; macro arguments keep 1.21.1's rule (one element type per list).
                Tag t = tag(e);
                if (!out.isEmpty() && out.get(0).getId() != t.getId() || !out.addTag(out.size(), t)) {
                    throw RpcException.badRequest("args: all elements of an NBT list must have the same type");
                }
                *///?} else {
                if (!out.addTag(out.size(), tag(e))) throw RpcException.badRequest("args: all elements of an NBT list must have the same type");
                //?}
            }
            return out;
        }
        if (json.isJsonPrimitive()) {
            JsonPrimitive p = json.getAsJsonPrimitive();
            if (p.isBoolean()) return ByteTag.valueOf(p.getAsBoolean());
            if (p.isString()) return StringTag.valueOf(p.getAsString());
            double d = p.getAsDouble();
            if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                long l = (long) d;
                return l == (int) l ? IntTag.valueOf((int) l) : LongTag.valueOf(l);
            }
            return DoubleTag.valueOf(d);
        }
        throw RpcException.badRequest("args: NBT has no null");
    }

    private static JsonArray strings(List<String> list) {
        JsonArray out = new JsonArray();
        list.forEach(out::add);
        return out;
    }
}
