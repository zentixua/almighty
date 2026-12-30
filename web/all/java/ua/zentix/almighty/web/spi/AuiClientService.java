/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.spi;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.style.Text;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;


/**
 * Loader-side client platform access.
 *
 * <p>Implemented by the Forge client bootstrap and registered through
 * {@link AuiServices}. Common rendering/layout code uses this interface instead
 * of referencing the loader's {@code Client} class directly, so {@code common}
 * remains compilable without the loader source tree.</p>
 */
public interface AuiClientService {
    /**
     * Returns the logical window size (scaled GUI size), falling back to a headless default.
     */
    Size getWindowSize();

    /**
     * Returns the current mouse position in GUI coordinates.
     */
    Position getMousePosition();

    /**
     * Returns the raw GLFW cursor position in GUI coordinates, or {@code null} without a window.
     */
    Position getMousePositionDirectly();

    /**
     * Returns the unscaled window width in physical pixels.
     */
    double getWindowWidth();

    /**
     * Returns the unscaled window height in physical pixels.
     */
    double getWindowHeight();

    /**
     * Returns the scaled GUI width.
     */
    int getScaledWidth();

    /**
     * Returns the scaled GUI height.
     */
    int getScaledHeight();

    int getDefaultFontWidth(String text, boolean bold, boolean oblique, double strokeWidth);

    void drawDefaultFont(PoseStack poseStack, Text text, String content, Position position);

    /** Lowest nonzero alpha the native font API accepts without making the color opaque. */
    default int minimumDefaultFontAlpha() {
        return 1;
    }

    boolean isKeyPressed(String keyName);

    /**
     * Returns whether the game mouse is grabbed (crosshair mode, cursor hidden).
     */
    boolean isMouseGrabbed();

    /**
     * Returns the pointer position used for world-window picking.
     */
    Position getMousePositionForWorldInteraction();

    /**
     * Returns whether the loader is running in a production (non-dev) environment.
     */
    boolean isProduction();

    // ------------------------------------------------------------------
    // Version-neutral client-platform ops (added for the 26.1 target).
    // net.minecraft.Util / ResourceLocation / Window / Camera changed names
    // or package across versions, so common asks the loader instead.
    // ------------------------------------------------------------------

    /**
     * Returns the GLFW window handle (0 when no window is available).
     */
    long getWindowHandle();

    /**
     * Returns the current camera position in world space.
     */
    Vec3 getCameraPosition();

    /**
     * Returns the current camera look (forward) vector in world space.
     */
    Vector3f getCameraLookVector();
}
