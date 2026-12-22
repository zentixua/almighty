package baritone.behavior;
import baritone.Baritone;
import baritone.api.utils.Rotation;
public final class LookBehavior {
    public Rotation target;
    public LookBehavior(Baritone b) {}
    public void updateTarget(Rotation r, boolean force) { target = r; }
    public LookBehavior getAimProcessor() { return this; }
    public Rotation peekRotation(Rotation r) { return r; }
}
