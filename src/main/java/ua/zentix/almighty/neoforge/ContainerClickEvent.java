package ua.zentix.almighty.neoforge;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.ICancellableEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import ua.zentix.almighty.platform.Mc;

/** A click in an open window, for rules ({@code mixin/ContainerClickMixin}; Fabric: {@code ContainerClickCallback}): cancelled, nothing moves. */
public final class ContainerClickEvent extends PlayerEvent implements ICancellableEvent {
    private final BlockPos pos;
    private final Slot slot;
    private final Mc.ContainerClick click;

    ContainerClickEvent(ServerPlayer player, BlockPos pos, Slot slot, Mc.ContainerClick click) {
        super(player);
        this.pos = pos;
        this.slot = slot;
        this.click = click;
    }

    /** The block whose window it is; null for a slot of the player's own, a window of no block and a double chest's. */
    public BlockPos getPos() {
        return pos;
    }

    /** The slot's number in the window, its own slots before the player's; -999 outside. */
    public int getSlot() {
        return click.slot();
    }

    /** The mouse button (0 left, 1 right), or the number key's slot of a {@code SWAP}. */
    public int getButton() {
        return click.button();
    }

    public ClickType getType() {
        return click.type();
    }

    /** What lies in the slot. */
    public ItemStack getItemStack() {
        return slot == null ? ItemStack.EMPTY : slot.getItem();
    }

    /** What the player holds on the cursor. */
    public ItemStack getCarried() {
        return getEntity().containerMenu.getCarried();
    }
}
