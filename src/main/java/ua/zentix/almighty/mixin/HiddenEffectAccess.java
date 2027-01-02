package ua.zentix.almighty.mixin;

import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The weaker effect a stronger one hides and gives way to: vanilla tells it only in the effect's saved form. Same field on 1.21.1 and 26.x. */
@Mixin(MobEffectInstance.class)
public interface HiddenEffectAccess {
    @org.jetbrains.annotations.Nullable
    @Accessor("hiddenEffect")
    MobEffectInstance almighty$hidden();
}
