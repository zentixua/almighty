package ua.zentix.almighty.mixin;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** The modifiers saved with an attribute, apart from what an item or a sprint lends (1.21.1 has no getter for them). Same field on 1.21.1 and 26.x. */
@Mixin(AttributeInstance.class)
public interface LastingModifiersAccess {
    @Accessor("permanentModifiers")
    Map<ResourceLocation, AttributeModifier> almighty$lasting();
}
