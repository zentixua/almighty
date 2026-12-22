package ua.zentix.almighty.engine.behavior;

import ua.zentix.almighty.engine.api.utils.Rotation;

/** Written for Almighty: where the engine wants the bot to look this tick; the aim is exact, as the bot's own is. */
public final class LookBehavior {
    /** Null: as it looks now. */
    public Rotation target;

    public void updateTarget(Rotation rotation, boolean force) {
        target = rotation;
    }

    public LookBehavior getAimProcessor() {
        return this;
    }

    public Rotation peekRotation(Rotation rotation) {
        return rotation;
    }
}
