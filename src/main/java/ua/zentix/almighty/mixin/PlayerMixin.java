package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import ua.zentix.almighty.audit.Fingerprints;

/**
 * A player's click on an entity, to mark a summoned one it changed ({@link Fingerprints#touching}), which an undo then
 * keeps. A mixin because the loaders' interact events fire only before the click and nothing tells what it did; vanilla
 * keeps no record of who changed an entity. It journals nothing: only entities a change summoned are looked at.
 */
@Mixin(Player.class)
abstract class PlayerMixin {
    //? if >=26.1 {
    /*@WrapMethod(method = "interactOn")
    private InteractionResult almighty$touching(Entity entity, InteractionHand hand, net.minecraft.world.phys.Vec3 at, Operation<InteractionResult> original) {
        return (Object) this instanceof ServerPlayer ? Fingerprints.touching(entity, () -> original.call(entity, hand, at)) : original.call(entity, hand, at);
    }
    *///?} else {
    @WrapMethod(method = "interactOn")
    private InteractionResult almighty$touching(Entity entity, InteractionHand hand, Operation<InteractionResult> original) {
        return (Object) this instanceof ServerPlayer ? Fingerprints.touching(entity, () -> original.call(entity, hand)) : original.call(entity, hand);
    }
    //?}
}
