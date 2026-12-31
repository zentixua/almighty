package ua.zentix.almighty.policy.effect;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.ParsedArgument;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.commands.arguments.NbtPathArgument;
import net.minecraft.commands.arguments.ScoreHolderArgument;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.pattern.BlockInWorld;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mixin.EntitySelectorAccess;
import ua.zentix.almighty.audit.PlayerState;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.CommandContent;
import ua.zentix.almighty.policy.CommandWalk;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.effect.EffectTable.Target;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.SharedSettings;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Reads one command's {@link Effect} from vanilla's parse, on the server thread, with the
 * source the command will run with: the literal path of the command that runs (aliases resolved), every entity
 * selector and game-profile argument resolved per {@code execute} fork ({@link CommandWalk}) and sorted by whose each
 * entity is ({@link Whose}); the kind from the {@link EffectTable}; and what the table cannot know from a path, read from
 * the arguments and the world around them ({@link Hazards}): a harmful effect, a deadly move, a burial or a shrinking
 * border, and an explosive it summons or places. A mod command's plain or greedy string arguments may name anyone: its
 * targets are unknown. What it holds beyond the content limits is read in the same walk ({@link CommandContent}). One
 * reader per command.
 */
public final class EffectReader implements CommandWalk.Visitor {
    /** Harmful effects that are harm on another player whatever their length (not a prank; instant damage). */
    public static final TagKey<MobEffect> HARM = TagKey.create(Registries.MOB_EFFECT, ResourceLocation.fromNamespaceAndPath(Almighty.ID, "harm"));
    /** Harmful effects that are harm on another player above level I (wither, poison). */
    public static final TagKey<MobEffect> HARM_ABOVE_ONE = TagKey.create(Registries.MOB_EFFECT,
            ResourceLocation.fromNamespaceAndPath(Almighty.ID, "harm_above_one"));
    /** Effects that lift their target, harm when long and strong enough for a deadly fall (levitation). */
    public static final TagKey<MobEffect> LIFTS = TagKey.create(Registries.MOB_EFFECT, ResourceLocation.fromNamespaceAndPath(Almighty.ID, "lifts"));
    /** Living entity types that are no mob: never counted toward the live-mob limits (armor stands). */
    public static final TagKey<EntityType<?>> NOT_A_MOB = TagKey.create(Registries.ENTITY_TYPE, ResourceLocation.fromNamespaceAndPath(Almighty.ID, "not_a_mob"));
    /** A harmful effect on another player lasting longer than this is harm, not a prank. */
    static final int PRANK_SECONDS = 30;
    /** Blocks of levitation lift (level × seconds) that make a deadly fall. */
    static final int LETHAL_LIFT = 20;
    /** At most this many entity targets' places per command (the rest are judged by those). */
    static final int MAX_TARGET_PLACES = 256;
    /** Execute subcommands that are a condition or a move, not whom it runs as or at: said as "with other conditions". */
    private static final Set<String> EXECUTE_OTHER = Set.of("if", "unless", "store", "positioned", "rotated", "facing", "align",
            "anchored", "in", "summon");
    /**
     * Entity arguments a command reads or aims at rather than changes: where a teleport lands or faces, a ride's
     * vehicle, a damage's attacker, an item command's source (a loot's {@code kill <target>} is told by its literal).
     */
    private static final Set<String> NOT_CHANGED = Set.of("destination", "facingEntity", "vehicle", "entity", "cause", "source", "sourceEntity");
    private static final String HARMS = "others.harm", EXPLODES = "world.explosive";

    private final MinecraftServer server;
    /** An {@code execute store} writes over a storage value too large for undo to keep. */
    private boolean lost;
    /** The storage a store writes into, until its path is read. */
    private String storage;
    private final CommandSourceStack source;
    private final String text;
    private final EffectTable table;
    private final UUID requester;
    private final Predicate<String> isBot;
    /**
     * Its player is away (#693): without an entity {@code @s} and a target left out are nobody, yet it is judged as theirs,
     * as while they are here (attribute @s … base set: self.creative, of nobody a read).
     */
    private final boolean away;

    /** Whom it acts on, and the other players among them (or whose things are) by name. */
    private final Set<Target> seen = EnumSet.noneOf(Target.class);
    private final Map<UUID, String> others = new LinkedHashMap<>();
    private final List<int[]> places = new ArrayList<>();
    private final List<Effect.At> targetPlaces = new ArrayList<>();
    /** Its arguments in plain words ({@link Effect.Arg}), in order: what questions, receipts and the memory's log say of it. */
    private final Map<String, Effect.Arg> args = new LinkedHashMap<>();
    /** The blocks it writes that whoever is asked about it reads by name. */
    private final Effect.Unusual unusual = new Effect.Unusual(new TreeSet<>(), new TreeSet<>());
    /** A game mode is an argument, not a literal: the table names it as the path's last part. */
    private final List<String> segments = new ArrayList<>();
    /** Kinds beside its own: what an execute summons or writes on the way, an explosion. */
    private final Set<String> also = new LinkedHashSet<>();
    /** What its execute's stores and conditions do, each as the command that does the same. */
    private final List<Stored> stored = new ArrayList<>();
    private boolean targeted, strings, mayHitPlayers;
    /**
     * Undo reverts only what the GM's own operations recorded: of the entities a command acts on only online players (not
     * GM bots) are journaled (their snapshots). A pet, a named mob, a vehicle, a bot or any other entity it changes is not
     * put back, whoever's it is.
     */
    private boolean entityChanged, botChanged;
    /**
     * Whether another player or what is theirs is changed, not only named as where it lands or what it faces (a visit: tp
     * @s Bob). Undo cannot restore a visit either, but it lands on the requester, not on Bob.
     */
    private boolean othersChanged;
    /** A slot the journal does not record (or this reader cannot resolve), and a player it is of. */
    private boolean oddSlot, playerTarget;
    /** Where it puts its target kills whoever comes there. */
    private boolean deadlyPlace;
    private long explosives, live;
    /** How often the last summoned type is summoned while it is a mob with AI, until its data says otherwise. */
    private long summoned;
    /** A summoned explosive is counted by its type; its NBT then only names the size. */
    private boolean explosiveSummon;
    private double nbtSize;
    private boolean tnt;
    /**
     * Fire or a fluid it places: what spreads or flows on later ticks is no write of the command's own, so undo cannot take
     * it back. A falling block is not: building with sand is ordinary, and where it lands is a block the undo leaves (kept).
     */
    private boolean spreads;
    private String kind;
    private Target target = Target.NONE;

    private EffectReader(MinecraftServer server, ParseResults<CommandSourceStack> parsed, UUID requester, Predicate<String> isBot, EffectTable table) {
        this.server = server;
        this.source = parsed.getContext().getSource();
        this.text = parsed.getReader().getString();
        this.table = table;
        this.requester = requester;
        this.isBot = isBot;
        this.away = requester != null && Logins.player(server, requester) == null;
    }

    /**
     * The effect of a line ({@link CommandWalk#parse}) run with the source it was parsed with for {@code requester} (null:
     * the agent unasked, so every player is someone else). {@code isBot}: the GM's bots, which are entities, not players.
     */
    static Effect read(MinecraftServer server, ParseResults<CommandSourceStack> parsed, UUID requester, Predicate<String> isBot, EffectTable table) {
        return new EffectReader(server, parsed, requester, isBot, table).read(parsed);
    }

    private Effect read(ParseResults<CommandSourceStack> parsed) {
        CommandContent limits = new CommandContent(server, table, text);
        CommandWalk.Walked[] walked = {null};
        String[] refusal = {null};
        var held = ContentLimits.collect(() -> {
            try {
                walked[0] = CommandWalk.walk(parsed, limits, this);
                return walked[0] == null ? ContentLimits.Amounts.NONE : limits.takes(walked[0]);
            } catch (RpcException hard) {
                // A bound no right lifts: text nobody may send, an execute that forks past vanilla's limit.
                refusal[0] = hard.getMessage();
                return ContentLimits.Amounts.NONE;
            }
        });
        CommandWalk.Walked w = walked[0];
        if (w == null) {
            return new Effect(text, refusal[0] != null, List.of(text.strip().split(" ", 2)[0]), null, Effect.MODS, Set.of(), Target.NONE,
                    Map.of(), false, Dims.id(source.getLevel()), List.of(), held.value(), 0, 1, refusal[0], 0, 0, null, List.of(), true, false, held.found());
        }
        return effect(w, held, refusal[0]);
    }

    // What the walk shows.

    @Override
    public void literal(String literal, CommandWalk.Step at) {
        if (!at.inExecute()) return;
        if ("on".equals(at.beforeLast())) args.put("execute.on", Effect.Arg.text(literal));
        else if (EXECUTE_OTHER.contains(literal)) args.putIfAbsent("execute.other", Effect.Arg.text(literal));
    }

    @Override
    public void argument(String name, Object v, StringRange range, CommandWalk.Step at) {
        if (v instanceof EntitySelector s && mayHitPlayers(s) || v instanceof GameProfileArgument.Result) mayHitPlayers = true;
        if (v instanceof Holder<?> h && h.value() instanceof EntityType<?>) {
            @SuppressWarnings("unchecked") Holder<EntityType<?>> type = (Holder<EntityType<?>>) h;
            summons(type, at);
        } else if (v instanceof BlockInput b) {
            writes(b.getState(), range.get(text), at);
        } else if (v instanceof CompoundTag tag) {
            entityData(tag, at);
        }
        if (at.inExecute()) {
            execute(name, v, range, at);
            return;
        }
        if (v instanceof GameType mode) segments.add(mode.getName());
        // A slot no player has, or one this reader cannot resolve (26.3's slot sources).
        if ((name.equals("slot") || name.equals("slots")) && !(v instanceof Integer slot && snapshotSlot(slot))) oddSlot = true;
        if (v instanceof EntitySelector s) {
            targets(name, s, range, at);
        } else if (v instanceof GameProfileArgument.Result r) {
            profiles(name, r, range, at);
        } else if (v instanceof Coordinates c) {
            if (!name.equals("rotation") && !at.sources().isEmpty()) place(name, c, at);
        } else {
            args.put(name, Effect.Arg.text(range.get(text)));
            // Whose score it is (#576): theirs by name, though the right stays the entry's kind (world.rules).
            if (v instanceof ScoreHolderArgument.Result) {
                targeted = true;
                for (Whose w : holders(v, at)) {
                    meets(w);
                    othersChanged |= w.others();
                }
            } else if (v instanceof String) {
                // A plain, quoted or greedy string: a mod's own player argument the parse cannot see.
                strings = true;
            }
        }
    }

    private static long times(CommandWalk.Step at) {
        return Math.max(1, at.sources().size());
    }

    private void summons(Holder<EntityType<?>> type, CommandWalk.Step at) {
        explosiveSummon = type.is(Hazards.EXPLOSIVE);
        if (explosiveSummon) explosives += at.sources().size();
        // A living entity type (mobs; villagers and golems are MISC but alive): it counts toward the live caps unless
        // NoAI. Not an item, arrow, boat or TNT. Every summon resets which one a NoAI tag belongs to.
        summoned = DefaultAttributes.hasSupplier(type.value()) && !type.is(NOT_A_MOB) ? at.sources().size() : 0;
        live += summoned;
        // execute summon <type>: the summon is the call's too, whatever runs after it.
        if (at.inExecute()) also.add(explosiveSummon ? EXPLODES : "spawn");
    }

    private void writes(BlockState state, String written, CommandWalk.Step at) {
        // An explosive block (TNT) a setblock or fill places is an explosion waiting for a spark.
        if (state.is(Hazards.EXPLOSIVE_BLOCK)) {
            explode(times(at));
            tnt = true;
        }
        if (Hazards.spreads(state)) spreads = true;
        CompoundTag data;
        try {
            data = ContentLimits.blockData(server.registryAccess(), written);
        } catch (CommandSyntaxException e) {
            data = null;
        }
        Hazards.unusual(state, data, unusual);
    }

    private void explode(long times) {
        explosives += times;
        also.add(EXPLODES);
    }

    private void entityData(CompoundTag tag, CommandWalk.Step at) {
        // An entity's NBT that explodes (explosive passengers, an ignited creeper, a radius or power).
        double blast = Hazards.explosiveNbt(server, tag, 0);
        if (blast >= 0) {
            explode(explosiveSummon ? 0 : times(at));
            nbtSize = Math.max(nbtSize, blast);
        }
        carries(tag, times(at));
        // summon <mob> <pos> {NoAI:1b}: the mob just summoned stands still and costs the server little.
        if (Mc.bool(tag, "NoAI")) live -= summoned;
        summoned = 0;
    }

    /** #562: a falling block (or a passenger) carrying fire, a fluid or TNT lands as that block, as setblock would place it. */
    private void carries(CompoundTag entity, long times) {
        int carried = Hazards.carriedBlocks(server, entity, 0);
        if ((carried & Hazards.SPREADING) != 0) spreads = true;
        if ((carried & Hazards.EXPLODING) != 0) explode(times);
    }

    /** One part of the execute before the command: whom it runs as or at, what its stores write and its conditions read. */
    private void execute(String name, Object v, StringRange range, CommandWalk.Step at) {
        String sub = at.last(), before = at.beforeLast();
        List<String> literals = at.literals();
        // Execute store result|success <entity|score|storage|bossbar> <its target>: a write there whatever runs
        // after run, read as the command that writes it (data modify entity on that entity, with its owner, place and
        // claim; scoreboard players set; data modify storage; bossbar set). Only the store's own first argument.
        String into = storeInto(name, literals);
        if (into != null && !into.equals("entity")) {
            stores(switch (into) {
                case "score" -> List.of("scoreboard", "players", "set");
                case "storage" -> List.of("data", "modify", "storage");
                default -> List.of("bossbar", "set");
            }, Set.of(Target.NONE));
            for (Whose w : holders(v, at)) if (w.others()) others.put(w.id(), w.name());
            if (into.equals("storage")) storage = v.toString();
        }
        if (storage != null && v instanceof NbtPathArgument.NbtPath) {
            lost |= !SharedSettings.keeps(server, List.of("data", "modify", "storage"), SharedSettings.Named.storage(storage, v));
            storage = null;
        }
        // Execute if|unless function <f> runs that function as its condition: read as the function command it is
        // (mods: never above the player's own level).
        if ("function".equals(sub) && ("if".equals(before) || "unless".equals(before))) stores(List.of("function"), Set.of(Target.NONE));
        if (!(v instanceof EntitySelector s)) return;
        // Who an execute runs it as or at, in plain words (not "positioned as" or "rotated as": a place).
        if ("at".equals(sub) || "as".equals(sub) && !"positioned".equals(before) && !"rotated".equals(before)) {
            Words words = new Words(!s.usesSelector());
            // At most MAX_TARGET_PLACES sources are read (a bound on reads per call; the fork reads them itself).
            for (CommandSourceStack src : at.sources().subList(0, Math.min(at.sources().size(), MAX_TARGET_PLACES))) {
                for (Entity e : matches(s, src)) words.add(e, whose(e));
            }
            args.merge("execute." + sub, new Effect.Arg(range.get(text), false, words.who()),
                    (a, b) -> new Effect.Arg(a.text() + ", " + b.text(), false, a.who().plus(b.who())));
        } else if ("entity".equals(into)) {
            Set<Target> written = EnumSet.noneOf(Target.class);
            for (CommandSourceStack src : at.sources()) {
                if (away && self(s, src)) written.add(Target.SELF);
                for (Entity e : matches(s, src)) {
                    written.add(names(whose(e)));
                    if (!(e instanceof ServerPlayer)) stands(e);
                }
            }
            stores(List.of("data", "modify", "entity"), written);
        } else if ("entity".equals(sub) && (literals.contains("if") || literals.contains("unless"))) {
            // An execute condition on an entity (if|unless entity, items entity, data entity) reads it as data get
            // entity does: another player's whereabouts or things are others.observe.
            Set<Target> read = EnumSet.noneOf(Target.class);
            for (CommandSourceStack src : at.sources()) for (Entity e : matches(s, src)) read.add(names(whose(e)));
            stores(List.of("data", "get", "entity"), read);
        }
    }

    private void stores(List<String> as, Collection<Target> whom) {
        EffectTable.Match match = table.lookup(as);
        if (match != null) for (Target t : whom) stored.add(new Stored(match, t));
    }

    private void targets(String name, EntitySelector s, StringRange range, CommandWalk.Step at) {
        targeted = true;
        boolean lands = name.equals("destination") || name.equals("vehicle"), changes = !NOT_CHANGED.contains(name);
        boolean changesEntities = changes && !("kill".equals(at.last()) && at.literals().contains("loot"));
        Words words = new Words(!s.usesSelector());
        for (CommandSourceStack src : at.sources()) {
            if (away && self(s, src)) {
                seen.add(Target.SELF);
                // As a destination (tp Bob @s) they are where they left (below).
                if (lands && Hazards.deadly(src.getLevel(), BlockPos.containing(src.getPosition()), true)) deadlyPlace = true;
            }
            for (Entity e : matches(s, src)) {
                Whose w = whose(e);
                words.add(e, w);
                meets(w);
                // An entity as the destination (tp Bob <a strider in lava>, ride Bob mount <it>) is where the target
                // lands (and still whom the move is about).
                if (lands && Hazards.deadly((ServerLevel) e.level(), e.blockPosition(), false)) deadlyPlace = true;
                if (changes && w.others()) othersChanged = true;
                boolean player = e instanceof ServerPlayer;
                boolean bot = player && isBot.test(Mc.name(((ServerPlayer) e).getGameProfile()));
                if (changesEntities && (!player || bot)) entityChanged = true;
                if (changesEntities && bot) botChanged = true;
                if (player) playerTarget = true;
                else stands(e);
            }
        }
        args.put(name, new Effect.Arg(range.get(text), false, words.who()));
    }

    /** Where it acts on an entity is a place of the command (claims, zones). */
    private void stands(Entity e) {
        if (targetPlaces.size() >= MAX_TARGET_PLACES) return;
        BlockPos p = e.blockPosition();
        targetPlaces.add(new Effect.At(Dims.id((ServerLevel) e.level()), p.getX(), p.getY(), p.getZ()));
    }

    /**
     * Players a game-profile argument names ({@code op}, {@code ban}, {@code whitelist}), without asking Mojang: a
     * selector resolves as vanilla would; a name is looked up among online players only (an offline or unknown name
     * counts as someone else, by name). Vanilla looks names up when the command runs, never here.
     */
    private void profiles(String name, GameProfileArgument.Result r, StringRange range, CommandWalk.Step at) {
        targeted = true;
        List<Whose> named = new ArrayList<>();
        // Named only when the command names them (a player name); a selector's matches are counted.
        boolean byName = !(r instanceof GameProfileArgument.SelectorResult);
        if (byName) {
            String given = range.get(text).strip();
            // Vanilla's name cache matches any case: with case twins online, each one the name may mean counts.
            for (ServerPlayer online : server.getPlayerList().getPlayers()) {
                if (Mc.name(online.getGameProfile()).equalsIgnoreCase(given)) named.add(whose(online));
            }
            if (named.isEmpty()) named.add(Whose.player(UUID.nameUUIDFromBytes(("name:" + given.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8)), given, requester));
        } else {
            try {
                for (var p : Mc.profiles(r, at.sources().isEmpty() ? source : at.sources().get(0)).entrySet()) {
                    ServerPlayer online = server.getPlayerList().getPlayer(p.getKey());
                    named.add(online != null ? whose(online) : Whose.player(p.getKey(), p.getValue(), requester));
                }
            } catch (CommandSyntaxException ex) {
                // No player matches: the command fails when it runs.
            }
        }
        Map<UUID, String> theirs = new LinkedHashMap<>();
        for (Whose w : named) {
            meets(w);
            if (w.others()) theirs.put(w.id(), w.name());
        }
        if (!theirs.isEmpty()) othersChanged = true;
        args.put(name, new Effect.Arg(range.get(text), false, new Effect.Who(named.contains(Whose.SELF),
                byName ? List.copyOf(theirs.values()) : List.of(), byName ? 0 : theirs.size(), named.contains(Whose.NOBODY) ? 1 : 0)));
    }

    private void place(String name, Coordinates c, CommandWalk.Step at) {
        List<CommandSourceStack> forks = at.sources();
        BlockPos p = c.getBlockPos(forks.get(0));
        places.add(new int[]{p.getX(), p.getY(), p.getZ()});
        args.put(name, Effect.Arg.place(p.getX(), p.getY(), p.getZ()));
        // A teleport's destination only (vanilla names it location; a rotation is no place), for every fork: the target ends
        // up at the last one's. At most MAX_TARGET_PLACES forks are looked at (the last always): a bound on reads.
        if (!name.equals("location")) return;
        for (CommandSourceStack src : forks.subList(Math.max(0, forks.size() - MAX_TARGET_PLACES), forks.size())) {
            // An absolute place may be unknown; a relative one (~, ^) starts where an online entity stands, whose
            // chunk is loaded, or where its player left (#693): unknown too.
            boolean unknownIsDeadly = !c.isXRelative() && !c.isYRelative() && !c.isZRelative() || away && src.getEntity() == null;
            if (deadlyPlace) return;
            deadlyPlace = Hazards.deadly(src.getLevel(), c.getBlockPos(src), unknownIsDeadly);
        }
    }

    // What it all comes to.

    private Effect effect(CommandWalk.Walked w, ContentLimits.Collected<ContentLimits.Amounts> held, String refusal) {
        // Where it runs: the forks' dimension (execute in), else the caller's.
        ServerLevel level = w.sources().isEmpty() ? source.getLevel() : w.sources().get(0).getLevel();
        Map<UUID, String> made = runners(w);
        written(w);
        for (Target t : seen) target = t;
        List<String> path = new ArrayList<>(w.path());
        path.addAll(segments);
        EffectTable.Match match = table.lookup(path);
        // A classified command's strings are messages and names the parse already resolved, not hidden targets.
        boolean unknownTargets = match == null && strings;
        // The box its entry names (fill, clone, fillbiome, setblock; a mod's by its own table), read from this
        // parse over every fork (whatever the level).
        ContentLimits.Amounts amounts = held.value().withVolume(w.volume(match == null ? null : match.entry().box()));
        // A fill of TNT is as many explosives as blocks it writes (as a build of it is), not one per fork.
        if (tnt) explosives = Math.max(explosives, amounts.volume());
        kind = match == null ? Effect.MODS : match.entry().kind(target);
        if (match != null) {
            if (!made.isEmpty() && match.entry().asOthers() != null) {
                others.putAll(made);
                kind = match.entry().asOthers();
                target = Target.OTHERS;
                othersChanged = true;
            }
            // What names nobody and changes the world (tick rate) is done to the world, not to whoever runs it.
            if (!targeted && target == Target.SELF && kind.startsWith("world.") && kind.equals(match.entry().kind(Target.NONE))) target = Target.NONE;
            if (explosives > 0 && (kind.equals("spawn") || kind.equals(Effect.READ))) kind = EXPLODES;
            if (target == Target.OTHERS) onOthers(w, match, path);
        }
        // These stay Java: each reads that vanilla command's own arguments and the world around them, a parse rule no table
        // entry could say.
        if (!w.sources().isEmpty() && !path.isEmpty()) {
            if (match != null && path.get(0).equals("worldborder") && path.size() > 1) border(w, path.get(1), level);
            burial(w, path, level);
        }
        boolean levelsTaken = false;
        // Lowering another player's experience takes from them (set to any value, or add a negative amount).
        if (match != null && target == Target.OTHERS && kind.equals("others.give") && path.size() > 1 && path.get(0).equals("experience")
                && (path.get(1).equals("set") || path.get(1).equals("add") && value(w, "amount") instanceof Integer n && n < 0)) {
            kind = "others.take";
            levelsTaken = true;
        }
        // An argument past its table cap (summed over the forks) is a content limit below the owner.
        if (match != null && refusal == null) refusal = overCap(w, match);
        EffectTable.Undoable undo = undone(match, path);
        // What is too large to keep.
        if (undo != EffectTable.Undoable.NONE) {
            SharedSettings.Named named = new SharedSettings.Named();
            named.add(path, w.last().getArguments().values());
            if (lost || !SharedSettings.keeps(server, path, named)) undo = EffectTable.Undoable.NONE;
        }
        // They come back, but not what they were wanted for meanwhile, so an owner decides first (Effect.unrestorable).
        if (levelsTaken) undo = EffectTable.Undoable.NONE;
        if (w.last().getArguments().values().stream().anyMatch(a -> PlayerState.acts(a.getResult()))) {
            undo = EffectTable.Undoable.min(undo, target == Target.OTHERS ? EffectTable.Undoable.NONE : EffectTable.Undoable.PARTIAL);
        }
        also.remove(kind);
        double size = Math.max(nbtSize, match == null || match.entry().size() == null ? 0 : number(w, match.entry().size()));
        // #574: what a clone's sources hold (every fork's, CommandContent.cloneSource) is copied as it is: fire, a fluid
        // or TNT spreads, flows or explodes on later ticks as the same block placed by setblock would.
        if ((amounts.copies() & ContentLimits.COPIES_SPREADING) != 0) spreads = true;
        if ((amounts.copies() & ContentLimits.COPIES_EXPLOSIVE) != 0) explode(explosives > 0 ? 0 : 1);
        // Undo reverts only what the GM's own operations recorded: an explosive it summons or places, or a strike (its
        // blast), and fire or a fluid it places (their spread or flow), change the world on later
        // ticks outside its change. Not undoable, whatever the kind, and it lands on the world whoever runs it: below
        // the owner that asks the owner (undoable.none, Effect.unrestorable).
        boolean spreading = explosives > 0 || spreads || kind.equals(EXPLODES) || also.contains(EXPLODES);
        if (spreading) undo = EffectTable.Undoable.NONE;
        // As much of a creature as its entry says comes back (audit/CreatureState); of a bot nothing does.
        else if (entityChanged && !EffectTable.readLike(kind)) {
            undo = botChanged || match == null ? EffectTable.Undoable.NONE
                    : EffectTable.Undoable.min(undo, table.undoable(match, Target.ENTITIES, match.entry().kind(Target.ENTITIES)));
        }
        return new Effect(text, true, List.copyOf(path), match == null ? null : match.prefix(), kind, Set.copyOf(also), target,
                Map.copyOf(others), unknownTargets, Dims.id(level), List.copyOf(places), amounts, explosives, w.sources().size(), refusal, size,
                Math.max(0, live), undo.id(), List.copyOf(targetPlaces), mayHitPlayers, spreading, held.found(),
                target == Target.OTHERS && !othersChanged, Collections.unmodifiableMap(args), unusual, entityChanged && !EffectTable.readLike(kind));
    }

    /**
     * Who runs it. Without a target argument it acts on them (kill, clear, gamemode creative): each fork's entity. Returns
     * the other players an execute made run it (execute as Bob run say|msg|trigger …), speaking or acting as them.
     */
    private Map<UUID, String> runners(CommandWalk.Walked w) {
        Map<UUID, String> made = new LinkedHashMap<>();
        for (CommandSourceStack src : w.sources()) {
            Entity e = src.getEntity();
            if (e == null) {
                if (!targeted && away) seen.add(Target.SELF);
                continue;
            }
            Whose runner = whose(e);
            if (!targeted) {
                meets(runner);
                othersChanged |= runner.others();
            }
            if (e instanceof ServerPlayer && e != source.getEntity() && runner.others()) made.put(runner.id(), runner.name());
        }
        return made;
    }

    /** #562: data modify entity &lt;e&gt; BlockState[.Name] set value &lt;v&gt;: the same block carried, written in parts. */
    private void written(CommandWalk.Walked w) {
        if (!(value(w, "targetPath") instanceof NbtPathArgument.NbtPath p) || !(value(w, "value") instanceof Tag value)) return;
        String path = p.toString();
        CompoundTag state;
        if (path.equals("BlockState") && value instanceof CompoundTag whole) {
            state = whole;
        } else if (path.equals("BlockState.Name") || path.equals("BlockState.id")) {
            state = new CompoundTag();
            state.put(path.substring("BlockState.".length()), value.copy());
        } else return;
        CompoundTag carrier = new CompoundTag();
        carrier.put("BlockState", state);
        carries(carrier, Math.max(1, w.sources().size()));
    }

    /** What makes an act on another player worse than its entry says: a harmful effect, a move that kills. */
    private void onOthers(CommandWalk.Walked w, EffectTable.Match match, List<String> path) {
        if (match.prefix().startsWith("effect.give")) {
            boolean infinite = path.contains("infinite");
            int seconds = value(w, "seconds") instanceof Integer n ? n : PRANK_SECONDS;
            int amplifier = value(w, "amplifier") instanceof Integer n ? n : 0;
            // A tag (26.4: effect give Bob #ns:tag) gives all its effects: the worst of them decides.
            List<Holder<MobEffect>> given = new ArrayList<>();
            for (ParsedArgument<CommandSourceStack, ?> a : w.last().getArguments().values()) given.addAll(Mc.mobEffects(a.getResult()));
            for (Holder<MobEffect> mob : given) {
                if (mob.value().getCategory() != MobEffectCategory.HARMFUL) continue;
                // Strong ones (level III and up: levitation 255 kills) are harm whatever their length.
                boolean harm = infinite || seconds > PRANK_SECONDS || amplifier >= 2 || mob.is(HARM)
                        || mob.is(HARM_ABOVE_ONE) && amplifier >= 1
                        // Levitation long enough to lift someone to a deadly fall (about a block a second per level).
                        || mob.is(LIFTS) && (amplifier + 1) * seconds >= LETHAL_LIFT;
                kind = harm ? HARMS : "others.prank";
                if (harm) break;
            }
        }
        // Moving another player below the world's floor kills them and loses what they carry: harm undo cannot bring
        // back, whatever the table says of a move.
        if (deadlyPlace && (match.prefix().startsWith("teleport") || match.prefix().startsWith("spreadplayers") || match.prefix().startsWith("ride"))) {
            kind = HARMS;
        }
    }

    private void harms(Map<UUID, String> whom) {
        if (whom.isEmpty()) return;
        kind = HARMS;
        others.putAll(whom);
        target = Target.OTHERS;
        othersChanged = true;
    }

    /**
     * A world border set, grown less or moved so another player stands outside it kills them by degrees, harm undo
     * cannot bring back. Only the border command shrinks the world around players, so it is read here.
     */
    private void border(CommandWalk.Walked w, String verb, ServerLevel level) {
        if (!verb.equals("set") && !verb.equals("add") && !verb.equals("center")) return;
        var border = level.getWorldBorder();
        double size = border.getSize(), cx = border.getCenterX(), cz = border.getCenterZ();
        // As written, signed: add -100 shrinks.
        if (value(w, "distance") instanceof Number n && !verb.equals("center")) size = verb.equals("set") ? n.doubleValue() : size + n.doubleValue();
        if (verb.equals("center") && !places.isEmpty()) {
            cx = places.getLast()[0] + 0.5;
            cz = places.getLast()[2] + 0.5;
        }
        Map<UUID, String> outside = new LinkedHashMap<>();
        for (var p : level.players()) {
            if (p.getUUID().equals(requester) || isBot.test(Mc.name(p.getGameProfile()))) continue;
            if (Math.abs(p.getX() - cx) > size / 2 || Math.abs(p.getZ() - cz) > size / 2) outside.put(p.getUUID(), Mc.name(p.getGameProfile()));
        }
        harms(outside);
    }

    /**
     * A write that puts lava, fire or a solid block where another player's feet or head are (execute at Bob run
     * fill ~-1 ~ ~-1 ~1 ~1 ~1 lava, a clone of stone over him) kills them as surely as moving them there: harm undo
     * cannot bring back. What lands at a position: setblock and fill by their mode, clone what its source holds there.
     */
    private void burial(CommandWalk.Walked w, List<String> path, ServerLevel level) {
        BlockState placed = null;
        for (ParsedArgument<CommandSourceStack, ?> a : w.last().getArguments().values()) if (a.getResult() instanceof BlockInput b) placed = b.getState();
        if (placed != null && !places.isEmpty() && Hazards.kills(placed, level, BlockPos.ZERO)) {
            int[] lo = places.get(0).clone(), hi = places.get(0).clone();
            for (int[] p : places) for (int k = 0; k < 3; k++) {
                lo[k] = Math.min(lo[k], p[k]);
                hi[k] = Math.max(hi[k], p[k]);
            }
            // What the fill's mode writes: keep only where air is, hollow and outline only their shell,
            // replace with a filter only what it matches; a plain fill, destroy and setblock every position.
            String mode = path.size() > 1 ? path.getLast() : "";
            @SuppressWarnings("unchecked")
            Predicate<BlockInWorld> filter = value(w, "filter") instanceof Predicate<?> f ? (Predicate<BlockInWorld>) f : null;
            harms(Hazards.buried(level, requester, isBot, lo, hi, q -> {
                boolean shell = q.getX() == lo[0] || q.getX() == hi[0] || q.getY() == lo[1] || q.getY() == hi[1] || q.getZ() == lo[2] || q.getZ() == hi[2];
                if ((mode.equals("hollow") || mode.equals("outline")) && !shell) return false;
                if (mode.equals("keep") && !level.getBlockState(q).isAir()) return false;
                return filter == null || filter.test(new BlockInWorld(level, q, true));
            }));
        } else if (path.get(0).equals("clone") && places.size() >= 3) {
            int[] b = places.get(0), e = places.get(1), to = places.get(2);
            ServerLevel named = Mc.dimensionId(value(w, "sourceDimension")) instanceof ResourceLocation dim
                    ? server.getLevel(ResourceKey.create(Registries.DIMENSION, dim)) : null;
            ServerLevel from = named == null ? level : named;
            int[] hi = new int[3], back = new int[3];
            for (int k = 0; k < 3; k++) {
                hi[k] = to[k] + Math.abs(e[k] - b[k]);
                back[k] = Math.min(b[k], e[k]) - to[k];
            }
            harms(Hazards.buried(level, requester, isBot, to, hi, q -> {
                BlockPos src = q.offset(back[0], back[1], back[2]);
                var chunk = from.getChunkSource().getChunkNow(src.getX() >> 4, src.getZ() >> 4);
                return chunk != null && Hazards.kills(chunk.getBlockState(src), from, src);
            }));
        }
    }

    private static String overCap(CommandWalk.Walked w, EffectTable.Match match) {
        for (var c : match.entry().caps().entrySet()) {
            double n = number(w, c.getKey());
            if (n > c.getValue()) return String.format(Locale.ROOT, "Below owner, %s %s is at most %.0f (here %.0f)",
                    match.prefix().replace('.', ' '), c.getKey(), c.getValue(), n);
        }
        return null;
    }

    /**
     * What an undo of it brings back: the least of the command's and each store's own. A store's write counts as the
     * command's when it weighs more (a read stored into someone's pet is taking from them), else beside it.
     */
    private EffectTable.Undoable undone(EffectTable.Match match, List<String> path) {
        EffectTable.Undoable undo = undoable(table, match, target, kind, oddSlot && playerTarget && path.contains("entity"));
        for (Stored s : stored) {
            String k = s.match().entry().kind(s.target());
            undo = EffectTable.Undoable.min(undo, table.undoable(s.match(), s.target(), k));
            if (kind.equals(Effect.READ) || kind.startsWith("chat.")) {
                also.add(kind);
                kind = k;
            } else also.add(k);
        }
        return undo;
    }

    /** An argument of the command that runs, as vanilla parsed it; null without it. */
    private static Object value(CommandWalk.Walked w, String name) {
        ParsedArgument<CommandSourceStack, ?> a = w.last().getArguments().get(name);
        return a == null ? null : a.getResult();
    }

    /** A numeric argument over every fork; a negative one never offsets another strike's. */
    private static double number(CommandWalk.Walked w, String name) {
        return value(w, name) instanceof Number n ? Math.max(0, n.doubleValue()) * Math.max(1, w.sources().size()) : 0;
    }

    /**
     * Whether a selector may match a player, whoever is online: any but one limited to a non-player entity type
     * ({@code @e[type=item]}); {@code @s} may (a pack's function runs as whoever calls it). Read from the parsed
     * selector (its type test has no getter: {@code mixin/EntitySelectorAccess}).
     */
    public static boolean mayHitPlayers(EntitySelector s) {
        // @s too: a pack's function runs as whoever calls it (execute as @a run function, an advancement's reward), so
        // only a type that is not a player keeps a selector off players.
        if (!s.includesEntities()) return true;
        if (((EntitySelectorAccess) s).almighty$type() instanceof EntityType<?> type) {
            return "minecraft:player".equals(String.valueOf(BuiltInRegistries.ENTITY_TYPE.getKey(type)));
        }
        return true;
    }

    /** {@code @s} for a source without an entity. */
    private static boolean self(EntitySelector s, CommandSourceStack src) {
        return s.isSelfSelector() && src.getEntity() == null;
    }

    /** Whom a selector matches; nobody where its source may not use it: it matches nothing when it runs either. */
    private static List<? extends Entity> matches(EntitySelector s, CommandSourceStack src) {
        try {
            return s.findEntities(src);
        } catch (CommandSyntaxException e) {
            return List.of();
        }
    }

    private Whose whose(Entity e) {
        return Whose.of(e, requester, isBot);
    }

    private void meets(Whose w) {
        seen.add(names(w));
    }

    /** Its other player goes on the list of those it is about. */
    private Target names(Whose w) {
        if (w.others()) others.put(w.id(), w.name());
        return w.target();
    }

    /** The entities among the score holders an argument names; a bare name ({@code #total}, a player who is offline) is nobody's here. */
    private List<Whose> holders(Object parsed, CommandWalk.Step at) {
        List<Whose> out = new ArrayList<>();
        for (CommandSourceStack src : at.sources()) {
            for (var holder : Mc.scoreHolders(parsed, src)) if (holder instanceof Entity e) out.add(whose(e));
        }
        return out;
    }

    /** A write an execute store makes: the table entry of the command that would write it, and whom. */
    private record Stored(EffectTable.Match match, Target target) {}

    /**
     * What an {@code execute store result|success} writes into, when {@code name} is that store's own first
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
     * What an undo of this command brings back: the table's value; when the reader raised the kind (a harmful
     * effect, a summoned explosive) no more than the raised kind's default; and journal becomes partial when the command
     * reaches what the journal does not record ({@code unrecorded}).
     */
    static EffectTable.Undoable undoable(EffectTable table, EffectTable.Match match, Target target, String kind, boolean unrecorded) {
        EffectTable.Undoable u = table.undoable(match, target, kind);
        if (match != null && !kind.equals(match.entry().kind(target))) u = EffectTable.Undoable.min(u, table.undoable(kind));
        if (unrecorded && u == EffectTable.Undoable.JOURNAL) u = EffectTable.Undoable.PARTIAL;
        return u;
    }

    /**
     * Whether an {@code item}/{@code loot} slot argument names a slot of a player, which the journal's player snapshot
     * records: container, hotbar and inventory slots, the hands and the armour, the ender chest, the cursor and the crafting grid.
     */
    static boolean snapshotSlot(int slot) {
        return slot >= 0 && slot < 36 || slot >= 98 && slot <= 103 || slot >= 200 && slot < 227 || slot >= 499 && slot < 504;
    }

    /**
     * Whom one selector matched, in words ({@link Effect.Who}): the requester's own; another player (or what is theirs)
     * by name only when the command named them ({@code byName}: a player name or UUID, not a selector), else counted,
     * so a question or receipt never tells a requester who stands where (others.observe); other entities counted.
     */
    private static final class Words {
        private final boolean byName;
        private boolean self;
        private final Map<UUID, String> named = new LinkedHashMap<>();
        private final Set<UUID> others = new HashSet<>(), entities = new HashSet<>();

        Words(boolean byName) {
            this.byName = byName;
        }

        void add(Entity e, Whose w) {
            switch (w.target()) {
                case SELF -> self = true;
                case OTHERS -> {
                    if (byName) named.put(w.id(), w.name());
                    else others.add(e.getUUID());
                }
                default -> entities.add(e.getUUID());
            }
        }

        Effect.Who who() {
            return new Effect.Who(self, List.copyOf(named.values()), others.size(), entities.size());
        }
    }
}
