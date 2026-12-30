/*
 * This file is part of ApricityUI (https://github.com/Tower-of-Sighs/AUI), copyright Tower of Sighs, LGPL-2.1.
 *
 * Modified for Almighty, 2026-12-30: relocated, cut and changed by scripts/sync_apricity.py from upstream commit
 * dc84ad0f444d7b9cde682037f4bdef70d56b260b.
 */
package ua.zentix.almighty.web.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.vertex.PoseStack;
import ua.zentix.almighty.web.event.MouseEvent;
import ua.zentix.almighty.web.platform.FeatureRenderBridge;
import ua.zentix.almighty.web.platform.ItemRenderService;
import ua.zentix.almighty.web.render.OutputTargets;
import ua.zentix.almighty.web.spi.PhysicalKeyState;
import ua.zentix.almighty.web.render.Operation;
import ua.zentix.almighty.web.layout.Position;
import ua.zentix.almighty.web.layout.Size;
import ua.zentix.almighty.web.style.Text;
import net.minecraft.ChatFormatting;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.system.MemoryStack;

import java.awt.Canvas;
import java.nio.FloatBuffer;



public class Client {
    /**
     * Maps an SDL mouse button id (1 = left, 2 = middle, 3 = right, 4.. = X
     * buttons) onto AUI's GLFW-era numbering (0 = left, 1 = right, 2 = middle,
     * 3 = X1 ...), which {@code Operation}, {@link MouseEvent} and DevTools use.
     */
    private static int toAuiButton(int sdlButton) {
        return switch (sdlButton) {
            case 1 -> 0;   // SDL_BUTTON_LEFT
            case 2 -> 2;   // SDL_BUTTON_MIDDLE
            case 3 -> 1;   // SDL_BUTTON_RIGHT
            default -> Math.max(0, sdlButton - 1);
        };
    }

    public static Position getMousePosition() {
        Minecraft mc = Minecraft.getInstance();
        MouseHandler mouseHandler = mc.mouseHandler;
        Window window = mc.getWindow();

        return MouseCoordinates.toGui(mouseHandler.xpos(), mouseHandler.ypos(),
                window.getScreenWidth(), window.getScreenHeight(),
                window.getGuiScaledWidth(), window.getGuiScaledHeight());
    }

    /**
     * Returns the pointer position represented by the screen for world-window picking.
     * A grabbed (pointer-locked) cursor has virtual coordinates that track look
     * movement, while the visible crosshair remains fixed at the center of the
     * GUI viewport.
     */
    public static Position getMousePositionForWorldInteraction() {
        Minecraft mc = Minecraft.getInstance();
        Window window = mc.getWindow();
        if (mc.mouseHandler.isMouseGrabbed()) {
            return new Position(
                    window.getGuiScaledWidth() * 0.5d,
                    window.getGuiScaledHeight() * 0.5d
            );
        }
        return getMousePosition();
    }

    /**
     * Returns the live cursor position directly from SDL, bypassing the cached
     * {@link MouseHandler} position.
     *
     * <p>26.3 has no GLFW: {@code SDL_GetMouseState} reports the pointer in the
     * focused window's coordinates (the same space {@code MouseHandler} caches),
     * and the window handle is an {@code SDL_Window*} — it is only checked for
     * "is there a window at all".</p>
     */
    public static Position getMousePositionDirectly() {
        Window window = Minecraft.getInstance().getWindow();
        if (window == null || window.handle() == 0L) return null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer xBuf = stack.mallocFloat(1);
            FloatBuffer yBuf = stack.mallocFloat(1);
            SDLMouse.SDL_GetMouseState(xBuf, yBuf);
            return MouseCoordinates.toGui(xBuf.get(0), yBuf.get(0),
                    window.getScreenWidth(), window.getScreenHeight(),
                    window.getGuiScaledWidth(), window.getGuiScaledHeight());
        }
    }

    /**
     * Polls the physical state of a {@code key.keyboard.*} / {@code key.mouse.*}
     * binding name.
     *
     * <p>26.3's {@link InputConstants#getKey(String)} owns the name table (the
     * old hand-written {@code KEY_MAP} duplicated it), and
     * {@code PhysicalKeyState} reads SDL's keyboard/mouse state in the same
     * scancode/1-based-button space, so no per-key table is needed here.</p>
     */
    public static boolean isKeyPressed(String keyName) {
        if (keyName == null || keyName.isEmpty()) {
            return false;
        }
        try {
            Minecraft minecraft = Minecraft.getInstance();
            Window window = minecraft.getWindow();
            if (window == null || window.handle() == 0L) return false;
            return PhysicalKeyState.isDown(InputConstants.getKey(keyName));
        } catch (RuntimeException | LinkageError e) {
            // Unknown names throw IllegalArgumentException; SDL state reads are
            // only safe on the main thread.
            return false;
        }
    }

    public static Window getWindow() {
        return Minecraft.getInstance().getWindow();
    }

    public static Size getWindowSize() {
        Window window = Minecraft.getInstance().getWindow();
        return new Size(window.getGuiScaledWidth(), window.getGuiScaledHeight());
    }

    public static int getDefaultFontWidth(String text) {
        return getDefaultFontWidth(text, false, false, 0);
    }

    public static int getDefaultFontWidth(String text, boolean bold) {
        return getDefaultFontWidth(text, bold, false, 0);
    }

    public static int getDefaultFontWidth(String text, boolean bold, boolean oblique) {
        return getDefaultFontWidth(text, bold, oblique, 0);
    }

    public static int getDefaultFontWidth(String text, boolean bold, boolean oblique, double strokeWidth) {
        double stroke = Math.max(0, strokeWidth) * 2;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.font == null) {
            int fontStyle = java.awt.Font.PLAIN;
            if (bold) fontStyle |= java.awt.Font.BOLD;
            if (oblique) fontStyle |= java.awt.Font.ITALIC;
            java.awt.Font fallbackFont = new java.awt.Font("Microsoft YaHei", fontStyle, 16);
            int width = new Canvas().getFontMetrics(fallbackFont).stringWidth(text == null ? "" : text);
            return (int) Math.ceil(width + stroke);
        }
        if (!bold && !oblique) return (int) Math.ceil(minecraft.font.width(text) + stroke);
        MutableComponent renderText = Component.literal(text);
        if (bold) renderText = renderText.withStyle(ChatFormatting.BOLD);
        if (oblique) renderText = renderText.withStyle(ChatFormatting.ITALIC);
        return (int) Math.ceil(minecraft.font.width(renderText) + stroke);
    }

    /** Draws native glyphs immediately, retaining the current target, clip and painter order. */
    public static void drawDefaultFont(PoseStack poseStack, Text text, String content, Position position) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.font == null) return;
        ItemRenderService.submitImmediately(
                OutputTargets.currentTarget(),
                immediate -> submitDefaultFont(immediate, poseStack, text, content, position));
    }

    private static void submitDefaultFont(SubmitNodeCollector collector, PoseStack poseStack,
                                          Text text, String content, Position position) {
        Font font = Minecraft.getInstance().font;
        poseStack.pushPose();
        try {
            poseStack.translate(position.x, position.y, 0);

            float scale = (float) text.defaultFontScale();
            poseStack.scale(scale, scale, 1f);
            MutableComponent renderText = Component.literal(content == null ? "" : content);
            if (text.isBold()) renderText = renderText.withStyle(ChatFormatting.BOLD);
            if (text.isOblique()) renderText = renderText.withStyle(ChatFormatting.ITALIC);
            if (text.isUnderlined()) renderText = renderText.withStyle(ChatFormatting.UNDERLINE);
            if (text.isStrikethrough()) renderText = renderText.withStyle(ChatFormatting.STRIKETHROUGH);
            FormattedCharSequence sequence = renderText.getVisualOrderText();
            int stroke = Math.max(0, (int) Math.ceil(text.strokeWidth));
            if (stroke > 0) {
                int strokeColor = text.strokeColor.getValue();
                for (int ox = -stroke; ox <= stroke; ox++) {
                    for (int oy = -stroke; oy <= stroke; oy++) {
                        if (ox == 0 && oy == 0) continue;
                        if (ox * ox + oy * oy > stroke * stroke) continue;
                        FeatureRenderBridge.submitText(
                                collector, poseStack, font, sequence, ox, oy, strokeColor, false);
                    }
                }
            }
            FeatureRenderBridge.submitText(
                    collector, poseStack, font, sequence, 0, 0, text.color.getValue(), false);
        } finally {
            poseStack.popPose();
        }
    }

    public static void drawDefaultFont(PoseStack poseStack, Text text, Position position) {
        drawDefaultFont(poseStack, text, text.content, position);
    }

}
