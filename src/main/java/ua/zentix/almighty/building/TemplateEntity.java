package ua.zentix.almighty.building;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.audit.Fingerprints;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.platform.Mc;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * An entity a structure template holds, on its way to its place: vanilla's own form ({@code StructureTemplate}'s entities), laid by
 * a build in portions, each recorded as a summoned one so that the build's undo takes it away. Laying one is summoning it:
 * who may, how many and what it may hold is decided on that very command ({@link #summon}).
 *
 * @param data its saved data, {@code id} included, without UUIDs
 * @param pos where it goes, and {@code block}, the block a hanging one belongs to
 */
public record TemplateEntity(CompoundTag data, Vec3 pos, BlockPos block, Rotation turn, Mirror flip) {
    public enum Laid { LAID, STANDS, FAILED }

    /** An entity's data as a template holds it: vanilla's, and nothing of the change that summoned it. Players are in no entity's data. */
    static CompoundTag save(Entity e) {
        CompoundTag tag = Mc.savedData(e).copy();
        tag.putString("id", EntityType.getKey(e.getType()).toString());
        clean(tag);
        return tag;
    }

    /** Without what makes it that one entity: UUIDs, passengers' too, and the journal's tags. */
    static CompoundTag clean(CompoundTag tag) {
        tag.remove("UUID");
        if (tag.get("Tags") instanceof ListTag tags) {
            tags.removeIf(t -> t instanceof StringTag && Mc.text(t) instanceof String s && (s.startsWith(Journal.SUMMON_TAG) || s.equals(Fingerprints.TOUCHED)));
        }
        if (tag.get("Passengers") instanceof ListTag riders) for (Tag t : riders) if (t instanceof CompoundTag rider) clean(rider);
        return tag;
    }

    /** The command that would summon it where it goes. */
    public String summon() {
        return String.format(Locale.ROOT, "summon %s %.3f %.3f %.3f %s", Mc.text(data.get("id")), pos.x, pos.y, pos.z, data);
    }

    /**
     * Lays it down, mirrored and then turned as the blocks are (vanilla turns an entity first, so a frame in a template both
     * mirrored and turned looks another way than its wall). One of its type that stands there already stays, and no
     * second one comes beside it; {@code laid}: what this build laid, which does not count. Server thread.
     */
    Laid lay(ServerLevel level, Set<UUID> laid) {
        Entity e = Mc.loadEntity(data.copy(), level);
        if (e == null) return Laid.FAILED;
        e.setYRot(e.mirror(flip));
        float yaw = e.rotate(turn);
        Mc.snapTo(e, pos, yaw, e.getXRot());
        if (e instanceof LivingEntity living) {
            living.setYHeadRot(yaw);
            living.setYBodyRot(yaw);
        }
        // A painting's middle may lie on the edge of its block.
        if (e instanceof HangingEntity) e.setPos(block.getX(), block.getY(), block.getZ());
        Vec3 at = e.position();
        for (Entity there : level.getEntities((Entity) null, new AABB(at, at).inflate(1), o -> o.isAlive() && o.getType() == e.getType() && !laid.contains(o.getUUID()))) {
            if (there.position().distanceToSqr(at) < 0.25) return Laid.STANDS;
        }
        level.addFreshEntityWithPassengers(e);
        // A mod may refuse a spawn.
        if (e.isRemoved() || level.getEntity(e.getUUID()) != e) return Laid.FAILED;
        laid.add(e.getUUID());
        Journal.Change change = Journal.current();
        if (change != null) {
            String dim = Mc.id(level.dimension()).toString();
            change.summoned(dim, e, false);
            for (Entity rider : e.getIndirectPassengers()) change.summoned(dim, rider, true);
        }
        return Laid.LAID;
    }
}
