package ua.zentix.almighty.mixin.client;

import net.minecraft.client.gui.Font;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import ua.zentix.almighty.client.door.DrawnText;

//? if >=26.1 {
/*import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import org.joml.Matrix3x2fc;
import org.joml.Vector2f;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
*///?} else {
import net.minecraft.client.renderer.MultiBufferSource;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
//?}

/** The words a screen really draws, at the one place every text of the game passes, for {@link DrawnText}. No loader has an event for it. */
//? if >=26.1 {
/*@Mixin(GuiTextRenderState.class)
public abstract class DrawnTextMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void almighty$text(Font font, FormattedCharSequence text, Matrix3x2fc pose, int x, int y, int color, int background, boolean shadow, boolean empty,
            ScreenRectangle scissor, CallbackInfo done) {
        if (!DrawnText.taking()) return;
        Vector2f at = pose.transformPosition(new Vector2f(x, y));
        int width = font.width(text);
        if (scissor == null || scissor.overlaps(new ScreenRectangle((int) at.x, (int) at.y, Math.max(1, width), font.lineHeight))) DrawnText.add(text, at.x, at.y, width);
    }
}
*///?} else {
@Mixin(Font.class)
public abstract class DrawnTextMixin {
    @Shadow
    public abstract int width(String text);

    @Shadow
    public abstract int width(FormattedCharSequence text);

    @Inject(method = "renderText(Ljava/lang/String;FFIZLorg/joml/Matrix4f;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/client/gui/Font$DisplayMode;II)F", at = @At("HEAD"))
    private void almighty$text(String text, float x, float y, int color, boolean shadow, Matrix4f pose, MultiBufferSource buffer, Font.DisplayMode mode, int background, int light,
            CallbackInfoReturnable<Float> end) {
        if (shadow || !DrawnText.taking()) return;
        Vector3f at = pose.transformPosition(new Vector3f(x, y, 0));
        DrawnText.add(text, at.x, at.y, width(text));
    }

    @Inject(method = "renderText(Lnet/minecraft/util/FormattedCharSequence;FFIZLorg/joml/Matrix4f;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/client/gui/Font$DisplayMode;II)F", at = @At("HEAD"))
    private void almighty$text(FormattedCharSequence text, float x, float y, int color, boolean shadow, Matrix4f pose, MultiBufferSource buffer, Font.DisplayMode mode, int background, int light,
            CallbackInfoReturnable<Float> end) {
        if (shadow || !DrawnText.taking()) return;
        Vector3f at = pose.transformPosition(new Vector3f(x, y, 0));
        DrawnText.add(text, at.x, at.y, width(text));
    }
}
//?}
