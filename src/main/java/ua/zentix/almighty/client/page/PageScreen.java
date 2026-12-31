package ua.zentix.almighty.client.page;

//? if >=26.1 {
/*import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
*///?} else
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The window of a program: its page, with the pointer and the keys. Esc closes it (the first leaves a text field), and the
 * program hears of it and cannot refuse.
 */
final class PageScreen extends Screen {
    final Sheet page;
    private boolean typing;

    PageScreen(Sheet page) {
        super(Component.literal(page.box.name()));
        this.page = page;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void removed() {
        //? if >=26.1
        /*if (typing) minecraft.onTextInputFocusChange(this, false);*/
        Pages.closed(this);
        super.removed();
    }

    /** From 26.1 the game hands out letters only while it is told that a field wants them. */
    private void typing() {
        //? if >=26.1 {
        /*boolean field = Pages.typing(page);
        if (field != typing) minecraft.onTextInputFocusChange(this, typing = field);
        *///?}
    }

    //? if >=26.1 {
    /*//? if >=26.4 {
    /^@Override
    public void extractRenderState(GuiGraphicsExtractor g) {
        int x = g.mouseX(), y = g.mouseY();
    ^///?} else {
    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int x, int y, float partial) {
    //?}
        typing();
        Pages.window(g, this);
        var item = Pages.itemAt(page, x, y);
        if (!item.isEmpty()) g.setTooltipForNextFrame(font, item, x, y);
    }

    //? if >=26.4 {
    /^@Override
    public void extractBackground(GuiGraphicsExtractor g) {}
    ^///?} else {
    @Override
    public void extractBackground(GuiGraphicsExtractor g, int x, int y, float partial) {}
    //?}

    @Override
    public boolean mouseClicked(MouseButtonEvent e, boolean twice) {
        PageInput.button(e.button(), true);
        return true;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent e) {
        PageInput.button(e.button(), false);
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent e) {
        //? if >=26.3 {
        /^return PageInput.key(e.key(), e.keycode(), true, e.modifiers()) || super.keyPressed(e);
        ^///?} else
        return PageInput.key(e.key(), e.scancode(), true, e.modifiers()) || super.keyPressed(e);
    }

    @Override
    public boolean keyReleased(KeyEvent e) {
        //? if >=26.3 {
        /^PageInput.key(e.key(), e.keycode(), false, e.modifiers());
        ^///?} else
        PageInput.key(e.key(), e.scancode(), false, e.modifiers());
        return true;
    }

    @Override
    public boolean charTyped(CharacterEvent e) {
        return PageInput.typed(e.codepoint());
    }
    *///?} else {
    @Override
    public void render(GuiGraphics g, int x, int y, float partial) {
        Pages.window(g, this);
        var item = Pages.itemAt(page, x, y);
        if (!item.isEmpty()) g.renderTooltip(font, item, x, y);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        PageInput.button(button, true);
        return true;
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        PageInput.button(button, false);
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int modifiers) {
        return PageInput.key(key, scan, true, modifiers) || super.keyPressed(key, scan, modifiers);
    }

    @Override
    public boolean keyReleased(int key, int scan, int modifiers) {
        PageInput.key(key, scan, false, modifiers);
        return true;
    }

    @Override
    public boolean charTyped(char c, int modifiers) {
        return PageInput.typed(c);
    }
    //?}

    @Override
    public boolean mouseScrolled(double x, double y, double across, double down) {
        PageInput.scroll(down);
        return true;
    }
}
