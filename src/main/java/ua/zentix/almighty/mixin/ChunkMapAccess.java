package ua.zentix.almighty.mixin;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Which entities the server sends to whom ({@link TrackedEntityAccess}): neither loader has a question for it that both share. */
@Mixin(ChunkMap.class)
public interface ChunkMapAccess {
    @Accessor("entityMap")
    Int2ObjectMap<?> almighty$entities();
}
