package ua.zentix.almighty.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import ua.zentix.almighty.audit.Afterwards;

/**
 * Explosions of GM sources (feedback F8): the block destruction of an explosion whose source entity carries a change
 * tag, or whose centre lies in a strike window a change opened, is recorded into that change ({@link
 * Afterwards#blast}), so an undo reverts the crater. Why a mixin: the change
 * must be current on this thread exactly while the explosion destroys blocks (and lights fire), and must stop being
 * current afterwards; the loaders report an explosion only before it ({@code ExplosionEvent.Detonate} on NeoForge,
 * nothing on Fabric), never after, and the journal's write hook ({@code LevelChunkMixin}) needs that bracket. Costs
 * one tag read of the source per explosion.
 */
//? if >=26.1 {
/*@Mixin(net.minecraft.world.level.ServerExplosion.class)
*///?} else {
@Mixin(net.minecraft.world.level.Explosion.class)
//?}
abstract class ExplosionMixin {
    //? if <26.1 {
    @org.spongepowered.asm.mixin.Shadow
    @org.spongepowered.asm.mixin.Final
    private net.minecraft.world.level.Level level;
    //?}

    //? if >=26.1 {
    /*// 26.x hurts entities inside explode() before the blocks: only the block destruction and the fire are
    // bracketed, so a player the blast kills drops their items as usual (F8 review).
    @Inject(method = {"interactWithBlocks", "createFire"}, at = @At("HEAD"))
    private void almighty$begin(java.util.List<net.minecraft.core.BlockPos> blocks, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        var self = (net.minecraft.world.level.ServerExplosion) (Object) this;
        Afterwards.blast(self.getDirectSourceEntity(), self.level(), self.center());
    }

    @Inject(method = {"interactWithBlocks", "createFire"}, at = @At("RETURN"))
    private void almighty$end(java.util.List<net.minecraft.core.BlockPos> blocks, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        Afterwards.end();
    }
    *///?} else {
    // 1.21.1 hurts entities in explode(); finalizeExplosion destroys the blocks and lights the fire.
    @Inject(method = "finalizeExplosion", at = @At("HEAD"))
    private void almighty$begin(boolean particles, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        var self = (net.minecraft.world.level.Explosion) (Object) this;
        Afterwards.blast(self.getDirectSourceEntity(), level, self.center());
    }

    @Inject(method = "finalizeExplosion", at = @At("RETURN"))
    private void almighty$end(boolean particles, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        Afterwards.end();
    }
    //?}
}
