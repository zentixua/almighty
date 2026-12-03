package ua.zentix.almighty.mixin;

import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.EntitySnapshots;

/**
 * Which command is running (G53): inside GM work, a command whose path the effect tables call a read or chat
 * ({@code data get entity}, {@code execute if entity … run say}) keeps none of the entities its selectors resolve
 * ({@link EntitySnapshots}). Why a mixin: NeoForge's {@code CommandEvent} reports a command before it runs but nothing
 * after, and Fabric reports neither; the bracket must close when the command ends.
 */
@Mixin(Commands.class)
abstract class PerformCommandMixin {
    @Inject(method = "performCommand", at = @At("HEAD"))
    private void almighty$begin(ParseResults<CommandSourceStack> command, String text, CallbackInfo ci) {
        EntitySnapshots.command(command);
    }

    @Inject(method = "performCommand", at = @At("RETURN"))
    private void almighty$end(ParseResults<CommandSourceStack> command, String text, CallbackInfo ci) {
        EntitySnapshots.commandEnded();
    }
}
