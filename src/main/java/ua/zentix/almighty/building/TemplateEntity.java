package ua.zentix.almighty.building;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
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

    /**
     * Whether a template keeps it: not a player, nor what only passes through a place (an item on the ground, experience, an arrow,
     * lit TNT, a falling block), which would come back twice.
     */
    static boolean stays(Entity e) {
        return !(e instanceof Player || e instanceof ItemEntity || e instanceof ExperienceOrb || e instanceof Projectile || e instanceof PrimedTnt || e instanceof FallingBlockEntity);
    }

    /** Without what makes it that one entity: UUIDs, passengers' too, the journal's tags, and a lead, whose post stands where it stood. */
    static CompoundTag clean(CompoundTag tag) {
        for (String own : new String[] {"UUID", "leash", "Leash"}) tag.remove(own);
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
        Entity e = Mc.loadEntity(data.copy(), level, pos);
        if (e == null) return Laid.FAILED;
        e.setYRot(e.mirror(flip));
        float yaw = e.rotate(turn);
        Mc.snapTo(e, pos, yaw, e.getXRot());
        if (e instanceof LivingEntity living) {
            living.setYHeadRot(yaw);
            living.setYBodyRot(yaw);
        }
        if (e instanceof HangingEntity) {
            e.setPos(block.getX(), block.getY(), block.getZ());
            // A painting of even width hangs to one side of its block, and mirrored to the other: a block along brings it to its place.
            Vec3 off = pos.subtract(e.position());
            BlockPos along = new BlockPos((int) Math.round(off.x), (int) Math.round(off.y), (int) Math.round(off.z));
            if (!along.equals(BlockPos.ZERO)) e.setPos(block.getX() + along.getX(), block.getY() + along.getY(), block.getZ() + along.getZ());
        }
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
            // The undo loads the chunks of the blocks it puts back: the block an entity stands in is one, as it is, or the next
            // above without data (a stand on a chest).
            BlockPos in = e.blockPosition();
            net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunkNow(in.getX() >> 4, in.getZ() >> 4);
            for (int up = 0; up < 3 && chunk != null && chunk.getBlockState(in).hasBlockEntity(); up++) in = in.above();
            if (chunk != null && !chunk.getBlockState(in).hasBlockEntity()) change.record(dim, in, chunk.getBlockState(in), chunk.getBlockState(in), null);
        }
        return Laid.LAID;
    }
}
