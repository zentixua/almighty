package ua.zentix.almighty.mixin.client;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Mixin;
import ua.zentix.almighty.client.door.Kept;

/**
 * The player's settings file keeps the player's own values while a program shows others ({@link Kept}): no loader has an
 * event around the game's own save.
 */
@Mixin(Options.class)
public abstract class OptionsMixin {
    @WrapMethod(method = "save")
    private void almighty$ownValues(Operation<Void> save) {
        Kept.withOwn(save::call);
    }
}
