package ua.zentix.almighty.policy;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.ParsedArgument;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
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
import ua.zentix.almighty.platform.PlainText;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 * entities an {@code execute as|at} runs it for, which the gate charges ({@link Charges#charge}).
 */
public final class ContentLimits {
    /**
     * The content kinds (E2.6, principle 2: limits are liftable defaults). Every refusal here names one; no row of the
     * rights table grants them by default, so below the owner they are refused as before. An owner's row (a profile
     * role's {@code kinds}) that names one lifts it for that role and up; a profile's {@code
     * "*"} never does ({@link ua.zentix.almighty.policy.rights.RightsTable#CONTENT}). The {@code never_*} tags stay the
     * classifier's data.
     */
    public static final String BLOCKS_DATA = "blocks.data", NEVER_BUILT = "blocks.never_build", ITEMS_CUSTOM = "items.custom",
            NEVER_GIVEN = "items.never_give", SPAWN_EGG = "items.spawn_egg", NEVER_SUMMONED = "summon.never_summon",
            PLACE = "world.place", LOOT = "loot.table", ENTITY_ITEMS = "entities.items", PASSENGERS = "execute.passengers",
            UNCHECKED = "content.unchecked", CLICKS = "speak.clicks",
            /** G92: a resource pack whose language files redefine the server's own lines ({@code almighty.*} keys). */
            SERVER_TEXT = "packs.server_text",
            /** G30: building in a claim the requester may not build in (unasked: any claim), {@code world/Claims}. */
            CLAIMS = "others.claims";

    /** A content refusal: 403 {@code policy} naming its kind ({@code content_kind}). */
    public static RpcException refusal(String kind, String message) {
        return new RpcException(403, "policy", message).detail("content_kind", kind);
    }

    /** What a {@link #collect} scope on this thread found: each content kind with the first line naming it, in order. */
    private static final ThreadLocal<Map<String, String>> FOUND = new ThreadLocal<>();

    /** A check run by {@link #collect}. */
    public interface Body<T> {
        T run() throws RpcException;
    }

    /**
     * What a check returned and every content kind it found (E2.6, one decision path): the checks classify, the rights
     * table decides ({@link #within}, or {@code Decide}'s content layer for a command's effects).
     */
    public record Collected<T>(T value, Map<String, String> found) {
        /** The value, or the refusal of the first kind found that {@code held} does not hold (the subject's rows). */
        public T within(java.util.function.Predicate<String> held) throws RpcException {
            for (var f : found.entrySet()) if (!held.test(f.getKey())) throw refusal(f.getKey(), f.getValue());
            return value;
        }
    }

    /**
     * Run {@code body} collecting every content kind it finds instead of stopping at the first (this thread; what a
     * nested scope finds counts for the outer one too). A refusal that names no kind (a hard bound) still throws.
     */
    public static <T> Collected<T> collect(Body<T> body) throws RpcException {
        Map<String, String> outer = FOUND.get(), mine = new java.util.LinkedHashMap<>();
        FOUND.set(mine);
        try {
            return new Collected<>(body.run(), java.util.Collections.unmodifiableMap(mine));
        } finally {
            if (outer == null) FOUND.remove();
            else {
                mine.forEach(outer::putIfAbsent);
                FOUND.set(outer);
            }
        }
    }

    /** Found {@code kind} with {@code message}: kept by the scope ({@link #collect}); outside one, refused at once. */
    static void refuse(String kind, String message) throws RpcException {
        Map<String, String> found = FOUND.get();
        if (found == null) throw refusal(kind, message);
        found.putIfAbsent(kind, message);
    }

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
    private ContentLimits() {}

    /**
     * What one command takes from the hourly quotas (before it runs), and {@code volume}: the positions of the box its
     * effect-table entry names ({@code "box"}) over every fork, for the per-call bound ({@code act/CommandVolume}; set by the effect reader,
     * never charged), and {@code copies}: what a clone's source holds that changes the world on later ticks
     * ({@link #COPIES_SPREADING}, {@link #COPIES_EXPLOSIVE}; #574), read by the effect reader, never charged.
     */
    public record Amounts(long items, long blocks, long summons, long volume, int copies) {
        public static final Amounts NONE = new Amounts(0, 0, 0);

        public Amounts(long items, long blocks, long summons) {
            this(items, blocks, summons, 0, 0);
        }

        public Amounts plus(Amounts o) {
            return new Amounts(items + o.items, blocks + o.blocks, summons + o.summons, volume + o.volume, copies | o.copies);
        }

        public Amounts withVolume(long v) {
            return new Amounts(items, blocks, summons, v, copies);
        }

        public boolean none() {
            return items == 0 && blocks == 0 && summons == 0;
        }
    }

    /**
     * A block below owner: refused with the reason if it carries block-entity data ({@code nbt}, {@link #BLOCKS_DATA})
     * or is in {@code #almighty:never_build}. Where {@code blocks.data} is lifted, the data is still read as any NBT
     * ({@link #nbt}): what it holds (a spawner's mob, a chest's items) is checked by its own kinds, and returned as what
     * one such block carries for the quotas.
     */
    public static Amounts block(MinecraftServer server, String text, BlockState state, Tag nbt) throws RpcException {
        if (nbt != null) refuse(BLOCKS_DATA, "block \"" + text + "\": block data ({…}) needs the owner; build block states only");
        if (state.is(NEVER_BUILD)) refuse(NEVER_BUILT, "block \"" + text + "\" is never built for others (#almighty:never_build)");
        return nbt == null ? Amounts.NONE : nbt(server, nbt);
    }

    /** An item below owner (plain): refused if never given or a spawn egg. */
    public static void item(String text, ItemStack stack) throws RpcException {
        if (stack.is(NEVER_GIVE)) refuse(NEVER_GIVEN, text + " is never given (#almighty:never_give)");
        // Spawn eggs work in survival (a wither from one egg): never below owner, whatever mod adds them.
        if (stack.getItem() instanceof net.minecraft.world.item.SpawnEggItem) {
            refuse(SPAWN_EGG, text + ": spawn eggs are given only by the owner");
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
            refuse(ITEMS_CUSTOM, text + ": item components beyond what survival gives (" + other + ") need the owner");
        }
        for (var type : List.of(DataComponents.ENCHANTMENTS, DataComponents.STORED_ENCHANTMENTS)) {
            ItemEnchantments e = stack.get(type);
            if (e == null) continue;
            for (var entry : e.entrySet()) {
                int max = entry.getKey().value().getMaxLevel();
                if (entry.getIntValue() > max) {
                    refuse(ITEMS_CUSTOM, text + ": " + entry.getKey().unwrapKey().map(k -> Mc.id(k).toString()).orElse("?")
                            + " " + entry.getIntValue() + " is above its maximum level " + max + " (the owner may)");
                }
            }
        }
        var potion = stack.get(DataComponents.POTION_CONTENTS);
        if (potion != null && !potion.customEffects().isEmpty()) {
            refuse(ITEMS_CUSTOM, text + ": potions with custom effects need the owner");
        }
        // Held items (containers, bundles, crossbows): every item inside, as its own saved form.
        Tag saved = DataComponentPatch.CODEC.encodeStart(server.registryAccess().createSerializationContext(NbtOps.INSTANCE), patch)
                .result().orElse(null);
        if (saved == null) {
            refuse(UNCHECKED, text + ": its components cannot be checked: needs the owner");
            return;
        }
        nbt(server, saved, depth + 1, new long[2], false);
    }
    /** An entity type below owner: refused if it is in {@code #almighty:never_summon}. */
    public static void entity(Holder<EntityType<?>> type) throws RpcException {
        if (type.is(NEVER_SUMMON)) {
            refuse(NEVER_SUMMONED, "Never summoned for others: " + type.unwrapKey().map(k -> Mc.id(k).toString()).orElse("?")
                    + " (#almighty:never_summon)");
        }
    }

    /** NBT keys of an entity's held, worn, carried or traded items: a data write there needs the owner (item duplication). */
    static final Set<String> ITEM_KEYS = Set.of("Item", "item", "Items", "Inventory", "EnderItems", "Offers", "HandItems", "ArmorItems",
            "equipment", "body_armor_item", "SaddleItem", "DecorItem", "FireworksItem", "Book", "RecordItem", "drop_chances");

    /**
     * NBT written into the world by a command below owner (summon data, {@code data merge|modify} values): refused if
     * it carries item components beyond survival, block-entity or spawner data, a never-given item or never-summoned
     * entity id (passengers, held items, minecart contents), or a never-built block state. Returns what it carries:
     * passengers (each one summon) and item counts.
     */
    public static Amounts nbt(MinecraftServer server, Tag tag) throws RpcException {
        long[] carried = new long[2];
        nbt(server, tag, 0, carried, false);
        return new Amounts(carried[0], 0, carried[1]);
    }

    private static void nbt(MinecraftServer server, Tag tag, int depth, long[] carried, boolean passenger) throws RpcException {
        if (depth > 32) {
            refuse(UNCHECKED, "NBT nested too deep to check: needs the owner");
            return;
        }
        if (tag instanceof CompoundTag c) {
            String id = Mc.text(c.get("id"));
            if (passenger) carried[1]++;
            if (id != null && itemId(server, id) != null && !passenger) {
                Integer count = Mc.intValue(c.get("count"));
                if (count == null) count = Mc.intValue(c.get("Count"));
                carried[0] += count == null ? 1 : Math.max(0, count);
                if (c.contains("components")) {
                    // An item with components (a held sword, a firework's rocket, a minecart's contents): read it as the
                    // game will and check it as an item; its components are not walked again as raw NBT.
                    ItemStack stack = ItemStack.CODEC.parse(server.registryAccess().createSerializationContext(NbtOps.INSTANCE), c).result().orElse(null);
                    if (stack == null) refuse(UNCHECKED, "item " + id + ": its data cannot be read: needs the owner");
                    else item(server, id, stack, depth + 1);
                    for (String k : Mc.keys(c)) if (!k.equals("components")) nbt(server, c.get(k), depth + 1, carried, false);
                    return;
                }
            }
            for (String k : Mc.keys(c)) {
                Tag v = c.get(k);
                if (BLOCK_DATA_KEYS.contains(k)) refuse(BLOCKS_DATA, "NBT " + k + " (block-entity or spawner data) needs the owner");
                if (k.equals("tag") && v instanceof CompoundTag legacy && !Mc.keys(legacy).isEmpty()) {
                    refuse(ITEMS_CUSTOM, "NBT tag (an item's old-style data) needs the owner");
                }
                if (k.equals("id") && Mc.text(v) != null) id(server, Mc.text(v));
                if (BLOCK_STATE_KEYS.contains(k) && v instanceof CompoundTag state) blockName(server, Mc.blockStateName(state.copy()));
                nbt(server, v, depth + 1, carried, k.equals("Passengers"));
            }
        } else if (tag instanceof net.minecraft.nbt.ListTag list) {
            for (Tag t : list) nbt(server, t, depth + 1, carried, passenger);
        }
    }

    /** Item quota for items inside the patch of a given stack (a bundle of 64 diamonds is 64 more items). */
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
        if (block.isPresent() && block.get().is(NEVER_BUILD)) refuse(NEVER_BUILT, "block " + text + " is never built for others (#almighty:never_build)");
    }

    /** One item as a command's item argument is checked: the item, then the text it carries, added to {@code components}. */
    private static void itemWithText(MinecraftServer server, String raw, ItemStack stack, List<com.google.gson.JsonElement> components) throws RpcException {
        item(server, raw, stack);
        if (stack.isEmpty()) return;
        // E2.10: the text an item carries (a name, lore, a book's pages), read as the game encodes it.
        var json = json(server.registryAccess(), ItemStack.CODEC, stack);
        // An item the game cannot write back is text nobody can read first (review of E2.10).
        if (json.isPresent()) components.add(json.get());
        else refuse(UNCHECKED, raw + ": its components cannot be read back to check: needs the owner");
    }

    /** What {@code give} with this very stack is checked for and takes, for an item obtained without a command (a bot's creative pick). */
    public static Collected<Amounts> given(MinecraftServer server, String text, ItemStack stack) throws RpcException {
        return collect(() -> {
            List<com.google.gson.JsonElement> components = new ArrayList<>();
            itemWithText(server, text, stack, components);
            for (com.google.gson.JsonElement json : components) ComponentCheck.check(json);
            return new Amounts(stack.getCount(), 0, 0);
        });
    }

    /**
     * One command below owner (with or without {@code /}; server thread): refused if anything it names is beyond the
     * content limits, else what it takes from the quotas, counted once per fork of its {@code execute}
     * ({@link CommandWalk}). {@code source} is the source it will run with. A command that does not parse even at
     * level 4 takes nothing: vanilla refuses it when it runs; nor does one its own source cannot run.
     */
    public static Collected<Amounts> check(CommandDispatcher<CommandSourceStack> dispatcher, MinecraftServer server, CommandSourceStack source,
                                           String command, ua.zentix.almighty.policy.effect.EffectTable table) throws RpcException {
        return collect(() -> command(dispatcher, server, source, command, table));
    }

    private static Amounts command(CommandDispatcher<CommandSourceStack> dispatcher, MinecraftServer server, CommandSourceStack source,
                                   String command, ua.zentix.almighty.policy.effect.EffectTable table) throws RpcException {
        HolderLookup<Block> blocks = server.registryAccess().lookupOrThrow(Registries.BLOCK);
        long[] taken = new long[3];
        // What its inline values roll, and what one use of its item modifier does.
        long[] rolls = {0}, modifier = {0};
        Amounts[] perBlock = {Amounts.NONE};
        // Every text the command carries, checked once the walk is done (ComponentCheck, E2.10).
        List<com.google.gson.JsonElement> components = new ArrayList<>();
        CommandWalk.Walked w = CommandWalk.walk(dispatcher, CommandWalk.full(source), command, new CommandWalk.Visitor() {
            @Override
            public void literal(String lit, CommandWalk.Step at) throws RpcException {
                if (at.inExecute() && lit.equals("passengers") && "on".equals(at.beforeLast())) {
                    refuse(PASSENGERS, "execute on passengers repeats the command for an unknown number of entities;"
                            + " below the owner, name one target instead");
                }
                // place puts down features and structures (dungeons with spawners, trial chambers): nothing to check first.
                // These literal checks stay Java: each reads where the literal stands in the parse (the command that runs,
                // not an execute subcommand) and pairs it with vanilla's own arguments, a parse rule rather than data.
                // A dialog (26.x) acts as whoever clicks its buttons (E2.10: the parsed literal, not the text).
                if (lit.equals("dialog") && (!at.inExecute() || at.literals().size() == 1 || "run".equals(at.beforeLast()))) {
                    refuse(CLICKS, "Below owner, commands may not show dialogs (dialog): their buttons act as whoever clicks");
                }
                if (lit.equals("place") && (!at.inExecute() || at.literals().size() == 1 || "run".equals(at.beforeLast()))) {
                    refuse(PLACE, "place (features, structures, jigsaws) can put down spawners and"
                            + " chests that cannot be checked first: needs the owner; build it instead");
                }
            }

            @Override
            public void argument(String name, Object v, com.mojang.brigadier.context.StringRange range, CommandWalk.Step at) throws RpcException {
                String raw = range.get(CommandWalk.unslash(command));
                if (v instanceof BlockInput b) {
                    Tag nbt;
                    try {
                        nbt = BlockStateParser.parseForBlock(blocks, raw, true).nbt();
                    } catch (CommandSyntaxException e) {
                        // Unreadable here though the command parsed: block data, and, where that is lifted, unchecked.
                        refuse(BLOCKS_DATA, "block \"" + raw + "\": block data ({…}) needs the owner; build block states only");
                        refuse(UNCHECKED, "block " + raw + ": its data cannot be read: needs the owner");
                        nbt = null;
                    }
                    // What one placed block's data holds (where blocks.data is lifted): charged per block below.
                    perBlock[0] = perBlock[0].plus(block(server, raw, b.getState(), nbt));
                    if (nbt != null) components.add(asJson(nbt));
                } else if (v instanceof ItemInput i) {
                    try {
                        itemWithText(server, raw, Mc.stack(i), components);
                    } catch (CommandSyntaxException e) {
                        refuse(UNCHECKED, raw + ": " + e.getMessage());
                    }
                } else if (!at.inExecute() && Mc.slots(v) == 0) {
                    // item's slots; a condition (execute if items) only reads them.
                    refuse(UNCHECKED, raw + ": a slot source finds its slots only when it runs, another player's too: name a slot (hotbar.0) or a range (hotbar.*), or ask the owner");
                } else if (v instanceof net.minecraft.network.chat.Component c) {
                    // tellraw, title, bossbar, team and scoreboard text: the parsed component, canonical (E2.10).
                    var json = json(server.registryAccess(), net.minecraft.network.chat.ComponentSerialization.CODEC, c);
                    if (json.isPresent()) components.add(json.get());
                    else refuse(UNCHECKED, "text that cannot be read back to check: needs the owner");
                } else if (v instanceof String s && (s.strip().startsWith("{") || s.strip().startsWith("["))) {
                    // A mod's argument that takes text as a JSON string: read as components too.
                    components.add(new com.google.gson.JsonPrimitive(s));
                } else if (v instanceof Holder<?> h && h.value() instanceof EntityType<?>) {
                    @SuppressWarnings("unchecked") Holder<EntityType<?>> type = (Holder<EntityType<?>>) h;
                    entity(type);
                    taken[2] += at.sources().size();
                } else if (name.equals("modifier") && at.literals().contains("modify") && !inlineText(raw)) {
                    // G127: an item modifier named by id (a datapack's, a GM pack's) is loot functions no item argument
                    // shows: what it writes cannot be read here, so below the owner it is unchecked. Decided by the
                    // argument and its text, not the value's class: 1.21.1 hands a Holder, 26.x a ResourceOrIdArgument
                    // result record (review of #542).
                    refuse(UNCHECKED, raw + ": a named item modifier writes what cannot be checked first: needs the owner");
                } else if (name.equals("modifier") && at.literals().contains("modify") || Mc.inlineValue(v)) {
                    // An inline value (item modify's loot function, a predicate, written as SNBT in the command): read with
                    // the game's SNBT parser and checked for the text it carries (set_written_book_pages, set_name, set_lore).
                    try {
                        Tag inline = Mc.parseCompound(raw);
                        components.add(asJson(inline));
                        // G104: a loot function written inline is read as a pack's loot is: any function writing what
                        // a plain item does not carry (enchantments, components, potions …) is items.custom, and
                        // set_item's item is checked as an item; names and lore stay plain.
                        for (String kind : ua.zentix.almighty.packs.PackKinds.lootKinds(server, asJson(inline))) {
                            refuse(kind, raw + ": an inline loot function that writes what survival items do not carry");
                        }
                        if (name.equals("modifier")) modifier[0] = rolls(asJson(inline));
                        else rolls[0] += times(rolls(asJson(inline)), at.sources().size());
                        Amounts carried = nbt(server, inline);
                        taken[0] += carried.items() * at.sources().size();
                    } catch (CommandSyntaxException | RuntimeException e) {
                        refuse(UNCHECKED, raw + ": an inline value that cannot be read to check: needs the owner");
                    }
                } else if (v instanceof Tag t) {
                    components.add(asJson(t));
                    Amounts carried = nbt(server, t);
                    taken[0] += carried.items() * at.sources().size();
                    taken[2] += carried.summons() * at.sources().size();
                } else if (v instanceof net.minecraft.commands.arguments.NbtPathArgument.NbtPath path && touchesItems(path)
                        && !readsPath(name, at.literals())) {
                    // Any path into item data but vanilla's reads: a mod's command writing one needs the owner too (#571).
                    refuse(ENTITY_ITEMS, "writing an entity's item data (" + path + ") needs the owner");
                }
            }
        });
        if (w == null) return Amounts.NONE;
        for (com.google.gson.JsonElement json : components) ComponentCheck.check(json);
        blockData(w.literals());
        List<String> lits = w.literals();
        // Items made by a roll or a copy are never an item argument the checks read (G103): loot from any source (a
        // table, fishing, mining a block such as someone's shulker box, a kill) and item … from (a copy of any slot).
        if (lits.contains("loot")) {
            refuse(LOOT, "loot gives items that cannot be checked first (a table's roll, a mined block's or a kill's drops): needs the owner");
        }
        if (lits.contains("item") && lits.contains("from")) {
            refuse(LOOT, "item … from copies a slot's items, which cannot be checked first: needs the owner");
        }
        String root = w.root();
        var args = w.last().getArguments();
        // A modifier is used on each slot of each target ("target" from 26.3, a block's position too: one a fork).
        if (modifier[0] > 0) {
            rolls[0] += times(times(modifier[0], targets(args, args.containsKey("target") ? "target" : "targets", w.sources())),
                    args.containsKey("slots") ? Mc.slots(args.get("slots").getResult()) : 1);
        }
        if (rolls[0] > MAX_ROLLS) {
            refuse(UNCHECKED, "a number the game rolls one by one (binomial's n, set_random_dyes' number_of_dyes) would hold the tick: below the owner a command may roll "
                    + MAX_ROLLS + " times over all it runs for, and this one may roll " + rolls[0] + "; write it as a smaller number (a score, a sum or a stored value counts as the largest there is)");
        }
        // data merge entity {…}: an entity's item data at the top of the compound.
        if ("data".equals(root) && lits.contains("merge") && args.get("nbt") != null && args.get("nbt").getResult() instanceof CompoundTag c) {
            for (String k : Mc.keys(c)) {
                if (ITEM_KEYS.contains(k)) refuse(ENTITY_ITEMS, "writing an entity's item data (" + k + ") needs the owner");
            }
        }
        int copies = "clone".equals(root) ? cloneSource(server, w) : 0;
        // A command its own source cannot run (a level it lacks) fails without taking anything: nothing to charge. What a
        // clone copies is still told: the command is decided at a raised level and may run so.
        if (CommandWalk.full(source) != source && !CommandWalk.complete(dispatcher.parse(w.text(), source))) return new Amounts(0, 0, 0, 0, copies);
        // The box its effect-table entry names (fill, clone, fillbiome, setblock; a mod's by its own table): each
        // position a block, with what each placed block carries.
        var match = table.lookup(w.path());
        long v = w.volume(match == null ? null : match.entry().box());
        taken[1] += v;
        taken[0] += perBlock[0].items() * v;
        taken[2] += perBlock[0].summons() * v;
        // give and item … with: their own count and target arguments (vanilla's argument names), read off the parse.
        if (root != null) {
            switch (root) {
                case "give" -> taken[0] += intArg(args, "count", 1) * targets(args, "targets", w.sources());
                case "item" -> {
                    // From 26.3 the target is "target", a block's position too (one a fork), and fill repeats the stack in every slot.
                    if (lits.contains("with")) taken[0] += intArg(args, "count", 1) * targets(args, args.containsKey("target") ? "target" : "targets", w.sources())
                            * (lits.contains("fill") ? Math.max(1, Mc.slots(args.get("slots").getResult())) : 1);
                }
                default -> {}
            }
        }
        return new Amounts(taken[0], taken[1], taken[2], 0, copies);
    }

    /**
     * How often an inline value may roll in one command (#888). Vanilla rolls in a loop up to 2^31-1 times, and what it rolls
     * may be a number provider of its own. Measured, 1.21.1 to 26.4.1: 11-24 ns a roll of a binomial, 18-52 ns of a dye, so
     * this many take 11 to 52 ms, about a tick at most, and the largest binomial 24 s.
     */
    static final long MAX_ROLLS = 1_000_000;

    /** The most rolls {@code e}, an inline value, makes when it is asked once: the loops whose length a command writes. */
    static long rolls(com.google.gson.JsonElement e) {
        long n = 0;
        if (e instanceof com.google.gson.JsonArray a) {
            for (var x : a) n += rolls(x);
        } else if (e instanceof com.google.gson.JsonObject o) {
            // A number provider is named by "type", a function by "function" up to 26.1.2; the game ignores the other key.
            for (String key : new String[] {"type", "function"}) {
                switch (ua.zentix.almighty.packs.PackKinds.vanilla(o, key)) {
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
    private static long most(com.google.gson.JsonElement e) {
        if (e instanceof com.google.gson.JsonPrimitive p && p.isNumber()) {
            // Past an int the game cuts it to one: which, differs by version and by how it is written.
            double d = p.getAsDouble();
            return d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE ? Math.max(0, (long) d) : Integer.MAX_VALUE;
        }
        if (e instanceof com.google.gson.JsonObject o) {
            String type = ua.zentix.almighty.packs.PackKinds.vanilla(o, "type");
            if (type.equals("constant")) return most(o.get("value"));
            // Without a type it is a range too.
            if (type.equals("uniform") || !o.has("type")) return Math.max(most(o.get("min")), most(o.get("max")));
        }
        return Integer.MAX_VALUE;
    }

    /** NBT as JSON for the component check: names, sign lines and book pages it stores (strings of component JSON or compounds). */
    private static com.google.gson.JsonElement asJson(Tag t) {
        return NbtOps.INSTANCE.convertTo(com.mojang.serialization.JsonOps.INSTANCE, t);
    }

    private static <T> java.util.Optional<com.google.gson.JsonElement> json(net.minecraft.core.RegistryAccess registries,
                                                                            com.mojang.serialization.Codec<T> codec, T value) {
        return codec.encodeStart(registries.createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE), value).result();
    }

    /**
     * Whether the game can send every string that {@code v}, an argument vanilla parsed from {@code raw}, puts into the
     * world ({@link PlainText#fits}): text, an item, block or entity data, or a name or id ({@link PlainText#MAX_NAME}). A
     * string is never longer than what it was parsed from, so only a longer {@code raw} is read.
     */
    static boolean sendable(net.minecraft.core.RegistryAccess registries, String raw, Object v) {
        // A team, an objective, a sound, whose scores are set: one word (a selector is not sent).
        if (raw.length() > PlainText.MAX_NAME && raw.indexOf(' ') < 0 && !raw.startsWith("@") && (v instanceof String && !inlineText(raw)
                || v instanceof ResourceLocation || v instanceof net.minecraft.commands.arguments.ScoreHolderArgument.Result)) return false;
        if (PlainText.fits(raw)) return true;
        try {
            if (v instanceof net.minecraft.network.chat.Component c) {
                return json(registries, net.minecraft.network.chat.ComponentSerialization.CODEC, c).map(PlainText::fits).orElse(true);
            }
            if (v instanceof net.minecraft.network.chat.Style s) {
                return json(registries, net.minecraft.network.chat.Style.Serializer.CODEC, s).map(PlainText::fits).orElse(true);
            }
            if (v instanceof ItemInput i) return json(registries, ItemStack.CODEC, Mc.stack(i)).map(PlainText::fits).orElse(true);
            Tag data = v instanceof Tag t ? t
                    : v instanceof BlockInput ? BlockStateParser.parseForBlock(registries.lookupOrThrow(Registries.BLOCK), raw, true).nbt()
                    : Mc.inlineValue(v) ? Mc.parseCompound(raw) : null;
            return data == null || PlainText.fits(asJson(data));
        } catch (CommandSyntaxException unreadable) {
            // Left to vanilla, and to the packet codec's guard (platform/PacketText).
            return true;
        }
    }

    /** A resource-or-id argument written inline (SNBT or JSON) rather than named by id. */
    private static boolean inlineText(String raw) {
        String t = raw.strip();
        return t.startsWith("{") || t.startsWith("[");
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

    /** Whether an NBT path starts at an entity's item data ({@link #ITEM_KEYS}); its first name is a plain token. */
    static boolean touchesItems(net.minecraft.commands.arguments.NbtPathArgument.NbtPath path) {
        String t = path.toString();
        int end = 0;
        while (end < t.length() && ".[{".indexOf(t.charAt(end)) < 0) end++;
        String first = t.substring(0, end);
        if (first.startsWith("\"") && first.endsWith("\"") && first.length() > 1) first = first.substring(1, first.length() - 1);
        return ITEM_KEYS.contains(first);
    }

    /** {@link Amounts#copies}: a clone's source holds fire or a fluid ({@code EffectReader.spreads}). */
    public static final int COPIES_SPREADING = 1;
    /** {@link Amounts#copies}: a clone's source holds a block in {@code #almighty:explosive} (TNT). */
    public static final int COPIES_EXPLOSIVE = 2;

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
        java.util.function.Predicate<net.minecraft.world.level.block.state.pattern.BlockInWorld> filter =
                args.get("filter") != null && args.get("filter").getResult() instanceof java.util.function.Predicate<?> f
                        ? (java.util.function.Predicate<net.minecraft.world.level.block.state.pattern.BlockInWorld>) f : null;
        int copies = 0;
        // Lifted once (the scope let it pass), the rest of the box is not asked again per block.
        boolean[] lifted = {false, false}; // never built, block data
        for (CommandSourceStack src : w.sources()) {
            net.minecraft.server.level.ServerLevel level = src.getLevel();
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
     * {@link #COPIES_SPREADING}. Public for its GameTest ({@code GmDecideGameTests.spreadingCopiesAskTheOwner}).
     */
    public static int scanSource(net.minecraft.server.level.ServerLevel level, BlockPos p, BlockPos q,
                                 java.util.function.Predicate<net.minecraft.world.level.block.state.pattern.BlockInWorld> filter,
                                 boolean[] lifted) throws RpcException {
        BlockPos lo = new BlockPos(Math.min(p.getX(), q.getX()), Math.min(p.getY(), q.getY()), Math.min(p.getZ(), q.getZ()));
        BlockPos hi = new BlockPos(Math.max(p.getX(), q.getX()), Math.max(p.getY(), q.getY()), Math.max(p.getZ(), q.getZ()));
        long volume = (long) (hi.getX() - lo.getX() + 1) * (hi.getY() - lo.getY() + 1) * (hi.getZ() - lo.getZ() + 1);
        if (volume > ua.zentix.almighty.act.CommandVolume.MAX_PER_CALL) return COPIES_SPREADING;
        int copies = 0;
        for (int cx = lo.getX() >> 4; cx <= hi.getX() >> 4; cx++) {
            for (int cz = lo.getZ() >> 4; cz <= hi.getZ() >> 4; cz++) {
                net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
                if (chunk == null) continue;
                for (BlockPos be : chunk.getBlockEntities().keySet()) {
                    if (!lifted[1] && be.getX() >= lo.getX() && be.getX() <= hi.getX() && be.getY() >= lo.getY() && be.getY() <= hi.getY()
                            && be.getZ() >= lo.getZ() && be.getZ() <= hi.getZ()) {
                        refuse(BLOCKS_DATA, "clone of blocks that hold data (a chest, a spawner at " + be.toShortString()
                                + ") needs the owner");
                        lifted[1] = true;
                    }
                }
                int x0 = Math.max(lo.getX(), cx << 4), x1 = Math.min(hi.getX(), (cx << 4) + 15);
                int z0 = Math.max(lo.getZ(), cz << 4), z1 = Math.min(hi.getZ(), (cz << 4) + 15);
                BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
                for (int x = x0; x <= x1; x++) for (int z = z0; z <= z1; z++) for (int y = lo.getY(); y <= hi.getY(); y++) {
                    BlockState st = chunk.getBlockState(m.set(x, y, z));
                    if (!lifted[0] && st.is(NEVER_BUILD)) {
                        refuse(NEVER_BUILT, "clone of " + BuiltInRegistries.BLOCK.getKey(st.getBlock())
                                + " (#almighty:never_build) needs the owner");
                        lifted[0] = true;
                    }
                    boolean spreads = ua.zentix.almighty.policy.effect.EffectReader.spreads(st);
                    boolean explodes = st.is(ua.zentix.almighty.policy.effect.EffectReader.EXPLOSIVE_BLOCK);
                    // The filter is asked only of what would matter (its chunk is loaded: the read loads nothing).
                    if ((spreads || explodes) && (filter == null || filter.test(new net.minecraft.world.level.block.state.pattern.BlockInWorld(level, m.immutable(), false)))) {
                        if (spreads) copies |= COPIES_SPREADING;
                        if (explodes) copies |= COPIES_EXPLOSIVE;
                    }
                }
            }
        }
        return copies;
    }

    /** Whether a parse is a whole command that runs ({@link CommandWalk#complete}). */
    public static boolean complete(ParseResults<CommandSourceStack> parsed) {
        return CommandWalk.complete(parsed);
    }

    /** {@code data merge|modify block …} and {@code execute store … block}: block-entity data, which builds never take below owner. */
    private static void blockData(List<String> literals) throws RpcException {
        for (int i = 0; i < literals.size(); i++) {
            String l = literals.get(i);
            if (l.equals("merge") || l.equals("modify") || l.equals("store")) {
                for (int j = i + 1; j < literals.size(); j++) {
                    String t = literals.get(j);
                    if (t.equals("block")) {
                        refuse(BLOCKS_DATA, "writing block data (" + l + " … block) needs the owner");
                        return;
                    }
                    if (t.equals("entity") || t.equals("storage") || t.equals("bossbar") || t.equals("score")) break;
                }
            }
        }
    }

    private static long intArg(java.util.Map<String, ParsedArgument<CommandSourceStack, ?>> args, String name, long fallback) {
        ParsedArgument<CommandSourceStack, ?> a = args.get(name);
        return a != null && a.getResult() instanceof Integer n ? Math.max(0, n) : fallback;
    }

    /** Entities a selector argument matches, summed over the command's forks; no such argument: one per fork. */
    private static long targets(java.util.Map<String, ParsedArgument<CommandSourceStack, ?>> args, String name, List<CommandSourceStack> sources) {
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
