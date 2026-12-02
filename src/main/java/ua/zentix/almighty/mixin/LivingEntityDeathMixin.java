package ua.zentix.almighty.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.platform.Mc;

/**
 * A living entity killed inside GM work (E3.4, ADR-3): its data as it dies goes into the change, and the drops its death
 * spawns are tagged ({@code mixin/ServerLevelMixin}), so an undo brings it back while those drops are still there. Why a
 * mixin: the loaders' death events (NeoForge's {@code LivingDeathEvent}, Fabric's {@code ALLOW_DEATH}) are cancellable
 * by other mods before the death happens, and none reports its end, which brackets the drops; {@code Entity.remove}
 * alone misses {@code /kill} ({@code die} comes first, the removal 20 ticks later, outside the change). Players are left
 * out: a player's death drops their inventory, which no undo may take ({@code PlayerSnapshot} skips the dead too).
 */
@Mixin(LivingEntity.class)
abstract class LivingEntityDeathMixin {
    @Shadow
    protected boolean dead;

    @Inject(method = "die", at = @At("HEAD"))
    private void almighty$dies(DamageSource source, CallbackInfo ci) {
        LivingEntity self = (LivingEntity) (Object) this;
        if (dead || self.isRemoved() || self instanceof Player || !(self.level() instanceof ServerLevel level)) return;
        Journal.dies(Mc.id(level.dimension()).toString(), self, () -> {
            // It comes back whole: its maximum health (attributes such as a tamed wolf's raise it above the default).
            var tag = Mc.saveEntity(self);
            tag.putFloat("Health", self.getMaxHealth());
            return tag;
        });
    }

    @Inject(method = "die", at = @At("RETURN"))
    private void almighty$died(DamageSource source, CallbackInfo ci) {
        Journal.died((LivingEntity) (Object) this, dead);
    }
}
