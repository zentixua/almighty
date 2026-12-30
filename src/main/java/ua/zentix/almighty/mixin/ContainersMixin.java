package ua.zentix.almighty.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.Containers;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.CommandRecord;

/**
 * A chest a recorded command replaces spills nothing: the journal has just copied it with all it holds
 * ({@link CommandRecord#recording}), so an undo would bring back what already lies on the ground. Vanilla's block commands
 * empty a chest first, but one nobody has opened keeps its loot table through that and rolls it as it breaks. A mixin
 * because neither loader has an event for a broken container's contents.
 */
@Mixin(Containers.class)
abstract class ContainersMixin {
    @Inject(method = "dropContents(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/Container;)V",
            at = @At("HEAD"), cancellable = true)
    private static void almighty$recorded(Level level, BlockPos pos, Container container, CallbackInfo ci) {
        if (level instanceof ServerLevel server && CommandRecord.recording(server, pos)) ci.cancel();
    }
}
