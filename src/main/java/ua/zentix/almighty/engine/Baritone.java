package ua.zentix.almighty.engine;

import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.engine.api.BaritoneAPI;
import ua.zentix.almighty.engine.api.IBaritone;
import ua.zentix.almighty.engine.api.Settings;
import ua.zentix.almighty.engine.api.utils.IPlayerContext;
import ua.zentix.almighty.engine.behavior.InventoryBehavior;
import ua.zentix.almighty.engine.behavior.LookBehavior;
import ua.zentix.almighty.engine.behavior.PathingBehavior;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.engine.utils.InputOverrideHandler;

import java.util.function.Supplier;

/**
 * One bot's walking engine (written for Almighty): upstream's object of the same name, reduced to what the vendored
 * pathing core asks for. It moves nothing itself: each tick it answers where to look and which keys to hold, and
 * {@code bot/Walk} passes that to the bot's own controls.
 */
public final class Baritone implements IBaritone {
    private final IPlayerContext ctx;
    private final LookBehavior look = new LookBehavior();
    private final InputOverrideHandler input = new InputOverrideHandler();
    private final InventoryBehavior inventory = new InventoryBehavior();
    private final PathingBehavior pathing;
    /** The live world as this tick sees it, for the path being walked. */
    public BlockStateInterface bsi;

    /** @param player the bot's current entity (a new one after a respawn) */
    public Baritone(Supplier<ServerPlayer> player) {
        ctx = new IPlayerContext(player);
        pathing = new PathingBehavior(this);
    }

    public static Settings settings() {
        return BaritoneAPI.getSettings();
    }

    @Override
    public IPlayerContext getPlayerContext() {
        return ctx;
    }

    @Override
    public LookBehavior getLookBehavior() {
        return look;
    }

    @Override
    public PathingBehavior getPathingBehavior() {
        return pathing;
    }

    @Override
    public InputOverrideHandler getInputOverrideHandler() {
        return input;
    }

    public InventoryBehavior getInventoryBehavior() {
        return inventory;
    }
}
