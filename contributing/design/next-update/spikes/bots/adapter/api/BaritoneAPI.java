package baritone.api;
public final class BaritoneAPI {
    private static final Settings SETTINGS = new Settings();
    static {
        // Walks only: never breaks or places, no parkour. Doors and gates are opened with the bot's own use click.
        SETTINGS.allowBreak.value = false;
        SETTINGS.allowPlace.value = false;
        SETTINGS.allowWaterBucketFall.value = false;
        SETTINGS.autoTool.value = false;
        SETTINGS.avoidance.value = false;
    }
    /** Left only for deprecated overloads of RotationUtils that nothing in the core calls. */
    public interface Provider { IBaritone getBaritoneForPlayer(net.minecraft.world.entity.player.Player p); IBaritone getPrimaryBaritone(); }
    public static Provider getProvider() { throw new UnsupportedOperationException("no primary player on a server"); }
    public static Settings getSettings() { return SETTINGS; }
}
