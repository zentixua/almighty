package ua.zentix.almighty.mixin;

import net.minecraft.core.Holder;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/**
 * The attributes a creature has of its own: vanilla tells them only by saving all of them, which costs most of what reading a creature
 * for the journal does ({@code audit/PlayerState}), and its getters make one that is not there. Same field on 1.21.1 and 26.x.
 */
@Mixin(AttributeMap.class)
public interface AttributesAccess {
    @Accessor("attributes")
    Map<Holder<Attribute>, AttributeInstance> almighty$own();
}
