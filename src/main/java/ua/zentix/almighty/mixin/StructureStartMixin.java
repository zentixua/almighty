package ua.zentix.almighty.mixin;

import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.act.Searches;

/**
 * {@code place structure} writes its structure chunk by chunk. On the thread that puts structures together ({@code act/Searches}) each
 * chunk is kept as a step for the job instead. A mixin because vanilla's command does both in one method.
 */
@Mixin(StructureStart.class)
abstract class StructureStartMixin {
    @Inject(method = "placeInChunk", at = @At("HEAD"), cancellable = true)
    private void almighty$later(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                ChunkPos chunk, CallbackInfo info) {
        if (!Searches.assembles()) return;
        StructureStart self = (StructureStart) (Object) this;
        if (Searches.instead(level, self, self.getPieces(),
                () -> self.placeInChunk(level, structures, generator, random, box, chunk))) info.cancel();
    }
}
