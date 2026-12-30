package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.ParsedArgument;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.NbtPathArgument;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.item.ItemInput;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.pattern.BlockInWorld;
import net.minecraft.world.level.chunk.LevelChunk;
import ua.zentix.almighty.act.CommandVolume;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.packs.PackKinds;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.ContentLimits.Amounts;
import ua.zentix.almighty.policy.ContentLimits.Collected;
import ua.zentix.almighty.policy.effect.EffectTable;
import ua.zentix.almighty.policy.effect.Hazards;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * What one command holds beyond the content limits below the owner ({@link ContentLimits}, whose scope collects it) and
 * what it takes from the hourly quotas ({@link Amounts}). Every parsed argument is read by its type: {@link BlockInput}
 * ({@code setblock}, {@code fill}), {@link ItemInput} ({@code give}, {@code item replace}), an entity type ({@code
 * summon}, {@code execute summon}), text and NBT, so no spelling of the command hides one. What it takes counts once per
 * fork of its {@code execute} ({@link CommandWalk}). One per walk. Server thread.
 */
public final class CommandContent implements CommandWalk.Visitor {
    private final MinecraftServer server;
    private final EffectTable table;
    private final String text;
    private long items, blocks, summons;
    /** What its inline values roll, and what one use of its item modifier does. */
    private long rolls, modifier;
    /** What one placed block's data holds (where {@code blocks.data} is lifted): charged per block. */
    private Amounts perBlock = Amounts.NONE;
    /** Every text the command carries, checked once the walk is done ({@link ComponentCheck}). */
    private final List<JsonElement> components = new ArrayList<>();

    /** For a walk of {@code text}, the parsed line; {@code table} names the box a command writes. */
    public CommandContent(MinecraftServer server, EffectTable table, String text) {
        this.server = server;
        this.table = table;
        this.text = text;
    }

    /**
     * What {@code parsed} ({@link CommandWalk#parse}) holds beyond the limits and takes, whatever level it later runs at. A
     * line that is no whole command takes nothing: vanilla refuses it when it runs.
     */
    public static Collected<Amounts> check(CommandDispatcher<CommandSourceStack> dispatcher, MinecraftServer server,
                                           ParseResults<CommandSourceStack> parsed, EffectTable table) throws RpcException {
        return ContentLimits.collect(() -> {
            CommandContent content = new CommandContent(server, table, parsed.getReader().getString());
            CommandWalk.Walked w = CommandWalk.walk(dispatcher, parsed, content);
            return w == null ? Amounts.NONE : content.takes(w);
        });
    }

    @Override
    public void literal(String lit, CommandWalk.Step at) throws RpcException {
        if (at.inExecute() && lit.equals("passengers") && "on".equals(at.beforeLast())) {
            ContentLimits.refuse(ContentLimits.PASSENGERS, "execute on passengers repeats the command for an unknown number of entities;"
                    + " below the owner, name one target instead");
        }
        // place puts down features and structures (dungeons with spawners, trial chambers): nothing to check first.
        // These literal checks stay Java: each reads where the literal stands in the parse (the command that runs,
        // not an execute subcommand) and pairs it with vanilla's own arguments, a parse rule rather than data.
        // A dialog (26.x) acts as whoever clicks its buttons (the parsed literal, not the text).
        if (lit.equals("dialog") && (!at.inExecute() || at.literals().size() == 1 || "run".equals(at.beforeLast()))) {
            ContentLimits.refuse(ContentLimits.CLICKS, "Below owner, commands may not show dialogs (dialog): their buttons act as whoever clicks");
        }
        if (lit.equals("place") && (!at.inExecute() || at.literals().size() == 1 || "run".equals(at.beforeLast()))) {
            ContentLimits.refuse(ContentLimits.PLACE, "place (features, structures, jigsaws) can put down spawners and"
                    + " chests that cannot be checked first: needs the owner; build it instead");
        }
    }

    @Override
    public void argument(String name, Object v, StringRange range, CommandWalk.Step at) throws RpcException {
        String raw = range.get(text);
        if (v instanceof BlockInput b) {
            Tag nbt;
            try {
                nbt = ContentLimits.blockData(server.registryAccess(), raw);
            } catch (CommandSyntaxException e) {
                // Unreadable here though the command parsed: block data, and, where that is lifted, unchecked.
                ContentLimits.refuse(ContentLimits.BLOCKS_DATA, "block \"" + raw + "\": block data ({…}) needs the owner; build block states only");
                ContentLimits.refuse(ContentLimits.UNCHECKED, "block " + raw + ": its data cannot be read: needs the owner");
                nbt = null;
            }
            // What one placed block's data holds (where blocks.data is lifted): charged per block below.
            perBlock = perBlock.plus(ContentLimits.block(server, raw, b.getState(), nbt));
            if (nbt != null) components.add(ContentLimits.asJson(nbt));
        } else if (v instanceof ItemInput i) {
            try {
                ContentLimits.itemWithText(server, raw, Mc.stack(i), components);
            } catch (CommandSyntaxException e) {
                ContentLimits.refuse(ContentLimits.UNCHECKED, raw + ": " + e.getMessage());
            }
        } else if (!at.inExecute() && Mc.slots(v) == 0) {
            // item's slots; a condition (execute if items) only reads them.
            ContentLimits.refuse(ContentLimits.UNCHECKED, raw + ": a slot source finds its slots only when it runs, another player's too: name a slot (hotbar.0) or a range (hotbar.*), or ask the owner");
        } else if (v instanceof Component c) {
            // tellraw, title, bossbar, team and scoreboard text: the parsed component, canonical.
            var json = ContentLimits.json(server.registryAccess(), ComponentSerialization.CODEC, c);
            if (json.isPresent()) components.add(json.get());
            else ContentLimits.refuse(ContentLimits.UNCHECKED, "text that cannot be read back to check: needs the owner");
        } else if (v instanceof String s && (s.strip().startsWith("{") || s.strip().startsWith("["))) {
            // A mod's argument that takes text as a JSON string: read as components too.
            components.add(new JsonPrimitive(s));
        } else if (v instanceof Holder<?> h && h.value() instanceof EntityType<?>) {
            @SuppressWarnings("unchecked") Holder<EntityType<?>> type = (Holder<EntityType<?>>) h;
            ContentLimits.entity(type);
            summons += at.sources().size();
        } else if (name.equals("modifier") && at.literals().contains("modify") && !ContentLimits.inlineText(raw)) {
            // An item modifier named by id (a datapack's, a GM pack's) is loot functions no item argument
            // shows: what it writes cannot be read here, so below the owner it is unchecked. Decided by the
            // argument and its text, not the value's class: 1.21.1 hands a Holder, 26.x a ResourceOrIdArgument
            // result record (review of #542).
            ContentLimits.refuse(ContentLimits.UNCHECKED, raw + ": a named item modifier writes what cannot be checked first: needs the owner");
        } else if (name.equals("modifier") && at.literals().contains("modify") || Mc.inlineValue(v)) {
            // An inline value (item modify's loot function, a predicate, written as SNBT in the command): read with
            // the game's SNBT parser and checked for the text it carries (set_written_book_pages, set_name, set_lore).
            try {
                Tag inline = Mc.parseCompound(raw);
                JsonElement json = ContentLimits.asJson(inline);
                components.add(json);
                // A loot function written inline is read as a pack's loot is: any function writing what
                // a plain item does not carry (enchantments, components, potions …) is items.custom, and
                // set_item's item is checked as an item; names and lore stay plain.
                for (String kind : PackKinds.lootKinds(server, json)) {
                    ContentLimits.refuse(kind, raw + ": an inline loot function that writes what survival items do not carry");
                }
                if (PackKinds.searches(json)) {
                    ContentLimits.refuse(ContentLimits.UNCHECKED, "exploration_map holds the server while it searches for its structure, and needs the owner: locate structure, as a line"
                            + " of a command call, finds it off the tick");
                }
                if (name.equals("modifier")) modifier = rolls(json);
                else rolls += times(rolls(json), at.sources().size());
                Amounts carried = ContentLimits.nbt(server, inline);
                items += carried.items() * at.sources().size();
            } catch (CommandSyntaxException | RuntimeException e) {
                ContentLimits.refuse(ContentLimits.UNCHECKED, raw + ": an inline value that cannot be read to check: needs the owner");
            }
        } else if (v instanceof Tag t) {
            components.add(ContentLimits.asJson(t));
            Amounts carried = ContentLimits.nbt(server, t);
            items += carried.items() * at.sources().size();
            summons += carried.summons() * at.sources().size();
        } else if (v instanceof NbtPathArgument.NbtPath path && touchesItems(path)
                && !readsPath(name, at.literals())) {
            // Any path into item data but vanilla's reads: a mod's command writing one needs the owner too (#571).
            ContentLimits.refuse(ContentLimits.ENTITY_ITEMS, "writing an entity's item data (" + path + ") needs the owner");
        }
    }

    /** What the walked command takes from the quotas; every text it carries and every item it makes is checked here too. */
    public Amounts takes(CommandWalk.Walked w) throws RpcException {
        for (JsonElement json : components) ComponentCheck.check(json);
        blockData(w.literals());
        List<String> lits = w.literals();
        // Items made by a roll or a copy are never an item argument the checks read: loot from any source (a
        // table, fishing, mining a block such as someone's shulker box, a kill) and item … from (a copy of any slot).
        if (lits.contains("loot")) {
            ContentLimits.refuse(ContentLimits.LOOT, "loot gives items that cannot be checked first (a table's roll, a mined block's or a kill's drops): needs the owner");
        }
        if (lits.contains("item") && lits.contains("from")) {
            ContentLimits.refuse(ContentLimits.LOOT, "item … from copies a slot's items, which cannot be checked first: needs the owner");
        }
        String root = w.root();
        var args = w.last().getArguments();
        // A modifier is used on each slot of each target ("target" from 26.3, a block's position too: one a fork).
        if (modifier > 0) {
            rolls += times(times(modifier, targets(args, args.containsKey("target") ? "target" : "targets", w.sources())),
                    args.containsKey("slots") ? Mc.slots(args.get("slots").getResult()) : 1);
        }
        if (rolls > MAX_ROLLS) {
            ContentLimits.refuse(ContentLimits.UNCHECKED, "a number the game rolls one by one (binomial's n, set_random_dyes' number_of_dyes) would hold the tick: below the owner a command may roll "
                    + MAX_ROLLS + " times over all it runs for, and this one may roll " + rolls + "; write it as a smaller number (a score, a sum or a stored value counts as the largest there is)");
        }
        // data merge entity {…}: an entity's item data at the top of the compound.
        if ("data".equals(root) && lits.contains("merge") && args.get("nbt") != null && args.get("nbt").getResult() instanceof CompoundTag c) {
            for (String k : Mc.keys(c)) {
                if (ContentLimits.ITEM_KEYS.contains(k)) ContentLimits.refuse(ContentLimits.ENTITY_ITEMS, "writing an entity's item data (" + k + ") needs the owner");
            }
        }
        int copies = "clone".equals(root) ? cloneSource(server, w) : 0;
        // The box its effect-table entry names (fill, clone, fillbiome, setblock; a mod's by its own table): each
        // position a block, with what each placed block carries.
        var match = table.lookup(w.path());
        long v = w.volume(match == null ? null : match.entry().box());
        blocks += v;
        items += perBlock.items() * v;
        summons += perBlock.summons() * v;
        // give and item … with: their own count and target arguments (vanilla's argument names), read off the parse.
        if (root != null) {
            switch (root) {
                case "give" -> items += intArg(args, "count", 1) * targets(args, "targets", w.sources());
                case "item" -> {
                    // From 26.3 the target is "target", a block's position too (one a fork), and fill repeats the stack in every slot.
                    if (lits.contains("with")) items += intArg(args, "count", 1) * targets(args, args.containsKey("target") ? "target" : "targets", w.sources())
                            * (lits.contains("fill") ? Math.max(1, Mc.slots(args.get("slots").getResult())) : 1);
                }
                default -> {}
            }
        }
        return new Amounts(items, blocks, summons, 0, copies);
    }

    /**
     * How often an inline value may roll in one command (#888). Vanilla rolls in a loop up to 2^31-1 times, and what it rolls
     * may be a number provider of its own. Measured, 1.21.1 to 26.4.1: 11-24 ns a roll of a binomial, 18-52 ns of a dye, so
     * this many take 11 to 52 ms, about a tick at most, and the largest binomial 24 s.
     */
    public static final long MAX_ROLLS = 1_000_000;

    /** The most rolls {@code e}, an inline value, makes when it is asked once: the loops whose length a command writes. */
    public static long rolls(JsonElement e) {
        long n = 0;
        if (e instanceof JsonArray a) {
            for (var x : a) n += rolls(x);
        } else if (e instanceof JsonObject o) {
            // A number provider is named by "type", a function by "function" up to 26.1.2; the game ignores the other key.
            for (String key : new String[] {"type", "function"}) {
                switch (PackKinds.vanilla(o, key)) {
                    case "binomial" -> n += most(o.get("n"));
                    case "set_random_dyes" -> n += most(o.get("number_of_dyes"));
                    default -> {}
                }
            }
            for (var x : o.entrySet()) n += rolls(x.getValue());
        }
        return Math.min(n, Integer.MAX_VALUE);
    }

    /**
     * {@code rolls} for each of {@code n}, at most the largest int. One that is nobody yet counts once: an earlier line of the
     * same call may make it. How many a line makes is not known here.
     */
    private static long times(long rolls, long n) {
        return Math.min(rolls * Math.max(1, n), Integer.MAX_VALUE);
    }

    /** The largest number a provider gives: a constant or the end of a range; of any other, known only when it runs, the largest there is. */
    private static long most(JsonElement e) {
        if (e instanceof JsonPrimitive p && p.isNumber()) {
            // Past an int the game cuts it to one: which, differs by version and by how it is written.
            double d = p.getAsDouble();
            return d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE ? Math.max(0, (long) d) : Integer.MAX_VALUE;
        }
        if (e instanceof JsonObject o) {
            String type = PackKinds.vanilla(o, "type");
            if (type.equals("constant")) return most(o.get("value"));
            // Without a type it is a range too.
            if (type.equals("uniform") || !o.has("type")) return Math.max(most(o.get("min")), most(o.get("max")));
        }
        return Integer.MAX_VALUE;
    }

    /**
     * Whether vanilla only reads the NBT path argument {@code name} that follows {@code literals} (#571): {@code data get
     * <entity|block|storage> <target> <path>}, {@code execute if|unless data <…> <target> <path>}, and the source of
     * {@code data modify … from}. Everything else (writes, a mod's own path arguments) is not known to be a read.
     */
    static boolean readsPath(String name, List<String> literals) {
        if (name.equals("sourcePath")) return true;
        int n = literals.size();
        if (n < 3) return false;
        String verb = literals.get(n - 2), before = literals.get(n - 3);
        return verb.equals("get") && before.equals("data") || verb.equals("data") && (before.equals("if") || before.equals("unless"));
    }

    /** Whether an NBT path starts at an entity's item data ({@link ContentLimits#ITEM_KEYS}); its first name is a plain token. */
    static boolean touchesItems(NbtPathArgument.NbtPath path) {
        String t = path.toString();
        int end = 0;
        while (end < t.length() && ".[{".indexOf(t.charAt(end)) < 0) end++;
        String first = t.substring(0, end);
        if (first.startsWith("\"") && first.endsWith("\"") && first.length() > 1) first = first.substring(1, first.length() - 1);
        return ContentLimits.ITEM_KEYS.contains(first);
    }

    /**
     * {@code clone} copies whatever its source holds: below owner the source may hold no block entity (chests full of
     * items, spawners, command blocks: duplication) and no never-built block. Returns what it copies that changes the
     * world on later ticks ({@link Amounts#copies}, #574: fire, a fluid, TNT), the same scan of every fork's own source
     * box (an {@code execute} repeats it per entity) in its own dimension ({@code clone from}). Loaded chunks only
     * (clone itself refuses an unloaded source); a box past {@code CommandVolume.MAX_PER_CALL} is not read (the call is
     * refused for its size) and counts as spreading, so the scan is bounded.
     */
    private static int cloneSource(MinecraftServer server, CommandWalk.Walked w) throws RpcException {
        var args = w.last().getArguments();
        if (!(args.get("begin") != null && args.get("begin").getResult() instanceof Coordinates a)
                || !(args.get("end") != null && args.get("end").getResult() instanceof Coordinates b)) return 0;
        // clone … filtered <block>: only what the filter matches is copied (masked skips only air, which never spreads).
        @SuppressWarnings("unchecked")
        Predicate<BlockInWorld> filter = args.get("filter") != null && args.get("filter").getResult() instanceof Predicate<?> f ? (Predicate<BlockInWorld>) f : null;
        int copies = 0;
        // Lifted once (the scope let it pass), the rest of the box is not asked again per block.
        boolean[] lifted = {false, false}; // never built, block data
        for (CommandSourceStack src : w.sources()) {
            ServerLevel level = src.getLevel();
            if (args.get("sourceDimension") != null && Mc.dimensionId(args.get("sourceDimension").getResult()) instanceof ResourceLocation dim) {
                level = server.getLevel(ResourceKey.create(Registries.DIMENSION, dim));
                if (level == null) return copies;
            }
            BlockPos p = a.getBlockPos(src), q = b.getBlockPos(src);
            copies |= scanSource(level, p, q, filter, lifted);
        }
        return copies;
    }

    /**
     * One clone source box {@code p..q} in {@code level}, read through loaded chunks only: refuses a block entity or a
     * never-built block (each once, {@code lifted}) and returns what it copies that spreads or explodes
     * ({@link Amounts#copies}); past {@code CommandVolume.MAX_PER_CALL} positions it reads nothing and returns
     * {@link ContentLimits#COPIES_SPREADING}. Public for its GameTest ({@code GmDecideGameTests.spreadingCopiesAskTheOwner}).
     */
    public static int scanSource(ServerLevel level, BlockPos p, BlockPos q, Predicate<BlockInWorld> filter, boolean[] lifted) throws RpcException {
        BlockPos lo = new BlockPos(Math.min(p.getX(), q.getX()), Math.min(p.getY(), q.getY()), Math.min(p.getZ(), q.getZ()));
        BlockPos hi = new BlockPos(Math.max(p.getX(), q.getX()), Math.max(p.getY(), q.getY()), Math.max(p.getZ(), q.getZ()));
        long volume = (long) (hi.getX() - lo.getX() + 1) * (hi.getY() - lo.getY() + 1) * (hi.getZ() - lo.getZ() + 1);
        if (volume > CommandVolume.MAX_PER_CALL) return ContentLimits.COPIES_SPREADING;
        int copies = 0;
        for (int cx = lo.getX() >> 4; cx <= hi.getX() >> 4; cx++) {
            for (int cz = lo.getZ() >> 4; cz <= hi.getZ() >> 4; cz++) {
                LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                for (BlockPos be : chunk.getBlockEntities().keySet()) {
                    if (!lifted[1] && be.getX() >= lo.getX() && be.getX() <= hi.getX() && be.getY() >= lo.getY() && be.getY() <= hi.getY()
                            && be.getZ() >= lo.getZ() && be.getZ() <= hi.getZ()) {
                        ContentLimits.refuse(ContentLimits.BLOCKS_DATA, "clone of blocks that hold data (a chest, a spawner at " + be.toShortString()
                                + ") needs the owner");
                        lifted[1] = true;
                    }
                }
                int x0 = Math.max(lo.getX(), cx << 4), x1 = Math.min(hi.getX(), (cx << 4) + 15);
                int z0 = Math.max(lo.getZ(), cz << 4), z1 = Math.min(hi.getZ(), (cz << 4) + 15);
                BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
                for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) for (int y = lo.getY(); y <= hi.getY(); y++) {
                    BlockState st = chunk.getBlockState(m.set(x, y, z));
                    if (!lifted[0] && st.is(ContentLimits.NEVER_BUILD)) {
                        ContentLimits.refuse(ContentLimits.NEVER_BUILT, "clone of " + BuiltInRegistries.BLOCK.getKey(st.getBlock())
                                + " (#almighty:never_build) needs the owner");
                        lifted[0] = true;
                    }
                    boolean spreads = Hazards.spreads(st);
                    boolean explodes = st.is(Hazards.EXPLOSIVE_BLOCK);
                    // The filter is asked only of what would matter (its chunk is loaded: the read loads nothing).
                    if ((spreads || explodes) && (filter == null || filter.test(new BlockInWorld(level, m.immutable(), false)))) {
                        if (spreads) copies |= ContentLimits.COPIES_SPREADING;
                        if (explodes) copies |= ContentLimits.COPIES_EXPLOSIVE;
                    }
                }
            }
        }
        return copies;
    }

    /** {@code data merge|modify block …} and {@code execute store … block}: block-entity data, which builds never take below owner. */
    private static void blockData(List<String> literals) throws RpcException {
        for (int i = 0; i < literals.size(); i++) {
            String l = literals.get(i);
            if (l.equals("merge") || l.equals("modify") || l.equals("store")) {
                for (int j = i + 1; j < literals.size(); j++) {
                    String t = literals.get(j);
                    if (t.equals("block")) {
                        ContentLimits.refuse(ContentLimits.BLOCKS_DATA, "writing block data (" + l + " … block) needs the owner");
                        return;
                    }
                    if (t.equals("entity") || t.equals("storage") || t.equals("bossbar") || t.equals("score")) break;
                }
            }
        }
    }

    private static long intArg(Map<String, ParsedArgument<CommandSourceStack, ?>> args, String name, long fallback) {
        ParsedArgument<CommandSourceStack, ?> a = args.get(name);
        return a != null && a.getResult() instanceof Integer n ? Math.max(0, n) : fallback;
    }

    /** Entities a selector argument matches, summed over the command's forks; no such argument: one per fork. */
    private static long targets(Map<String, ParsedArgument<CommandSourceStack, ?>> args, String name, List<CommandSourceStack> sources) {
        ParsedArgument<CommandSourceStack, ?> a = args.get(name);
        if (a == null || !(a.getResult() instanceof EntitySelector s)) return sources.size();
        long n = 0;
        for (CommandSourceStack src : sources) {
            try {
                n += s.findEntities(src).size();
            } catch (CommandSyntaxException e) {
                // A selector the source may not use matches nothing when it runs either.
            }
        }
        return n;
    }
}
