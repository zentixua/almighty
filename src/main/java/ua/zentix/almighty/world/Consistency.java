package ua.zentix.almighty.world;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandZones;
import ua.zentix.almighty.policy.FunctionLines;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.scope.ScopePaths;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Block work of many workers at once never overwrites another's unseen: {@link Holds}, wired to the calls that write blocks
 * ({@code build}, {@code command}, {@code function}, scripts, rules, bots) and to the change journal. Settings the whole
 * server shares: {@link GlobalChanges}. Server thread unless a method says otherwise.
 */
public final class Consistency {
    private final GmServer gm;
    private final Holds holds;

    public Consistency(GmServer gm) {
        this.gm = gm;
        this.holds = new Holds(System::currentTimeMillis, () -> GmConfig.HOLD_SECONDS.get() * 1000L,
                gm.journal()::running);
        gm.journal().onEnd(this::ended);
    }

    /**
     * Whose hold meets one position for work of {@code owner} that declares no box first (a script's or rule's
     * write, a bot's break or placement), as a refusal line naming the holder (never their summary), or null.
     */
    public String heldAgainst(String owner, String dim, BlockPos pos) {
        int[] at = {pos.getX(), pos.getY(), pos.getZ()};
        Holds.Hold h = holds.conflict(owner, dim, at, at);
        return h == null ? null : "Busy: " + h.where() + "; nothing was written there";
    }

    /**
     * Whose hold a script's or rule's command meets, from its parse (the box it writes or names, as a command
     * call's claim reads it), or null. A command whose box is unknown before it runs (a moving {@code execute}) passes
     * here; its writes are held after its change ends, as any undeclared write. Server thread.
     */
    public String heldAgainst(String owner, ParseResults<CommandSourceStack> command) {
        if (holds.empty()) return null;
        CommandZones.Shape s = shape(gm, command);
        if (s == null || !s.boxKnown()) return null;
        Holds.Hold h = holds.conflict(owner, s.dim(), s.holdLo(), s.holdHi());
        return h == null ? null : "Busy: " + h.where() + "; /" + command.getReader().getString() + " did not run";
    }

    /** What a parsed command holds or shares; null when it does not parse, or its shape cannot be read. */
    static CommandZones.Shape shape(GmServer gm, ParseResults<CommandSourceStack> command) {
        try {
            return CommandZones.shape(command, gm.effects().table());
        } catch (RuntimeException e) {
            return null;
        }
    }

    public Holds holds() {
        return holds;
    }

    /**
     * The name of the person work is for, or null when there is none or the server does not know it: from their id, not from
     * a ticket ({@code for} is a mind's to leave out or give as a name). From the snapshots and the profile cache alone,
     * since every call's claim asks. Any thread.
     */
    static String player(MinecraftServer server, UUID requester) {
        if (requester == null) return null;
        String seen = Nodes.nameOf(requester);
        return seen != null ? seen : Mc.cachedName(server, requester);
    }

    /** Whose work a call's box is ({@link Holds#owner}). */
    private static String owner(Caller c) {
        return Holds.owner(c.mind(), c.requester(), c.name());
    }

    /** Whose work a change's writes are: the mind whose scope tree it acts in, as {@link #owner(Caller)} of its calls. */
    public static String owner(Journal.Change c) {
        return Holds.owner(ScopePaths.mind(c.scope), c.requester, c.agent);
    }

    /** A box block work is about to write in. */
    public record Box(String what, String dim, int[] lo, int[] hi) {}

    /**
     * Before block work for {@code caller}: refuse with 409 {@code busy} if another owner's work holds any of the
     * boxes, else hold them all for this call's journal change. In-process calls (GameTest, the server) neither wait
     * nor hold. {@code override: true} lets the owner's work through (anyone else's: 403).
     */
    public void claim(Caller caller, JsonObject params, boolean owner, List<Box> boxes) throws RpcException {
        for (Box b : boxes) {
            net.minecraft.server.level.ServerLevel level = Dims.level(gm.server(), b.dim());
            if (gm.areas() != null) gm.areas().used(level, b.lo()[0], b.lo()[2], b.hi()[0], b.hi()[2]);
        }
        if (caller.agent() == null || boxes.isEmpty()) return;
        meet(caller, params, owner, boxes);
        Journal.Change change = Journal.current();
        String player = player(gm.server(), caller.requester());
        for (Box b : boxes) {
            Holds.Hold h = holds.take(change == null ? 0 : change.id, caller.requester(), player, caller.name(), caller.mind(), b.what(), b.dim(), b.lo(), b.hi());
            // Nothing will end it.
            if (change == null) holds.endNow(h);
        }
    }

    /** Refuses {@link #claim} what it would be refused now. */
    private void meet(Caller caller, JsonObject params, boolean owner, List<Box> boxes) throws RpcException {
        boolean override = params.get("override") instanceof JsonPrimitive o && o.isBoolean() && o.getAsBoolean();
        if (override && !owner) {
            throw new RpcException(403, "policy", "override: only the owner's work may write over a box another request holds");
        }
        String key = owner(caller);
        if (!override) {
            for (Box b : boxes) {
                Holds.Hold h = holds.conflict(key, b.dim(), b.lo(), b.hi());
                if (h != null) throw busy(h, b);
            }
        }
    }

    private RpcException busy(Holds.Hold h, Box b) {
        long now = System.currentTimeMillis();
        String when = h.ended == 0 ? "it is still running" : "it ended " + (now - h.ended) / 1000 + " s ago and the place is held "
                + Math.max(1, (h.ended + holds.holdMs() - now + 999) / 1000) + " s more";
        RpcException e = new RpcException(409, "busy", "Busy: " + h.where() + ", which this " + b.what() + " meets; " + when + ". Nothing was written."
                + " Tell your player whose work is there and choose: another place, or ask again after it is free.");
        return e.detail("holder", h.describe(now, holds.holdMs()));
    }

    /**
     * The commands of a {@code command} or {@code function} call: the shape of each of its {@code lines} (null for one that
     * does not parse, a macro line, or one that runs nothing), and boxes claimed for those whose edit box is known before
     * they run (no {@code execute} that moves them). {@code parsed}: its lines that run something, in order, as
     * {@code Effects.parse} read them. {@code hold} false: others' holds are met, and none is taken.
     */
    public List<CommandZones.Shape> commands(Caller caller, JsonObject params, List<String> lines,
                                             List<ParseResults<CommandSourceStack>> parsed, boolean owner, boolean hold) throws RpcException {
        List<CommandZones.Shape> shapes = new ArrayList<>();
        List<Box> boxes = new ArrayList<>();
        var next = parsed.iterator();
        for (String line : lines) {
            ParseResults<CommandSourceStack> command = FunctionLines.command(line) == null ? null : next.next();
            CommandZones.Shape s = command == null || CommandZones.unchecked(line) != null ? null : shape(gm, command);
            shapes.add(s);
            if (s != null && s.boxKnown()) boxes.add(new Box("command " + s.path().getFirst(), s.dim(), s.holdLo(), s.holdHi()));
        }
        if (hold) claim(caller, params, owner, boxes);
        else meet(caller, params, owner, boxes);
        return shapes;
    }

    /**
     * A journal change has ended (server thread or not): its declared hold starts to run out, or, if it declared
     * none, the box it wrote is held from now. Rules' and in-process changes hold nothing.
     */
    private void ended(Journal.Change c, Map<String, int[][]> bounds) {
        if (c.agent.equals(Caller.INTERNAL.name()) || c.method.startsWith("rule ")) return;
        Runnable r = () -> holds.ended(c.id, c.requester, player(gm.server(), c.requester), c.agent, ScopePaths.mind(c.scope), c.method, bounds);
        if (gm.server().isSameThread()) r.run();
        else gm.server().execute(r);
    }
}
