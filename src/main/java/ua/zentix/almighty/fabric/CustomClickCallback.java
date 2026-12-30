package ua.zentix.almighty.fabric;

import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.EventFactory;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;

/**
 * A player's custom click (a dialog's {@code dynamic/custom} button, a text's {@code custom} click event), for rules:
 * Fabric API has no event for it, NeoForge has {@code CustomClickActionEvent}, whose names the arguments repeat, so one
 * rule reads the same on both. Fired by {@link ua.zentix.almighty.fabric.mixin.CustomClickMixin} on the server thread;
 * {@link InteractionResult#FAIL} skips vanilla's handling.
 */
@FunctionalInterface
public interface CustomClickCallback {
    Event<CustomClickCallback> EVENT = EventFactory.createArrayBacked(CustomClickCallback.class, listeners -> (player, identifier, payload) -> {
        for (CustomClickCallback l : listeners) {
            InteractionResult r = l.onCustomClick(player, identifier, payload);
            if (r != InteractionResult.PASS) return r;
        }
        return InteractionResult.PASS;
    });

    /** {@code payload}: what the button sends, a dialog's inputs by their keys among it; null when it sends nothing. */
    InteractionResult onCustomClick(ServerPlayer player, ResourceLocation identifier, Tag payload);
}
