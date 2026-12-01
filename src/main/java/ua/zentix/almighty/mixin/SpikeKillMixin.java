package ua.zentix.almighty.mixin;

import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.SpikeUndo;

/** SPIKE (Q5d): a living entity dying while a change records keeps its full data (kill runs hurt → die at once). */
@Mixin(LivingEntity.class)
abstract class SpikeKillMixin {
    @Inject(method = "die", at = @At("HEAD"))
    private void almighty$die(DamageSource source, CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (!self.isRemoved()) SpikeUndo.dying(self);
    }
}
