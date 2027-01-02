package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.engine.behavior.Lookout;
import ua.zentix.almighty.engine.pathing.calc.AirSearch;
import ua.zentix.almighty.engine.utils.BlockStateInterface;
import ua.zentix.almighty.engine.utils.Sight;
import ua.zentix.almighty.platform.Mc;

import java.util.List;
import java.util.Set;

/**
 * To the nearest place from which a point can be clicked, on foot or in flight, for {@code walk_to} with {@code reach} and for
 * {@code cell}. From afar it first comes near the point; then the search itself asks each place it looks at ({@link Sight}), so the way
 * and the place are found as one: a place nobody gets to is never chosen. Server thread.
 */
final class Approach {
    /** Further off than this it comes near first: the copy a search reads is this wide at least. */
    private static final double NEAR = 24;
    /** What the game reads round a cell when it is asked about a click there, blocks: two for a signal, and scaffolding looks seven along. */
    private static final int READ = 8;
    /** So near, blocks: every place that could do is within it. */
    private static final double CLOSE = 8;
    /** How near to the place found it comes to rest, on foot and in flight. */
    private static final double AFOOT = 0.2, ALOFT = 0.3;

    private final Vec3 point;
    private final boolean sprint;
    /** Ticks it may take from here. */
    private final int most;
    private Steps.Walking way;
    private boolean wide;
    private Lookout<AirSearch.Way> lookout;

    Approach(Vec3 point, boolean sprint, int most) {
        this.point = point;
        this.sprint = sprint;
        this.most = Math.max(1, most);
    }

    /** What the bot could click from where it is sent: it stands as it will when it clicks. */
    static Sight sight(ServerPlayer p, List<Sight.Spot> spots, boolean sneaking, BlockPos out) {
        // In flight the sneak key lowers nobody.
        Pose pose = sneaking && !FlyTo.flying(p) ? Pose.CROUCHING : Pose.STANDING;
        var size = p.getDimensions(Pose.STANDING);
        return new Sight(spots, p.getEyeHeight(pose), p.blockInteractionRange(), size.width() / 2, size.height(), out, Set.of());
    }

    /** Whether the blocks round the point can be asked about now: near enough to go on, and ready. */
    static boolean near(ServerPlayer p, BlockPos at) {
        if (p.position().distanceTo(Vec3.atCenterOf(at)) > NEAR) return false;
        var chunks = Mc.level(p).getChunkSource();
        for (int cx = at.getX() - READ >> 4; cx <= at.getX() + READ >> 4; cx++) for (int cz = at.getZ() - READ >> 4; cz <= at.getZ() + READ >> 4; cz++) if (chunks.getChunkNow(cx, cz) == null) return false;
        return true;
    }

    /**
     * One tick: null on the way, an empty text once it is there, else why it gets no further.
     *
     * @param sight null: only near the point, whose blocks are not known yet
     */
    String tick(Bot bot, ServerPlayer p, Sight sight) {
        if (way == null) {
            if (p.isPassenger() && !Vehicles.walks(p)) return "the bot rides: bring it within reach, or get out first";
            if (sight == null) {
                way = new WalkTo(new WalkTo.Order(point, null, false, sprint, CLOSE, most));
            } else if (FlyTo.flying(p)) {
                String why = seek(bot, p, sight);
                if (why != null || way == null) return why;
            } else {
                way = new Walk(new WalkTo.Order(point, null, false, sprint, AFOOT, most), bot, sight);
            }
        }
        JsonObject out = new JsonObject();
        if (!way.tick(bot, p, out)) return null;
        way = null;
        if (out.get("reached").getAsBoolean()) return "";
        String why = out.get("reason").getAsString();
        return sight != null && why.startsWith("no way found") ? NOWHERE + why.substring("no way found".length()) : why;
    }

    private String seek(Bot bot, ServerPlayer p, Sight sight) {
        FlyTo.brake(bot, p);
        if (!Controls.ready(p)) return null;
        if (lookout == null) lookout = new Lookout<>();
        if (!lookout.searching()) {
            BlockStateInterface.Copy copy = lookout.copy((ServerLevel) p.level(), p.getBlockX() >> 4, p.getBlockZ() >> 4, wide ? BlockStateInterface.RADIUS : 2, 0);
            if (copy != null) {
                AirSearch search = Airway.towards(p, copy, point, sight);
                lookout.search(search::find, search::cancel);
            }
            return null;
        }
        if (!lookout.done()) return null;
        AirSearch.Way found = lookout.take();
        if (found == null) return "the search for a way failed";
        if (!found.whole() && !found.none() && !wide) {
            wide = true;
            return null;
        }
        if (!found.whole()) return NOWHERE + Airway.body(p);
        if (found.corners().isEmpty()) return "";
        way = new FlyTo(new WalkTo.Order(found.corners().getLast().at(), null, false, sprint, ALOFT, most), found);
        return null;
    }

    static final String NOWHERE = "no way found to a place from which it can be reached and seen";

    void cancel(Bot bot, ServerPlayer p) {
        if (way != null) way.cancel(bot, p);
        else bot.controls.steer(p, Set.of());
        if (lookout != null) lookout.forget();
        way = null;
    }
}
