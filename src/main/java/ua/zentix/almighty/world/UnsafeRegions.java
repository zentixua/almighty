package ua.zentix.almighty.world;

import java.util.List;

/**
 * Regions a compatibility module declares unsafe to load or build in (E2.9: the core knows no mod's coordinates). A
 * region is every place whose x or z is at least {@code from} from the origin (a mod's far storage band, such as Sable's
 * ship plots), with what to say for each kind of call refused there. The deny list ({@code policy/DenyList}) checks
 * the parsed coordinates of far commands, builds, area preparation and bot spawns against them; with no such mod installed there
 * is no region and nothing is refused for its coordinates. Set once at server start ({@code Compat.unsafeRegions}).
 */
public final class UnsafeRegions {
    /** One band: {@code |x| or |z| ≥ from}; the reasons for a build or area, a bot, a command. */
    public record Region(String name, double from, String build, String bot, String command) {}

    private static volatile List<Region> regions = List.of();

    private UnsafeRegions() {}

    /** The regions of the installed mods (replacing any before). */
    public static void set(List<Region> declared) {
        regions = List.copyOf(declared);
    }

    /** The regions declared now. */
    public static List<Region> declared() {
        return regions;
    }

    /** The region a coordinate lies in, or null. */
    public static Region at(double coordinate) {
        double a = Math.abs(coordinate);
        for (Region r : regions) if (a >= r.from()) return r;
        return null;
    }
}
