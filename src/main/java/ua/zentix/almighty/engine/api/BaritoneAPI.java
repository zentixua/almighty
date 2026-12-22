package ua.zentix.almighty.engine.api;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;

import java.util.List;

/** Written for Almighty: the engine's settings, the same for every bot. */
public final class BaritoneAPI {
    private static final Settings SETTINGS = new Settings();

    static {
        // A bot walks as a polite player: it never breaks or places to get through. Doors and gates it opens by hand.
        SETTINGS.allowBreak.value = false;
        SETTINGS.allowPlace.value = false;
        SETTINGS.allowWaterBucketFall.value = false;
        SETTINGS.autoTool.value = false;
        SETTINGS.avoidance.value = false;
        // Portals are ways to somewhere else (END_PORTAL is refused by the core itself).
        SETTINGS.blocksToAvoid.value = List.of(Blocks.TRIPWIRE, Blocks.NETHER_PORTAL, Blocks.END_GATEWAY);
    }

    private BaritoneAPI() {}

    /** Asked only by deprecated overloads of {@code RotationUtils} that nothing in the core calls. */
    public interface Provider {
        IBaritone getBaritoneForPlayer(Player player);

        IBaritone getPrimaryBaritone();
    }

    public static Provider getProvider() {
        throw new UnsupportedOperationException("a server has no primary player");
    }

    public static Settings getSettings() {
        return SETTINGS;
    }
}
