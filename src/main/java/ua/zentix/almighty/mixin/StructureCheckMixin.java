package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import org.spongepowered.asm.mixin.Mixin;

import java.util.Map;

/**
 * Vanilla's record of which chunk has which structure, one per level, takes one thread at a time: a structure search
 * runs off the server thread ({@code act/Searches}) while the server thread adds every chunk that loads. A mixin
 * because the record is plain hash maps inside vanilla, reached only through these three methods, and vanilla's search
 * takes the level's own one. The server thread waits at most for the check of one chunk, which needs nothing of it.
 */
@Mixin(StructureCheck.class)
abstract class StructureCheckMixin {
    @WrapMethod(method = "checkStart")
    private StructureCheckResult almighty$checkStart(ChunkPos pos, Structure structure, StructurePlacement placement, boolean skipKnown,
                                                     Operation<StructureCheckResult> original) {
        synchronized (this) {
            return original.call(pos, structure, placement, skipKnown);
        }
    }

    @WrapMethod(method = "onStructureLoad")
    private void almighty$onStructureLoad(ChunkPos pos, Map<Structure, StructureStart> starts, Operation<Void> original) {
        synchronized (this) {
            original.call(pos, starts);
        }
    }

    @WrapMethod(method = "incrementReference")
    private void almighty$incrementReference(ChunkPos pos, Structure structure, Operation<Void> original) {
        synchronized (this) {
            original.call(pos, structure);
        }
    }
}
