package ua.zentix.almighty.audit;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.RedirectModifier;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedArgument;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.ScoreHolderArgument;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.commands.arguments.selector.EntitySelectorParser;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ScoreHolder;
import org.slf4j.Logger;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.act.CommandVolume;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.platform.CommandTree;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.CommandZones;
import ua.zentix.almighty.policy.FunctionLines;
import ua.zentix.almighty.policy.effect.EffectTable;
import ua.zentix.almighty.world.Globals;
import ua.zentix.almighty.world.SharedSettings;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The journal records a GM command at the command itself, never through a hook on the game (undo reverts exactly what
 * the GM's own operations recorded). Every GM command runs through {@code CommandRunner.run}, which parses it once and
 * asks this recorder before running that parse; the effect tables say how ({@link EffectTable#recorded}):
 * <ul>
 * <li>{@code BOX}: the box the entry names ({@code fill}, {@code setblock}, {@code clone} with its destination,
 * {@code data|item … block}, {@code loot insert|replace block}) is copied before the command, block states and block
 * entity data, read only from loaded chunks ({@code getChunkNow}); after it, a position whose state changed is a block
 * write (record types 2/3), one whose state stayed but whose block entity changed an edit (type 10).</li>
 * <li>{@code AT}: the entities around where it spawns ({@code summon}'s {@code pos}) are listed before; the ones new
 * after it are tagged and recorded (type 7). Nothing ticks between the two, so only the command added them.</li>
 * <li>{@code PLAYERS}: the online players its selectors match (every online player for a random selector) and those who
 * run it are copied before and after, slots and state (type 5, {@link PlayerSnapshot}).</li>
 * <li>{@code SETTINGS}: the setting the command shares with the whole server (the time, the weather, a game rule, the
 * difficulty, the border: {@link Globals}), or whatever else one shares ({@link SharedSettings}: teams, objectives, boss bars,
 * storage and the like), is read before and after it (type 9). Cost: a game rule is read by vanilla's own query, twice; the others say theirs.</li>
 * <li>{@code PARTIAL}, {@code UNRECORDED}: nothing is recorded and the change says its undo is partial.</li>
 * </ul>
 * Beside these, the scores of whoever a journaled command's score holder arguments name (and those of an {@code execute store
 * … score}) are read before and after it (type 9, #576, {@code Journal.Change.setting}): only in the objectives it names, two map lookups
 * and a few strings each, none where it names more holders than one change records.
 *
 * <p>Where it runs is read as vanilla runs it: the {@code execute} modifiers of the parse are applied to the source one by
 * one ({@code RedirectModifier}, as brigadier's {@code ContextChain.runModifier}), keeping a source a condition drops
 * (a superset costs a copy, never a missed write); {@code execute summon} and {@code if function} are not run twice,
 * and a random selector in the chain, {@code execute store} into a block or entity, {@code execute summon} or a dimension argument of the
 * command itself ({@code clone from|to}) leave the change partial instead. One command copies at most
 * {@link #MAX_POSITIONS} positions; beyond, its change is partial. Cost, measured in
 * {@code GmUndoGameTests.boxCopyCost}: a few ms for {@code 131 072} positions, the same order as the fill itself.
 *
 * <p>Why our own: WorldEdit and CoreProtect record at their own edit API or through global hooks, and the mod's promise
 * is not to follow what the game does on its own; vanilla records nothing.
 */
public final class CommandRecord {
    private static final Logger LOG = LogUtils.getLogger();
    /** Positions one command may copy: a clone's source and destination at the call's whole volume bound. */
    public static final long MAX_POSITIONS = 2 * CommandVolume.MAX_PER_CALL;
    /** How far around a spawn place new entities count as the command's (passengers, a slime split at once). */
    static final double AT_REACH = 2;

    /**
     * What writes running on this thread will put back on undo or write themselves ({@code mixin/BlockMixin}): the boxes
     * recorded commands copied, and the positions a running revert has still to write ({@link #writing}).
     */
    private static final ThreadLocal<java.util.ArrayDeque<java.util.function.BiPredicate<ServerLevel, BlockPos>>> WRITING =
            ThreadLocal.withInitial(java.util.ArrayDeque::new);

    private final Supplier<EffectTable> table;

    public CommandRecord(Supplier<EffectTable> table) {
        this.table = table;
    }

    /**
     * Whether an undo would put back the block at {@code pos}: the open change already recorded it (a build's or an
     * undo's write, an earlier command's), a running recorded command copied it, or a running revert will still write
     * it (#587: it ends as it was before the change whether it was broken or not). Only such a block, broken by a
     * knock-on update (a torch on a block a {@code fill … replace} removed), drops no item: an undo putting it back
     * beside its drop would duplicate it (N9). Any other block drops as vanilla's: nothing brings it back.
     */
    public static boolean restores(net.minecraft.world.level.Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel server)) return false;
        Journal.Change change = Journal.current();
        if (change == null) return false;
        for (var covers : WRITING.get()) if (covers.test(server, pos)) return true;
        return change.covers(Mc.id(server.dimension()).toString(), pos);
    }

    /** Whether a recorded command now running has copied a block entity at {@code pos}, so an undo brings back what it held. */
    public static boolean recording(ServerLevel level, BlockPos pos) {
        for (var covers : WRITING.get()) if (covers instanceof Copied c && c.contents(level, pos)) return true;
        return false;
    }

    /** What a running command's copies hold. */
    private record Copied(List<Copy> copies) implements java.util.function.BiPredicate<ServerLevel, BlockPos> {
        @Override
        public boolean test(ServerLevel level, BlockPos pos) {
            for (Copy c : copies) if (c.holds(level, pos)) return true;
            return false;
        }

        boolean contents(ServerLevel level, BlockPos pos) {
            for (Copy c : copies) if (c.holds(level, pos) && c.tags.containsKey(c.index(pos.getX(), pos.getY(), pos.getZ()))) return true;
            return false;
        }
    }

    /**
     * Run {@code writes} with {@code covers} counted as what undo puts back ({@link #restores}): a revert's positions it
     * has still to write, so a block that is broken there before its own turn drops nothing.
     */
    public static void writing(java.util.function.BiPredicate<ServerLevel, BlockPos> covers, Runnable writes) {
        WRITING.get().push(covers);
        try {
            writes.run();
        } finally {
            WRITING.get().remove(covers);
        }
    }

    /** What one command, or a function's lines together, will record. */
    private static final class Plan {
        final List<Box> boxes = new ArrayList<>();
        final List<At> ats = new ArrayList<>();
        final Map<UUID, ServerPlayer> players = new LinkedHashMap<>();
        /** Whose scores, by name, and in which objectives. */
        final Map<String, ScoreHolder> holders = new LinkedHashMap<>();
        final Set<String> objectives = new LinkedHashSet<>();
        boolean everyObjective;
        /** The lane's settings it may change, by {@link Globals#kind}, and which others ({@link SharedSettings}), of the ids it names. */
        final Set<String> settings = new LinkedHashSet<>();
        final Set<SharedSettings.Field> shared = new LinkedHashSet<>();
        final SharedSettings.Named named = new SharedSettings.Named();
        /** {@code execute store}: it writes its target even when the command it runs fails; into what no record follows. */
        boolean stores, storesUnrecorded;
        boolean allPlayers, unrecorded, unrestorable;
        long positions;

        /** One more box to copy; false: more than one command may, so none is. */
        boolean box(Box b) {
            boxes.add(b);
            positions += b.size();
            if (positions <= MAX_POSITIONS) return true;
            boxes.clear();
            unrecorded = true;
            return false;
        }

        boolean empty() {
            return boxes.isEmpty() && ats.isEmpty() && players.isEmpty() && holders.isEmpty() && settings.isEmpty() && shared.isEmpty() && !allPlayers;
        }

        void add(Plan p) {
            boxes.addAll(p.boxes);
            ats.addAll(p.ats);
            players.putAll(p.players);
            holders.putAll(p.holders);
            objectives.addAll(p.objectives);
            settings.addAll(p.settings);
            shared.addAll(p.shared);
            named.add(p.named);
            everyObjective |= p.everyObjective;
            stores |= p.stores;
            storesUnrecorded |= p.storesUnrecorded;
            allPlayers |= p.allPlayers;
            unrecorded |= p.unrecorded;
            unrestorable |= p.unrestorable;
            positions += p.positions;
        }
    }

    private record Box(ServerLevel level, int x0, int y0, int z0, int x1, int y1, int z1) {
        long size() {
            return (long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
        }

        boolean contains(BlockPos p) {
            return p.getX() >= x0 && p.getX() <= x1 && p.getY() >= y0 && p.getY() <= y1 && p.getZ() >= z0 && p.getZ() <= z1;
        }
    }

    /** Where a command spawns; {@code ownId}: its NBT chose the entity's UUID, which then proves nothing about who that is. */
    private record At(ServerLevel level, Vec3 pos, boolean ownId) {
        AABB area() {
            return new AABB(pos, pos).inflate(AT_REACH);
        }
    }

    /** What to record of this command once it ran; null: nothing. */
    public CommandRunner.Recording before(ParseResults<CommandSourceStack> parsed) {
        Journal.Change change = Journal.current();
        if (change == null) return null;
        Plan plan;
        try {
            plan = plan(parsed, false);
        } catch (RuntimeException e) {
            LOG.warn("Almighty journal: could not read a command for its record: {}", e.toString());
            change.unrecorded();
            return null;
        }
        return start(parsed.getContext().getSource().getServer(), change, plan);
    }

    /**
     * The owner's function in one go (vanilla runs its lines, not {@code CommandRunner}): its lines' boxes, spawn
     * places and players together around the whole run. A line whose places depend on an {@code execute} cannot be
     * placed before earlier lines ran, so it is not recorded and the change is partial.
     */
    public <T, E extends Exception> T around(CommandSourceStack source, List<String> lines, Dispatch.ThrowingSupplier<T, E> work) throws E {
        Journal.Change change = Journal.current();
        if (change == null) return work.get();
        Plan all = new Plan();
        try {
            var dispatcher = CommandTree.of(source.getServer());
            for (String line : lines) {
                String t = FunctionLines.command(line);
                if (t == null) continue;
                ParseResults<CommandSourceStack> parsed = dispatcher.parse(CommandWalk.unslash(t), source);
                if (!CommandWalk.complete(parsed)) continue;
                all.add(plan(parsed, true));
            }
        } catch (RuntimeException e) {
            LOG.warn("Almighty journal: could not read a function for its record: {}", e.toString());
            all = new Plan();
            all.unrecorded = true;
        }
        // An objective cleared by taking it away and adding it: whoever had a score in it, though no line names them.
        for (String name : all.named.anew()) {
            Objective cleared = source.getServer().getScoreboard().getObjective(name);
            if (cleared == null) continue;
            all.objectives.add(name);
            for (var s : source.getServer().getScoreboard().listPlayerScores(cleared)) all.holders.put(s.owner(), ScoreHolder.forNameOnly(s.owner()));
        }
        if (all.positions > MAX_POSITIONS) {
            all.boxes.clear();
            all.unrecorded = true;
        }
        CommandRunner.Recording r = start(source.getServer(), change, all);
        boolean ran = false;
        try {
            T out = work.get();
            ran = true;
            return out;
        } finally {
            // Lines before the one that threw may have stored.
            if (r != null) r.after(ran, true);
        }
    }

    /** How one parsed command records; {@code inFunction}: its sources may depend on earlier lines. */
    private Plan plan(ParseResults<CommandSourceStack> parsed, boolean inFunction) {
        Plan plan = new Plan();
        String input = parsed.getReader().getString();
        CommandContext<CommandSourceStack> ctx = parsed.getContext().build(input);
        List<CommandSourceStack> sources = List.of(ctx.getSource());
        boolean moved = false;
        CommandContext<CommandSourceStack> last = ctx;
        // The builders beside the contexts: only they list a context's parsed arguments.
        CommandContextBuilder<CommandSourceStack> b = parsed.getContext(), lastBuilt = b;
        for (CommandContext<CommandSourceStack> c = ctx; c.getChild() != null; c = c.getChild(), b = b.getChild()) {
            last = c.getChild();
            lastBuilt = b.getChild();
            boolean summon = false, store = false, score = false;
            // The command that writes what a store writes.
            List<String> into = null;
            for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
                if (n.getNode() instanceof LiteralCommandNode<CommandSourceStack> l) {
                    // execute summon spawns what no record follows; execute store writes a block or entity after the
                    // command, which no record covers either. A score, storage or boss bar it writes is read as any other.
                    if (l.getLiteral().equals("summon")) summon = true;
                    if (l.getLiteral().equals("store")) store = true;
                    if (l.getLiteral().equals("score")) score = true;
                    if (l.getLiteral().equals("storage")) into = List.of("data", "modify", "storage");
                    if (l.getLiteral().equals("bossbar")) into = List.of("bossbar", "set");
                }
            }
            // A command that does not parse never runs, and stores nothing.
            if (store) {
                boolean stores = CommandWalk.complete(parsed);
                Plan target = new Plan();
                if (score) scores(target, c, b, sources, inFunction, moved);
                else if (into != null) shared(target, sources.getFirst().getServer(), into, b);
                else target.unrecorded = true;
                target.stores = stores;
                // Who runs it may be unknown already (as @r … store … @s).
                target.storesUnrecorded = stores && (target.unrecorded || plan.unrecorded);
                plan.add(target);
            }
            for (ParsedArgument<CommandSourceStack, ?> a : b.getArguments().values()) {
                if (a.getResult() instanceof EntitySelector s && random(s)) plan.unrecorded = true;
            }
            if (summon) {
                plan.unrecorded = true;
                continue;
            }
            RedirectModifier<CommandSourceStack> m = c.getRedirectModifier();
            // No modifier (execute … run), or one vanilla runs itself (if|unless function): the source goes on as it is.
            if (m == null || m instanceof net.minecraft.commands.execution.CustomModifierExecutor<?>) continue;
            moved = true;
            List<CommandSourceStack> next = new ArrayList<>();
            for (CommandSourceStack src : sources) {
                Collection<CommandSourceStack> out;
                try {
                    out = m.apply(c.copyFor(src));
                } catch (CommandSyntaxException | RuntimeException e) {
                    out = List.of();
                }
                // A condition or selector that drops this source keeps it here: a superset only costs a copy.
                if (out.isEmpty()) next.add(src);
                else next.addAll(out);
                if (next.size() > CommandWalk.MAX_FORKS) {
                    plan.unrecorded = true;
                    return plan;
                }
            }
            sources = next;
        }
        EffectTable t = table.get();
        EffectTable.Match match = t.lookup(CommandWalk.path(parsed));
        EffectTable.Recorded how = t.recorded(match);
        switch (how) {
            // A boss bar is what players are shown, so its kind is chat; but it stays.
            case NOTHING -> {
                if (!match.entry().kind(EffectTable.Target.NONE).equals(ua.zentix.almighty.policy.effect.Effect.READ)) shared(plan, ctx.getSource().getServer(), CommandWalk.path(parsed), lastBuilt);
            }
            case SETTINGS -> {
                // One the list knows is the list's, whatever the lane calls it.
                CommandZones.Shape shape = CommandZones.shape(parsed, t);
                if (!shared(plan, ctx.getSource().getServer(), CommandWalk.path(parsed), lastBuilt)
                        || shape != null && shape.global() != null && shape.global().startsWith("worldborder")) settings(plan, shape, sources);
                scores(plan, last, lastBuilt, sources, inFunction, moved);
            }
            // What it leads to stays, what it set goes back (the border's damage hurts whoever is outside).
            case PARTIAL -> {
                plan.unrestorable = true;
                shared(plan, ctx.getSource().getServer(), CommandWalk.path(parsed), lastBuilt);
            }
            case UNRECORDED -> plan.unrecorded = true;
            case BOX, AT, PLAYERS -> {
                if (inFunction && moved || plan.unrecorded) {
                    plan.unrecorded = true;
                    break;
                }
                // The command changes what the entry calls journal only partly (clone: what flows out of it).
                EffectTable.Entry e = match.entry();
                if (how != EffectTable.Recorded.PLAYERS
                        && t.undoable(match, EffectTable.Target.NONE, e.kind(EffectTable.Target.NONE)) == EffectTable.Undoable.PARTIAL) {
                    plan.unrestorable = true;
                }
                switch (how) {
                    case BOX -> boxes(plan, last, lastBuilt, sources, e.box());
                    case AT -> ats(plan, last, lastBuilt, sources, e.at());
                    default -> players(plan, lastBuilt, sources, t, match);
                }
            }
        }
        return plan;
    }

    private static void boxes(Plan plan, CommandContext<CommandSourceStack> last, CommandContextBuilder<CommandSourceStack> built,
                              List<CommandSourceStack> sources, List<String> box) {
        for (ParsedCommandNode<CommandSourceStack> n : last.getNodes()) {
            // A copy into or out of another dimension (clone from|to) names its levels by argument: not recorded.
            if (n.getNode() instanceof ArgumentCommandNode<CommandSourceStack, ?> a && CommandTree.type(a) instanceof DimensionArgument) {
                plan.unrecorded = true;
                return;
            }
        }
        Set<String> names = last.getNodes().stream().map(n -> n.getNode().getName()).collect(java.util.stream.Collectors.toSet());
        String[] args = new String[box.size()];
        for (int i = 0; i < args.length; i++) {
            args[i] = EffectTable.Entry.argument(box.get(i), names);
            if (args[i] == null) {
                plan.unrecorded = true;
                return;
            }
        }
        for (CommandSourceStack src : sources) {
            BlockPos a, b;
            try {
                a = last.getArgument(args[0], Coordinates.class).getBlockPos(src);
                if (built.getArguments().get(args[1]).getResult() instanceof ResourceLocation template) {
                    Box placed = placed(src.getLevel(), template, a, built);
                    if (placed == null) continue;
                    // Vanilla checks that the template's place is loaded before it turns it: what lies outside is not copied.
                    if (!loaded(placed)) plan.unrecorded = true;
                    if (!plan.box(placed)) return;
                    continue;
                }
                b = last.getArgument(args[1], Coordinates.class).getBlockPos(src);
            } catch (RuntimeException e) {
                plan.unrecorded = true;
                return;
            }
            Box first = new Box(src.getLevel(), Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()),
                    Math.max(a.getX(), b.getX()), Math.max(a.getY(), b.getY()), Math.max(a.getZ(), b.getZ()));
            if (!plan.box(first)) return;
            if (args.length > 2) {
                // The destination: the source box's size from its lower corner (clone).
                BlockPos d = last.getArgument(args[2], Coordinates.class).getBlockPos(src);
                if (!plan.box(new Box(src.getLevel(), d.getX(), d.getY(), d.getZ(), d.getX() + first.x1 - first.x0, d.getY() + first.y1 - first.y0,
                        d.getZ() + first.z1 - first.z0))) return;
            }
        }
    }

    private static boolean loaded(Box box) {
        for (int x = box.x0() >> 4; x <= box.x1() >> 4; x++) {
            for (int z = box.z0() >> 4; z <= box.z1() >> 4; z++) if (box.level().getChunkSource().getChunkNow(x, z) == null) return false;
        }
        return true;
    }

    /**
     * The box a structure template fills from {@code at}, turned and mirrored as the command's arguments say (#563); null when
     * there is no such template (the command fails). Read as the command itself reads it: vanilla keeps it loaded for it.
     */
    private static Box placed(ServerLevel level, ResourceLocation id, BlockPos at, CommandContextBuilder<CommandSourceStack> built) {
        var template = Mc.templates(level.getServer()).get(id).orElse(null);
        if (template == null) return null;
        var turned = new net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings();
        for (ParsedArgument<CommandSourceStack, ?> a : built.getArguments().values()) {
            if (a.getResult() instanceof net.minecraft.world.level.block.Rotation r) turned.setRotation(r);
            if (a.getResult() instanceof net.minecraft.world.level.block.Mirror m) turned.setMirror(m);
        }
        var b = template.getBoundingBox(turned, at);
        return new Box(level, b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ());
    }

    /** The lane's setting the command changes, wherever it runs (a border is its dimension's on 26.x). */
    private static void settings(Plan plan, CommandZones.Shape shape, List<CommandSourceStack> sources) {
        if (shape == null || shape.global() == null) return;
        for (CommandSourceStack src : sources) plan.settings.add(Globals.kind(shape.global(), Mc.id(src.getLevel().dimension()).toString()));
    }

    /** Whatever else a server shares that a command of {@code path} may change; a boss bar's kind is chat, but it stays. False: nothing. */
    private static boolean shared(Plan plan, MinecraftServer server, List<String> path, CommandContextBuilder<CommandSourceStack> built) {
        var fields = SharedSettings.of(path);
        if (fields.isEmpty()) return false;
        SharedSettings.Named named = new SharedSettings.Named();
        named.add(path, built.getArguments().values());
        // Known before it runs, as its decision says it (policy/effect/EffectReader).
        if (!SharedSettings.keeps(server, path, named)) plan.unrestorable = true;
        plan.shared.addAll(fields);
        plan.named.add(named);
        return true;
    }

    /** What the command did to the settings {@code before} it. */
    private static void record(MinecraftServer server, Journal.Change change, List<Globals.Recorded> before) {
        for (Globals.Recorded was : before) {
            String after = Globals.fingerprint(server, was.kind());
            if (!after.equals(was.after())) change.setting(was, after);
        }
    }

    /**
     * Whose scores the arguments of {@code c} name, and in which objectives. A selector is not known before the command where
     * it picks at random or lines before it ({@code inFunction}) may change whom it matches, nor is a source these may have
     * {@code moved}.
     */
    private static void scores(Plan plan, CommandContext<CommandSourceStack> c, CommandContextBuilder<CommandSourceStack> built,
                               List<CommandSourceStack> sources, boolean inFunction, boolean moved) {
        boolean named = false, objective = false;
        for (ParsedArgument<CommandSourceStack, ?> a : built.getArguments().values()) {
            if (!(a.getResult() instanceof ScoreHolderArgument.Result)) continue;
            named = true;
            if (a.getResult() instanceof ScoreHolderArgument.SelectorResult s
                    && (inFunction || random(((ua.zentix.almighty.mixin.ScoreHolderSelectorAccess) (Object) s).almighty$selector()))
                    || inFunction && moved) {
                plan.unrecorded = true;
                continue;
            }
            for (CommandSourceStack src : sources) for (var holder : Mc.scoreHolders(a.getResult(), src)) plan.holders.putIfAbsent(holder.getScoreboardName(), holder);
        }
        if (!named) return;
        for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
            if (n.getNode() instanceof ArgumentCommandNode<CommandSourceStack, ?> a
                    && CommandTree.type(a) instanceof net.minecraft.commands.arguments.ObjectiveArgument) {
                objective = true;
                plan.objectives.add(built.getArguments().get(a.getName()).getResult().toString());
            }
        }
        // scoreboard players reset <holder>: every score they have.
        if (!objective) plan.everyObjective = true;
    }

    /** The scores {@code plan} names as they stand, or null when they are more than one change records ({@link Journal#SETTINGS_MAX}). */
    private static Map<ScoreAt, Globals.Score> scores(MinecraftServer server, Plan plan) {
        if (plan.holders.size() > Journal.SETTINGS_MAX) return null;
        var board = server.getScoreboard();
        List<Objective> named = plan.objectives.stream().map(board::getObjective).filter(java.util.Objects::nonNull).toList();
        Map<ScoreAt, Globals.Score> out = new LinkedHashMap<>();
        for (var holder : plan.holders.values()) {
            for (Objective o : plan.everyObjective ? board.listPlayerScores(holder).keySet() : named) {
                Globals.Score score = Globals.score(server, holder, o);
                if (score != null) out.put(new ScoreAt(holder, o), score);
            }
            if (out.size() > Journal.SETTINGS_MAX) return null;
        }
        return out;
    }

    /** One holder's place in one objective. */
    private record ScoreAt(ScoreHolder holder, Objective objective) {}

    /** The scores that differ from {@code before} go into {@code change}. */
    private static void record(MinecraftServer server, Journal.Change change, Plan plan, Map<ScoreAt, Globals.Score> before) {
        Map<ScoreAt, Globals.Score> now = before == null ? null : scores(server, plan);
        if (now == null) {
            change.unrecorded();
            return;
        }
        Set<ScoreAt> places = new LinkedHashSet<>(before.keySet());
        places.addAll(now.keySet());
        for (ScoreAt at : places) {
            Globals.Score was = before.get(at), is = now.get(at);
            // Gone with its objective, which comes back with it.
            String in = "objective " + at.objective().getName();
            if (is == null && server.getScoreboard().getObjective(at.objective().getName()) == null && SharedSettings.covers(plan.shared, in)) continue;
            Globals.Recorded back = was == null ? Globals.noScore(at.holder(), at.objective()) : was.back();
            String after = is == null ? "absent" : is.back().after();
            // The game's own to write (health): no command brings it back.
            boolean games = back.restore().isEmpty();
            if (was != null && was.loses(is) || games && is == null) change.unrecorded();
            boolean closed = was != null && was.open() && is != null && !is.open();
            if (!games && (closed || !back.after().equals(after))) change.setting(back, after);
        }
    }

    private static void ats(Plan plan, CommandContext<CommandSourceStack> last, CommandContextBuilder<CommandSourceStack> built,
                            List<CommandSourceStack> sources, String at) {
        Set<String> names = last.getNodes().stream().map(n -> n.getNode().getName()).collect(java.util.stream.Collectors.toSet());
        String arg = EffectTable.Entry.argument(at, names);
        boolean ownId = built.getArguments().values().stream().anyMatch(a -> a.getResult() instanceof CompoundTag t && t.contains("UUID"));
        for (CommandSourceStack src : sources) {
            // A spawn without the argument happens where its source stands.
            Vec3 p = arg == null ? src.getPosition() : last.getArgument(arg, Coordinates.class).getPosition(src);
            plan.ats.add(new At(src.getLevel(), p, ownId));
        }
    }

    private static void players(Plan plan, CommandContextBuilder<CommandSourceStack> last, List<CommandSourceStack> sources, EffectTable t,
                                EffectTable.Match match) {
        boolean named = false;
        for (ParsedArgument<CommandSourceStack, ?> a : last.getArguments().values()) {
            if (PlayerState.acts(a.getResult())) plan.unrestorable = true;
            if (!(a.getResult() instanceof EntitySelector s)) continue;
            named = true;
            if (random(s)) {
                plan.allPlayers = true;
                continue;
            }
            for (CommandSourceStack src : sources) {
                List<? extends Entity> found;
                try {
                    found = s.findEntities(src);
                } catch (CommandSyntaxException e) {
                    continue;
                }
                for (Entity e : found) {
                    if (e instanceof ServerPlayer p && !(p instanceof ua.zentix.almighty.bot.BotPlayer)) {
                        plan.players.put(p.getUUID(), p);
                    } else if (t.undoable(match, EffectTable.Target.ENTITIES, match.entry().kind(EffectTable.Target.ENTITIES)) != EffectTable.Undoable.JOURNAL) {
                        // A mob's or a bot's slots are not recorded: undo does not give them back.
                        plan.unrestorable = true;
                    }
                }
            }
        }
        // Whoever runs it too: a bare clear acts on them, and in tp Bob the player named is only where they go.
        for (CommandSourceStack src : sources) {
            if (src.getEntity() instanceof ServerPlayer p) plan.players.put(p.getUUID(), p);
            else if (!named && src.getEntity() != null) plan.unrestorable = true;
        }
        UUID asker = Journal.current() == null ? null : Journal.current().requester;
        for (EffectTable.Target who : List.of(EffectTable.Target.SELF, EffectTable.Target.OTHERS)) {
            boolean there = plan.allPlayers || plan.players.keySet().stream().anyMatch(p -> p.equals(asker) == (who == EffectTable.Target.SELF));
            // Only some of it comes back (a move once they have walked on, a mode with what was done in it, an effect on another).
            if (there && t.undoable(match, who, match.entry().kind(who)) != EffectTable.Undoable.JOURNAL) plan.unrestorable = true;
        }
    }

    /** Whether a selector picks at random ({@code @r}, {@code sort=random}): who it picks now is not who it picks when run. */
    private static boolean random(EntitySelector s) {
        return ((ua.zentix.almighty.mixin.EntitySelectorAccess) s).almighty$order() == EntitySelectorParser.ORDER_RANDOM;
    }

    /** Copy what {@code plan} names now; the recording records what changed when {@code after} is called. */
    private static CommandRunner.Recording start(MinecraftServer server, Journal.Change change, Plan plan) {
        // A command that never ran (a typo, a refusal) changed nothing: only one that ran marks the change.
        if (plan.empty()) {
            if (!plan.unrestorable && !plan.unrecorded) return null;
            return (ran, answered) -> {
                if (ran && plan.unrecorded || answered && plan.storesUnrecorded) change.unrecorded();
                if (ran && plan.unrestorable) change.unrestorable();
            };
        }
        List<Copy> copies = copies(plan.boxes);
        Map<At, Set<UUID>> around = new LinkedHashMap<>();
        for (At at : plan.ats) {
            Set<UUID> there = new HashSet<>();
            for (Entity e : at.level().getEntities((Entity) null, at.area(), e -> true)) there.add(e.getUUID());
            around.put(at, there);
        }
        Collection<ServerPlayer> targets = plan.allPlayers ? server.getPlayerList().getPlayers() : plan.players.values();
        List<PlayerSnapshot.Live> players = PlayerSnapshot.capture(targets);
        Map<ScoreAt, Globals.Score> scores = plan.holders.isEmpty() ? null : scores(server, plan);
        List<Globals.Recorded> settings = plan.settings.stream().map(k -> Globals.before(server, k)).filter(java.util.Objects::nonNull).toList();
        // A setting nothing here can set back (a mod's or a datapack's own, another dimension's clock).
        boolean unknown = settings.size() < plan.settings.size();
        Map<String, SharedSettings.Value> shared = SharedSettings.read(server, plan.shared, plan.named);
        Copied copied = new Copied(copies);
        WRITING.get().push(copied);
        return (ran, answered) -> {
            WRITING.get().remove(copied);
            if (ran && (plan.unrecorded || unknown) || answered && plan.storesUnrecorded) change.unrecorded();
            if (ran && plan.unrestorable) change.unrestorable();
            for (Copy c : copies) c.record(change);
            Set<UUID> seen = new HashSet<>();
            around.forEach((at, before) -> {
                String dim = Mc.id(at.level().dimension()).toString();
                for (Entity e : at.level().getEntities((Entity) null, at.area(), e -> true)) {
                    if (before.contains(e.getUUID()) || PlayerSnapshot.gift(e, players)) continue;
                    summoned(change, dim, e, at.ownId(), seen);
                    for (Entity p : e.getIndirectPassengers()) summoned(change, dim, p, at.ownId(), seen);
                }
            });
            PlayerSnapshot.record(server, change, players);
            record(server, change, settings);
            SharedSettings.record(server, change, plan.shared, plan.named, shared, () -> {
                // Forks before a failing one have written.
                if (scores != null || !plan.holders.isEmpty() && (ran || answered && plan.stores)) record(server, change, plan, scores);
            });
        };
    }

    private static void summoned(Journal.Change change, String dim, Entity e, boolean ownId, Set<UUID> seen) {
        if (e instanceof Player || !seen.add(e.getUUID())) return;
        // A passenger's NBT lies inside its vehicle's and may choose a UUID too: never taken as proof.
        change.summoned(dim, e, ownId || e.isPassenger());
    }

    /** The boxes as copies, each position once (boxes of one level may overlap: a clone onto itself, two forks). */
    private static List<Copy> copies(List<Box> boxes) {
        List<Copy> out = new ArrayList<>();
        Map<ServerLevel, LongOpenHashSet> seen = boxes.size() > 1 ? new java.util.IdentityHashMap<>() : null;
        for (Box b : boxes) out.add(new Copy(b, seen == null ? null : seen.computeIfAbsent(b.level(), k -> new LongOpenHashSet())));
        return out;
    }

    /** One box as it stood before the command: state ids (-1: not copied) and block entity data by index. */
    private static final class Copy {
        final Box box;
        final String dim;
        final int[] states;
        final Long2ObjectOpenHashMap<CompoundTag> tags = new Long2ObjectOpenHashMap<>();

        Copy(Box box, LongOpenHashSet seen) {
            this.box = box;
            this.dim = Mc.id(box.level().dimension()).toString();
            this.states = new int[(int) box.size()];
            java.util.Arrays.fill(states, -1);
            each((chunk, p, i) -> {
                if (seen != null && !seen.add(p.asLong())) return;
                BlockState s = chunk.getBlockState(p);
                states[i] = Block.getId(s);
                if (!s.hasBlockEntity()) return;
                // IMMEDIATE: a chunk's pending block entity (worldgen loot) is made now, as the command would.
                BlockEntity be = chunk.getBlockEntity(p, LevelChunk.EntityCreationType.IMMEDIATE);
                if (be != null) tags.put(i, be.saveWithFullMetadata(box.level().registryAccess()));
            });
        }

        private interface Visit {
            void at(LevelChunk chunk, BlockPos.MutableBlockPos p, int index);
        }

        /** Every position of the box in a loaded chunk: vanilla's block commands refuse unloaded places, so nothing is written there. */
        private void each(Visit visit) {
            ServerLevel level = box.level();
            BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
            int y0 = Math.max(box.y0(), Mc.minBuildHeight(level)), y1 = Math.min(box.y1(), Mc.maxBuildHeight(level) - 1);
            for (int x = box.x0(); x <= box.x1(); x++) {
                for (int z = box.z0(); z <= box.z1(); z++) {
                    LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
                    if (chunk == null) continue;
                    for (int y = y0; y <= y1; y++) visit.at(chunk, p.set(x, y, z), index(x, y, z));
                }
            }
        }

        /** Whether it was copied: what stood in a chunk that was not loaded was not. */
        boolean holds(ServerLevel level, BlockPos p) {
            return box.level() == level && box.contains(p) && states[index(p.getX(), p.getY(), p.getZ())] >= 0;
        }

        int index(int x, int y, int z) {
            int sy = box.y1() - box.y0() + 1, sz = box.z1() - box.z0() + 1;
            return ((x - box.x0()) * sz + (z - box.z0())) * sy + (y - box.y0());
        }

        /** What changed since the copy, into {@code change}: block writes (types 2/3, 8) and block entity edits (type 10). */
        void record(Journal.Change change) {
            var registries = box.level().registryAccess();
            each((chunk, p, i) -> {
                if (states[i] < 0) return;
                BlockState now = chunk.getBlockState(p);
                boolean changed = Block.getId(now) != states[i];
                CompoundTag before = tags.get(i);
                if (!changed && before == null) return;
                BlockEntity be = now.hasBlockEntity() ? chunk.getBlockEntity(p, LevelChunk.EntityCreationType.CHECK) : null;
                BlockPos at = p.immutable();
                try {
                    if (changed) {
                        change.record(dim, at, Block.stateById(states[i]), now, before);
                        if (be instanceof net.minecraft.world.Container c) change.left(dim, at, Fingerprints.contents(registries, c));
                    } else if (be != null) {
                        CompoundTag after = be.saveWithFullMetadata(registries);
                        if (before.equals(after)) return;
                        if (!change.covers(dim, at)) change.beforeEdit(dim, at, before);
                        change.afterEdit(dim, at, after);
                    }
                } catch (RuntimeException e) {
                    change.unrecorded();
                    LOG.warn("Almighty journal: could not record {}: {}", at, e.toString());
                }
            });
        }
    }
}
