package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.List;

/**
 * An item into the bot's hand as a player gets one (#690): {@code "block"} is the pick-block key on what the crosshair is
 * on ({@code Minecraft.pickBlock}, 26.x {@code pickBlockOrEntity}): an item the bot carries comes to its hand, and only in
 * creative a new one is made; any other text is an item taken from the creative inventory, in creative only. The packets
 * are the client's own on each version. A new item is decided as the {@code give} of it
 * ({@code EffectDecisions.botItem}); one the bot already carries needs no decision, as nothing is given.
 */
record Pick(String item, int count, Steps.Target at) implements Steps.Step {
    private static final String BLOCK = "block";

    static Pick parse(Args a) throws RpcException {
        String item = a.string("pick");
        boolean block = item.equals(BLOCK);
        if (block && a.has("count")) throw RpcException.badRequest("count: only with an item id (the pick-block key takes one)");
        if (!block && a.has("at")) throw RpcException.badRequest("at: only with {\"pick\": \"block\"}");
        return new Pick(item, a.integer("count", 1, 1, 99), a.has("at") ? Steps.Target.parse(a, "at") : null);
    }

    @Override
    public boolean tick(Bot bot, ServerPlayer p, JsonObject out) {
        out.addProperty("do", "pick");
        if (p.isDeadOrDying()) throw new Steps.Failed("the bot is dead: respawn first");
        // A client with a menu open has neither the pick key nor the creative inventory.
        if (p.containerMenu != p.inventoryMenu) throw new Steps.Failed("a menu is open: close it first");
        if (item.equals(BLOCK)) world(bot, p, out);
        else named(bot, p, out);
        return true;
    }

    /** An item by name, from the creative inventory. */
    private void named(Bot bot, ServerPlayer p, JsonObject out) {
        ItemStack stack = parsed(p);
        if (!p.isCreative()) {
            carried(bot, p, stack, out);
            return;
        }
        if (count > stack.getMaxStackSize()) throw new Steps.Failed("count: at most " + stack.getMaxStackSize() + " of this item in one slot");
        stack.setCount(count);
        int has = p.getInventory().findSlotMatchingItem(stack);
        if (Inventory.isHotbarSlot(has) && p.getInventory().getItem(has).getCount() >= count) {
            select(bot, p, has, out);
            return;
        }
        if (refused(bot, p, stack, out)) return;
        create(bot, p, stack, Inventory.isHotbarSlot(has) ? has : p.getInventory().getSuitableHotbarSlot(), out);
    }

    /** Outside creative: what it carries comes to hand, as the inventory's number keys bring it. The item alone counts unless its data is named. */
    private void carried(Bot bot, ServerPlayer p, ItemStack wanted, JsonObject out) {
        boolean exact = item.contains("[");
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
            ItemStack has = p.getInventory().getItem(i);
            if (has.isEmpty() || !(exact ? ItemStack.isSameItemSameComponents(has, wanted) : has.is(wanted.getItem()))) continue;
            if (Inventory.isHotbarSlot(i)) {
                select(bot, p, i, out);
                return;
            }
            List<ItemStack> before = slots(p);
            ItemStack comes = has.copy();
            int slot = p.getInventory().getSuitableHotbarSlot();
            bot.send(new ServerboundSetCarriedItemPacket(slot));
            // The inventory menu numbers the main inventory as the inventory does.
            Steps.click(bot, p.inventoryMenu, i, slot, net.minecraft.world.inventory.ClickType.SWAP);
            done(p, comes, before, out);
            return;
        }
        // It ran out, which ends no fight.
        out.addProperty("ignored", "the bot carries no " + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(wanted.getItem()) + ", and only creative makes one");
    }

    private ItemStack parsed(ServerPlayer p) {
        try {
            StringReader reader = new StringReader(item);
            //? if >=26.4 {
            /*ItemStack stack = Mc.stack(ItemArgument.INSTANCE.parse(reader, net.minecraft.commands.ParseContext.of(p)));
            *///?} else {
            ItemStack stack = Mc.stack(ItemArgument.item(net.minecraft.commands.CommandBuildContext.simple(Mc.server(p).registryAccess(), p.level().enabledFeatures())).parse(reader));
            //?}
            if (reader.canRead()) throw new Steps.Failed("pick: unexpected \"" + reader.getRemaining() + "\" after the item");
            return stack;
        } catch (CommandSyntaxException e) {
            throw new Steps.Failed("pick: " + e.getMessage() + " (\"" + BLOCK + "\", or an item as in /give: minecraft:oak_planks)");
        }
    }

    /** The pick-block key on the crosshair's block or entity. */
    private void world(Bot bot, ServerPlayer p, JsonObject out) {
        if (at != null && !Aim.at(bot, p, at, Aim.Click.PICK, out)) return;
        HitResult hit = Controls.pick(p);
        Controls.describe(p, hit, out);
        if (hit.getType() == HitResult.Type.MISS) return;
        ItemStack stack = copyOf(p, hit);
        if (stack.isEmpty()) throw new Steps.Failed("the target has no item to pick");
        if (!stack.isItemEnabled(p.level().enabledFeatures())) throw new Steps.Failed("the item is disabled on the server");
        int has = p.getInventory().findSlotMatchingItem(stack);
        if (has < 0 && !p.isCreative()) {
            throw new Steps.Failed("the bot carries no " + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()) + ", and only creative makes one");
        }
        if (has < 0 && refused(bot, p, stack, out)) return;
        //? if >=26.1 {
        /*// The server works out the item and the slot itself; the client only names the target.
        List<ItemStack> before = slots(p);
        bot.send(hit instanceof EntityHitResult e ? new net.minecraft.network.protocol.game.ServerboundPickItemFromEntityPacket(e.getEntity().getId(), false)
                : new net.minecraft.network.protocol.game.ServerboundPickItemFromBlockPacket(((BlockHitResult) hit).getBlockPos(), false));
        done(p, stack, before, out);
        *///?} else {
        if (Inventory.isHotbarSlot(has)) {
            select(bot, p, has, out);
        } else if (has >= 0) {
            List<ItemStack> before = slots(p);
            bot.send(new net.minecraft.network.protocol.game.ServerboundPickItemPacket(has));
            done(p, stack, before, out);
        } else {
            create(bot, p, stack, p.getInventory().getSuitableHotbarSlot(), out);
        }
        //?}
    }

    /** The item the pick-block key means for what is under the crosshair, without block-entity data (no Ctrl). */
    private static ItemStack copyOf(ServerPlayer p, HitResult hit) {
        ServerLevel level = Mc.level(p);
        if (hit instanceof EntityHitResult e) {
            Entity entity = e.getEntity();
            //? if >=26.1 {
            /*ItemStack picked = entity.getPickResult();
            *///?} else {
            if (!p.isCreative()) throw new Steps.Failed("outside creative the pick key takes only blocks");
            ItemStack picked = entity.getPickedResult(e);
            //?}
            return picked == null ? ItemStack.EMPTY : picked;
        }
        BlockPos pos = ((BlockHitResult) hit).getBlockPos();
        BlockState state = level.getBlockState(pos);
        //? if >=26.1 && neoforge {
        /*return state.getCloneItemStack(pos, level, false, p);
        *///?} else if >=26.1 {
        /*return state.getCloneItemStack(level, pos, false);
        *///?} else {
        return state.getCloneItemStack(hit, level, pos, p);
        //?}
    }

    private static void select(Bot bot, ServerPlayer p, int slot, JsonObject out) {
        List<ItemStack> before = slots(p);
        bot.send(new ServerboundSetCarriedItemPacket(slot));
        done(p, p.getInventory().getItem(slot), before, out);
    }

    /** A new stack in a hotbar slot, as the creative inventory sets one (the menu's hotbar starts at 36), and in hand. */
    private static void create(Bot bot, ServerPlayer p, ItemStack stack, int slot, JsonObject out) {
        List<ItemStack> before = slots(p);
        bot.send(new ServerboundSetCarriedItemPacket(slot));
        bot.send(new ServerboundSetCreativeModeSlotPacket(36 + slot, stack.copy()));
        done(p, stack, before, out);
    }

    private static List<ItemStack> slots(ServerPlayer p) {
        List<ItemStack> out = new ArrayList<>();
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) out.add(p.getInventory().getItem(i).copy());
        return out;
    }

    /**
     * The hand must hold the very item that was decided. The server may make another one: 1.21.1 fills an item whose
     * block-entity data names coordinates with the block standing there, and a mod may change a pick. Then the slots go
     * back as they were, so nothing undecided stays with the bot.
     */
    private static void done(ServerPlayer p, ItemStack wanted, List<ItemStack> before, JsonObject out) {
        ItemStack hand = p.getMainHandItem();
        if (!ItemStack.isSameItemSameComponents(hand, wanted)) {
            for (int i = 0; i < before.size(); i++) p.getInventory().setItem(i, before.get(i));
            throw new Steps.Failed("the server did not put this very item in the bot's hand");
        }
        out.add("hand", Steps.item(hand));
        int slot = Mc.selectedSlot(p.getInventory());
        out.addProperty("slot", slot);
        // What a full inventory lost to the new item (26.x moves it to a free slot when there is one).
        ItemStack was = before.get(slot);
        if (!was.isEmpty() && count(slots(p), was) < count(before, was)) out.add("replaced", Steps.item(was));
    }

    private static int count(List<ItemStack> slots, ItemStack of) {
        return slots.stream().filter(s -> ItemStack.isSameItemSameComponents(s, of)).mapToInt(ItemStack::getCount).sum();
    }

    /** A new item the bot's requester may not be given: told as every refused act of a bot is, with who can allow it. */
    static boolean refused(Bot bot, ServerPlayer p, ItemStack stack, JsonObject out) {
        if (!(GmServer.of(Mc.server(p)) instanceof GmServer gm)) return false;
        String why = gm.effectDecisions().botItem(bot.agent(), bot.requester(), BotActs.mind(bot), p, stack);
        if (why == null) return false;
        out.addProperty("refused", ua.zentix.almighty.policy.OwnerAsks.plain(why,
                ua.zentix.almighty.policy.Nodes.deciders(ua.zentix.almighty.policy.Role.OWNER, bot.requester())));
        gm.bots().acts().refused(bot, "item " + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()), why, bot.requester());
        return true;
    }
}
