package ua.zentix.almighty.policy;

import com.google.gson.JsonElement;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.commands.arguments.ScoreHolderArgument;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.commands.arguments.item.ItemInput;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.PlainText;
import ua.zentix.almighty.policy.rights.RightsTable;
import ua.zentix.almighty.view.MapPicture;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Content limits below owner (on every path). Builds take block states only — no NBT,
 * so no command blocks with commands, signs with click events or spawner data — and never blocks in the datapack tag
 * {@code #almighty:never_build} (command, structure and jigsaw blocks, spawners); items are plain, never one in
 * {@code #almighty:never_give} nor a spawn egg; summons are never an entity in {@code #almighty:never_summon} (wither,
 * ender dragon, command-block and spawner minecarts). Item components are those survival gives
 * ({@link #PLAIN_COMPONENTS}: enchantments up to their maximum level, names, fireworks …), so "sharpness 255" or an
 * attribute-modified sword needs the owner, a fully enchanted pickaxe does not. Datapacks may add to all three tags.
 *
 * <p>What a command names is read on its parse and held to the same limits: {@link CommandContent}.
 */
public final class ContentLimits {
    /**
     * The content kinds (principle 2: limits are liftable defaults). Every refusal here names one; no row of the
     * rights table grants them by default, so below the owner they are refused as before. An owner's row (a profile
     * role's {@code kinds}) that names one lifts it for that role and up; a profile's {@code
     * "*"} never does ({@link RightsTable#CONTENT}). The {@code never_*} tags stay the
     * classifier's data.
     */
    public static final String BLOCKS_DATA = "blocks.data", NEVER_BUILT = "blocks.never_build", ITEMS_CUSTOM = "items.custom",
            NEVER_GIVEN = "items.never_give", SPAWN_EGG = "items.spawn_egg", NEVER_SUMMONED = "summon.never_summon",
            PLACE = "world.place", LOOT = "loot.table", ENTITY_ITEMS = "entities.items", PASSENGERS = "execute.passengers",
            UNCHECKED = "content.unchecked", CLICKS = "speak.clicks",
            // A resource pack whose language files redefine the server's own lines (almighty.* keys).
            SERVER_TEXT = "packs.server_text",
            // Building in a claim the requester may not build in (unasked: any claim), world/Claims.
            CLAIMS = "others.claims";

    /** A content refusal: 403 {@code policy} naming its kind ({@code content_kind}). */
    public static RpcException refusal(String kind, String message) {
        return new RpcException(403, "policy", message).detail("content_kind", kind);
    }

    /** What a {@link #collect} scope on this thread found: each content kind with the first line naming it, in order. */
    private static final ThreadLocal<Map<String, String>> FOUND = new ThreadLocal<>();

    /** A check run by {@link #collect}. */
    public interface Body<T, E extends Exception> {
        T run() throws E;
    }

    /**
     * What a check returned and every content kind it found (one decision path): the checks classify, the rights
     * table decides ({@link #within}, or {@code Decide}'s content layer for a command's effects).
     */
    public record Collected<T>(T value, Map<String, String> found) {
        /** The value, or the refusal of the first kind found that {@code held} does not hold (the subject's rows). */
        public T within(Predicate<String> held) throws RpcException {
            for (var f : found.entrySet()) if (!held.test(f.getKey())) throw refusal(f.getKey(), f.getValue());
            return value;
        }
    }

    /**
     * Run {@code body} collecting every content kind it finds instead of stopping at the first (this thread; what a
     * nested scope finds counts for the outer one too). A refusal that names no kind (a hard bound) still throws.
     */
    public static <T, E extends Exception> Collected<T> collect(Body<T, E> body) throws E {
        Map<String, String> outer = FOUND.get(), mine = new LinkedHashMap<>();
        FOUND.set(mine);
        try {
            return new Collected<>(body.run(), Collections.unmodifiableMap(mine));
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
     * Item components a player could have in survival or on a crafting table ("fully enchanted" tools and
     * firework rockets are ordinary asks): names, lore, colours, damage, enchantments up to their maximum level,
     * potions without custom effects, fireworks, trims, banners, books, heads, and containers whose contents pass the
     * same check; also a map that is a picture ({@link MapPicture#is}). Anything else (attribute modifiers, unbreakable, entity, block or custom data, tool and food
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

    /** {@link Amounts#copies}: a clone's source holds fire or a fluid ({@code Hazards.spreads}). */
    public static final int COPIES_SPREADING = 1;
    /** {@link Amounts#copies}: a clone's source holds a block in {@code #almighty:explosive} (TNT). */
    public static final int COPIES_EXPLOSIVE = 2;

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

    /** The data a block argument written {@code text} carries ({@code chest{Items:[…]}}), which its parsed form keeps to itself; null: none. */
    public static CompoundTag blockData(RegistryAccess registries, String text) throws CommandSyntaxException {
        return text.indexOf('{') < 0 ? null : BlockStateParser.parseForBlock(registries.lookupOrThrow(Registries.BLOCK), text, true).nbt();
    }

    /** An item below owner (plain): refused if never given or a spawn egg. */
    public static void item(String text, ItemStack stack) throws RpcException {
        if (stack.is(NEVER_GIVE)) refuse(NEVER_GIVEN, text + " is never given (#almighty:never_give)");
        // Spawn eggs work in survival (a wither from one egg): never below owner, whatever mod adds them.
        if (stack.getItem() instanceof SpawnEggItem) {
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
            return id != null && id.getNamespace().equals("minecraft") && PLAIN_COMPONENTS.contains(id.getPath())
                    // A picture's map is anybody's; another's may show where somebody lives.
                    || t == DataComponents.MAP_ID && stack.has(DataComponents.MAP_ID)
                    && MapPicture.is(server.overworld().getMapData(stack.get(DataComponents.MAP_ID)));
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
        } else if (tag instanceof ListTag list) {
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
    static void itemWithText(MinecraftServer server, String raw, ItemStack stack, List<JsonElement> components) throws RpcException {
        item(server, raw, stack);
        if (stack.isEmpty()) return;
        // The text an item carries (a name, lore, a book's pages), read as the game encodes it.
        var json = json(server.registryAccess(), ItemStack.CODEC, stack);
        // An item the game cannot write back is text nobody can read first.
        if (json.isPresent()) components.add(json.get());
        else refuse(UNCHECKED, raw + ": its components cannot be read back to check: needs the owner");
    }

    /** What {@code give} with this very stack is checked for and takes, for an item obtained without a command (a bot's creative pick). */
    public static Collected<Amounts> given(MinecraftServer server, String text, ItemStack stack) throws RpcException {
        return collect(() -> {
            List<JsonElement> components = new ArrayList<>();
            itemWithText(server, text, stack, components);
            for (JsonElement json : components) ComponentCheck.check(json);
            return new Amounts(stack.getCount(), 0, 0);
        });
    }

    /** NBT as JSON for the component check: names, sign lines and book pages it stores (strings of component JSON or compounds). */
    static JsonElement asJson(Tag t) {
        return NbtOps.INSTANCE.convertTo(JsonOps.INSTANCE, t);
    }

    static <T> Optional<JsonElement> json(RegistryAccess registries, Codec<T> codec, T value) {
        return codec.encodeStart(registries.createSerializationContext(JsonOps.INSTANCE), value).result();
    }

    /**
     * Whether the game can send every string that {@code v}, an argument vanilla parsed from {@code raw}, puts into the
     * world ({@link PlainText#fits}): text, an item, block or entity data, or a name or id ({@link PlainText#MAX_NAME}). A
     * string is never longer than what it was parsed from, so only a longer {@code raw} is read.
     */
    static boolean sendable(RegistryAccess registries, String raw, Object v) {
        // A team, an objective, a sound, whose scores are set: one word (a selector is not sent).
        if (raw.length() > PlainText.MAX_NAME && raw.indexOf(' ') < 0 && !raw.startsWith("@") && (v instanceof String && !inlineText(raw)
                || v instanceof ResourceLocation || v instanceof ScoreHolderArgument.Result)) return false;
        if (PlainText.fits(raw)) return true;
        try {
            if (v instanceof Component c) {
                return json(registries, ComponentSerialization.CODEC, c).map(PlainText::fits).orElse(true);
            }
            if (v instanceof Style s) {
                return json(registries, Style.Serializer.CODEC, s).map(PlainText::fits).orElse(true);
            }
            if (v instanceof ItemInput i) return json(registries, ItemStack.CODEC, Mc.stack(i)).map(PlainText::fits).orElse(true);
            Tag data = v instanceof Tag t ? t
                    : v instanceof BlockInput ? blockData(registries, raw)
                    : Mc.inlineValue(v) ? Mc.parseCompound(raw) : null;
            return data == null || PlainText.fits(asJson(data));
        } catch (CommandSyntaxException unreadable) {
            // Left to vanilla, and to the packet codec's guard (platform/PacketText).
            return true;
        }
    }

    /** A resource-or-id argument written inline (SNBT or JSON) rather than named by id. */
    static boolean inlineText(String raw) {
        String t = raw.strip();
        return t.startsWith("{") || t.startsWith("[");
    }
}
