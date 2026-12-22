package ua.zentix.almighty.engine.utils;

import ua.zentix.almighty.engine.api.utils.input.Input;

import java.util.EnumSet;
import java.util.Set;

/** Written for Almighty: the keys the engine wants held this tick; {@code bot/Walk} holds them on the bot's own controls. */
public final class InputOverrideHandler {
    private final EnumSet<Input> down = EnumSet.noneOf(Input.class);

    public Set<Input> down() {
        return down;
    }

    public boolean isInputForcedDown(Input input) {
        return down.contains(input);
    }

    public void setInputForceState(Input input, boolean forced) {
        if (forced) down.add(input);
        else down.remove(input);
    }

    public void clearAllKeys() {
        down.clear();
    }

    public InputOverrideHandler getBlockBreakHelper() {
        return this;
    }

    public void stopBreakingBlock() {
        down.remove(Input.CLICK_LEFT);
    }
}
