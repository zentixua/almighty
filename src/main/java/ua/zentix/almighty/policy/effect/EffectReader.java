package ua.zentix.almighty.policy.effect;

import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.OwnableEntity;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.world.Dims;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Reads one command's {@link Effect} from vanilla's parse (feedback F4, design 2.3), on the server thread, with the
 * source the command will run with: the literal path of the command that runs (aliases resolved), every entity
 * selector and game-profile argument resolved per {@code execute} fork ({@link CommandWalk}) and sorted into the
 * requester's own (themself, their tamed animals, a vehicle they ride), other players' (another player, their pets,
 * a named mob: someone's), and other entities (mobs, the GM's bots, a named mob summoned for the requester); the kind from the {@link EffectTable}; two kinds
 * the table cannot know from a path: a harmful effect on another player (a short prank or lasting harm, design 2.2)
 * and a summoned explosive ({@code #almighty:explosive}: TNT, end crystals, fireballs). A mod command's plain or
 * greedy string arguments may name anyone: its targets are unknown.
 */
public final class EffectReader {
    public static final TagKey<EntityType<?>> EXPLOSIVE = TagKey.create(Registries.ENTITY_TYPE, ResourceLocation.fromNamespaceAndPath(Almighty.ID, "explosive"));
    /** Blocks that are an explosion waiting for a spark (G65: TNT a command, a build or a bot places). */
    public static final TagKey<net.minecraft.world.level.block.Block> EXPLOSIVE_BLOCK = TagKey.create(Registries.BLOCK,
            ResourceLocation.fromNamespaceAndPath(Almighty.ID, "explosive"));
    /** A creeper's own radius when NBT ignites it without naming one. */
    static final double CREEPER_SIZE = 3;
    /** Harmful effects that are harm on another player whatever their length (design 2.2: not a prank; instant damage). */
    public static final TagKey<MobEffect> HARM = TagKey.create(Registries.MOB_EFFECT, ResourceLocation.fromNamespaceAndPath(Almighty.ID, "harm"));
    /** Harmful effects that are harm on another player above level I (wither, poison). */
    public static final TagKey<MobEffect> HARM_ABOVE_ONE = TagKey.create(Registries.MOB_EFFECT,
            ResourceLocation.fromNamespaceAndPath(Almighty.ID, "harm_above_one"));
    /** Effects that lift their target, harm when long and strong enough for a deadly fall (G94; levitation). */
    public static final TagKey<MobEffect> LIFTS = TagKey.create(Registries.MOB_EFFECT, ResourceLocation.fromNamespaceAndPath(Almighty.ID, "lifts"));
    /** Living entity types that are no mob: never counted toward the live-mob limits (armor stands). */
    public static final TagKey<EntityType<?>> NOT_A_MOB = TagKey.create(Registries.ENTITY_TYPE, ResourceLocation.fromNamespaceAndPath(Almighty.ID, "not_a_mob"));
    /** A harmful effect on another player lasting longer than this is harm, not a prank (design 2.2). */
    static final int PRANK_SECONDS = 30;

    private EffectReader() {}

    /**
     * The effect of {@code command} run with {@code source} for {@code requester} (null: the agent unasked, so every
     * player is someone else). {@code isBot}: the GM's bots, which are entities, not players.
     */
    public static Effect read(MinecraftServer server, CommandSourceStack source, String command, UUID requester, Predicate<String> isBot,
                              EffectTable table) {
        var dispatcher = ua.zentix.almighty.platform.CommandTree.of(server);
        String text = ua.zentix.almighty.policy.CommandWalk.unslash(command);
        String refusal = null;
        ContentLimits.Amounts amounts = ContentLimits.Amounts.NONE;
        Map<String, String> content = Map.of();
        try {
            var checked = ContentLimits.check(dispatcher, server, source, text, table);
            amounts = checked.value();
            content = checked.found();
        } catch (RpcException e) {
            refusal = e.getMessage();
        }
        // Its player is away (#693): without an entity @s and a target left out are nobody, yet it is judged as theirs, as
        // while they are here (attribute @s … base set: self.creative, of nobody a read).
        boolean away = requester != null && ua.zentix.almighty.policy.Logins.player(server, requester) == null;
        Map<UUID, String> others = new LinkedHashMap<>();
        boolean[] seen = new boolean[4]; // by Target ordinal
        boolean[] unknown = {false};
        List<int[]> places = new ArrayList<>();
        List<Effect.At> targetPlaces = new ArrayList<>();
        boolean[] hitsPlayers = {false};
        long[] explosives = {0};
        Object[] effect = {null, null, null}; // MobEffect holder, seconds, amplifier
        boolean[] infinite = {false};
        boolean[] targeted = {false};
        // E3.8: what the journal does not record although the entry says journal: a slot outside a player's own
        // inventory (the ender chest).
        boolean[] playerTarget = {false};
        boolean[] oddSlot = {false};
        // Undo reverts only what the GM's own operations recorded: of the entities a command acts on only online
        // players (not GM bots) are journaled (their snapshots). A pet, a named mob, a vehicle, a bot or any other
        // entity it changes is not put back, whoever's it is.
        boolean[] entityChanged = {false};
        // Whether another player or what is theirs is changed, not only named as where it lands or what it faces (a
        // visit: tp @s Bob). Undo cannot restore a visit either, but it lands on the requester, not on Bob.
        boolean[] othersChanged = {false};
        List<String> segments = new ArrayList<>();
        java.util.Set<String> also = new java.util.LinkedHashSet<>();
        // G102: kinds of what an execute store writes into (an entity's data), beside the command's own kind.
        List<Stored> stored = new ArrayList<>();
        // Numeric arguments by name, summed over forks (a table's size argument, F9), and mobs summoned with AI.
        Map<String, Double> numbers = new java.util.HashMap<>();
        long[] live = {0};
        Object[] summoned = {null};
        double[] nbtSize = {0};
        // G65: a summoned explosive is counted by its type; its NBT then only names the size (review of #476).
        boolean[] explosiveSummon = {false};
        boolean[] tntBlock = {false};
        // Fire or a fluid it places: what spreads or flows on later ticks is no write of the command's own, so undo
        // cannot take it back. A falling block is not: building with sand is ordinary, and where it lands is a block
        // the undo leaves (kept), never one it duplicates.
        boolean[] spreads = {false};
        // #574: the dimension a clone copies from (clone from <dimension>), else where it runs.
        Object[] cloneFrom = {null};
        // #562: a data modify's target path when it writes a carried block state (BlockState, BlockState.Name).
        String[] statePath = {null};
        // G74: a place below the world's floor (a move there is a death in the void); G77: a negative amount.
        boolean[] belowWorld = {false};
        boolean[] negative = {false};
        // G114: the block a setblock or fill writes (lava, fire or stone where someone stands kills them).
        net.minecraft.world.level.block.state.BlockState[] placed = {null};
        // A fill's replace filter: only positions it matches are written.
        Object[] filter = {null};
        // G110: a border command's distance as written (signed: add -100 shrinks).
        double[] distance = {Double.NaN};
        // Its arguments in plain words (Effect.Arg), in order: what questions, receipts and the memory's log say of it.
        Map<String, Effect.Arg> args = new LinkedHashMap<>();
        // The blocks it writes that whoever is asked about it reads by name.
        Effect.Unusual unusual = new Effect.Unusual(new java.util.TreeSet<>(), new java.util.TreeSet<>());
        CommandWalk.Walked w;
        try {
            w = CommandWalk.walk(dispatcher, CommandWalk.full(source), text, new CommandWalk.Visitor() {
                @Override
                public void literal(String literal, CommandWalk.Step at) {
                    if (!at.inExecute() && literal.equals("infinite")) infinite[0] = true;
                    if (at.inExecute()) {
                        if ("on".equals(at.beforeLast())) args.put("execute.on", Effect.Arg.text(literal));
                        else if (EXECUTE_OTHER.contains(literal)) args.putIfAbsent("execute.other", Effect.Arg.text(literal));
                    }
                }

                @Override
                public void argument(String name, Object v, StringRange range, CommandWalk.Step at) {
                    if (v instanceof EntitySelector sel && mayHitPlayers(sel) || v instanceof GameProfileArgument.Result) hitsPlayers[0] = true;
                    if (v instanceof Holder<?> h && h.value() instanceof EntityType<?>) {
                        @SuppressWarnings("unchecked") Holder<EntityType<?>> type = (Holder<EntityType<?>>) h;
                        if (type.is(EXPLOSIVE)) explosives[0] += at.sources().size();
                        explosiveSummon[0] = type.is(EXPLOSIVE);
                        // A living entity type (mobs; villagers and golems are MISC but alive): it counts toward the live caps
                        // unless NoAI. Not an item, arrow, boat or TNT. Every summon resets which one a NoAI tag belongs to.
                        summoned[0] = null;
                        if (net.minecraft.world.entity.ai.attributes.DefaultAttributes.hasSupplier(type.value()) && !type.is(NOT_A_MOB)) {
                            live[0] += at.sources().size();
                            summoned[0] = (long) at.sources().size();
                        }
                        // execute summon <type>: the summon is the call's too, whatever runs after it.
                        if (at.inExecute()) also.add(type.is(EXPLOSIVE) ? "world.explosive" : "spawn");
                    }
                    // G65: an explosive block (TNT) a setblock or fill places is an explosion waiting for a spark.
                    if (v instanceof net.minecraft.commands.arguments.blocks.BlockInput b && b.getState().is(EXPLOSIVE_BLOCK)) {
                        explosives[0] += Math.max(1, at.sources().size());
                        tntBlock[0] = true;
                        also.add("world.explosive");
                    }
                    // G65: an entity's NBT that explodes (explosive passengers, an ignited creeper, a radius or power).
                    if (v instanceof net.minecraft.nbt.CompoundTag tag) {
                        double blast = explosiveNbt(server, tag, 0);
                        if (blast >= 0) {
                            if (!explosiveSummon[0]) explosives[0] += Math.max(1, at.sources().size());
                            nbtSize[0] = Math.max(nbtSize[0], blast);
                            also.add("world.explosive");
                        }
                    }
                    // #562: a falling block (or a passenger) carrying fire, a fluid or TNT lands as that block: it
                    // spreads, flows or explodes on later ticks as the same block placed by setblock would.
                    if (v instanceof net.minecraft.nbt.CompoundTag tag) {
                        int carried = carriedBlocks(server, tag, 0);
                        if ((carried & SPREADING) != 0) spreads[0] = true;
                        if ((carried & EXPLODING) != 0) {
                            explosives[0] += Math.max(1, at.sources().size());
                            also.add("world.explosive");
                        }
                    }
                    // #562: data modify entity <e> BlockState[.Name] set value <v>: the same block carried, written in parts.
                    if (v instanceof net.minecraft.commands.arguments.NbtPathArgument.NbtPath np && name.equals("targetPath") && !at.inExecute()) {
                        String path = np.toString();
                        statePath[0] = path.equals("BlockState") || path.startsWith("BlockState.") ? path : null;
                    }
                    if (v instanceof net.minecraft.nbt.Tag value && name.equals("value") && statePath[0] != null) {
                        net.minecraft.nbt.CompoundTag state = null;
                        if (statePath[0].equals("BlockState") && value instanceof net.minecraft.nbt.CompoundTag c) state = c;
                        else if (statePath[0].equals("BlockState.Name") || statePath[0].equals("BlockState.id")) {
                            state = new net.minecraft.nbt.CompoundTag();
                            state.put(statePath[0].substring("BlockState.".length()), value.copy());
                        }
                        if (state != null) {
                            net.minecraft.nbt.CompoundTag carrier = new net.minecraft.nbt.CompoundTag();
                            carrier.put("BlockState", state);
                            int carried = carriedBlocks(server, carrier, 0);
                            if ((carried & SPREADING) != 0) spreads[0] = true;
                            if ((carried & EXPLODING) != 0) {
                                explosives[0] += Math.max(1, at.sources().size());
                                also.add("world.explosive");
                            }
                        }
                    }
                    if (v instanceof net.minecraft.nbt.CompoundTag tag && summoned[0] instanceof Long forks) {
                        // summon <mob> <pos> {NoAI:1b}: the mob just summoned stands still and costs the server little.
                        if (Mc.bool(tag, "NoAI")) live[0] -= forks;
                        summoned[0] = null;
                    }
                    // A negative size never offsets another strike's.
                    if (v instanceof Number n && !at.inExecute() && name.equals("distance")) distance[0] = n.doubleValue();
                    if (v instanceof net.minecraft.commands.arguments.blocks.BlockInput b && !at.inExecute()) placed[0] = b.getState();
                    if (v instanceof net.minecraft.commands.arguments.blocks.BlockInput b && spreads(b.getState())) spreads[0] = true;
                    if (v instanceof net.minecraft.commands.arguments.blocks.BlockInput b) unusual(b.getState(), blockData(server, range.get(text)), unusual);
                    if (name.equals("filter") && !at.inExecute()) filter[0] = v;
                    if (name.equals("sourceDimension")) cloneFrom[0] = Mc.dimensionId(v);
                    if (v instanceof Number n && !at.inExecute()) numbers.merge(name, Math.max(0, n.doubleValue()) * Math.max(1, at.sources().size()), Double::sum);
                    if (at.inExecute()) {
                        // Who an execute runs it as or at, in plain words (not "positioned as" or "rotated as": a place).
                        String sub = at.last(), before = at.beforeLast();
                        if (v instanceof EntitySelector s && ("at".equals(sub) || "as".equals(sub) && !"positioned".equals(before) && !"rotated".equals(before))) {
                            Effect.Who who = who(s, at.sources(), requester, isBot);
                            args.merge("execute." + sub, new Effect.Arg(range.get(text), false, who),
                                    (a, b) -> new Effect.Arg(a.text() + ", " + b.text(), false, a.who().plus(b.who())));
                        }
                        // G102, G106: execute store result|success <entity|score|storage|bossbar> <its target>: a write
                        // there whatever runs after run, read as the command that writes it (data modify entity on that
                        // entity, with its owner, place and claim; scoreboard players set; data modify storage; bossbar
                        // set). Only the store's own first argument (an if entity's selector is a read).
                        String into = storeInto(name, at.literals());
                        if (into != null && !into.equals("entity")) {
                            List<String> path = switch (into) {
                                case "score" -> List.of("scoreboard", "players", "set");
                                case "storage" -> List.of("data", "modify", "storage");
                                default -> List.of("bossbar", "set");
                            };
                            EffectTable.Match store = table.lookup(path);
                            if (store != null) stored.add(new Stored(store, EffectTable.Target.NONE));
                            holders(v, at.sources(), requester, isBot, others, new boolean[seen.length]);
                        }
                        // G107: execute if|unless function <f> runs that function as its condition: read as the
                        // function command it is (mods: never above the player's own level).
                        List<String> lits = at.literals();
                        if ("function".equals(at.last()) && lits.size() >= 2
                                && (lits.get(lits.size() - 2).equals("if") || lits.get(lits.size() - 2).equals("unless"))) {
                            EffectTable.Match fn = table.lookup(List.of("function"));
                            if (fn != null) stored.add(new Stored(fn, EffectTable.Target.NONE));
                        }
                        // G122: an execute condition on an entity (if|unless entity, items entity, data entity) reads
                        // it as data get entity does: another player's whereabouts or things are others.observe.
                        if (v instanceof EntitySelector s && into == null && "entity".equals(at.last())
                                && (lits.contains("if") || lits.contains("unless"))) {
                            boolean[] readSeen = new boolean[4];
                            for (CommandSourceStack src : at.sources()) {
                                try {
                                    for (Entity e : s.findEntities(src)) whom(e, requester, isBot, others, readSeen);
                                } catch (CommandSyntaxException ex) {
                                    // A selector the source may not use matches nothing when it runs either.
                                }
                            }
                            EffectTable.Match read = table.lookup(List.of("data", "get", "entity"));
                            if (read != null) {
                                for (EffectTable.Target t : EffectTable.Target.values()) if (readSeen[t.ordinal()]) stored.add(new Stored(read, t));
                            }
                        }
                        if (v instanceof EntitySelector s && "entity".equals(into)) {
                            boolean[] storeSeen = new boolean[4];
                            for (CommandSourceStack src : at.sources()) {
                                try {
                                    if (away && self(s, src)) storeSeen[EffectTable.Target.SELF.ordinal()] = true;
                                    for (Entity e : s.findEntities(src)) {
                                        whom(e, requester, isBot, others, storeSeen);
                                        if (!(e instanceof net.minecraft.server.level.ServerPlayer) && targetPlaces.size() < MAX_TARGET_PLACES) {
                                            BlockPos where = e.blockPosition();
                                            targetPlaces.add(new Effect.At(Dims.id((net.minecraft.server.level.ServerLevel) e.level()), where.getX(), where.getY(), where.getZ()));
                                        }
                                    }
                                } catch (CommandSyntaxException ex) {
                                    // A selector the source may not use matches nothing when it runs either.
                                }
                            }
                            EffectTable.Match store = table.lookup(List.of("data", "modify", "entity"));
                            if (store != null) {
                                for (EffectTable.Target t : EffectTable.Target.values()) if (storeSeen[t.ordinal()]) stored.add(new Stored(store, t));
                            }
                        }
                        return;
                    }
                    if (v instanceof net.minecraft.world.level.GameType mode) {
                        // gamemode creative|spectator: the mode is an argument, not a literal; the table names it.
                        segments.add(mode.getName());
                    }
                    if (v instanceof EntitySelector || v instanceof GameProfileArgument.Result) targeted[0] = true;
                    if (!(v instanceof EntitySelector || v instanceof GameProfileArgument.Result || v instanceof Coordinates)) args.put(name, Effect.Arg.text(range.get(text)));
                    // Whose score it is (#576): theirs by name, though the right stays the entry's kind (world.rules).
                    if (v instanceof net.minecraft.commands.arguments.ScoreHolderArgument.Result) {
                        targeted[0] = true;
                        boolean[] theirs = new boolean[seen.length];
                        holders(v, at.sources(), requester, isBot, others, theirs);
                        for (int k = 0; k < seen.length; k++) seen[k] |= theirs[k];
                        if (theirs[EffectTable.Target.OTHERS.ordinal()]) othersChanged[0] = true;
                    }
                    // A slot outside a player's own inventory, or one this reader cannot resolve (26.3's slot sources).
                    if ((name.equals("slot") || name.equals("slots")) && !(v instanceof Integer sl && snapshotSlot(sl))) oddSlot[0] = true;
                    if (v instanceof EntitySelector s) {
                        Whom words = new Whom(!s.usesSelector());
                        for (CommandSourceStack src : at.sources()) {
                            try {
                                if (away && self(s, src)) {
                                    seen[EffectTable.Target.SELF.ordinal()] = true;
                                    // As a destination (tp Bob @s) they are where they left (G105 below).
                                    if ((name.equals("destination") || name.equals("vehicle"))
                                            && deadly(src.getLevel(), BlockPos.containing(src.getPosition()), true)) belowWorld[0] = true;
                                }
                                for (Entity e : s.findEntities(src)) {
                                    words.add(e, requester, isBot);
                                    // G105: an entity as the destination (tp Bob <a strider in lava>, ride Bob mount <it>)
                                    // is where the target lands (and still whom the move is about).
                                    if ((name.equals("destination") || name.equals("vehicle"))
                                            && deadly((net.minecraft.server.level.ServerLevel) e.level(), e.blockPosition(), false)) belowWorld[0] = true;
                                    whom(e, requester, isBot, others, seen);
                                    if (!NOT_CHANGED.contains(name) && whose(e, requester, isBot) == EffectTable.Target.OTHERS) othersChanged[0] = true;
                                    boolean lootSource = "kill".equals(at.last()) && at.literals().contains("loot");
                                    if (!NOT_CHANGED.contains(name) && !lootSource && !(e instanceof net.minecraft.server.level.ServerPlayer sp
                                            && !isBot.test(Mc.name(sp.getGameProfile())))) entityChanged[0] = true;
                                    if (e instanceof net.minecraft.server.level.ServerPlayer) playerTarget[0] = true;
                                    else {
                                        // G95: where it acts on an entity is a place of the command (claims, zones).
                                        if (targetPlaces.size() < MAX_TARGET_PLACES) {
                                            BlockPos where = e.blockPosition();
                                            targetPlaces.add(new Effect.At(Dims.id((net.minecraft.server.level.ServerLevel) e.level()), where.getX(), where.getY(), where.getZ()));
                                        }
                                    }
                                }
                            } catch (CommandSyntaxException ex) {
                                // A selector the source may not use matches nothing when it runs either.
                            }
                        }
                        args.put(name, new Effect.Arg(range.get(text), false, words.who()));
                    } else if (v instanceof GameProfileArgument.Result r) {
                        boolean[] named = new boolean[seen.length];
                        Map<UUID, String> theirs = new LinkedHashMap<>();
                        profiles(server, r, range.get(text), at, source, requester, isBot, theirs, named);
                        others.putAll(theirs);
                        // Named only when the command names them (a player name); a selector's matches are counted.
                        boolean byName = !(r instanceof GameProfileArgument.SelectorResult);
                        args.put(name, new Effect.Arg(range.get(text), false, new Effect.Who(named[EffectTable.Target.SELF.ordinal()],
                                byName ? List.copyOf(theirs.values()) : List.of(), byName ? 0 : theirs.size(),
                                named[EffectTable.Target.ENTITIES.ordinal()] ? 1 : 0)));
                        for (int k = 0; k < seen.length; k++) seen[k] |= named[k];
                        if (named[EffectTable.Target.OTHERS.ordinal()]) othersChanged[0] = true;
                    } else if (v instanceof Coordinates c && !name.equals("rotation") && !at.sources().isEmpty()) {
                        BlockPos p = c.getBlockPos(at.sources().get(0));
                        places.add(new int[]{p.getX(), p.getY(), p.getZ()});
                        args.put(name, Effect.Arg.place(p.getX(), p.getY(), p.getZ()));
                        // A teleport's destination only (vanilla names it location; a rotation is no place), for every
                        // fork: the target ends up at the last one's (G105).
                        if (name.equals("location")) {
                            // At most MAX_TARGET_PLACES forks are looked at (the last always): a bound on reads per call.
                            List<CommandSourceStack> forks = at.sources();
                            int n = forks.size();
                            for (int i = Math.max(0, n - MAX_TARGET_PLACES); i < n && !belowWorld[0]; i++) {
                                // G116: an absolute place may be unknown; a relative one (~, ^) starts where an online
                                // entity stands, whose chunk is loaded, or where its player left (#693): unknown too.
                                boolean unknownIsDeadly = !c.isXRelative() && !c.isYRelative() && !c.isZRelative() || away && forks.get(i).getEntity() == null;
                                if (deadly(forks.get(i).getLevel(), c.getBlockPos(forks.get(i)), unknownIsDeadly)) belowWorld[0] = true;
                            }
                        }
                    } else if (v instanceof String) {
                        // A plain, quoted or greedy string: a mod's own player argument the parse cannot see.
                        unknown[0] = true;
                    } else if (!Mc.mobEffects(v).isEmpty()) {
                        effect[0] = v;
                    } else if (v instanceof Integer n) {
                        if (name.equals("amount") && n < 0) negative[0] = true;
                        if (name.equals("seconds")) effect[1] = n;
                        if (name.equals("amplifier")) effect[2] = n;
                    }
                }
            });
        } catch (RpcException e) {
            // The walk refuses an execute that forks past vanilla's limit: a content refusal like the others.
            if (refusal == null) refusal = e.getMessage();
            w = null;
        }
        // Where it runs: the forks' dimension (execute in), else the caller's.
        String dim = Dims.id(w != null && !w.sources().isEmpty() ? w.sources().get(0).getLevel() : source.getLevel());
        if (w == null) {
            return new Effect(text, refusal != null, List.of(firstWord(text)), null, Effect.MODS, java.util.Set.of(), EffectTable.Target.NONE,
                    Map.of(), false, dim, List.of(), amounts, 0, 1, refusal, 0, amounts.summons(), null, List.of(), true, false, content);
        }
        // No target argument: the command acts on whoever runs it (kill, clear, gamemode creative): each fork's entity.
        if (!targeted[0]) {
            for (CommandSourceStack src : w.sources()) {
                if (src.getEntity() == null) {
                    if (away) seen[EffectTable.Target.SELF.ordinal()] = true;
                    continue;
                }
                whom(src.getEntity(), requester, isBot, others, seen);
                if (whose(src.getEntity(), requester, isBot) == EffectTable.Target.OTHERS) othersChanged[0] = true;
            }
        }
        // G109: another player an execute made run it (execute as Bob run say|msg|trigger …): speaking or acting as them.
        boolean[] asSeen = new boolean[4];
        Map<UUID, String> asWhom = new LinkedHashMap<>();
        Entity origin = source.getEntity();
        for (CommandSourceStack src : w.sources()) {
            Entity e = src.getEntity();
            if (e instanceof net.minecraft.server.level.ServerPlayer && e != origin) whom(e, requester, isBot, asWhom, asSeen);
        }
        boolean asOther = asSeen[EffectTable.Target.OTHERS.ordinal()];
        EffectTable.Target target = EffectTable.Target.NONE;
        for (EffectTable.Target t : EffectTable.Target.values()) if (seen[t.ordinal()]) target = t;
        List<String> path = new ArrayList<>(w.path());
        path.addAll(segments);
        EffectTable.Match match = table.lookup(path);
        // E2.10: the box its entry names (fill, clone, fillbiome, setblock; a mod's by its own table), read from this
        // parse over every fork (whatever the level).
        amounts = amounts.withVolume(w.volume(match == null ? null : match.entry().box()));
        // A fill of TNT is as many explosives as blocks it writes (as a build of it is), not one per fork.
        if (tntBlock[0]) explosives[0] = Math.max(explosives[0], amounts.volume());
        String kind;
        if (match == null) {
            kind = Effect.MODS;
        } else {
            // A classified command's strings are messages and names the parse already resolved, not hidden targets.
            unknown[0] = false;
            kind = match.entry().kind(target);
        }
        if (match != null && asOther && match.entry().asOthers() != null) {
            kind = match.entry().asOthers();
            others.putAll(asWhom);
            target = EffectTable.Target.OTHERS;
            othersChanged[0] = true;
        }
        if (explosives[0] > 0 && (kind.equals("spawn") || kind.equals(Effect.READ))) kind = "world.explosive";
        if (match != null && match.prefix().startsWith("effect.give") && target == EffectTable.Target.OTHERS) {
            int seconds = effect[1] instanceof Integer n ? n : PRANK_SECONDS;
            int amplifier = effect[2] instanceof Integer n ? n : 0;
            // A tag (26.4: effect give Bob #ns:tag) gives all its effects: the worst of them decides.
            for (Holder<MobEffect> mob : Mc.mobEffects(effect[0])) {
                if (mob.value().getCategory() != MobEffectCategory.HARMFUL) continue;
                // Strong ones (level III and up: levitation 255 kills) are harm whatever their length.
                boolean harm = infinite[0] || seconds > PRANK_SECONDS || amplifier >= 2 || mob.is(HARM)
                        || mob.is(HARM_ABOVE_ONE) && amplifier >= 1
                        // G94: levitation long enough to lift someone to a deadly fall (about a block a second per level).
                        || mob.is(LIFTS) && (amplifier + 1) * seconds >= LETHAL_LIFT;
                kind = harm ? "others.harm" : "others.prank";
                if (harm) break;
            }
        }
        // G74: moving another player below the world's floor kills them and loses what they carry: harm undo cannot
        // bring back, whatever the table says of a move. This and the reads below (worldborder, the buried check of
        // setblock, fill and clone, experience) stay Java: each reads that vanilla command's own arguments and the world
        // around them, a parse rule no table entry could say.
        if (match != null && target == EffectTable.Target.OTHERS && belowWorld[0]
                && (match.prefix().startsWith("teleport") || match.prefix().startsWith("spreadplayers") || match.prefix().startsWith("ride"))) {
            kind = "others.harm";
        }
        // G110: a world border set, grown less or moved so another player stands outside it kills them by degrees, harm
        // undo cannot bring back. Only the border command shrinks the world around players, so it is read here.
        if (match != null && path.size() > 1 && path.get(0).equals("worldborder")
                && (path.get(1).equals("set") || path.get(1).equals("add") || path.get(1).equals("center")) && !w.sources().isEmpty()) {
            net.minecraft.server.level.ServerLevel level = w.sources().get(0).getLevel();
            var border = level.getWorldBorder();
            double size = border.getSize(), cx = border.getCenterX(), cz = border.getCenterZ();
            if (path.get(1).equals("set") && !Double.isNaN(distance[0])) size = distance[0];
            if (path.get(1).equals("add") && !Double.isNaN(distance[0])) size += distance[0];
            if (path.get(1).equals("center") && !places.isEmpty()) {
                cx = places.get(places.size() - 1)[0] + 0.5;
                cz = places.get(places.size() - 1)[2] + 0.5;
            }
            for (var p : level.players()) {
                if (p.getUUID().equals(requester) || isBot.test(Mc.name(p.getGameProfile()))) continue;
                if (Math.abs(p.getX() - cx) > size / 2 || Math.abs(p.getZ() - cz) > size / 2) {
                    kind = "others.harm";
                    others.put(p.getUUID(), Mc.name(p.getGameProfile()));
                    target = EffectTable.Target.OTHERS;
                    othersChanged[0] = true;
                }
            }
        }
        // G114, G117: a write that puts lava, fire or a solid block where another player's feet or head are (execute at
        // Bob run fill ~-1 ~ ~-1 ~1 ~1 ~1 lava, a clone of stone over him) kills them as surely as moving them there
        // (G74): harm undo cannot bring back. What lands at a position: setblock and fill by their mode, clone what its
        // source holds there.
        if (!w.sources().isEmpty() && !path.isEmpty()) {
            net.minecraft.server.level.ServerLevel level = w.sources().get(0).getLevel();
            Map<UUID, String> hit = Map.of();
            if (placed[0] != null && !places.isEmpty() && kills(placed[0], level, BlockPos.ZERO)) {
                int[] lo = places.get(0).clone(), hi = places.get(0).clone();
                for (int[] p : places) for (int k = 0; k < 3; k++) {
                    lo[k] = Math.min(lo[k], p[k]);
                    hi[k] = Math.max(hi[k], p[k]);
                }
                // What the fill's mode writes (review of #528): keep only where air is, hollow and outline only their
                // shell, replace with a filter only what it matches; a plain fill, destroy and setblock every position.
                String mode = path.size() > 1 ? path.get(path.size() - 1) : "";
                hit = buried(level, requester, isBot, lo, hi, q -> {
                    boolean shell = q.getX() == lo[0] || q.getX() == hi[0] || q.getY() == lo[1] || q.getY() == hi[1] || q.getZ() == lo[2] || q.getZ() == hi[2];
                    if ((mode.equals("hollow") || mode.equals("outline")) && !shell) return false;
                    if (mode.equals("keep") && !level.getBlockState(q).isAir()) return false;
                    if (filter[0] instanceof java.util.function.Predicate<?> f) {
                        @SuppressWarnings("unchecked") var test = (java.util.function.Predicate<net.minecraft.world.level.block.state.pattern.BlockInWorld>) f;
                        return test.test(new net.minecraft.world.level.block.state.pattern.BlockInWorld(level, q, true));
                    }
                    return true;
                });
            } else if (path.get(0).equals("clone") && places.size() >= 3) {
                int[] b = places.get(0), e = places.get(1), d = places.get(2);
                net.minecraft.server.level.ServerLevel fromLevel = cloneFrom[0] instanceof ResourceLocation dimension
                        ? server.getLevel(net.minecraft.resources.ResourceKey.create(Registries.DIMENSION, dimension)) : level;
                if (fromLevel == null) fromLevel = level;
                net.minecraft.server.level.ServerLevel copyFrom = fromLevel;
                int[] lo = new int[3], hi = new int[3];
                for (int k = 0; k < 3; k++) {
                    lo[k] = d[k];
                    hi[k] = d[k] + Math.abs(e[k] - b[k]);
                }
                int[] from = {Math.min(b[0], e[0]), Math.min(b[1], e[1]), Math.min(b[2], e[2])};
                hit = buried(level, requester, isBot, lo, hi, q -> {
                    BlockPos src = new BlockPos(from[0] + q.getX() - lo[0], from[1] + q.getY() - lo[1], from[2] + q.getZ() - lo[2]);
                    var chunk = copyFrom.getChunkSource().getChunkNow(src.getX() >> 4, src.getZ() >> 4);
                    return chunk != null && kills(chunk.getBlockState(src), copyFrom, src);
                });

            }
            if (!hit.isEmpty()) {
                kind = "others.harm";
                others.putAll(hit);
                target = EffectTable.Target.OTHERS;
                othersChanged[0] = true;
            }
        }
        // G77: lowering another player's experience takes from them (set to any value, or add a negative amount).
        if (match != null && target == EffectTable.Target.OTHERS && kind.equals("others.give")
                && (path.size() > 1 && path.get(0).equals("experience") && (path.get(1).equals("set") || path.get(1).equals("add") && negative[0]))) {
            kind = "others.take";
        }
        // G101: an argument past its table cap (summed over the forks) is a content limit below the owner.
        if (match != null && refusal == null) {
            for (var c : match.entry().caps().entrySet()) {
                double n = numbers.getOrDefault(c.getKey(), 0.0);
                if (n > c.getValue()) {
                    refusal = "Below owner, " + match.prefix().replace('.', ' ') + " " + c.getKey() + " is at most "
                            + String.format(java.util.Locale.ROOT, "%.0f", c.getValue()) + " (here " + String.format(java.util.Locale.ROOT, "%.0f", n) + ")";
                    break;
                }
            }
        }
        // A store's write counts as the command's when it weighs more (a read stored into someone's pet is taking from
        // them); otherwise beside it. What undo restores is the least of the command's and each store's own.
        String runKind = kind;
        EffectTable.Undoable storedUndo = EffectTable.Undoable.JOURNAL;
        for (Stored st : stored) {
            String k = st.match().entry().kind(st.target());
            storedUndo = EffectTable.Undoable.min(storedUndo, table.undoable(st.match(), st.target(), k));
            if (kind.equals(Effect.READ) || kind.startsWith("chat.")) {
                also.add(kind);
                kind = k;
            } else also.add(k);
        }
        also.remove(kind);
        double size = 0;
        if (match != null && match.entry().size() != null) size = numbers.getOrDefault(match.entry().size(), 0.0);
        size = Math.max(size, nbtSize[0]);
        EffectTable.Undoable undo = stored.isEmpty() ? undoable(table, match, target, kind,
                oddSlot[0] && playerTarget[0] && path.contains("entity"))
                : EffectTable.Undoable.min(storedUndo, undoable(table, match, target, runKind,
                oddSlot[0] && playerTarget[0] && path.contains("entity")));
        // #574: what a clone's sources hold (every fork's, ContentLimits.cloneSource) is copied as it is: fire, a fluid
        // or TNT spreads, flows or explodes on later ticks as the same block placed by setblock would.
        if ((amounts.copies() & ContentLimits.COPIES_SPREADING) != 0) spreads[0] = true;
        if ((amounts.copies() & ContentLimits.COPIES_EXPLOSIVE) != 0) {
            explosives[0] = Math.max(1, explosives[0]);
            also.add("world.explosive");
        }
        // Undo reverts only what the GM's own operations recorded: an explosive it summons or places, or a strike (its
        // blast), and fire or a fluid it places (their spread or flow), change the world on later
        // ticks outside its change. Not undoable, whatever the kind, and it lands on the world whoever runs it: below
        // the owner that asks the owner (undoable.none, Effect.unrestorable).
        boolean spreading = explosives[0] > 0 || spreads[0] || kind.equals("world.explosive") || also.contains("world.explosive");
        if (spreading) undo = EffectTable.Undoable.NONE;
        if (entityChanged[0] && !EffectTable.readLike(kind)) undo = EffectTable.Undoable.NONE;
        return new Effect(text, true, List.copyOf(path), match == null ? null : match.prefix(), kind, java.util.Set.copyOf(also), target,
                Map.copyOf(others), unknown[0], dim, List.copyOf(places), amounts, explosives[0], w.sources().size(), refusal, size,
                Math.max(0, live[0]), undo.id(), List.copyOf(targetPlaces), hitsPlayers[0], spreading, content,
                target == EffectTable.Target.OTHERS && !othersChanged[0], java.util.Collections.unmodifiableMap(args), unusual);
    }

    /**
     * G121: whether a selector may match a player, whoever is online: any but one limited to a non-player entity type
     * ({@code @e[type=item]}); {@code @s} may (a pack's function runs as whoever calls it). Read from the parsed
     * selector (its type test has no getter: {@code mixin/EntitySelectorAccess}).
     */
    public static boolean mayHitPlayers(EntitySelector s) {
        // @s too: a pack's function runs as whoever calls it (execute as @a run function, an advancement's reward), so
        // only a type that is not a player keeps a selector off players (review of #542).
        if (!s.includesEntities()) return true;
        if (((ua.zentix.almighty.mixin.EntitySelectorAccess) s).almighty$type() instanceof EntityType<?> type) {
            return "minecraft:player".equals(String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getKey(type)));
        }
        return true;
    }

    /** {@code @s} for a source without an entity. */
    private static boolean self(EntitySelector s, CommandSourceStack src) {
        return s.isSelfSelector() && src.getEntity() == null;
    }

    /** G114: a block that kills whoever stands in it: lava, fire, or one that suffocates. */
    public static boolean kills(net.minecraft.world.level.block.state.BlockState s, net.minecraft.server.level.ServerLevel level, BlockPos at) {
        return s.getFluidState().is(net.minecraft.tags.FluidTags.LAVA) || s.getBlock() instanceof net.minecraft.world.level.block.BaseFireBlock
                || s.isSuffocating(level, at);
    }

    /**
     * G114, G117: the players other than the requester (bots aside) whose feet or head lie in the box {@code lo..hi}
     * at a position {@code kills} says the write fills with what kills them: setblock, fill, clone and build share it.
     */
    public static Map<UUID, String> buried(net.minecraft.server.level.ServerLevel level, UUID requester, Predicate<String> isBot,
                                           int[] lo, int[] hi, Predicate<BlockPos> kills) {
        Map<UUID, String> out = new LinkedHashMap<>();
        for (var p : level.players()) {
            if (p.getUUID().equals(requester) || isBot.test(Mc.name(p.getGameProfile()))) continue;
            BlockPos feet = p.blockPosition();
            for (BlockPos q : new BlockPos[] {feet, feet.above()}) {
                if (q.getX() >= lo[0] && q.getX() <= hi[0] && q.getY() >= lo[1] && q.getY() <= hi[1] && q.getZ() >= lo[2] && q.getZ() <= hi[2]
                        && kills.test(q)) {
                    out.put(p.getUUID(), Mc.name(p.getGameProfile()));
                }
            }
        }
        return out;
    }

    /** A write an execute store makes: the table entry of the command that would write it, and whom. */
    private record Stored(EffectTable.Match match, EffectTable.Target target) {}

    /**
     * G102, G106: what an {@code execute store result|success} writes into, when {@code name} is that store's own first
     * argument ({@code target} for entity and storage, {@code targets} for score, {@code id} for bossbar), else null.
     */
    static String storeInto(String name, List<String> literals) {
        int k = literals.size();
        if (k < 3 || !literals.get(k - 3).equals("store") || !(literals.get(k - 2).equals("result") || literals.get(k - 2).equals("success"))) return null;
        String into = literals.get(k - 1);
        String first = switch (into) {
            case "entity", "storage" -> "target";
            case "score" -> "targets";
            case "bossbar" -> "id";
            default -> null;
        };
        return name.equals(first) ? into : null;
    }

    /**
     * What an undo of this command brings back (E3.8): the table's value; when the reader raised the kind (a harmful
     * effect, a summoned explosive) no more than the raised kind's default; and journal becomes partial when the command
     * reaches what the journal does not record ({@code unrecorded}).
     */
    static EffectTable.Undoable undoable(EffectTable table, EffectTable.Match match, EffectTable.Target target, String kind, boolean unrecorded) {
        EffectTable.Undoable u = table.undoable(match, target, kind);
        if (match != null && !kind.equals(match.entry().kind(target))) u = EffectTable.Undoable.min(u, table.undoable(kind));
        if (unrecorded && u == EffectTable.Undoable.JOURNAL) u = EffectTable.Undoable.PARTIAL;
        return u;
    }

    /**
     * Whether a placed block changes the world on later ticks by itself: fire spreads, a fluid flows (a source or a
     * waterlogged block).
     */
    public static boolean spreads(net.minecraft.world.level.block.state.BlockState state) {
        return state.getBlock() instanceof net.minecraft.world.level.block.BaseFireBlock || !state.getFluidState().isEmpty();
    }

    /**
     * Name a block out of the ordinary in {@code out}: one that spreads ({@link #spreads}; a waterlogged one by its
     * fluid), explodes, or is in {@code #almighty:never_build}; and one written with contents ({@code data}, null: none).
     */
    public static void unusual(net.minecraft.world.level.block.state.BlockState state, net.minecraft.nbt.CompoundTag data, Effect.Unusual out) {
        if (!state.getFluidState().isEmpty()) out.blocks().add(name(state.getFluidState().createLegacyBlock()));
        else if (spreads(state) || state.is(EXPLOSIVE_BLOCK)) out.blocks().add(name(state));
        if (state.is(ContentLimits.NEVER_BUILD)) out.blocks().add(name(state));
        // A template keeps each block entity's id and its empty lists: those are no contents.
        if (data != null) for (String k : Mc.keys(data)) {
            net.minecraft.nbt.Tag v = data.get(k);
            if (k.equals("id") || v instanceof net.minecraft.nbt.ListTag list && list.isEmpty()
                    || v instanceof net.minecraft.nbt.CompoundTag c && c.isEmpty()) continue;
            out.filled().add(name(state));
            break;
        }
    }

    /** The data a block argument carries ({@code chest{Items:[…]}}), which its parsed form keeps to itself; null: none. */
    private static net.minecraft.nbt.CompoundTag blockData(MinecraftServer server, String block) {
        try {
            return net.minecraft.commands.arguments.blocks.BlockStateParser.parseForBlock(server.registryAccess().lookupOrThrow(Registries.BLOCK), block, true).nbt();
        } catch (CommandSyntaxException e) {
            return null;
        }
    }

    private static String name(net.minecraft.world.level.block.state.BlockState state) {
        ResourceLocation id = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString();
    }

    /** {@link #carriedBlocks}: a block that spreads or flows ({@link #spreads}). */
    static final int SPREADING = 1;
    /** {@link #carriedBlocks}: a block in {@code #almighty:explosive} (TNT). */
    static final int EXPLODING = 2;

    /**
     * #562: what an entity's NBT carries as a block that lands as itself ({@code BlockState}: a falling block), read by
     * the version's own block-state reader, passengers' NBT the same way (depth 16 at most): {@link #SPREADING} for
     * fire or a fluid, {@link #EXPLODING} for TNT, 0 for none.
     */
    static int carriedBlocks(MinecraftServer server, net.minecraft.nbt.CompoundTag tag, int depth) {
        if (depth > 16) return 0;
        int found = 0;
        if (tag.get("BlockState") instanceof net.minecraft.nbt.CompoundTag saved) {
            // A copy: 26.3 renames a state's fields in place, and the argument is the command's own parse.
            net.minecraft.nbt.CompoundTag copy = saved.copy();
            Mc.blockStateName(copy);
            var state = net.minecraft.nbt.NbtUtils.readBlockState(server.registryAccess().lookupOrThrow(Registries.BLOCK), copy);
            if (spreads(state)) found |= SPREADING;
            if (state.is(EXPLOSIVE_BLOCK)) found |= EXPLODING;
        }
        if (tag.get("Passengers") instanceof net.minecraft.nbt.ListTag list) {
            for (net.minecraft.nbt.Tag t : list) {
                if (t instanceof net.minecraft.nbt.CompoundTag p) found |= carriedBlocks(server, p, depth + 1);
            }
        }
        return found;
    }

    /** At most this many entity targets' places per command (the rest are judged by those). */
    static final int MAX_TARGET_PLACES = 256;

    /** Blocks of levitation lift (level × seconds) that make a deadly fall (G94). */
    static final int LETHAL_LIFT = 20;
    /** A fall from this high is deadly without armour (G94). */
    static final int LETHAL_FALL = 20;

    /**
     * G74, G94: whether being put at {@code p} kills: below the world's floor; inside lava, fire or a solid block (feet or
     * head); or with no block to stand on within {@link #LETHAL_FALL} below. Read only through loaded chunks
     * ({@code getChunkNow}); a place in an unloaded chunk is not known safe and counts as deadly (G116).
     */
    static boolean deadly(net.minecraft.server.level.ServerLevel level, BlockPos p, boolean unknownIsDeadly) {
        if (p.getY() < Mc.minBuildHeight(level)) return true;
        var chunk = level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4);
        // G116: an unloaded place is not known safe (no read loads a chunk): a move of someone else there waits for area.prepare.
        if (chunk == null) return unknownIsDeadly;
        for (BlockPos at : new BlockPos[] {p, p.above()}) {
            var state = chunk.getBlockState(at);
            if (state.getFluidState().is(net.minecraft.tags.FluidTags.LAVA) || state.getBlock() instanceof net.minecraft.world.level.block.BaseFireBlock
                    || state.isSuffocating(level, at)) return true;
        }
        for (int dy = 1; dy <= LETHAL_FALL; dy++) {
            BlockPos below = p.below(dy);
            if (below.getY() < Mc.minBuildHeight(level)) return true;
            var state = chunk.getBlockState(below);
            if (!state.isAir() || !state.getFluidState().isEmpty()) return false;
        }
        return true;
    }

    /**
     * G65: the largest explosion an entity's NBT sets up, -1 for none: {@code ExplosionRadius} (creepers) and
     * {@code ExplosionPower} (fireballs) as named, an ignited creeper at its default radius, an explosive passenger
     * ({@code #almighty:explosive}) without a size of its own (0, as a summoned one), passengers' own NBT read the same
     * way (depth 16 at most).
     */
    static double explosiveNbt(MinecraftServer server, net.minecraft.nbt.CompoundTag tag, int depth) {
        if (depth > 16) return -1;
        double size = -1;
        for (String key : Mc.keys(tag)) {
            net.minecraft.nbt.Tag v = tag.get(key);
            if ((key.equals("ExplosionRadius") || key.equals("ExplosionPower")) && Mc.intValue(v) instanceof Integer n && n > 0) {
                size = Math.max(size, n);
            } else if (key.equals("ignited") && Mc.intValue(v) instanceof Integer n && n != 0) {
                size = Math.max(size, CREEPER_SIZE);
            } else if (key.equals("Passengers") && v instanceof net.minecraft.nbt.ListTag list) {
                for (net.minecraft.nbt.Tag t : list) {
                    if (!(t instanceof net.minecraft.nbt.CompoundTag p)) continue;
                    ResourceLocation id = ResourceLocation.tryParse(Mc.string(p, "id"));
                    if (id != null && server.registryAccess().lookupOrThrow(Registries.ENTITY_TYPE)
                            .get(net.minecraft.resources.ResourceKey.create(Registries.ENTITY_TYPE, id)).map(h -> h.is(EXPLOSIVE)).orElse(false)) {
                        size = Math.max(size, 0);
                    }
                    size = Math.max(size, explosiveNbt(server, p, depth + 1));
                }
            }
        }
        return size;
    }

    /**
     * Whether an {@code item}/{@code loot} slot argument names a slot of a player's own inventory, which the journal's
     * player snapshot records: container, hotbar and inventory slots, the hands and the armour.
     */
    static boolean snapshotSlot(int slot) {
        return slot >= 0 && slot < 36 || slot >= 98 && slot <= 103;
    }

    /**
     * Players a game-profile argument names ({@code op}, {@code ban}, {@code whitelist}), without asking Mojang: a
     * selector resolves as vanilla would; a name is looked up among online players only (an offline or unknown name
     * counts as someone else, by name). Vanilla looks names up when the command runs, never here.
     */
    private static void profiles(MinecraftServer server, GameProfileArgument.Result r, String token, CommandWalk.Step at, CommandSourceStack source,
                                 UUID requester, Predicate<String> isBot, Map<UUID, String> others, boolean[] seen) {
        if (r instanceof GameProfileArgument.SelectorResult) {
            try {
                for (var p : Mc.profiles(r, at.sources().isEmpty() ? source : at.sources().get(0)).entrySet()) {
                    ServerPlayer online = server.getPlayerList().getPlayer(p.getKey());
                    if (online != null) whom(online, requester, isBot, others, seen);
                    else player(p.getKey(), p.getValue(), requester, others, seen);
                }
            } catch (CommandSyntaxException ex) {
                // No player matches: the command fails when it runs.
            }
            return;
        }
        String name = token.strip();
        // Vanilla's name cache matches any case: with case twins online, each one the name may mean counts (G133).
        boolean any = false;
        for (ServerPlayer online : server.getPlayerList().getPlayers()) {
            if (!Mc.name(online.getGameProfile()).equalsIgnoreCase(name)) continue;
            whom(online, requester, isBot, others, seen);
            any = true;
        }
        if (!any) player(UUID.nameUUIDFromBytes(("name:" + name.toLowerCase(java.util.Locale.ROOT)).getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                name, requester, others, seen);
    }

    /**
     * Whose one entity is, as {@link #whom} reads a command's targets (G33: a bot's attack or use of an entity is read
     * the same way): {@code SELF} (the requester, their pet or vehicle), {@code OTHERS} (another player, their pet or
     * vehicle, a named mob not summoned for them) or {@code ENTITIES}.
     */
    public static EffectTable.Target whose(Entity e, UUID requester, Predicate<String> isBot) {
        boolean[] seen = new boolean[EffectTable.Target.values().length];
        whom(e, requester, isBot, new java.util.HashMap<>(), seen);
        EffectTable.Target target = EffectTable.Target.NONE;
        for (EffectTable.Target t : EffectTable.Target.values()) if (seen[t.ordinal()]) target = t;
        return target;
    }

    /** Execute subcommands that are a condition or a move, not whom it runs as or at: said as "with other conditions". */
    private static final Set<String> EXECUTE_OTHER = Set.of("if", "unless", "store", "positioned", "rotated", "facing", "align",
            "anchored", "in", "summon");

    /**
     * Whom an execute's {@code as} or {@code at} matches from {@code sources}, for the plain words of a question; at
     * most {@link #MAX_TARGET_PLACES} sources are read (a bound on reads per call; the fork reads them itself).
     */
    private static Effect.Who who(EntitySelector s, List<CommandSourceStack> sources, UUID requester, Predicate<String> isBot) {
        Whom words = new Whom(!s.usesSelector());
        for (int i = 0; i < Math.min(sources.size(), MAX_TARGET_PLACES); i++) {
            try {
                for (Entity e : s.findEntities(sources.get(i))) words.add(e, requester, isBot);
            } catch (CommandSyntaxException ex) {
                // A selector the source may not use matches nothing when it runs either.
            }
        }
        return words.who();
    }

    /**
     * Whom one selector matched, in words ({@link Effect.Who}): the requester's own; another player (or what is theirs)
     * by name only when the command named them ({@code byName}: a player name or UUID, not a selector), else counted,
     * so a question or receipt never tells a requester who stands where (others.observe, G122); other entities counted.
     */
    private static final class Whom {
        private final boolean byName;
        private boolean self;
        private final Map<UUID, String> named = new LinkedHashMap<>();
        private final java.util.Set<UUID> others = new java.util.HashSet<>(), entities = new java.util.HashSet<>();

        Whom(boolean byName) {
            this.byName = byName;
        }

        void add(Entity e, UUID requester, Predicate<String> isBot) {
            switch (whose(e, requester, isBot)) {
                case SELF -> self = true;
                case ENTITIES -> entities.add(e.getUUID());
                case OTHERS -> {
                    if (byName) whom(e, requester, isBot, named, new boolean[EffectTable.Target.values().length]);
                    else others.add(e.getUUID());
                }
                default -> {}
            }
        }

        Effect.Who who() {
            return new Effect.Who(self, List.copyOf(named.values()), others.size(), entities.size());
        }
    }

    /** The entities among the score holders an argument names; a bare name ({@code #total}, a player who is offline) is nobody's here. */
    private static void holders(Object parsed, List<CommandSourceStack> sources, UUID requester, Predicate<String> isBot, Map<UUID, String> others, boolean[] seen) {
        for (CommandSourceStack src : sources) {
            for (var holder : Mc.scoreHolders(parsed, src)) if (holder instanceof Entity e) whom(e, requester, isBot, others, seen);
        }
    }

    /**
     * Entity arguments a command reads or aims at rather than changes: where a teleport lands or faces, a ride's
     * vehicle, a damage's attacker, an item command's source (a loot's {@code kill <target>} is told by its literal).
     */
    private static final java.util.Set<String> NOT_CHANGED = java.util.Set.of("destination", "facingEntity", "vehicle", "entity", "cause", "source",
            "sourceEntity");

    /**
     * Whose an entity is: the requester's (themself, a pet of theirs, a vehicle they ride), another player's (another
     * player, their pet or vehicle, or a named mob: someone cared for it), or nobody's (mobs, items, the GM's bots, and a
     * named mob summoned for the requester, {@link ua.zentix.almighty.audit.Journal#summonedFor}).
     */
    static void whom(Entity e, UUID requester, Predicate<String> isBot, Map<UUID, String> others, boolean[] seen) {
        if (e instanceof ServerPlayer p) {
            String name = Mc.name(p.getGameProfile());
            if (isBot.test(name)) seen[EffectTable.Target.ENTITIES.ordinal()] = true;
            else player(p.getUUID(), name, requester, others, seen);
            return;
        }
        if (e instanceof OwnableEntity o && Mc.ownerId(o) != null) {
            UUID owner = Mc.ownerId(o);
            String name = e.level().getServer() == null ? null : nameOf(e.level().getServer(), owner);
            player(owner, name == null ? owner.toString() : name, requester, others, seen);
            return;
        }
        for (Entity rider : e.getPassengers()) {
            if (rider instanceof ServerPlayer p && !isBot.test(Mc.name(p.getGameProfile()))) {
                player(p.getUUID(), Mc.name(p.getGameProfile()), requester, others, seen);
                return;
            }
        }
        GmServer gm = e.hasCustomName() && e.level().getServer() != null ? GmServer.of(e.level().getServer()) : null;
        // Their own summon is a mob like an unnamed one, not SELF: claims and zones guard where it stands and goes.
        if (e.hasCustomName() && !(gm != null && gm.journal().summonedFor(e, requester))) {
            // A named mob is someone's (design 2.3): its owner is unknown, so it counts as another player's.
            others.put(e.getUUID(), e.getCustomName().getString());
            seen[EffectTable.Target.OTHERS.ordinal()] = true;
            return;
        }
        seen[EffectTable.Target.ENTITIES.ordinal()] = true;
    }

    private static void player(UUID id, String name, UUID requester, Map<UUID, String> others, boolean[] seen) {
        if (id.equals(requester)) {
            seen[EffectTable.Target.SELF.ordinal()] = true;
        } else {
            others.put(id, name);
            seen[EffectTable.Target.OTHERS.ordinal()] = true;
        }
    }

    private static String nameOf(MinecraftServer server, UUID id) {
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        return p == null ? null : Mc.name(p.getGameProfile());
    }

    private static String firstWord(String text) {
        String t = text.strip();
        int sp = t.indexOf(' ');
        return sp < 0 ? t : t.substring(0, sp);
    }
}
