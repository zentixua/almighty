package ua.zentix.almighty.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;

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
        return keyDown(InputConstants.KEY_ESCAPE);
    }

    /** Whether this key of the keyboard is held (its number in {@code InputConstants}). */
    public static boolean keyDown(int key) {
        //? if >=26.3 {
        /*return InputConstants.isKeyDown(key);
        *///?} else if >=26.1 {
        /*return InputConstants.isKeyDown(Minecraft.getInstance().getWindow(), key);
        *///?} else
        return InputConstants.isKeyDown(Minecraft.getInstance().getWindow().getWindow(), key);
    }

    /**
     * Whether this mapping takes that key in the world: not one for screens alone, nor vanilla's that act with F3 held. One
     * with Ctrl, Shift or Alt counts only {@code now}, while that is held.
     */
    public static boolean takes(net.minecraft.client.KeyMapping m, InputConstants.Key key, boolean now) {
        //? if >=26.1
        /*if (java.util.Arrays.asList(Minecraft.getInstance().options.debugKeys).contains(m)) return false;*/
        //? if neoforge {
        var context = m.getKeyConflictContext();
        return key.equals(m.getKey()) && context != net.neoforged.neoforge.client.settings.KeyConflictContext.GUI
                && (m.getKeyModifier() == net.neoforged.neoforge.client.settings.KeyModifier.NONE || now && m.getKeyModifier().isActive(context));
        //?} else
        /*return m.saveString().equals(key.getName());*/
    }

    /** The screen open now, or null. */
    public static net.minecraft.client.gui.screens.Screen screen(Minecraft mc) {
        //? if >=26.3 {
        /*return mc.gui.screen();
        *///?} else
        return mc.screen;
    }

    /** A line above the hotbar. */
    public static void overlay(net.minecraft.client.player.LocalPlayer player, Component line) {
        //? if >=26.1 {
        /*player.sendOverlayMessage(line);
        *///?} else
        player.displayClientMessage(line, true);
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

    /** F1: the HUD is hidden. */
    public static boolean hudHidden() {
        //? if >=26.3 {
        /*return Minecraft.getInstance().gui.hud.isHidden();
        *///?} else
        return Minecraft.getInstance().options.hideGui;
    }
}
