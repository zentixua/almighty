package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.act.Searches;

import java.util.List;

/** {@code place jigsaw} writes piece by piece: as {@link StructureStartMixin}, each piece is a step for the job. */
@Mixin(PoolElementStructurePiece.class)
abstract class PoolElementStructurePieceMixin {
    @Inject(method = "place", at = @At("HEAD"), cancellable = true)
    private void almighty$later(WorldGenLevel level, StructureManager structures, ChunkGenerator generator, RandomSource random, BoundingBox box,
                                BlockPos at, boolean keepJigsaws, CallbackInfo info) {
        if (!Searches.assembles()) return;
        PoolElementStructurePiece self = (PoolElementStructurePiece) (Object) this;
        if (Searches.instead(level, self, List.of(self),
                () -> self.place(level, structures, generator, random, box, at, keepJigsaws))) info.cancel();
    }
}
