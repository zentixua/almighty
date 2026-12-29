package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ua.zentix.almighty.act.Searches;

/**
 * The chunk a structure search needs to be sure of its find: on the search thread it is waited for there
 * ({@link Searches#chunk}). A mixin because vanilla's search asks with {@code getChunk}, which from another thread makes
 * the server thread stand still until that chunk is generated.
 */
@Mixin(ChunkGenerator.class)
abstract class ChunkGeneratorMixin {
    @WrapOperation(method = "getStructureGeneratingAt", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/LevelReader;getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;)Lnet/minecraft/world/level/chunk/ChunkAccess;"))
    private static ChunkAccess almighty$waitHere(LevelReader reader, int x, int z, ChunkStatus status, Operation<ChunkAccess> original) {
        return Searches.searching() && reader instanceof ServerLevel level ? Searches.chunk(level, x, z, status) : original.call(reader, x, z, status);
    }
}
