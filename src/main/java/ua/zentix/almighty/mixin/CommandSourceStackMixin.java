package ua.zentix.almighty.mixin;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.Journal;

/**
 * A command acting on whoever runs it ({@code tp <location>} under {@code execute as}, a script's {@code commandAs}):
 * its source entity is a target too (G53, as {@code EntitySelectorMixin}). Why a mixin: no loader event reports it.
 */
@Mixin(CommandSourceStack.class)
abstract class CommandSourceStackMixin {
    @Inject(method = "getEntityOrException", at = @At("RETURN"))
    private void almighty$source(CallbackInfoReturnable<Entity> cir) {
        Journal.targeted(cir.getReturnValue());
    }
}
