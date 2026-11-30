package ua.zentix.almighty.policy;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedArgument;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.commands.arguments.coordinates.Coordinates;
import net.minecraft.commands.arguments.item.ItemInput;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Content limits below owner (plan 4.3, step 7; feedback F2: on every path). Builds take block states only — no NBT,
 * so no command blocks with commands, signs with click events or spawner data — and never blocks in the datapack tag
 * {@code #almighty:never_build} (command, structure and jigsaw blocks, spawners); items are plain, never one in
 * {@code #almighty:never_give} nor a spawn egg; summons are never an entity in {@code #almighty:never_summon} (wither,
 * ender dragon, command-block and spawner minecarts). Item components are those survival gives
 * ({@link #PLAIN_COMPONENTS}: enchantments up to their maximum level, names, fireworks …), so "sharpness 255" or an
 * attribute-modified sword needs the owner, a fully enchanted pickaxe does not. Datapacks may add to all three tags.
 *
 * <p>The same limits hold for commands ({@link #command}): the command is parsed by vanilla's own dispatcher with the
 * source it will run with (raised to level 4 for the parse only, so a limit holds whatever level it later runs at),
 * and every parsed argument is read by its type: {@link BlockInput} ({@code setblock}, {@code fill}), {@link ItemInput}
 * ({@code give}, {@code item replace}), an entity type ({@code summon}, {@code execute summon}) and NBT ({@code summon}'s
 * data, {@code data merge|modify}), so no spelling of the command hides one. The parse also gives what the command
 * takes from the hourly quotas ({@link Amounts}: items given, blocks written, entities summoned), multiplied by the
 * entities an {@code execute as|at} runs it for, which the gate charges ({@link Gate#charge}).
 */
public final class ContentLimits {
    public static final TagKey<Block> NEVER_BUILD = TagKey.create(Registries.BLOCK, ResourceLocation.fromNamespaceAndPath(Almighty.ID, "never_build"));
    public static final TagKey<Item> NEVER_GIVE = TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath(Almighty.ID, "never_give"));
    public static final TagKey<EntityType<?>> NEVER_SUMMON = TagKey.create(Registries.ENTITY_TYPE,
            ResourceLocation.fromNamespaceAndPath(Almighty.ID, "never_summon"));

    /** NBT keys that carry block-entity data or spawner content (a falling spawner, a spawner minecart's mobs, a command). */
    static final Set<String> BLOCK_DATA_KEYS = Set.of("TileEntityData", "block_entity_data", "SpawnData", "SpawnPotentials", "Command");
    /** NBT keys of a block state written into an entity (falling blocks, displays, minecart contents). */
    static final Set<String> BLOCK_STATE_KEYS = Set.of("BlockState", "block_state", "DisplayState");
    /**
     * Item components a player could have in survival or on a crafting table (feedback F2: "fully enchanted" tools and
     * firework rockets are ordinary asks, R48): names, lore, colours, damage, enchantments up to their maximum level,
     * potions without custom effects, fireworks, trims, banners, books, heads, and containers whose contents pass the
     * same check. Anything else (attribute modifiers, unbreakable, entity, block or custom data, tool and food
     * overrides, removed components) needs the owner.
     */
    static final Set<String> PLAIN_COMPONENTS = Set.of("enchantments", "stored_enchantments", "custom_name", "item_name", "lore",
            "dyed_color", "damage", "repair_cost", "potion_contents", "fireworks", "firework_explosion", "trim", "banner_patterns",
            "base_color", "enchantment_glint_override", "writable_book_content", "written_book_content", "profile", "instrument",
            "container", "bundle_contents", "charged_projectiles", "suspicious_stew_effects", "map_color", "pot_decorations",
            "jukebox_playable", "note_block_sound", "ominous_bottle_amplifier", "rarity", "hide_tooltip", "hide_additional_tooltip",
            "tooltip_display", "provides_trim_material", "provides_banner_patterns");
    /** {@code execute} subcommands whose next selector runs the rest once per matched entity. */
    static final Set<String> FAN_OUT = Set.of("as", "at", "entity");

    private ContentLimits() {}

    /** What one command takes from the hourly quotas (before it runs). */
    public record Amounts(long items, long blocks, long summons) {
        public static final Amounts NONE = new Amounts(0, 0, 0);

        public Amounts plus(Amounts o) {
            return new Amounts(items + o.items, blocks + o.blocks, summons + o.summons);
        }

        public boolean none() {
            return items == 0 && blocks == 0 && summons == 0;
        }
    }

    /** A build block below owner: refused with the reason if it carries NBT or is in {@code #almighty:never_build}. */
    public static void block(String text, BlockState state, boolean hasNbt) throws RpcException {
        if (hasNbt) {
            throw new RpcException(403, "policy", "block \"" + text + "\": block data ({…}) needs the owner; build block states only");
        }
        if (state.is(NEVER_BUILD)) {
            throw new RpcException(403, "policy", "block \"" + text + "\" is never built for others (#almighty:never_build)");
        }
    }

    /** An item below owner (plain, from the {@code give} method): refused if never given or a spawn egg. */
    public static void item(String text, ItemStack stack) throws RpcException {
        if (stack.is(NEVER_GIVE)) throw new RpcException(403, "policy", text + " is never given (#almighty:never_give)");
        // Spawn eggs work in survival (a wither from one egg): never below owner, whatever mod adds them.
        if (stack.getItem() instanceof net.minecraft.world.item.SpawnEggItem) {
            throw new RpcException(403, "policy", text + ": spawn eggs are given only by the owner");
        }
    }

    /**
     * An item with its components below owner: {@link #item(String, ItemStack)}, then only {@link #PLAIN_COMPONENTS},
     * enchantments at most their maximum level, potions without custom effects, and every item held inside (bundles,
     * shulker boxes, loaded crossbows) checked the same way.
     */
    public static void item(MinecraftServer server, String text, ItemStack stack) throws RpcException {
        item(server, text, stack, 0);
    }

    private static void item(MinecraftServer server, String text, ItemStack stack, int depth) throws RpcException {
        item(text, stack);
        DataComponentPatch patch = stack.getComponentsPatch();
        if (patch.isEmpty()) return;
        DataComponentPatch other = patch.forget(t -> {
            ResourceLocation id = BuiltInRegistries.DATA_COMPONENT_TYPE.getKey(t);
            return id != null && id.getNamespace().equals("minecraft") && PLAIN_COMPONENTS.contains(id.getPath());
        });
        if (!other.isEmpty()) {
            throw new RpcException(403, "policy", text + ": item components beyond what survival gives (" + other
                    + ") need the owner");
        }
        for (var type : List.of(DataComponents.ENCHANTMENTS, DataComponents.STORED_ENCHANTMENTS)) {
            ItemEnchantments e = stack.get(type);
            if (e == null) continue;
            for (var entry : e.entrySet()) {
                int max = entry.getKey().value().getMaxLevel();
                if (entry.getIntValue() > max) {
                    throw new RpcException(403, "policy", text + ": " + entry.getKey().unwrapKey().map(k -> Mc.id(k).toString()).orElse("?")
                            + " " + entry.getIntValue() + " is above its maximum level " + max + " (the owner may)");
                }
            }
        }
        var potion = stack.get(DataComponents.POTION_CONTENTS);
        if (potion != null && !potion.customEffects().isEmpty()) {
            throw new RpcException(403, "policy", text + ": potions with custom effects need the owner");
        }
        // Held items (containers, bundles, crossbows): every item inside, as its own saved form.
        Tag saved = DataComponentPatch.CODEC.encodeStart(server.registryAccess().createSerializationContext(NbtOps.INSTANCE), patch)
                .result().orElse(null);
        if (saved == null) throw new RpcException(403, "policy", text + ": its components cannot be checked: needs the owner");
        nbt(server, saved, depth + 1);
    }
    /** An entity type below owner: refused if it is in {@code #almighty:never_summon}. */
    public static void entity(Holder<EntityType<?>> type) throws RpcException {
        if (type.is(NEVER_SUMMON)) {
            throw new RpcException(403, "policy", "Never summoned for others: " + type.unwrapKey().map(k -> Mc.id(k).toString()).orElse("?")
                    + " (#almighty:never_summon)");
        }
    }

    /**
     * NBT written into the world by a command below owner (summon data, {@code data merge|modify} values): refused if
     * it carries item components, block-entity or spawner data, a never-given item or never-summoned entity id
     * (passengers, held items, minecart contents), or a never-built block state.
     */
    public static void nbt(MinecraftServer server, Tag tag) throws RpcException {
        nbt(server, tag, 0);
    }

    private static void nbt(MinecraftServer server, Tag tag, int depth) throws RpcException {
        if (depth > 32) throw new RpcException(403, "policy", "NBT nested too deep to check: needs the owner");
        if (tag instanceof CompoundTag c) {
            String id = Mc.text(c.get("id"));
            if (id != null && c.contains("components") && itemId(server, id) != null) {
                // An item with components (a held sword, a firework's rocket, a minecart's contents): read it as the game
                // will and check it as an item; its components are not walked again as raw NBT.
                ItemStack stack = ItemStack.CODEC.parse(server.registryAccess().createSerializationContext(NbtOps.INSTANCE), c).result().orElse(null);
                if (stack == null) throw new RpcException(403, "policy", "item " + id + ": its data cannot be read: needs the owner");
                item(server, id, stack, depth + 1);
                for (String k : Mc.keys(c)) if (!k.equals("components")) nbt(server, c.get(k), depth + 1);
                return;
            }
            for (String k : Mc.keys(c)) {
                Tag v = c.get(k);
                if (BLOCK_DATA_KEYS.contains(k)) {
                    throw new RpcException(403, "policy", "NBT " + k + " (block-entity or spawner data) needs the owner");
                }
                if (k.equals("tag") && v instanceof CompoundTag legacy && !Mc.keys(legacy).isEmpty()) {
                    throw new RpcException(403, "policy", "NBT tag (an item's old-style data) needs the owner");
                }
                if (k.equals("id") && Mc.text(v) != null) id(server, Mc.text(v));
                if (BLOCK_STATE_KEYS.contains(k) && v instanceof CompoundTag state) blockName(server, Mc.blockStateName(state.copy()));
                nbt(server, v, depth + 1);
            }
        } else if (tag instanceof net.minecraft.nbt.ListTag list) {
            for (Tag t : list) nbt(server, t, depth + 1);
        }
    }

    private static Holder<Item> itemId(MinecraftServer server, String text) {
        ResourceLocation id = ResourceLocation.tryParse(text);
        if (id == null) return null;
        return server.registryAccess().lookupOrThrow(Registries.ITEM).get(ResourceKey.create(Registries.ITEM, id)).orElse(null);
    }

    /** An {@code id} inside NBT: an entity (passengers, spawn data) or an item (held, worn, contained). */
    private static void id(MinecraftServer server, String text) throws RpcException {
        ResourceLocation id = ResourceLocation.tryParse(text);
        if (id == null) return;
        var entity = server.registryAccess().lookupOrThrow(Registries.ENTITY_TYPE).get(ResourceKey.create(Registries.ENTITY_TYPE, id));
        if (entity.isPresent()) entity(entity.get());
        var item = server.registryAccess().lookupOrThrow(Registries.ITEM).get(ResourceKey.create(Registries.ITEM, id));
        if (item.isPresent()) item(text, new ItemStack(item.get().value()));
    }

    private static void blockName(MinecraftServer server, String text) throws RpcException {
        ResourceLocation id = ResourceLocation.tryParse(text);
        if (id == null) return;
        var block = server.registryAccess().lookupOrThrow(Registries.BLOCK).get(ResourceKey.create(Registries.BLOCK, id));
        if (block.isPresent() && block.get().is(NEVER_BUILD)) {
            throw new RpcException(403, "policy", "block " + text + " is never built for others (#almighty:never_build)");
        }
    }

    /**
     * One command below owner (with or without {@code /}; server thread): refused if anything it names is beyond the
     * content limits, else what it takes from the quotas. {@code source} is the source it will run with. A command
     * that does not parse even at level 4 takes nothing: vanilla refuses it when it runs.
     */
    public static Amounts command(CommandDispatcher<CommandSourceStack> dispatcher, MinecraftServer server, CommandSourceStack source,
                                  String command) throws RpcException {
        String text = command.startsWith("/") ? command.substring(1) : command;
        CommandSourceStack full = Mc.withLevel(source, 4);
        ParseResults<CommandSourceStack> parsed = dispatcher.parse(text, full);
        if (!complete(parsed)) return Amounts.NONE;
        HolderLookup<Block> blocks = server.registryAccess().lookupOrThrow(Registries.BLOCK);
        List<String> literals = new ArrayList<>();
        boolean inExecute = false;
        long fan = 1, items = 0, blocksWritten = 0, summons = 0;
        String last = null;
        CommandContextBuilder<CommandSourceStack> lastContext = null;
        for (CommandContextBuilder<CommandSourceStack> c = parsed.getContext(); c != null; c = c.getChild()) {
            lastContext = c;
            for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
                if (n.getNode() instanceof LiteralCommandNode<CommandSourceStack> l) {
                    String lit = l.getLiteral();
                    if (lit.equals("execute")) inExecute = true;
                    else if (lit.equals("run")) inExecute = false;
                    if (inExecute && lit.equals("passengers") && "on".equals(last)) {
                        throw new RpcException(403, "policy", "execute on passengers repeats the command for an unknown number of entities;"
                                + " below the owner, name one target instead");
                    }
                    last = lit;
                    literals.add(lit);
                    continue;
                }
                ParsedArgument<CommandSourceStack, ?> a = c.getArguments().get(n.getNode().getName());
                if (a == null) continue;
                Object v = a.getResult();
                if (v instanceof BlockInput b) {
                    String raw = n.getRange().get(text);
                    boolean nbt;
                    try {
                        nbt = BlockStateParser.parseForBlock(blocks, raw, true).nbt() != null;
                    } catch (CommandSyntaxException e) {
                        nbt = true;
                    }
                    block(raw, b.getState(), nbt);
                } else if (v instanceof ItemInput i) {
                    String raw = n.getRange().get(text);
                    try {
                        item(server, raw, Mc.stack(i));
                    } catch (CommandSyntaxException e) {
                        throw new RpcException(403, "policy", raw + ": " + e.getMessage());
                    }
                } else if (v instanceof Holder<?> h && h.value() instanceof EntityType<?>) {
                    @SuppressWarnings("unchecked") Holder<EntityType<?>> type = (Holder<EntityType<?>>) h;
                    entity(type);
                    summons += fan;
                } else if (v instanceof Tag t) {
                    nbt(server, t);
                } else if (v instanceof EntitySelector s && inExecute && last != null && FAN_OUT.contains(last)) {
                    fan *= Math.max(0, count(s, full));
                }
            }
        }
        blockData(literals);
        if (literals.contains("loot") && (literals.contains("fish") || literals.lastIndexOf("loot") > literals.indexOf("loot"))) {
            throw new RpcException(403, "policy", "loot from a loot table gives items that cannot be checked first: needs the owner");
        }
        // A command its own source cannot run (a level it lacks) fails without taking anything: nothing to charge.
        if (full != source) {
            ParseResults<CommandSourceStack> own = dispatcher.parse(text, source);
            if (!complete(own)) return Amounts.NONE;
        }
        // The command that runs: the last context's arguments.
        String root = rootOf(literals);
        if (lastContext != null && root != null) {
            var args = lastContext.getArguments();
            switch (root) {
                case "give" -> items += fan * intArg(args, "count", 1) * targets(args, "targets", full);
                case "item" -> {
                    if (literals.contains("with")) items += fan * intArg(args, "count", 1) * (args.containsKey("targets") ? targets(args, "targets", full) : 1);
                }
                case "setblock" -> blocksWritten += fan;
                case "fill" -> blocksWritten += fan * volume(args, "from", "to", full);
                case "clone" -> blocksWritten += fan * volume(args, "begin", "end", full);
                default -> {}
            }
        }
        return new Amounts(items, blocksWritten, summons);
    }

    /**
     * Whether a parse is a whole command that runs: no errors, nothing left over, and a command on its last context
     * ({@code execute … run} keeps the command on the redirect's last child, not on the root).
     */
    public static boolean complete(ParseResults<CommandSourceStack> parsed) {
        if (!parsed.getExceptions().isEmpty() || parsed.getReader().canRead()) return false;
        CommandContextBuilder<CommandSourceStack> c = parsed.getContext();
        while (c.getChild() != null) c = c.getChild();
        return c.getCommand() != null;
    }

    /** {@code data merge|modify block …} and {@code execute store … block}: block-entity data, which builds never take below owner. */
    private static void blockData(List<String> literals) throws RpcException {
        for (int i = 0; i < literals.size(); i++) {
            String l = literals.get(i);
            if (l.equals("merge") || l.equals("modify") || l.equals("store")) {
                for (int j = i + 1; j < literals.size(); j++) {
                    String t = literals.get(j);
                    if (t.equals("block")) {
                        throw new RpcException(403, "policy", "writing block data (" + l + " … block) needs the owner");
                    }
                    if (t.equals("entity") || t.equals("storage") || t.equals("bossbar") || t.equals("score")) break;
                }
            }
        }
    }

    /** The root literal of the command that finally runs (after the last {@code run}). */
    private static String rootOf(List<String> literals) {
        int run = literals.lastIndexOf("run");
        int i = literals.contains("execute") ? run + 1 : 0;
        if (literals.contains("execute") && run < 0) return null;
        return i < literals.size() ? literals.get(i) : null;
    }

    private static long intArg(java.util.Map<String, ParsedArgument<CommandSourceStack, ?>> args, String name, long fallback) {
        ParsedArgument<CommandSourceStack, ?> a = args.get(name);
        return a != null && a.getResult() instanceof Integer n ? Math.max(0, n) : fallback;
    }

    private static long targets(java.util.Map<String, ParsedArgument<CommandSourceStack, ?>> args, String name, CommandSourceStack source) {
        ParsedArgument<CommandSourceStack, ?> a = args.get(name);
        return a != null && a.getResult() instanceof EntitySelector s ? count(s, source) : 1;
    }

    /** How many entities a selector matches now (from the command's own source); an error counts as none. */
    private static long count(EntitySelector s, CommandSourceStack source) {
        try {
            return s.findEntities(source).size();
        } catch (CommandSyntaxException e) {
            return 0;
        }
    }

    private static long volume(java.util.Map<String, ParsedArgument<CommandSourceStack, ?>> args, String from, String to, CommandSourceStack source) {
        ParsedArgument<CommandSourceStack, ?> a = args.get(from), b = args.get(to);
        if (a == null || b == null || !(a.getResult() instanceof Coordinates ca) || !(b.getResult() instanceof Coordinates cb)) return 0;
        BlockPos p = ca.getBlockPos(source), q = cb.getBlockPos(source);
        return (long) (Math.abs(p.getX() - q.getX()) + 1) * (Math.abs(p.getY() - q.getY()) + 1) * (Math.abs(p.getZ() - q.getZ()) + 1);
    }
}
