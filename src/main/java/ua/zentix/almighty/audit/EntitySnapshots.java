package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Entities a change's commands moved or rewrote (G53, VISION principle 5): {@code tp} and {@code spreadplayers} of
 * mobs, {@code data merge|modify|remove entity}, {@code attribute}, {@code effect}, {@code item replace entity},
 * {@code tag}, {@code rotate}. The hook is where vanilla resolves a command's targets: every entity an entity selector
 * returns ({@code mixin/EntitySelectorMixin}) and a command's own source entity ({@code getEntityOrException},
 * {@code mixin/CommandSourceStackMixin}). Inside GM work each loaded non-player entity a command targets is kept once
 * per change before the command runs: its place, rotation and full data (record type 15); at the change's end what it
 * holds then (type 16), only when something differs. An undo puts it back only while it still is what the change
 * left (same dimension, within {@link #MOVED_SINCE} blocks of that place, same data but what ticks by itself): moved
 * only, it is teleported back with vanilla's {@code tp}; rewritten, it is replaced by its saved self through vanilla's
 * {@code summon} under its own UUID (loading data into a live entity merges: a name, tag, effect or modifier added
 * since would stay), riders and vehicle put back. Anything else is {@code kept}. Players are the player snapshot's
 * ({@link PlayerSnapshot}); entities the change summoned are discarded by their tag instead.
 *
 * <p>Bounds: {@link #MAX_PER_CHANGE} entities and {@link #MAX_BYTES} of their data per change; beyond, the change's
 * undo is partial ({@code unrecorded}). Cost: one save of each targeted entity at its first touch and one at the
 * change's end (a villager about 20-60 µs each). A command whose path the effect tables call a read or chat
 * ({@code data get}, {@code execute if entity … run say}) takes no snapshot ({@code mixin/PerformCommandMixin}), nor do
 * the mod's own parses of a command ({@link #quiet}). Not recorded: a script's own Java edits of an entity (no command).
 */
public final class EntitySnapshots {
    private EntitySnapshots() {}

    /** Entities one change keeps at most. */
    public static final int MAX_PER_CHANGE = 256;
    /** Bytes of entity data one change keeps at most. */
    static final long MAX_BYTES = 4L << 20;
    /** An entity farther than this (blocks) from where its change left it moved since: its undo keeps it. */
    static final double MOVED_SINCE = 16;

    /** Data keys that change by themselves as an entity lives (motion, timers, memories): not part of its fingerprint. */
    private static final Set<String> TICKING = Set.of("Pos", "Motion", "Rotation", "FallDistance", "fall_distance", "Fire", "Air",
            "OnGround", "PortalCooldown", "HurtTime", "HurtByTimestamp", "DeathTime", "Brain", "Age", "PickupDelay", "Gossips",
            "LastRestock", "RestocksToday", "LastGossipDecay", "AngerTime", "AngryAt", "TicksFrozen", "DespawnDelay",
            "TicksSincePollination", "CannotEnterHiveTicks", "InLove", "UUID", "Passengers");

    /** What one change keeps of an entity before its first touch: where and the fingerprint of its data. */
    record Snap(String dim, double x, double y, double z, float yaw, float pitch, int print) {}

    /**
     * An entity a change moved or rewrote, read back: where it was and its data before, and where it was and the
     * fingerprint of its data when the change ended.
     */
    public record Moved(String dim, UUID uuid, double x, double y, double z, float yaw, float pitch, CompoundTag before,
                        String afterDim, double ax, double ay, double az, int afterPrint) {}

    /** An entity by UUID in any loaded dimension (set by the server). */
    static volatile Function<UUID, Entity> finder;

    public static void finder(Function<UUID, Entity> find) {
        finder = find;
    }

    /** Whether a parsed command may change the entities it targets (set by the server from the effect tables). */
    private static volatile Predicate<ParseResults<CommandSourceStack>> touches;

    public static void touches(Predicate<ParseResults<CommandSourceStack>> p) {
        touches = p;
    }

    /** Per thread: whether the command running now may change its targets (innermost first); empty: yes. */
    private static final ThreadLocal<ArrayDeque<Boolean>> TOUCHING = ThreadLocal.withInitial(ArrayDeque::new);

    static boolean touching() {
        // Only inside a command's bracket (performCommand, a GM function run): a selector resolved elsewhere (a GM
        // datapack's tick function, a script's own Java) is no command of the change, and its state after could not be
        // read at its end (review of #458).
        Boolean top = TOUCHING.get().peek();
        return top != null && top;
    }

    /** A command starts ({@code Commands.performCommand}): only inside GM work is its path read. */
    public static void command(ParseResults<CommandSourceStack> parsed) {
        boolean t = true;
        Predicate<ParseResults<CommandSourceStack>> p = touches;
        if (p != null && Journal.recording() && Journal.current() != null) {
            try {
                t = p.test(parsed);
            } catch (RuntimeException e) {
                t = true;
            }
        }
        TOUCHING.get().push(t);
    }

    /** The command ended: once the outermost bracket closes, what it touched is read as it stands now. */
    public static void commandEnded() {
        ArrayDeque<Boolean> stack = TOUCHING.get();
        stack.poll();
        if (stack.isEmpty()) Journal.entitiesTouchedEnded();
    }

    /** Run a GM function as one command bracket: its lines' targets are kept, and read after when it ends. */
    public static <T, E extends Exception> T bracket(ua.zentix.almighty.bridge.Dispatch.ThrowingSupplier<T, E> work) throws E {
        TOUCHING.get().push(true);
        try {
            return work.get();
        } finally {
            commandEnded();
        }
    }

    /** Run the mod's own reading of a command (its parse walk, a count of targets): what it resolves is not touched. */
    public static <T, E extends Exception> T quiet(ua.zentix.almighty.bridge.Dispatch.ThrowingSupplier<T, E> work) throws E {
        ArrayDeque<Boolean> stack = TOUCHING.get();
        stack.push(false);
        try {
            return work.get();
        } finally {
            stack.poll();
        }
    }

    /** GM work ended on this thread: nothing left over (a command that threw past its end hook). */
    static void clear() {
        TOUCHING.remove();
    }

    /** An entity's data as kept: with its id, without its riders (they are entities of their own). */
    static CompoundTag data(Entity e) {
        CompoundTag tag = Mc.saveEntity(e);
        tag.remove("Passengers");
        return tag;
    }

    /** A fingerprint of an entity's data without what changes by itself; effects by kind and level, not time left. */
    static int print(CompoundTag data) {
        CompoundTag t = data.copy();
        for (String k : TICKING) t.remove(k);
        for (String k : List.of("active_effects", "ActiveEffects")) {
            if (!(t.get(k) instanceof ListTag list)) continue;
            ListTag kinds = new ListTag();
            for (Tag x : list) {
                if (!(x instanceof CompoundTag eff)) continue;
                CompoundTag one = new CompoundTag();
                if (eff.get("id") != null) one.put("id", eff.get("id").copy());
                if (eff.get("amplifier") != null) one.put("amplifier", eff.get("amplifier").copy());
                kinds.add(one);
            }
            t.put(k, kinds);
        }
        return t.hashCode();
    }

    /** Killed and not yet removed: a death's own record brings it back (E3.4), never this one. */
    /** The after-print of a target the command removed without its dying (G89): undo summons it again. */
    public static final int REMOVED = Integer.MIN_VALUE;

    static boolean dying(Entity e) {
        return e instanceof net.minecraft.world.entity.LivingEntity l && l.isDeadOrDying();
    }

    static String dim(Entity e) {
        return Mc.id(e.level().dimension()).toString();
    }

    /**
     * Undo (server thread, inside the undo's own change): newest first, each entity back while it still is what the
     * change left. Returns {@code restored}, {@code kept} (changed or moved since), {@code missing} (gone or not loaded)
     * and {@code failed}.
     */
    public static JsonObject restore(MinecraftServer server, List<Moved> moved) {
        return restore(server, moved, 0, null);
    }

    /** As above for change {@code change} of {@code journal} (G89: a removed target comes back once, never after its own summon was undone). */
    public static JsonObject restore(MinecraftServer server, List<Moved> moved, long change, Journal journal) {
        java.util.Set<String> back = journal == null ? java.util.Set.of() : journal.summonedBack(change);
        int restored = 0, kept = 0, missing = 0, failed = 0;
        for (int i = moved.size() - 1; i >= 0; i--) {
            Moved m = moved.get(i);
            Entity e = find(server, m.uuid());
            ServerLevel to = PlayerSnapshot.level(server, m.dim());
            if (m.afterPrint() == REMOVED) {
                // G89: removed by the change (an item frame, an armour stand, a minecart): back under its own UUID while
                // nothing with that UUID stands again and its place is loaded.
                net.minecraft.core.BlockPos at = net.minecraft.core.BlockPos.containing(m.x(), m.y(), m.z());
                if (back.contains(m.uuid().toString())) {
                    kept++;   // brought back by an earlier revert: never twice
                } else if (to == null || !to.areEntitiesLoaded(Mc.chunkKey(at.getX() >> 4, at.getZ() >> 4))) {
                    missing++;
                } else if (e != null && !e.isRemoved() || summonedByUndone(m.before(), journal)) {
                    kept++;
                } else if (summonBack(server, m.before(), to, new Vec3(m.x(), m.y(), m.z()))) {
                    restored++;
                    if (journal != null) journal.markSummonedBack(change, m.uuid());
                } else {
                    failed++;
                }
                continue;
            }
            if (e == null || e.isRemoved() || dying(e) || to == null) {
                missing++;
                continue;
            }
            CompoundTag now = data(e);
            if (!dim(e).equals(m.afterDim()) || e.distanceToSqr(m.ax(), m.ay(), m.az()) > MOVED_SINCE * MOVED_SINCE || print(now) != m.afterPrint()) {
                kept++;
                continue;
            }
            Vec3 at = new Vec3(m.x(), m.y(), m.z());
            if (print(m.before()) == m.afterPrint()) {
                // Only moved or turned: vanilla's tp puts it back (recorded into this undo's change, so it can be redone).
                // As the entity itself (@s), never by UUID: the deny list reads a UUID's digits as coordinates.
                String tp = String.format(java.util.Locale.ROOT, "execute in %s run tp @s %.6f %.6f %.6f %.4f %.4f", m.dim(), m.x(), m.y(), m.z(),
                        m.yaw(), m.pitch());
                if (ok(CommandRunner.run(server, (ServerLevel) e.level(), e.position(), e, List.of(tp), true))) restored++;
                else failed++;
                continue;
            }
            if (replace(server, e, m.before(), to, at, now)) restored++;
            else failed++;
        }
        JsonObject out = new JsonObject();
        out.addProperty("restored", restored);
        if (kept > 0) out.addProperty("kept", kept);
        if (missing > 0) out.addProperty("missing", missing);
        if (failed > 0) out.addProperty("failed", failed);
        return out;
    }

    /**
     * Replace {@code e} by its saved self under the same UUID: kept in this undo's change first (a redo puts back what
     * stands now), then discarded and summoned again from {@code saved} at {@code at}, outside any change (it is no
     * new entity), its riders and vehicle put back. A summon that fails brings back what stood ({@code now}).
     */
    private static boolean replace(MinecraftServer server, Entity e, CompoundTag saved, ServerLevel to, Vec3 at, CompoundTag now) {
        String type = Mc.string(saved, "id");
        var known = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getOptional(net.minecraft.resources.ResourceLocation.tryParse(type));
        if (known.isEmpty() || !known.get().canSummon()) return false;
        Journal.snapshot(e);
        Entity vehicle = e.getVehicle();
        List<Entity> riders = List.copyOf(e.getPassengers());
        ServerLevel here = (ServerLevel) e.level();
        Vec3 was = e.position();
        boolean ok = Journal.with(null, () -> {
            e.discard();
            if (ok(CommandRunner.runAs(server, to, at, List.of(summon(saved, at)), CommandRunner.As.GM))) return true;
            CommandRunner.runAs(server, here, was, List.of(summon(now, was)), CommandRunner.As.GM);
            return false;
        });
        Entity fresh = find(server, e.getUUID());
        if (fresh != null) {
            for (Entity r : riders) if (!r.isRemoved()) Mc.ride(r, fresh);
            if (vehicle != null && !vehicle.isRemoved()) Mc.ride(fresh, vehicle);
        }
        return ok;
    }

    /** Whether the target carries the summon tag of a change already undone (its summon is taken back: it stays gone). */
    private static boolean summonedByUndone(CompoundTag saved, Journal journal) {
        if (journal == null || !(saved.get("Tags") instanceof net.minecraft.nbt.ListTag tags)) return false;
        for (net.minecraft.nbt.Tag t : tags) {
            String s = Mc.text(t);
            if (s == null || !s.startsWith("almighty.c")) continue;
            try {
                if (journal.undone(Long.parseLong(s.substring("almighty.c".length())))) return true;
            } catch (NumberFormatException ignored) {
                // another tag of the same shape
            }
        }
        return false;
    }

    /** A removed target summoned again from its kept data, outside any change (it is no new entity). */
    private static boolean summonBack(MinecraftServer server, CompoundTag saved, ServerLevel to, Vec3 at) {
        String type = Mc.string(saved, "id");
        var known = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getOptional(net.minecraft.resources.ResourceLocation.tryParse(type));
        if (known.isEmpty() || !known.get().canSummon()) return false;
        return Journal.with(null, () -> ok(CommandRunner.runAs(server, to, at, List.of(summon(saved, at)), CommandRunner.As.GM)));
    }

    private static String summon(CompoundTag saved, Vec3 at) {
        CompoundTag tag = saved.copy();
        String type = Mc.string(tag, "id");
        tag.remove("id");
        tag.remove("Pos");
        tag.remove("Passengers");
        return String.format(java.util.Locale.ROOT, "summon %s %.6f %.6f %.6f %s", type, at.x, at.y, at.z, tag);
    }

    private static boolean ok(com.google.gson.JsonArray r) {
        return r.size() > 0 && r.get(0) instanceof JsonObject o && o.get("ok").getAsBoolean();
    }

    static Entity find(MinecraftServer server, UUID uuid) {
        for (ServerLevel l : server.getAllLevels()) {
            Entity e = l.getEntity(uuid);
            if (e != null) return e;
        }
        return null;
    }
}
