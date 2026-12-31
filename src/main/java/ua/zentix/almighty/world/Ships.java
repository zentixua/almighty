package ua.zentix.almighty.world;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import ua.zentix.almighty.compat.Compat;

import java.util.ArrayList;
import java.util.List;

/** Physics-mod ships ({@link Ship}): supplied by mod compatibility; unavailable without the mod. Server thread. */
public final class Ships {
    /** The mod's ships in one dimension. */
    public interface Source {
        List<Ship> all(ServerLevel level);
    }

    private static final Source NONE = level -> List.of();
    private static Source source;

    private Ships() {}

    private static Source source() {
        if (source == null) {
            Source s = Compat.ships();
            source = s == null ? NONE : s;
        }
        return source;
    }

    public static boolean available() {
        return source() != NONE;
    }

    public static List<Ship> all(ServerLevel level) {
        return source().all(level);
    }

    /** All ships in all dimensions. */
    public static List<Ship> all(MinecraftServer server) {
        List<Ship> out = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) out.addAll(all(level));
        return out;
    }

    /** Ship by name (Overworld first); null if absent. */
    public static Ship find(MinecraftServer server, String name) {
        for (Ship s : all(server)) if (name.equals(s.name())) return s;
        return null;
    }
}
