package ua.zentix.almighty.audit;

import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.player.Player;
import org.slf4j.Logger;
import ua.zentix.almighty.bot.BotPlayer;
import ua.zentix.almighty.platform.Mc;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * What an undo gives back to whoever is no player: a mob, a pet, an armour stand a command changed is read before and after it by the
 * same fields as a player ({@link PlayerState}), and what differs is kept as one delta each. Undo puts a value back only while it is
 * what the change left.
 *
 * <p>Never one that died: one rule says who lives ({@link Entity#isAlive}: not one in its last moments either), when a change is recorded and
 * when it is undone, and nothing makes the dead anew. Never one that somebody has since ({@link #people}): tamed, taken on a lead, mounted
 * or named after the change, it stays as they have it, whole; a name tells not who gave it, so one the game master gave in a later change
 * counts as well, until that is undone. One that is not found may live in a chunk that is not loaded: it is missed, said to be, and looked for
 * again by another undo.
 *
 * <p>Not kept: what it holds or wears, whom it rides, and all else in its data that no field reads.
 */
public final class CreatureState {
    private static final Logger LOG = LogUtils.getLogger();
    private CreatureState() {}

    /** What one call changed of one creature; {@code people}: whose it was right after; {@code at}: where the change left it. */
    public record Delta(UUID id, String kind, Set<String> people, JournalFiles.At at, List<PlayerState.Part<?>> state) {
        static final Codec<Delta> CODEC = RecordCodecBuilder.create(i -> i.group(
                UUIDUtil.STRING_CODEC.fieldOf("creature").forGetter(Delta::id),
                Codec.STRING.fieldOf("kind").forGetter(Delta::kind),
                Codec.STRING.listOf().<Set<String>>xmap(TreeSet::new, List::copyOf).fieldOf("people").forGetter(Delta::people),
                Codec.STRING.fieldOf("dimension").forGetter(d -> d.at.dim()),
                Codec.LONG.fieldOf("pos").forGetter(d -> d.at.pos()),
                PlayerState.Part.CODEC.listOf().fieldOf("state").forGetter(Delta::state)).apply(i, (id, kind, people, dim, pos, state) ->
                new Delta(id, kind, people, new JournalFiles.At(dim, pos), state)));

        /** Where it was before the change. */
        JournalFiles.At from() {
            return !state.isEmpty() && state.getFirst().before().orElse(null) instanceof PlayerState.Place p
                    ? new JournalFiles.At(p.dimension(), net.minecraft.core.BlockPos.containing(p.x(), p.y(), p.z()).asLong()) : at;
        }
    }

    /** A creature as it is now. */
    record Live(Entity body, Map<PlayerState.Field<?>, Map<String, Object>> state) {}

    /** Whether {@code e} is one of these: no player, no bot (which is one). */
    static boolean of(Entity e) {
        return !(e instanceof Player);
    }

    /** By whom {@code e} is had: its owner, whoever holds its lead or rides it, and the name somebody gave it. */
    static Set<String> people(Entity e) {
        Set<String> out = new TreeSet<>();
        if (e instanceof OwnableEntity o && Mc.ownerId(o) instanceof UUID owner) out.add("owner " + owner);
        if (e instanceof Leashable l && l.getLeashHolder() instanceof Player p) out.add("lead " + p.getUUID());
        for (Entity rider : e.getPassengers()) if (rider instanceof ServerPlayer p && !(p instanceof BotPlayer)) out.add("rider " + p.getUUID());
        if (e.getCustomName() != null) out.add("name " + e.getCustomName().getString());
        return out;
    }

    static List<Live> capture(Collection<? extends Entity> bodies) {
        List<Live> out = new ArrayList<>();
        for (Entity e : bodies) if (of(e) && e.isAlive()) out.add(new Live(e, PlayerState.read(e)));
        return out;
    }

    /** What changed on each since {@link #capture}, into {@code change}; whoever died of it is left out: nothing brings them back. */
    static void record(MinecraftServer server, Journal.Change change, List<Live> before) {
        if (change == null) return;
        for (Live was : before) {
            // A body that went to another dimension is a new one with the same id.
            Entity now = was.body.isRemoved() ? find(server, was.body.getUUID()) : was.body;
            if (now == null || !now.isAlive()) continue;
            List<PlayerState.Part<?>> state = PlayerState.diff(now, was.state, PlayerState.read(now));
            if (!state.isEmpty()) change.creature(server, new Delta(now.getUUID(), EntityType.getKey(now.getType()).toString(), people(now),
                    new JournalFiles.At(Mc.id(now.level().dimension()).toString(), now.blockPosition().asLong()), state));
        }
    }

    /** Run {@code work}, which changes {@code bodies}, and record what it changed into {@code change} (a redo gives it back). */
    static <T> T around(MinecraftServer server, Journal.Change change, Collection<? extends Entity> bodies, Supplier<T> work) {
        List<Live> before = change == null ? List.of() : capture(bodies);
        T out = work.get();
        record(server, change, before);
        return out;
    }

    /** Its body, dying or not; null: dead and gone, or in a chunk that is not loaded. */
    static Entity find(MinecraftServer server, UUID id) {
        for (ServerLevel level : server.getAllLevels()) if (level.getEntity(id) instanceof Entity e && !e.isRemoved()) return e;
        return null;
    }

    /** How records are written and read: one for all of a change, since making one costs as much as a creature. */
    static RegistryOps<Tag> ops(MinecraftServer server) {
        return server.registryAccess().createSerializationContext(NbtOps.INSTANCE);
    }

    /** Whom an encoded record is of. */
    static String id(CompoundTag encoded) {
        return Mc.string(encoded, "creature");
    }

    static CompoundTag encoded(RegistryOps<Tag> ops, Delta d) {
        return (CompoundTag) Delta.CODEC.encodeStart(ops, d).getOrThrow();
    }

    /** What a change did to creatures, one delta for each that is not as it was, in the order it came to them; {@code unread}: records that cannot be read, or not whole (a mod is gone);
     * {@code partly}: of whom something could be: that goes back, and the rest may by another undo. */
    record Read(List<Delta> deltas, int unread, Set<UUID> partly) {}

    static Read read(MinecraftServer server, List<CompoundTag> tags) {
        Map<UUID, List<Delta>> by = new LinkedHashMap<>();
        RegistryOps<Tag> ops = ops(server);
        int unread = 0;
        Set<UUID> partly = new java.util.HashSet<>();
        for (CompoundTag t : tags) {
            var parsed = Delta.CODEC.parse(ops, t);
            var d = parsed.resultOrPartial(e -> LOG.warn("Almighty journal: what a change did to a creature cannot be read: {}", e));
            if (parsed.error().isPresent()) {
                unread++;
                d.ifPresent(x -> partly.add(x.id));
            }
            d.ifPresent(x -> by.computeIfAbsent(x.id, k -> new ArrayList<>()).add(x));
        }
        return new Read(by.values().stream().map(CreatureState::merge).filter(d -> !d.state.isEmpty()).toList(), unread, partly);
    }

    /** Several writes of one change to one creature as one. */
    static Delta merge(List<Delta> ds) {
        Delta last = ds.getLast();
        return ds.size() == 1 ? last : new Delta(last.id, last.kind, last.people, last.at, PlayerState.merge(ds.stream().<PlayerState.Part<?>>flatMap(d -> d.state.stream()).toList()));
    }

    /** What one undo did for creatures. */
    static final class Outcome {
        int restored, kept, dead, lost, theirs;

        JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("restored", restored);
            // Values changed since; creatures somebody has since; those dying as it came; those not found, dead or in a chunk that is not loaded.
            if (kept > 0) o.addProperty("conflicts", kept);
            if (theirs > 0) o.addProperty("kept", theirs);
            if (dead > 0) o.addProperty("dead", dead);
            if (lost > 0) o.addProperty("not_found", lost);
            return o;
        }
    }

    /** Puts back on {@code e} what is {@code d}'s, counted in {@code out}; false: it goes somewhere that is not ready, and nothing was done. */
    static boolean restore(Entity e, Delta d, boolean blocksDone, Outcome out) {
        if (!d.people.containsAll(people(e))) {
            out.theirs++;
            return true;
        }
        var done = PlayerState.restore(e, d.state, blocksDone, p -> false);
        if (done.isEmpty()) return false;
        for (var how : done.get().values()) if (how == PlayerState.Back.DONE) out.restored++;
        else out.kept++;
        return true;
    }
}
