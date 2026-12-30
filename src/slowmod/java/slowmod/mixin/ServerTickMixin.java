package slowmod.mixin;

import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import slowmod.SlowMod;

/** Slow at the start of every server tick; {@code IN_MIXIN} works in the game's own class, where no class of the mod is on the stack. */
@Mixin(MinecraftServer.class)
abstract class ServerTickMixin {
    @Inject(method = "tickChildren", at = @At("HEAD"))
    private void slowmod$hidden(CallbackInfo ci) {
        SlowMod.turn();
        if (SlowMod.how != SlowMod.How.IN_MIXIN) return;
        long end = System.nanoTime() + SlowMod.NANOS;
        double x = 1;
        while (System.nanoTime() < end) for (int i = 0; i < 1000; i++) x = Math.sqrt(x + i);
        SlowMod.kept = x;
    }
}
