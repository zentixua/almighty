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

import java.util.concurrent.ExecutionException;

/**
 * The chunk a structure search needs to be sure of its find, when it searches off the server thread
 * ({@code act/Searches}): asked for with vanilla's chunk future, which the search's thread waits for. A mixin because
 * vanilla's search asks with {@code getChunk}, which from another thread makes the server thread stand still until that
 * chunk is generated. On the server thread nothing changes.
 */
@Mixin(ChunkGenerator.class)
abstract class ChunkGeneratorMixin {
    @WrapOperation(method = "getStructureGeneratingAt", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/LevelReader;getChunk(IILnet/minecraft/world/level/chunk/status/ChunkStatus;)Lnet/minecraft/world/level/chunk/ChunkAccess;"))
    private static ChunkAccess almighty$waitHere(LevelReader reader, int x, int z, ChunkStatus status, Operation<ChunkAccess> original) {
        if (!(reader instanceof ServerLevel level) || level.getServer().isSameThread()) return original.call(reader, x, z, status);
        try {
            ChunkAccess chunk = level.getChunkSource().getChunkFuture(x, z, status, true).get().orElse(null);
            if (chunk == null) throw new IllegalStateException("chunk " + x + " " + z + " did not load");
            return chunk;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("the server is stopping");
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        }
    }
}
