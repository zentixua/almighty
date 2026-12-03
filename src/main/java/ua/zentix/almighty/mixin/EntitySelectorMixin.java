package ua.zentix.almighty.mixin;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.Journal;

import java.util.List;

/**
 * The entities a command targets (G53): every selector a command resolves (its targets, {@code execute as}) passes its
 * matches to the journal, which keeps each non-player one once per change before the command changes it. Why a mixin:
 * the selector is where vanilla and mods resolve targets, and no loader event reports it. One volatile read per
 * resolution outside GM work.
 */
@Mixin(EntitySelector.class)
abstract class EntitySelectorMixin {
    @Inject(method = "findEntities", at = @At("RETURN"))
    private void almighty$found(CommandSourceStack source, CallbackInfoReturnable<List<? extends Entity>> cir) {
        Journal.targeted(cir.getReturnValue());
    }
}
