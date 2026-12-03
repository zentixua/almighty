package ua.zentix.almighty.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import ua.zentix.almighty.audit.Journal;

/**
 * Explosions are not undoable: while an explosion destroys blocks and lights fire, the change recording on this thread
 * steps out ({@link Journal#blastStarts}, {@link Journal#blastEnds}), so a blast set off inside a GM call (a command
 * damaging an end crystal) is never recorded by the journal's write hook ({@code LevelChunkMixin}). Recorded, an undo
 * would put a chest back full while the blast's drops lie on the ground. Why a mixin: the loaders report an explosion
 * only before it ({@code ExplosionEvent.Detonate} on NeoForge, nothing on Fabric), never after, and the step-out
 * must end with it. Two thread-local operations per explosion. PR 5b, which deletes the write hook, revisits this:
 * with nothing recorded by a hook there is nothing to step out of.
 */
//? if >=26.1 {
/*@Mixin(net.minecraft.world.level.ServerExplosion.class)
*///?} else {
@Mixin(net.minecraft.world.level.Explosion.class)
//?}
abstract class ExplosionMixin {
    //? if >=26.1 {
    /*// 26.x hurts entities inside explode() before the blocks: the block destruction and the fire are bracketed.
    @Inject(method = {"interactWithBlocks", "createFire"}, at = @At("HEAD"))
    private void almighty$begin(java.util.List<net.minecraft.core.BlockPos> blocks, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        Journal.blastStarts();
    }

    @Inject(method = {"interactWithBlocks", "createFire"}, at = @At("RETURN"))
    private void almighty$end(java.util.List<net.minecraft.core.BlockPos> blocks, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        Journal.blastEnds();
    }
    *///?} else {
    // 1.21.1 hurts entities in explode(); finalizeExplosion destroys the blocks and lights the fire.
    @Inject(method = "finalizeExplosion", at = @At("HEAD"))
    private void almighty$begin(boolean particles, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        Journal.blastStarts();
    }

    @Inject(method = "finalizeExplosion", at = @At("RETURN"))
    private void almighty$end(boolean particles, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        Journal.blastEnds();
    }
    //?}
}
