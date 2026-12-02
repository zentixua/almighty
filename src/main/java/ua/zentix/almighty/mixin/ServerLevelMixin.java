package ua.zentix.almighty.mixin;

import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.platform.Mc;

/**
 * Entities a GM call creates (feedback F6, technical design §4.2): {@code /summon}, {@code execute … summon}, a
 * function's or a script's spawn, all reach {@code ServerLevel.addFreshEntity}; while GM work runs on this thread
 * ({@link Journal#current}) the entity is tagged {@code almighty.c<change>} and recorded, so an undo discards it.
 *
 * <p>Why a mixin rather than the loaders' join events ({@code EntityJoinLevelEvent}, Fabric's
 * {@code ServerEntityEvents.ENTITY_LOAD}): those also fire for entities loaded from disk and for entities moved to
 * another dimension (re-added as new objects), which a call did not create and an undo must never delete; only
 * {@code addFreshEntity} means "new in the world". Players, dropped items and experience orbs are left out: a
 * {@code /kill} of a player drops their own items, which an undo must not destroy. Inside a journaled explosion or
 * fire tick ({@code audit/Afterwards}) items and experience are not spawned at all (F8). One volatile read otherwise.
 */
@Mixin(ServerLevel.class)
abstract class ServerLevelMixin {
    @Inject(method = "addFreshEntity", at = @At("HEAD"), cancellable = true)
    private void almighty$summoned(Entity entity, CallbackInfoReturnable<Boolean> cir) {
        if (!Journal.recording()) return;
        Journal.Change c = Journal.current();
        if (c == null) return;
        // A journaled explosion or fire drops nothing (F8): undo puts the chest back full, so its contents must not
        // also lie on the ground.
        if ((entity instanceof ItemEntity || entity instanceof ExperienceOrb) && ua.zentix.almighty.audit.Afterwards.active()) {
            cir.setReturnValue(false);
            return;
        }
        // A death the change records (E3.4): its drops are tagged and remembered, so the undo can take them back.
        if (entity instanceof ItemEntity || entity instanceof ExperienceOrb) {
            Journal.Dying dying = Journal.dying();
            if (dying != null) dying.dropped(entity);
            // A bot's break (G12): its drops are kept so an undo can take them back and put the block back.
            else if (entity instanceof ItemEntity item) Journal.spawnedItem(item);
            return;
        }
        if (entity instanceof Player) return;
        try {
            c.summoned(Mc.id(((ServerLevel) (Object) this).dimension()).toString(), entity);
        } catch (RuntimeException e) {
            LogUtils.getLogger().warn("Almighty journal: could not record a summoned {}: {}", entity.getType(), e.toString());
        }
    }
}
