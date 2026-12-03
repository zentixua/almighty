package ua.zentix.almighty.mixin;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Journal;

/**
 * An entity killed inside GM work without a recorded death ({@code /kill} of an item, a minecart, an armour stand, which
 * is removed without dying): nothing records it, so the change's undo is partial (E3.4; deaths:
 * {@link LivingEntityDeathMixin}).
 */
@Mixin(Entity.class)
abstract class EntityKillMixin {
    @Inject(method = "remove", at = @At("HEAD"))
    private void almighty$removed(Entity.RemovalReason reason, CallbackInfo ci) {
        // A living entity removed as killed without dying (an armour stand's /kill) is no recorded death either.
        if (reason == Entity.RemovalReason.KILLED && !((Object) this instanceof LivingEntity l && l.isDeadOrDying())) {
            Journal.killedUnrecorded(((Entity) (Object) this).getUUID());
        }
    }
}
