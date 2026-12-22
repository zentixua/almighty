package ua.zentix.almighty.engine.api;

import ua.zentix.almighty.engine.api.utils.IPlayerContext;
import ua.zentix.almighty.engine.behavior.LookBehavior;
import ua.zentix.almighty.engine.behavior.PathingBehavior;
import ua.zentix.almighty.engine.utils.InputOverrideHandler;

/** Written for Almighty: what the vendored core asks of its owner. */
public interface IBaritone {
    IPlayerContext getPlayerContext();

    LookBehavior getLookBehavior();

    PathingBehavior getPathingBehavior();

    InputOverrideHandler getInputOverrideHandler();
}
