package baritone.utils;
import baritone.api.utils.input.Input;
import java.util.EnumSet;
public final class InputOverrideHandler {
    public final EnumSet<Input> down = EnumSet.noneOf(Input.class);
    public boolean isInputForcedDown(Input i) { return down.contains(i); }
    public void setInputForceState(Input i, boolean on) { if (on) down.add(i); else down.remove(i); }
    public void clearAllKeys() { down.clear(); }
    public InputOverrideHandler getBlockBreakHelper() { return this; }
    public void stopBreakingBlock() { down.remove(Input.CLICK_LEFT); }
}
