package ua.zentix.almighty.mixin;

import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.UUID;

/** Whom an item on the ground is kept for: {@code /give} sets it on what did not fit; vanilla has the setter alone (NeoForge adds a getter, Fabric none). */
@Mixin(ItemEntity.class)
public interface ItemEntityAccess {
    @Accessor("target")
    UUID almighty$target();
}
