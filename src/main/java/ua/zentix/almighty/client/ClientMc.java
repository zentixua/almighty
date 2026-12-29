package ua.zentix.almighty.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.Locale;

/** Client game-version differences of the client part (as {@code platform/Mc} is for the server side). */
public final class ClientMc {
    private ClientMc() {}

    //? if >=26.1 {
    /*/^* The key category (26.x: a record the loader registers; its label is {@code key.category.almighty.almighty}). ^/
    public static final KeyMapping.Category CATEGORY = new KeyMapping.Category(
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(ua.zentix.almighty.Almighty.ID, ua.zentix.almighty.Almighty.ID));
    *///?}

    /** A keyboard key mapping in Almighty's category with its default key ({@code InputConstants.KEY_*}). */
    static KeyMapping keyMapping(String name, int key) {
        //? if >=26.3 {
        /*return new KeyMapping(name, InputConstants.Type.KEYBOARD, key, CATEGORY);
        *///?} else if >=26.1 {
        /*return new KeyMapping(name, InputConstants.Type.KEYSYM, key, CATEGORY);
        *///?} else
        return new KeyMapping(name, InputConstants.Type.KEYSYM, key, "key.categories.almighty");
    }

    static void toast(Component title, Component text) {
        Minecraft mc = Minecraft.getInstance();
        //? if >=26.3 {
        /*SystemToast.addOrUpdate(mc.gui.toastManager(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION, title, text);
        *///?} else if >=26.1 {
        /*SystemToast.addOrUpdate(mc.getToastManager(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION, title, text);
        *///?} else
        SystemToast.addOrUpdate(mc.getToasts(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION, title, text);
    }

    /** Whether Esc is held right now (a pause screen opened by Esc, not by losing focus). */
    public static boolean escapeDown() {
        //? if >=26.3 {
        /*return InputConstants.isKeyDown(InputConstants.KEY_ESCAPE);
        *///?} else if >=26.1 {
        /*return InputConstants.isKeyDown(Minecraft.getInstance().getWindow(), InputConstants.KEY_ESCAPE);
        *///?} else
        return InputConstants.isKeyDown(Minecraft.getInstance().getWindow().getWindow(), InputConstants.KEY_ESCAPE);
    }

    /** The screen open now, or null. */
    public static net.minecraft.client.gui.screens.Screen screen(Minecraft mc) {
        //? if >=26.3 {
        /*return mc.gui.screen();
        *///?} else
        return mc.screen;
    }

    public static void setScreen(Minecraft mc, net.minecraft.client.gui.screens.Screen screen) {
        //? if >=26.3 {
        /*mc.gui.setScreen(screen);
        *///?} else
        mc.setScreen(screen);
    }

    /** A multiline text box (the long-text box's), {@code placeholder} shown while empty. */
    static net.minecraft.client.gui.components.MultiLineEditBox multiLineBox(net.minecraft.client.gui.Font font, int x, int y,
                                                                            int width, int height, Component placeholder, Component message) {
        //? if >=26.1 {
        /*return net.minecraft.client.gui.components.MultiLineEditBox.builder().setX(x).setY(y).setPlaceholder(placeholder)
                .build(font, width, height, message);
        *///?} else
        return new net.minecraft.client.gui.components.MultiLineEditBox(font, x, y, width, height, placeholder, message);
    }

    public static void closeScreen(Minecraft mc) {
        //? if >=26.3 {
        /*mc.gui.setScreen(null);
        *///?} else
        mc.setScreen(null);
    }

    /**
     * The languages this player probably speaks: the game's, the system's, and the one its dates and numbers are in.
     * No test covers it: it reads a running client.
     */
    public static List<Locale> languages() {
        String game = Minecraft.getInstance().getLanguageManager().getSelected();
        return List.of(Locale.forLanguageTag(game.replace('_', '-')), Locale.getDefault(Locale.Category.DISPLAY),
                Locale.getDefault(Locale.Category.FORMAT));
    }

    /** F1: the HUD is hidden. */
    public static boolean hudHidden() {
        //? if >=26.3 {
        /*return Minecraft.getInstance().gui.hud.isHidden();
        *///?} else
        return Minecraft.getInstance().options.hideGui;
    }
}
