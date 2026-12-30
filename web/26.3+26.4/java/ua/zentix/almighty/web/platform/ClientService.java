/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.platform;

import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.client.Client;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.spi.AuiClientService;
import ua.zentix.almighty.web.style.Text;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.awt.Canvas;
import java.awt.Font;

/**
 * Forge implementation of {@link AuiClientService}, delegating to the loader's
 * {@link Client} static facade. Headless environments (no Minecraft instance)
 * fall back to deterministic defaults so common tests behave identically.
 */
public final class ClientService implements AuiClientService {
    public static final ClientService INSTANCE = new ClientService();

    /**
     * The camera state for the current frame.
     *
     * <p>26.3 extracts render state before drawing, so the level frame's camera
     * is already available on {@code GameRenderer.gameRenderState()}; reuse it
     * when the level was rendered this frame. GUI-only frames (title screen,
     * screen-only ticks) leave it uninitialised, so those fall back to
     * extracting the main camera with the current {@code DeltaTracker}
     * ({@code Camera.extractRenderState} takes a tracker, not a partial tick).</p>
     */
    private static CameraRenderState cameraState() {
        Minecraft minecraft = Minecraft.getInstance();
        LevelRenderState levelState =
                minecraft.gameRenderer.gameRenderState().levelRenderState;
        CameraRenderState extracted =
                levelState == null ? null : levelState.cameraRenderState;
        if (extracted != null && extracted.initialized) {
            return extracted;
        }
        Camera camera = minecraft.gameRenderer.mainCamera();
        CameraRenderState state =
                new CameraRenderState();
        camera.extractRenderState(state, minecraft.getDeltaTracker());
        return state;
    }

    @Override
    public Size getWindowSize() {
        try {
            return Client.getWindowSize();
        } catch (RuntimeException | LinkageError ignored) {
            return new Size(1920, 1080);
        }
    }

    @Override
    public Position getMousePosition() {
        try {
            return Client.getMousePosition();
        } catch (RuntimeException | LinkageError ignored) {
            return new Position(0, 0);
        }
    }

    @Override
    public Position getMousePositionDirectly() {
        try {
            return Client.getMousePositionDirectly();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    @Override
    public double getWindowWidth() {
        try {
            return Client.getWindow().getWidth();
        } catch (RuntimeException | LinkageError ignored) {
            return 1920;
        }
    }

    @Override
    public double getWindowHeight() {
        try {
            return Client.getWindow().getHeight();
        } catch (RuntimeException | LinkageError ignored) {
            return 1080;
        }
    }

    @Override
    public int getScaledWidth() {
        try {
            return Client.getWindow().getGuiScaledWidth();
        } catch (RuntimeException | LinkageError ignored) {
            return 1920;
        }
    }

    @Override
    public int getScaledHeight() {
        try {
            return Client.getWindow().getGuiScaledHeight();
        } catch (RuntimeException | LinkageError ignored) {
            return 1080;
        }
    }

    @Override
    public int getDefaultFontWidth(String text, boolean bold, boolean oblique, double strokeWidth) {
        try {
            return Client.getDefaultFontWidth(text, bold, oblique, strokeWidth);
        } catch (RuntimeException | LinkageError ignored) {
            double stroke = Math.max(0, strokeWidth) * 2;
            int fontStyle = Font.PLAIN;
            if (bold) fontStyle |= Font.BOLD;
            if (oblique) fontStyle |= Font.ITALIC;
            Font fallbackFont = new Font("Microsoft YaHei", fontStyle, 16);
            int width = new Canvas().getFontMetrics(fallbackFont).stringWidth(text == null ? "" : text);
            return (int) Math.ceil(width + stroke);
        }
    }

    @Override
    public void drawDefaultFont(PoseStack poseStack, Text text, String content, Position position) {
        try {
            Client.drawDefaultFont(poseStack, text, content, position);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    @Override
    public boolean isKeyPressed(String keyName) {
        try {
            return Client.isKeyPressed(keyName);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    @Override
    public boolean isMouseGrabbed() {
        try {
            return Minecraft.getInstance().mouseHandler.isMouseGrabbed();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    @Override
    public Position getMousePositionForWorldInteraction() {
        try {
            return Client.getMousePositionForWorldInteraction();
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    @Override
    public boolean isProduction() {
        // FMLLoader.isProduction() became an instance method in NeoForge 26.1; keep it simple.
        return false;
    }

    /**
     * The game window's native handle: an {@code SDL_Window*} on 26.3 (it was a
     * {@code GLFWwindow*} on 26.1). Only pass it to SDL-shaped code.
     */
    @Override
    public long getWindowHandle() {
        try {
            return Minecraft.getInstance().getWindow().handle();
        } catch (RuntimeException | LinkageError ignored) {
            return 0L;
        }
    }

    @Override
    public Vec3 getCameraPosition() {
        try {
            return cameraState().pos;
        } catch (RuntimeException | LinkageError ignored) {
            return new Vec3(0.0, 0.0, 0.0);
        }
    }

    @Override
    public Vector3f getCameraLookVector() {
        try {
            return new Vector3f(0.0F, 0.0F, -1.0F).rotate(cameraState().orientation);
        } catch (RuntimeException | LinkageError ignored) {
            return new Vector3f(0.0F, 0.0F, -1.0F);
        }
    }
}
