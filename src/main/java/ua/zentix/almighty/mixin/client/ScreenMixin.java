package ua.zentix.almighty.mixin.client;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import ua.zentix.almighty.client.door.DrawnText;

//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
*///?} else
import net.minecraft.client.gui.GuiGraphics;

/** One whole drawing of a screen, for {@link DrawnText}: the loaders' events around it differ and Fabric has them per screen only. */
@Mixin(Screen.class)
public abstract class ScreenMixin {
    //? if >=26.4 {
    /*@WrapMethod(method = "extractRenderStateWithTooltipAndSubtitles")
    private void almighty$text(GuiGraphicsExtractor graphics, Operation<Void> draw) {
        DrawnText.begin();
        draw.call(graphics);
        DrawnText.end();
    }
    *///?} else if >=26.1 {
    /*@WrapMethod(method = "extractRenderStateWithTooltipAndSubtitles")
    private void almighty$text(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick, Operation<Void> draw) {
        DrawnText.begin();
        draw.call(graphics, mouseX, mouseY, partialTick);
        DrawnText.end();
    }
    *///?} else {
    @WrapMethod(method = "renderWithTooltip")
    private void almighty$text(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, Operation<Void> draw) {
        DrawnText.begin();
        draw.call(graphics, mouseX, mouseY, partialTick);
        DrawnText.end();
    }
    //?}
}
