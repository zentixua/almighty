package baritone;
import baritone.api.BaritoneAPI;
import baritone.api.IBaritone;
import baritone.api.Settings;
import baritone.api.utils.IPlayerContext;
import baritone.behavior.InventoryBehavior;
import baritone.behavior.LookBehavior;
import baritone.behavior.PathingBehavior;
import baritone.utils.BlockStateInterface;
import baritone.utils.InputOverrideHandler;
import net.minecraft.server.level.ServerPlayer;
import java.util.function.Supplier;
/** One bot's engine: upstream's object of the same name, reduced to what the pathing core asks for. */
public final class Baritone implements IBaritone {
    private final IPlayerContext ctx;
    private final LookBehavior look = new LookBehavior(this);
    private final InputOverrideHandler input = new InputOverrideHandler();
    private final InventoryBehavior inventory = new InventoryBehavior();
    private final PathingBehavior pathing;
    public BlockStateInterface bsi;
    public Baritone(Supplier<ServerPlayer> player) { ctx = new IPlayerContext(player); pathing = new PathingBehavior(this); }
    public static Settings settings() { return BaritoneAPI.getSettings(); }
    @Override public IPlayerContext getPlayerContext() { return ctx; }
    @Override public LookBehavior getLookBehavior() { return look; }
    @Override public PathingBehavior getPathingBehavior() { return pathing; }
    @Override public InputOverrideHandler getInputOverrideHandler() { return input; }
    public InventoryBehavior getInventoryBehavior() { return inventory; }
}
