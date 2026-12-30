package ua.zentix.almighty.mixin.client;

import net.minecraft.client.resources.IndexedAssetSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ua.zentix.almighty.client.door.GamePart;

import java.nio.file.Path;

/** Where the launcher keeps the game's assets: the game uses the folder once at its start and tells nobody, and launchers pass it in ways of their own. */
@Mixin(IndexedAssetSource.class)
public abstract class IndexedAssetSourceMixin {
    @Inject(method = "createIndexFs", at = @At("HEAD"))
    private static void almighty$folder(Path assets, String index, CallbackInfoReturnable<Path> made) {
        GamePart.assets = assets;
    }
}
