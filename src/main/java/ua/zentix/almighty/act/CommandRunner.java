package ua.zentix.almighty.act;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.ParseResults;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandResultCallback;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.FunctionInstantiationException;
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
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.event.Level;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Reflect;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.DenyList;
import ua.zentix.almighty.world.Consistency;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.ForcedChunks;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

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
    private static final ResourceLocation INLINE = ResourceLocation.fromNamespaceAndPath(Almighty.ID, "inline");
    public static final int MAX_COMMANDS = 100;
    public static final int MAX_LINES = 10_000;
    private static final TextColor RED = TextColor.fromLegacyFormat(ChatFormatting.RED);


    /** Output of one command or function. */
    static final class Capture implements CommandSource {
        final List<String> output = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        Boolean success;
        /** Whether any branch of a line that forks succeeded: {@link #success} is its last one's. */
        boolean any;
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
                any |= ok;
                result = value;
            };
        }

        JsonObject describe(String key, String what) {
            return describe(key, what, false);
        }

        /** {@code ranNothing}: an {@code execute} whose condition matched nothing. */
        JsonObject describe(String key, String what, boolean ranNothing) {
            JsonObject out = new JsonObject();
            out.addProperty(key, what);
            // A function without return reports no result: success means execution without errors.
            out.addProperty("ok", !Boolean.FALSE.equals(success) && errors.isEmpty());
            out.addProperty("result", result);
            if (ranNothing) out.addProperty("ran", false);
            if (!output.isEmpty()) out.add("output", strings(output));
            if (!errors.isEmpty()) out.add("errors", strings(errors));
            return out;
        }
    }

    /**
     * Who a GM command runs as: the GM itself at a permission level (unasked: the agent's trust floor), or
     * the requesting player's own command source at their level capped by the agent's ceiling, so vanilla's
     * permission checks and any permission mod decide exactly as if the player had typed it. {@code away}: that player
     * left, and what they asked for goes on without their entity ({@link Absent}).
     */
    public record As(int level, ServerPlayer player, Absent.Player away) {
        public static final As GM = new As(4, null);

        public As(int level, ServerPlayer player) {
            this(level, player, null);
        }

        /** The same one at another level. */
        public As at(int level) {
            return new As(level, player, away);
        }
    }

    private final GmServer gm;
    private final MinecraftServer server;
    private final ServerLevel level;
    private final Vec3 pos;
    /** Runs the lines as this entity ({@code @s}, its place and rotation), at the GM's level; null: as {@link #who}. */
    private final Entity as;
    private final As who;
    /** Logged at DEBUG instead of INFO: a rule may run a command every tick. */
    private final boolean quiet;
    /** Whether the open change records what the lines do ({@code audit/CommandRecord}). */
    private final boolean records;
    /** Takes off the tick what a call waits for ({@link Searches}); null: nobody waits, so searches are refused and structures answer with their job. */
    private final Searches.Call searches;
    /** Why a script may do no more, asked before a line that had to wait ({@link ProfileNames#later}) runs; null: nothing stops it. */
    private final Supplier<String> rests;

    private CommandRunner(MinecraftServer server, ServerLevel level, Vec3 pos, Entity as, As who, boolean quiet, boolean records,
                          Searches.Call searches, Supplier<String> rests) {
        this.gm = GmServer.of(server);
        if (gm == null) throw new IllegalStateException("the game master is not running");
        this.server = server;
        this.level = level;
        this.pos = pos;
        this.as = as;
        this.who = who;
        this.quiet = quiet;
        this.records = records;
        this.searches = searches;
        this.rests = rests;
    }

    /** The lines of an agent's call, {@code dimension} and {@code pos} its source location. */
    public static CommandRunner call(MinecraftServer server, Args args, As who, Searches.Call searches) throws RpcException {
        return call(server, args, who, searches, false);
    }

    /** As above; {@code quiet}: the lines of a function already logged as one ({@link #checkFunction}). */
    public static CommandRunner call(MinecraftServer server, Args args, As who, Searches.Call searches, boolean quiet) throws RpcException {
        ServerLevel level = Dims.level(server, args);
        return new CommandRunner(server, level, origin(level, args), null, who, quiet, true, searches, null);
    }

    /** Commands in order as the game master at {@code level} and {@code pos} or, if {@code as} is set, as that entity. */
    public static JsonArray run(MinecraftServer server, ServerLevel level, Vec3 pos, Entity as, List<String> commands, boolean quiet) {
        return run(server, level, pos, as, commands, quiet, null);
    }

    /** As above for a script ({@link #rests}). */
    public static JsonArray run(MinecraftServer server, ServerLevel level, Vec3 pos, Entity as, List<String> commands, boolean quiet, Supplier<String> rests) {
        return new CommandRunner(server, level, pos, as, As.GM, quiet, true, null, rests).run(commands);
    }

    /** Commands as {@code who} at a place (declarative rules: as the rule's creator). */
    public static JsonArray runAs(MinecraftServer server, ServerLevel level, Vec3 pos, List<String> commands, As who) {
        return new CommandRunner(server, level, pos, null, who, true, true, null, null).run(commands);
    }

    /**
     * The journal's and the lane's own commands as the GM (restores, reads): never marked nor recorded.
     */
    public static JsonArray runInternal(MinecraftServer server, ServerLevel level, Vec3 pos, List<String> commands) {
        return new CommandRunner(server, level, pos, null, As.GM, true, false, null, null).run(commands);
    }

    private JsonArray run(List<String> commands) {
        JsonArray results = new JsonArray();
        for (String command : commands) results.add(run(command));
        return results;
    }

    /** An {@code execute} whose last command is not {@code function}/{@code return}: no result back means no branch ran. */
    public static boolean mayRunNothing(MinecraftServer server, ParseResults<CommandSourceStack> parsed) {
        List<String> roots = CommandWalk.roots(parsed);
        if (roots.isEmpty() || !roots.get(0).equals("execute")) return false;
        String last = roots.get(roots.size() - 1);
        return !last.equals("function") && !last.equals("return");
    }

    /**
     * The journal's record of one command, begun with the parse that then runs ({@code audit/CommandRecord}): {@code ran}
     * whether it ran without an error, {@code answered} whether any branch of it gave a result, a failure too ({@code
     * execute store} writes with it).
     */
    public interface Recording {
        void after(boolean ran, boolean answered);
    }

    /** One command line (with or without {@code /}) and its result. {@link IllegalArgumentException}: it is refused, as the deny list says. */
    public JsonObject run(String command) {
        return run(command, null);
    }

    /** As above for a line of a function: {@code returned} hears what its {@code return} said, once it was reached. */
    public JsonObject run(String command, CommandResultCallback returned) {
        long start = System.nanoTime();
        JsonObject result = line(command, returned, start);
        held(server, result, System.nanoTime() - start);
        return result;
    }

    /**
     * A line's result says how long it held the server thread at a stretch, when that is a tick or more: whoever sent it sees what it cost,
     * whatever the command and whoever's. What runs off the tick or over several is not held, so it is not counted.
     */
    static void held(MinecraftServer server, JsonObject result, long nanos) {
        if (nanos >= server.tickRateManager().nanosecondsPerTick()) result.addProperty("held_server_ms", nanos / 1_000_000);
    }

    private JsonObject line(String command, CommandResultCallback returned, long start) {
        if (DenyList.plainStop(command)) return stop();
        String text = CommandWalk.unslash(command);
        Capture capture = new Capture();
        CommandSourceStack source = source(server, level, pos, capture, who).withCallback(capture.callback());
        if (as != null && as.level() instanceof ServerLevel own) {
            source = source.withEntity(as).withLevel(own).withPosition(as.position()).withRotation(as.getRotationVector());
        }
        // Parsed once: what is asked of the line here is read from the very parse that runs.
        var parsed = CommandTree.of(server).parse(text, source);
        Reloads.Change reload = Reloads.asked(parsed);
        if (reload != null) return reload(reload, text);
        // forceload add loads its chunks in the background first, never vanilla's synchronous way.
        ForcedChunks.Box box = ForcedChunks.asked(parsed);
        if (box != null) return gm.forced().add(gm, box, command);
        // Scripts and rules reach here without the bridge's per-call check: the deny list holds for every GM command.
        // A structure is put together off the tick whoever asks: a line that cannot wait for it is answered with the job.
        Searches.Line search = (searches != null ? searches : gm.searches().places(gm)).takes(parsed, command, capture);
        String denied = Searches.asked(parsed) && search != null ? null : DenyList.command(CommandTree.of(server), command, parsed);
        if (denied != null) {
            LOG.warn("GM: refused /{}: {}", text, denied);
            throw new IllegalArgumentException("denied: " + denied);
        }
        Journal.Change change = Journal.current();
        // A script's or rule's command below the owner whose box meets another request's hold does not run,
        // decided before it writes anything (never a write cut halfway: drops, cleared chests).
        String held = change != null && change.guarded ? gm.consistency().heldAgainst(Consistency.owner(change), parsed) : null;
        if (held != null) {
            change.heldOff(held);
            JsonObject busy = new JsonObject();
            busy.addProperty("command", command);
            busy.addProperty("ok", false);
            busy.addProperty("busy", held);
            return busy;
        }
        // A player name the server would have to ask Mojang for: a call or a rule's command has it by now, a script on the server thread may not.
        Set<String> names = ProfileNames.unknown(server, parsed);
        if (!names.isEmpty()) {
            LOG.info("GM: /{} (looking up {} first)", text, names);
            var then = new CommandRunner(server, level, pos, as, who, quiet, records, null, rests);
            return ProfileNames.later(gm, command, names, rests, () -> then.run(command));
        }
        LOG.atLevel(quiet ? Level.DEBUG : Level.INFO).log("GM: /{}", text);
        Recording recording = records ? gm.commandRecord().before(parsed) : null;
        CommandSourceStack from = source;
        JsonObject result;
        try {
            if (returned != null && CommandWalk.roots(parsed).contains("return")) {
                // One whose command answered nothing (no branch of it ran) returns a failure.
                if (returns(from, parsed, text)) returned.onResult(Boolean.TRUE.equals(capture.success), capture.result);
            } else {
                outsideCurrentExecution(() -> CommandTree.run(server, from, parsed, text, search == null ? null : search::instead));
            }
        } finally {
            result = capture.describe("command", command, capture.success == null && capture.errors.isEmpty() && mayRunNothing(server, parsed));
            if (!ran(result) && capture.any) result.addProperty("partly", true);
            if (recording != null) recording.after(ran(result) || capture.any, capture.success != null);
        }
        if (search != null && search.reached()) {
            search.held(System.nanoTime() - start);
            return searches != null ? searches.add(search) : gm.searches().begin(gm, search);
        }
        if (!ran(result)) hint(result, source, text);
        return result;
    }

    /** Whether a result says its command ran: no error, and no {@code execute} that matched nothing. */
    private static boolean ran(JsonObject result) {
        return result.get("ok").getAsBoolean() && !result.has("ran");
    }

    /** A stop line of its own runs through the restart wrapper: countdown, vanilla's stop, the supervisor's exit code. */
    private JsonObject stop() {
        LOG.info("GM: /stop (through the restart wrapper)");
        JsonObject out;
        try {
            out = gm.stopServer();
        } catch (RpcException e) {
            throw new IllegalArgumentException(e.getMessage());
        }
        out.addProperty("command", "stop");
        out.addProperty("ok", true);
        return out;
    }

    /** Reload and datapack enable|disable run off the server thread ({@link Reloads}), never vanilla's blocking way. */
    private JsonObject reload(Reloads.Change change, String text) {
        LOG.info("GM: /{} (off the tick)", text);
        gm.reloads().request(change);
        JsonObject out = new JsonObject();
        out.addProperty("command", text);
        out.addProperty("ok", true);
        out.addProperty("reload", "started");
        out.add("output", strings(List.of("Reloading off the tick; the reload event in the feed says when it applied and in how many ms.")));
        return out;
    }

    /** Why a command that did not run may have failed, where vanilla's own words do not say it. */
    private void hint(JsonObject result, CommandSourceStack source, String text) {
        if (who.away() != null) {
            result.addProperty("hint", who.away().name() + " is offline: @s and a target left out are nobody. If this meant them, name the target or wait until they are back.");
        }
        if (result.get("ok").getAsBoolean() || who.level() >= 4) return;
        // Vanilla hides a command the source may not use ("Unknown or incomplete command"): say that it is a
        // permission level, not a typo, so the agent asks the right person instead of retrying the syntax.
        int needs = levelNeeded(source, text);
        if (needs == 0) return;
        result.addProperty("needs_level", needs);
        result.addProperty("hint", "This command needs permission level " + needs + "; this call runs at level "
                + who.level() + ". Unasked, the agent acts at its trust floor (policy.toml); a player's request"
                + " runs at that player's level.");
    }

    /** The lowest permission level above this run's at which the command parses completely; 0 if it does at its own, or at none (a real typo). */
    private int levelNeeded(CommandSourceStack source, String command) {
        var tree = CommandTree.of(server);
        for (int l = who.level(); l <= 4; l++) {
            if (CommandWalk.complete(tree.parse(command, Mc.withLevel(source, l)))) return l == who.level() ? 0 : l;
        }
        return 0;
    }

    /**
     * What a function is checked for as a whole before its first line runs, as vanilla does when it loads one: every line parses
     * and passes the deny list. {@code lines}: function lines; {@code args}: an object of values for
     * {@code $(...)} macros (numbers without a fractional part are integers).
     */
    public static void checkFunction(MinecraftServer server, Args args, As who) throws RpcException {
        List<String> lines = args.strings("lines");
        if (lines.size() > MAX_LINES) throw RpcException.badRequest("lines: at most " + MAX_LINES + " lines");
        CompoundTag macro = args.has("args") ? macroArgs(args.raw().get("args")) : null;
        CommandSourceStack source = sourceFor(server, args, who);
        DenyList.commands(CommandTree.of(server), source, "function", args.raw());
        try {
            CommandTree.function(server, source, INLINE, lines, macro);
        } catch (IllegalArgumentException e) {
            throw RpcException.badRequest("Function failed to parse: " + e.getMessage());
        } catch (FunctionInstantiationException e) {
            throw RpcException.badRequest("Macro substitution failed: " + e.messageComponent().getString());
        }
        LOG.info("GM: function of {} lines", lines.size());
    }

    /** Whether the line's {@code return} was reached. What a mod's command throws is this line's failure, as vanilla has it. */
    private boolean returns(CommandSourceStack from, ParseResults<CommandSourceStack> parsed, String text) {
        boolean[] out = {false};
        outsideCurrentExecution(() -> {
            try {
                out[0] = CommandTree.returns(server, from, parsed, text);
            } catch (RuntimeException e) {
                LOG.warn("GM: /{} threw an exception", text, e);
                from.sendFailure(Component.translatable("command.failed"));
                out[0] = true;   // it ends a function there
            }
        });
        return out[0];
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
            return (ThreadLocal<Object>) Reflect.field(Commands.class, "CURRENT_EXECUTION_CONTEXT").get(null);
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
        if (!json.isJsonObject()) throw RpcException.badRequest("args: an object of macro values");
        return (CompoundTag) tag(json);
    }

    /** A macro argument's text in a line, as {@code MacroFunction} writes it: 5.0 is 5, true is 1, no exponents. */
    public static String macroValue(JsonElement json) {
        if (json instanceof JsonPrimitive p) {
            if (p.isBoolean()) return p.getAsBoolean() ? "1" : "0";
            if (p.isString()) return p.getAsString();
            double d = p.getAsDouble();
            if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
            var format = new java.text.DecimalFormat("#", java.text.DecimalFormatSymbols.getInstance(java.util.Locale.US));
            format.setMaximumFractionDigits(15);
            return format.format(d);
        }
        try {
            return tag(json).toString();
        } catch (RpcException e) {
            return json.toString();   // no value vanilla takes: the call is refused for it
        }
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
