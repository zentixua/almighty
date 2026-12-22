package baritone.api;
import baritone.api.utils.IPlayerContext;
import baritone.behavior.LookBehavior;
import baritone.behavior.PathingBehavior;
import baritone.utils.InputOverrideHandler;
public interface IBaritone {
    IPlayerContext getPlayerContext();
    LookBehavior getLookBehavior();
    PathingBehavior getPathingBehavior();
    InputOverrideHandler getInputOverrideHandler();
}
