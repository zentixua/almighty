package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.BeaconMenu;
import net.minecraft.world.inventory.BrewingStandMenu;
import net.minecraft.world.inventory.CrafterMenu;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.LecternMenu;
import net.minecraft.world.inventory.LoomMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.trading.MerchantOffer;
import ua.zentix.almighty.feed.Inbox;
import ua.zentix.almighty.mixin.MenuNumbersAccess;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * An open menu as its viewer's screen shows it: slots, the numbers the server sends that screen, and what its buttons choose
 * between. The numbers are read of any menu, a mod's too; {@link #names} only gives the game's own their words.
 */
final class MenuView {
    private MenuView() {}

    /** Lore lines read from one item. */
    private static final int MAX_LORE = 12;

    /** Type, id, nonempty slots by index for the {@code menu} step, the item held by the mouse, {@code numbers}, {@code choices} and {@code offers}. */
    static JsonObject of(ServerPlayer p) {
        AbstractContainerMenu menu = p.containerMenu;
        JsonObject o = new JsonObject();
        o.addProperty("container_id", menu.containerId);
        MenuType<?> type = menu.containerId == 0 ? null : type(menu);
        o.addProperty("type", type == null ? "inventory" : String.valueOf(BuiltInRegistries.MENU.getKey(type)));
        o.addProperty("slots", menu.slots.size());
        JsonArray items = new JsonArray();
        for (Slot slot : menu.slots) {
            if (!slot.hasItem()) continue;
            JsonObject s = shown(slot.getItem());
            s.addProperty("slot", slot.index);
            s.addProperty("of", slot.container == null ? "?" : slot.container.getClass().getSimpleName().toLowerCase(Locale.ROOT));
            items.add(s);
        }
        o.add("items", items);
        o.add("carried", Steps.item(menu.getCarried()));
        JsonObject numbers = numbers(menu);
        if (!numbers.isEmpty()) o.add("numbers", numbers);
        JsonArray choices = choices(p, menu);
        if (choices != null) o.add("choices", choices);
        if (menu instanceof MerchantMenu trader) o.add("offers", offers(trader));
        if (menu.containerId == 0) o.addProperty("layout", "0 crafting result, 1–4 crafting grid, 5–8 armor (head…feet), 9–35 main inventory, 36–44 hotbar, 45 offhand");
        return o;
    }

    /** By name where the game's own menu has one, else by the place in the menu's list, as a mod's screen reads them. */
    private static JsonObject numbers(AbstractContainerMenu menu) {
        JsonObject o = new JsonObject();
        // Its numbers are the choices' (and the seed of its runes, which only the client's drawing uses).
        if (menu instanceof EnchantmentMenu) return o;
        if (menu instanceof BeaconMenu beacon) {
            o.addProperty("levels", beacon.getLevels());
            effect(o, "primary", beacon.getPrimaryEffect());
            effect(o, "secondary", beacon.getSecondaryEffect());
            return o;
        }
        var slots = ((MenuNumbersAccess) menu).almighty$numbers();
        List<String> names = names(menu);
        for (int i = 0; i < slots.size(); i++) o.addProperty(i < names.size() ? names.get(i) : String.valueOf(i), slots.get(i).get());
        return o;
    }

    private static void effect(JsonObject o, String name, Holder<?> effect) {
        if (effect != null) o.addProperty(name, effect.getRegisteredName());
    }

    /** The game's numbers in the order its menus list them; times are in ticks. */
    private static List<String> names(AbstractContainerMenu menu) {
        return switch (menu) {
            case AbstractFurnaceMenu f -> List.of("burn_left", "burn_total", "cooked", "cook_total");
            case BrewingStandMenu b -> List.of("brew_left", "fuel");
            case AnvilMenu a -> List.of("cost");
            case LecternMenu l -> List.of("page");
            case StonecutterMenu s -> List.of("chosen");
            case LoomMenu l -> List.of("chosen");
            case CrafterMenu c -> List.of("closed_0", "closed_1", "closed_2", "closed_3", "closed_4", "closed_5", "closed_6", "closed_7", "closed_8", "powered");
            default -> List.of();
        };
    }

    /** What the menu's buttons choose between, in the order {@code menu_button} counts them; null: a menu of no such kind. */
    private static JsonArray choices(ServerPlayer p, AbstractContainerMenu menu) {
        JsonArray out = new JsonArray();
        switch (menu) {
            case EnchantmentMenu table -> {
                var kinds = Mc.registry(p.registryAccess(), Registries.ENCHANTMENT).asHolderIdMap();
                for (int i = 0; i < table.costs.length; i++) {
                    JsonObject one = new JsonObject();
                    // 0: nothing is offered there.
                    one.addProperty("cost", table.costs[i]);
                    // The one the screen gives away; what else comes with it the player does not know either.
                    var hint = table.enchantClue[i] < 0 ? null : kinds.byId(table.enchantClue[i]);
                    if (hint != null) {
                        one.addProperty("enchantment", hint.getRegisteredName());
                        one.addProperty("level", table.levelClue[i]);
                    }
                    out.add(one);
                }
            }
            case StonecutterMenu cutter -> {
                //? if >=26.1 {
                /*var context = net.minecraft.world.item.crafting.display.SlotDisplayContext.fromLevel(Mc.level(p));
                for (var e : cutter.getVisibleRecipes().entries()) out.add(Steps.item(e.recipe().optionDisplay().resolveForFirstStack(context)));
                *///?} else
                for (var r : cutter.getRecipes()) out.add(Steps.item(r.value().getResultItem(p.registryAccess())));
            }
            case LoomMenu loom -> loom.getSelectablePatterns().forEach(pattern -> out.add(pattern.getRegisteredName()));
            default -> {
                return null;
            }
        }
        return out;
    }

    private static JsonArray offers(MerchantMenu trader) {
        JsonArray offers = new JsonArray();
        for (MerchantOffer offer : trader.getOffers()) {
            JsonObject one = new JsonObject();
            JsonArray wants = new JsonArray();
            wants.add(shown(offer.getCostA()));
            if (!offer.getCostB().isEmpty()) wants.add(shown(offer.getCostB()));
            one.add("wants", wants);
            one.add("gives", shown(offer.getResult()));
            if (offer.isOutOfStock()) one.addProperty("out_of_stock", true);
            offers.add(one);
        }
        return offers;
    }

    /** An item as whoever looks at it sees it: what is written on it, and its enchantments, which tell one book from another. */
    private static JsonObject shown(ItemStack stack) {
        JsonObject o = Steps.item(stack).getAsJsonObject();
        worded(o, stack);
        JsonObject levels = new JsonObject();
        for (var kind : List.of(DataComponents.ENCHANTMENTS, DataComponents.STORED_ENCHANTMENTS)) {
            var of = stack.get(kind);
            if (of != null) for (var e : of.entrySet()) levels.addProperty(e.getKey().getRegisteredName(), e.getIntValue());
        }
        if (!levels.isEmpty()) o.add("enchantments", levels);
        return o;
    }

    /** What is written on an item (its given name, its lore): in a menu a plugin or datapack makes of items, that is what each does. */
    private static void worded(JsonObject o, ItemStack stack) {
        List<String> untrusted = new ArrayList<>();
        if (stack.has(DataComponents.CUSTOM_NAME) || stack.has(DataComponents.ITEM_NAME)
                && !stack.getHoverName().equals(stack.getItem().getDefaultInstance().getHoverName())) {
            o.addProperty("name", stack.getHoverName().getString());
            // The other kind is the item's own, or a datapack's.
            if (stack.has(DataComponents.CUSTOM_NAME)) untrusted.add("name");
        }
        ItemLore lore = stack.get(DataComponents.LORE);
        if (lore != null && !lore.lines().isEmpty()) {
            JsonArray lines = new JsonArray();
            for (Component line : lore.lines()) if (lines.size() < MAX_LORE) lines.add(line.getString());
            o.add("lore", lines);
            untrusted.add("lore");
        }
        if (!untrusted.isEmpty()) o.add("untrusted", Inbox.untrusted(untrusted.toArray(String[]::new)));
    }

    private static MenuType<?> type(AbstractContainerMenu menu) {
        try {
            return menu.getType();
        } catch (UnsupportedOperationException e) {
            return null;
        }
    }
}
