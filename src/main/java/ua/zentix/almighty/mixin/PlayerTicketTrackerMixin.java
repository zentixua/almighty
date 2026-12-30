package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.longs.Long2IntMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.server.level.ChunkTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Before 26.4 (which fixed it; {@code MixinPlugin} leaves this out there) vanilla decides whether a chunk needs a player's ticket by comparing its new level with {@code queueLevels}, which a
 * worker thread writes some time after the server thread decided. While the workers are busy (generating chunks), someone
 * who comes and is gone again within that time leaves the record at "a player is here": the next one to come to that very
 * place gets no ticket, and the chunks round them never load until they go elsewhere. A bot stands there for good. Here the
 * comparison is with what the server thread itself decided last. A mixin because no event or API reaches the record.
 */
@Mixin(targets = "net.minecraft.server.level.DistanceManager$PlayerTicketTracker")
abstract class PlayerTicketTrackerMixin extends ChunkTracker {
    /** The level each chunk's ticket was last decided for; server thread. */
    @Unique
    private Long2IntMap almighty$decided;

    private PlayerTicketTrackerMixin() {
        super(0, 0, 0);
    }

    // Not required: a mod with a chunk system of its own may have replaced this method, and its fault with it.
    @WrapOperation(method = "runAllUpdates", at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/Long2IntMap;get(J)I"), require = 0)
    private int almighty$lastDecided(Long2IntMap queueLevels, long chunk, Operation<Integer> original) {
        if (almighty$decided == null) {
            almighty$decided = new Long2IntOpenHashMap();
            almighty$decided.defaultReturnValue(queueLevels.defaultReturnValue());
        }
        int level = getLevel(chunk);
        return level >= almighty$decided.defaultReturnValue() ? almighty$decided.remove(chunk) : almighty$decided.put(chunk, level);
    }
}
