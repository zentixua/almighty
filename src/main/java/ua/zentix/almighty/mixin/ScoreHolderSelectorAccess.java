package ua.zentix.almighty.mixin;

import net.minecraft.commands.arguments.ScoreHolderArgument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The selector of a parsed score holder ({@code scoreboard players set @r …}), which has no getter: see {@link EntitySelectorAccess}. */
@Mixin(ScoreHolderArgument.SelectorResult.class)
public interface ScoreHolderSelectorAccess {
    @Accessor("selector")
    EntitySelector almighty$selector();
}
