package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;

/**
 * A player's click in an open window, before it moves anything, for rules: a chest window is the only window of buttons
 * a 1.21.1 client has without mods. A gap: Fabric API has no event for it, and NeoForge's {@code ItemStackedOnOtherEvent}
 * tells of a plain click only (a shift click, a number key or a drop takes the item past it). Where vanilla is about to
 * act: the window is the open one, still in reach, the slot one of its own. A refused click is shown to the client as it was.
 */
@Mixin(ServerGamePacketListenerImpl.class)
abstract class ContainerClickMixin {
    @Shadow
    public ServerPlayer player;

    @Inject(method = "handleContainerClick", cancellable = true, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;suppressRemoteUpdates()V"))
    private void almighty$click(ServerboundContainerClickPacket packet, CallbackInfo ci) {
        AbstractContainerMenu menu = player.containerMenu;
        var click = Mc.containerClick(packet);
        // Outside the window (-999) there is no slot: the carried item is dropped or a drag begins.
        Slot slot = click.slot() < 0 ? null : menu.getSlot(click.slot());
        BlockPos pos = slot != null && slot.container instanceof BlockEntity block ? block.getBlockPos() : null;
        boolean cancelled = Platform.get().containerClick(player, pos, slot, click);
        // A rule that opened or closed a window: the slot's number means another one now.
        if (!cancelled && player.containerMenu == menu) return;
        ci.cancel();
        player.containerMenu.sendAllDataToRemote();
    }
}
