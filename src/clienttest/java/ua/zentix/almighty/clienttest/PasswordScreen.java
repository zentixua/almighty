package ua.zentix.almighty.clienttest;

import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

/** A window as login mods have: a name, a password drawn as stars, and one that is a password by its label alone ({@code password.js}). */
final class PasswordScreen extends Screen {
    PasswordScreen() {
        super(Component.literal("Sign in"));
    }

    @Override
    protected void init() {
        box(20, "Name", "Alex");
        EditBox stars = box(50, "Secret word", "secret88");
        //? if >=26.1
        /*stars.addFormatter((s, at) -> FormattedCharSequence.forward("*".repeat(s.length()), Style.EMPTY));*/
        //? if <26.1
        stars.setFormatter((s, at) -> FormattedCharSequence.forward("*".repeat(s.length()), Style.EMPTY));
        box(80, "Password", "");
    }

    private EditBox box(int y, String label, String value) {
        EditBox box = new EditBox(font, 20, y, 200, 20, Component.literal(label));
        box.setValue(value);
        return addRenderableWidget(box);
    }
}
