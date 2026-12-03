package ua.zentix.almighty.audit;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayDeque;

/**
 * What a GM change's sources do after its call ended (feedback F8): an explosion whose source entity carries the
 * change's tag ({@code almighty.c<change>}: TNT the GM summoned, a mob or a mod projectile it spawned) and the ticks
 * of fire the change lit record their block writes into that change ({@link Journal#extend}), so an undo reverts the
 * crater and the burnt planks like a build; so does an untagged blast inside a strike window the change opened (a
 * mod's delayed strike). While such a blast or fire tick records (or any blast inside a GM call),
 * it drops no items or experience ({@code mixin/ServerLevelMixin}): as GM builds drop nothing, so an undo that puts a
 * chest back full cannot duplicate its contents. Lava a change poured is tracked as its fire is (G54): its flow and
 * the fire its random tick lights record into the change. Server thread; the hooks are {@code mixin/ExplosionMixin},
 * {@code mixin/FireBlockMixin} and {@code mixin/LavaFluidMixin}.
 */
public final class Afterwards {
    private Afterwards() {}

    /** One open bracket: the change recording before it, and whether it switched to another one. */
    private record Frame(Journal.Change previous, boolean entered) {}

    private static final ThreadLocal<ArrayDeque<Frame>> FRAMES = ThreadLocal.withInitial(ArrayDeque::new);

    /** Whether a blast or fire tick is running on this thread (its drops are suppressed while a change records). */
    public static boolean active() {
        return !FRAMES.get().isEmpty();
    }

    /** The change id in an entity's tags, or 0. */
    public static long changeOf(Entity e) {
        if (e == null) return 0;
        for (String t : Mc.tags(e)) {
            if (!t.startsWith("almighty.c")) continue;
            try {
                return Long.parseLong(t.substring("almighty.c".length()));
            } catch (NumberFormatException ignored) {
                // Someone else's tag that only looks like ours.
            }
        }
        return 0;
    }

    /**
     * An explosion starts destroying blocks; {@code source} is its direct source entity (may be null). A tagged source
     * records into its change; an untagged one into the change whose strike window holds its centre ({@link
     * Journal#strikeAt}), if any.
     */
    public static void blast(Entity source, net.minecraft.world.level.Level at, net.minecraft.world.phys.Vec3 center) {
        Journal.Change ext = null;
        if (Journal.current() == null && at instanceof ServerLevel level) {
            GmServer gm = GmServer.of(level.getServer());
            long id = source == null ? 0 : changeOf(source);
            if (gm != null && id == 0) id = gm.journal().strikeAt(Mc.id(level.dimension()).toString(), center.x, center.z);
            if (gm != null && id > 0) ext = gm.journal().extend(id);
        }
        push(ext);
    }

    /** A fire block at {@code pos} ticks: if a GM change lit it, its spreading and burning record into that change. */
    public static void fire(ServerLevel level, BlockPos pos) {
        Journal.Change ext = null;
        if (Journal.current() == null) {
            GmServer gm = GmServer.of(level.getServer());
            if (gm != null && gm.journal().anyLit()) {
                Long id = gm.journal().litAt(level, pos.asLong());
                if (id != null) ext = gm.journal().extend(id);
            }
        }
        push(ext);
    }

    /**
     * A fluid at {@code pos} ticks (its flow, or lava's random tick that lights fire nearby; G54, G67): if a GM change
     * poured it, what it spreads and the fire it lights record into that change, and are known in turn.
     */
    public static void fluid(ServerLevel level, BlockPos pos) {
        fire(level, pos);
    }

    /** The fire or fluid tick at {@code pos} ended: forget the position if it no longer burns or holds a fluid. */
    public static void fireEnded(ServerLevel level, BlockPos pos) {
        end();
        GmServer gm = GmServer.of(level.getServer());
        // The map first, the world only for a known position: lava ticks everywhere (review of #458).
        if (gm != null && gm.journal().anyLit() && gm.journal().litAt(level, pos.asLong()) != null
                && !(level.getBlockState(pos).getBlock() instanceof net.minecraft.world.level.block.BaseFireBlock)
                && level.getFluidState(pos).isEmpty()) {
            gm.journal().out(level, pos.asLong());
        }
    }

    /**
     * G119: an entity a change made (its tag) acts on its own tick: a falling block landing where it lands. What it
     * writes records into that change, as a tagged blast's does.
     */
    public static void tagged(Entity e) {
        Journal.Change ext = null;
        if (Journal.current() == null && e.level() instanceof ServerLevel level) {
            long id = changeOf(e);
            GmServer gm = id > 0 ? GmServer.of(level.getServer()) : null;
            if (gm != null) ext = gm.journal().extend(id);
        }
        push(ext);
    }

    private static void push(Journal.Change ext) {
        FRAMES.get().push(ext == null ? new Frame(null, false) : new Frame(Journal.enter(ext), true));
    }

    /**
     * Tick end: a blast or fire tick that threw past its RETURN hook left its frame; unwind them all, so the change
     * recording before it records again and drops are no longer suppressed (F8 review). A blast or fire tick never
     * spans ticks, so nothing open is cut short.
     */
    public static void unwind() {
        ArrayDeque<Frame> frames = FRAMES.get();
        while (!frames.isEmpty()) end();
    }

    /** The blast (or fire tick) ended: the change recording before it records again. */
    public static void end() {
        Frame f = FRAMES.get().poll();
        if (f != null && f.entered()) Journal.exit(f.previous());
    }
}
