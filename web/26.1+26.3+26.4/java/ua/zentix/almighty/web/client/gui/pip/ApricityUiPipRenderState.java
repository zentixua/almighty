package ua.zentix.almighty.web.client.gui.pip;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.jspecify.annotations.Nullable;
import ua.zentix.almighty.web.init.Document;

import java.util.List;

/** Written for Almighty: these pages, back to front, as one picture over the whole window. */
public record ApricityUiPipRenderState(int x1, int y1, @Nullable ScreenRectangle scissorArea, List<Document> documents) implements PictureInPictureRenderState {
    @Override
    public int x0() {
        return 0;
    }

    @Override
    public int y0() {
        return 0;
    }

    @Override
    public float scale() {
        return 1;
    }

    @Override
    public @Nullable ScreenRectangle bounds() {
        return PictureInPictureRenderState.getBounds(0, 0, x1, y1, scissorArea);
    }
}
