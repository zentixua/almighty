package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import net.minecraft.server.level.ChunkMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Queue;

/**
 * 1.21.1 only (26.1 waits for the chunk instead; {@code MixinPlugin} leaves this out there). An unload can still be queued for
 * a chunk that has come back meanwhile and that a neighbour's generation needs: it then goes back into the queue at once, and
 * vanilla empties that queue for as long as there is time. A stopping server always has time, so the server thread went round here for ever, while the
 * generation waited for that very thread: the server never stopped and its world was not saved to the end. Here each queued
 * unload has one turn a tick, and the generation goes on between two. A mixin because no event or API reaches the queue.
 */
@Mixin(ChunkMap.class)
abstract class ChunkMapMixin {
    // Not required: a mod with a chunk system of its own may have replaced this method, and its fault with it.
    @WrapOperation(method = "processUnloads", require = 0, at = @At(value = "INVOKE", target = "Ljava/util/Queue;poll()Ljava/lang/Object;"))
    private Object almighty$onceEach(Queue<Runnable> unloads, Operation<Object> poll, @Share("turns") LocalIntRef turns) {
        // One more than the unloads that were queued as the loop began; 0 before it.
        if (turns.get() == 0) turns.set(unloads.size() + 1);
        if (turns.get() == 1) return null;
        turns.set(turns.get() - 1);
        return poll.call(unloads);
    }
}
