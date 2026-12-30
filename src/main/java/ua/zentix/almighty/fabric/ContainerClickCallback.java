package ua.zentix.almighty.fabric;

import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.EventFactory;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;

/**
 * A click in an open window, for rules ({@code mixin/ContainerClickMixin}; NeoForge: {@code ContainerClickEvent}, which
 * says what each value is under the same names): {@link InteractionResult#FAIL} and nothing moves.
 */
@FunctionalInterface
public interface ContainerClickCallback {
    Event<ContainerClickCallback> EVENT = EventFactory.createArrayBacked(ContainerClickCallback.class,
            listeners -> (player, pos, slot, button, type, itemStack, carried) -> {
                for (ContainerClickCallback l : listeners) {
                    InteractionResult r = l.onContainerClick(player, pos, slot, button, type, itemStack, carried);
                    if (r != InteractionResult.PASS) return r;
                }
                return InteractionResult.PASS;
            });

    InteractionResult onContainerClick(ServerPlayer player, BlockPos pos, int slot, int button, ClickType type, ItemStack itemStack, ItemStack carried);
}
