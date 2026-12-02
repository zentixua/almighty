package ua.zentix.almighty.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Journal;

/**
 * An entity that is not a living one killed inside GM work ({@code /kill} of an item or a minecart): nothing records it,
 * so the change's undo is partial (E3.4; living entities: {@link LivingEntityDeathMixin}).
 */
@Mixin(Entity.class)
abstract class EntityKillMixin {
    @Inject(method = "remove", at = @At("HEAD"))
    private void almighty$removed(Entity.RemovalReason reason, CallbackInfo ci) {
        if (reason == Entity.RemovalReason.KILLED && !((Object) this instanceof LivingEntity)) Journal.killedUnrecorded();
    }
}
