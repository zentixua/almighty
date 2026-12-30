package ua.zentix.almighty.mixin.client;

import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.client.page.PageInput;

/** A click or the wheel with the crosshair on a program's page in the world goes to the page. Fabric has no event for either. */
@Mixin(MouseHandler.class)
abstract class PageMouseMixin {
    //? if >=26.1 {
    /*@Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void almighty$page(long window, net.minecraft.client.input.MouseButtonInfo button, int action, CallbackInfo ci) {
        if (PageInput.worldButton(button.button(), action == 1)) ci.cancel();
    }
    *///?} else {
    @Inject(method = "onPress", at = @At("HEAD"), cancellable = true)
    private void almighty$page(long window, int button, int action, int modifiers, CallbackInfo ci) {
        if (PageInput.worldButton(button, action == 1)) ci.cancel();
    }
    //?}

    @Inject(method = "onScroll", at = @At("HEAD"), cancellable = true)
    private void almighty$page(long window, double across, double down, CallbackInfo ci) {
        if (PageInput.worldScroll(down)) ci.cancel();
    }
}
