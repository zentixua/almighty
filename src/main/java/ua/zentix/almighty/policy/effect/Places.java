package ua.zentix.almighty.policy.effect;

import com.google.gson.JsonArray;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.StringRange;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.CommandZones;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Profiles;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.rights.RightsTable;
import ua.zentix.almighty.rules.Declarative;
import ua.zentix.almighty.world.Dims;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Where a decided call acts: the zones and claims its commands' places meet, a rule's at every fire, and the kinds a zone
 * takes or gives there ({@link CommandZones} reads the places). Server thread, before anything runs.
 */
public final class Places {
    private final GmServer gm;
    private final MinecraftServer server;

    Places(GmServer gm, MinecraftServer server) {
        this.gm = gm;
        this.server = server;
    }

    /**
     * E2.4, the {@code where} column by kind: below the owner, a zone denying a kind the command has where it acts (its
     * named coordinates, else its source's place) refuses it (403 {@code policy}, layer {@code zone}); unasked, a kind
     * the agent lacks is held for this call when every place of every effect with it lies wholly inside a zone whose
     * {@code agent_may} lists it. Commands that move where they run are refused before this while a zone denies a kind
     * ({@code Policy.Zone.guards}, {@code CommandZones}). Server thread.
     */
    Decide.Allowance kinds(Profiles.Profile profile, Decide.Allowance a, RightsTable.Subject s, List<Effect> list,
                           List<ParseResults<CommandSourceStack>> lines, CommandSourceStack source) throws RpcException {
        if (a.owner() || gm.policies().current().zones().isEmpty()) return a;
        var t = gm.rights().table(profile);
        long now = gm.rights().now();
        Vec3 at = source.getPosition();
        int[] here = {(int) Math.floor(at.x), (int) Math.floor(at.y), (int) Math.floor(at.z)};
        Set<String> held = new LinkedHashSet<>(a.kinds());
        Map<String, Boolean> inside = new HashMap<>();
        var dispatcher = CommandTree.of(server);
        for (int n = 0; n < list.size(); n++) {
            var e = list.get(n);
            if (!e.parsed()) continue;
            // Where it acts, as one box: what it writes (CommandZones.shape: fill/clone/place extents), else the hull of
            // the points it names, else its source. A deny meets the box; an agent_may grant must hold all of it.
            var shape = lines.isEmpty() ? null : CommandZones.shape(dispatcher, lines.get(n), EffectTable.EMPTY);
            int[] lo, hi;
            if (shape != null && shape.lo() != null) {
                lo = shape.lo();
                hi = shape.hi();
            } else {
                List<int[]> pts = shape != null && !shape.points().isEmpty() ? shape.points()
                        : !e.places().isEmpty() ? e.places() : List.of(here);
                lo = pts.get(0).clone();
                hi = pts.get(0).clone();
                for (int[] p : pts) {
                    for (int i = 0; i < 3; i++) {
                        lo[i] = Math.min(lo[i], p[i]);
                        hi[i] = Math.max(hi[i], p[i]);
                    }
                }
            }
            // A command that moves where it runs or forks is not known to stay in the box: never granted by a zone.
            boolean pinned = shape != null && !shape.moved() && e.forks() <= 1;
            var place = new RightsTable.Place(e.dim(), lo, hi);
            for (String k : e.kinds()) {
                var row = t.refusedHere(s, k, place, now);
                if (row != null) {
                    String zone = row.where() instanceof RightsTable.Meets m ? m.z().name() : row.source();
                    RpcException x = new RpcException(403, "policy", "Not allowed: zone " + zone + " denies "
                            + Effect.words(k) + " (" + k + ") at " + lo[0] + " " + lo[1] + " " + lo[2]
                            + (Arrays.equals(lo, hi) ? "" : " .. " + hi[0] + " " + hi[1] + " " + hi[2]));
                    x.detail("layer", "zone");
                    JsonArray kinds = new JsonArray();
                    kinds.add(k);
                    x.detail("kinds", kinds);
                    x.detail("zone", zone);
                    throw x;
                }
                if (s.player() == null && !held.contains(k)) {
                    inside.merge(k, pinned && t.evaluate(s, Set.of(k), place, now).allowed(), Boolean::logicalAnd);
                }
            }
        }
        boolean more = false;
        for (var e : inside.entrySet()) if (e.getValue() && held.add(e.getKey())) more = true;
        return !more ? a : new Decide.Allowance(a.profile(), a.role(), false, Set.copyOf(held),
                a.maxLevel(), a.opLevel(), a.ceilingLevel(), a.levelNeeded(), a.ownerDecidesUnrestorable());
    }

    /** A rule's zones and claims: its commands' boxes where the creator's role is denied, or a claim they may not build in. */
    public void rule(Declarative.Creator c, Role role, CommandSourceStack source, String command) throws RpcException {
        var subject = gm.creator(c, role);
        var dispatcher = CommandTree.of(server);
        CommandZones.check(dispatcher, CommandWalk.parse(dispatcher, source, command), (node, dim, lo, hi) -> {
            String d = gm.gate().zoneDenies(role, c.agent(), c.mind(), node, dim, lo, hi);
            if (d != null) throw new RpcException(403, "policy", d);
            // A rule's block edits go only where its creator may build (claims, unless others.claims is lifted), as its cancels do.
            if (node == Node.BUILD) {
                claim(subject, c.player(), dim, lo[0], lo[2], hi[0], hi[2]);
            }
        });
    }

    /** Commands that move their source (aliases are named by their target: {@code tp} is {@code teleport}). */
    private static final Set<String> MOVES = Set.of("teleport", "spreadplayers", "ride", "spectate");

    /**
     * Zones and claims for a call's decided commands (plan 4.7), server thread, before anything runs: below owner, each
     * is checked where it runs and, while any zone denies build or command, at every coordinate it names
     * ({@link CommandZones}). A command's block edits go only where the requester may build
     * (unasked: unclaimed only), as a build's do (rights audit M6); a row lifting others.claims for these rights (G30)
     * leaves claims out of it.
     */
    public void call(Args a, EffectDecisions.ByEffect decided) throws RpcException {
        Gate.Rights rights = gm.gate().rights(a.caller(), a.raw());
        if (rights.owner()) return;
        CommandSourceStack source = CommandRunner.sourceFor(server, a, decided.as());
        var subject = Gate.subject(rights);
        boolean claimed = gm.claims().active() && !gm.claimsLifted(subject);
        UUID requester = a.caller().requester();
        CommandZones.Check check = (node, dim, lo, hi) -> {
            gm.gate().zone(a.caller(), a.raw(), node, dim, lo, hi);
            // The dimension the write lands in (execute in), not the caller's.
            if (claimed && node == Node.BUILD) claim(subject, requester, dim, lo[0], lo[2], hi[0], hi[2]);
        };
        if (!gm.policies().current().guardsPlaces() && !claimed) {
            // Nothing guards places: only the source position matters (a zone may still deny other nodes there).
            Vec3 v = source.getPosition();
            int[] p = {(int) Math.floor(v.x), (int) Math.floor(v.y), (int) Math.floor(v.z)};
            check.zone(Node.COMMAND, Dims.id(source.getLevel()), p, p);
            return;
        }
        var dispatcher = CommandTree.of(server);
        // Each command of a request starts from where the requester is when it runs, but all are checked from where
        // they are now: after a command that moves them, relative places are refused (send them in a later call).
        boolean moved = false;
        for (int i = 0; i < decided.lines().size(); i++) {
            var line = decided.lines().get(i);
            if (moved && relative(dispatcher, line)) {
                throw new RpcException(403, "policy", "Not run: a command with relative places after one that moves you, while zones or"
                        + " claims protect places; send it in a separate call");
            }
            List<String> path = CommandWalk.path(dispatcher, line);
            moved |= !path.isEmpty() && MOVES.contains(path.get(0)) && CommandWalk.complete(line);
            CommandZones.check(dispatcher, line, check);
            if (claimed) for (Effect.At p : guarded(decided.read().get(i))) claim(subject, requester, p.dim(), p.x(), p.z(), p.x(), p.z());
        }
    }

    /** A place written relative (~ or ^) anywhere in a whole command. */
    private static boolean relative(CommandDispatcher<CommandSourceStack> dispatcher,
                                    ParseResults<CommandSourceStack> line) {
        if (!CommandWalk.complete(line)) return false;
        boolean[] relative = {false};
        CommandWalk.read(dispatcher, line, new CommandWalk.Reader() {
            @Override
            public void argument(String name, Object value, StringRange range, boolean inExecute) {
                if (value instanceof Coordinates c
                        && (c.isXRelative() || c.isYRelative() || c.isZRelative())) relative[0] = true;
            }
        });
        return relative[0];
    }

    /**
     * G95: what a command acts on beyond blocks, checked against claims too for the kinds that change what is there (the
     * effect tables' claims), as a GM bot's act on the same entity is: its own places (where it summons, sets off) in the
     * dimension it runs in, its targets where they stand. Going somewhere is not (claim mods let people in). G122: one
     * that only reads still meets the claim where it names a container (data get block; an execute condition's place is
     * not among its places): what someone keeps in a claimed chest is theirs to show.
     */
    private List<Effect.At> guarded(Effect e) throws RpcException {
        boolean changes = gm.effects().table().claimed(e.kinds());
        List<Effect.At> at = new ArrayList<>(changes ? e.targetPlaces() : List.of());
        var chunks = Dims.level(server, e.dim()).getChunkSource();
        for (int[] p : e.places()) {
            if (!changes) {
                var chunk = chunks.getChunkNow(p[0] >> 4, p[2] >> 4);
                if (chunk == null || !(chunk.getBlockEntity(new BlockPos(p[0], p[1], p[2])) instanceof Container)) continue;
            }
            at.add(new Effect.At(e.dim(), p[0], p[1], p[2]));
        }
        return at;
    }

    private void claim(RightsTable.Subject subject, UUID requester, String dim, int x1, int z1, int x2, int z2)
            throws RpcException {
        String refusal = gm.claimRefusal(subject, requester, Dims.level(server, dim), x1, z1, x2, z2);
        if (refusal != null) throw ContentLimits.refusal(ContentLimits.CLAIMS, "Not run: " + refusal);
    }
}
