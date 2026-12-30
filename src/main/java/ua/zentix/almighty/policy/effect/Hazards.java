package ua.zentix.almighty.policy.effect;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.ContentLimits;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * What a block, a place or an entity's data does to whoever is there or on later ticks: explodes, spreads, burns,
 * buries, drops. The one reading of it for commands ({@link EffectReader}), builds, bots and undo. Loaded chunks only.
 */
public final class Hazards {
    public static final TagKey<EntityType<?>> EXPLOSIVE = TagKey.create(Registries.ENTITY_TYPE, ResourceLocation.fromNamespaceAndPath(Almighty.ID, "explosive"));
    /** Blocks that are an explosion waiting for a spark (G65: TNT a command, a build or a bot places). */
    public static final TagKey<Block> EXPLOSIVE_BLOCK = TagKey.create(Registries.BLOCK,
            ResourceLocation.fromNamespaceAndPath(Almighty.ID, "explosive"));
    /** A creeper's own radius when NBT ignites it without naming one. */
    static final double CREEPER_SIZE = 3;

    private Hazards() {}

    /** G114: a block that kills whoever stands in it: lava, fire, or one that suffocates. */
    public static boolean kills(BlockState s, ServerLevel level, BlockPos at) {
        return s.getFluidState().is(FluidTags.LAVA) || s.getBlock() instanceof BaseFireBlock
                || s.isSuffocating(level, at);
    }

    /**
     * G114, G117: the players other than the requester (bots aside) whose feet or head lie in the box {@code lo..hi}
     * at a position {@code kills} says the write fills with what kills them: setblock, fill, clone and build share it.
     */
    public static Map<UUID, String> buried(ServerLevel level, UUID requester, Predicate<String> isBot,
                                           int[] lo, int[] hi, Predicate<BlockPos> kills) {
        Map<UUID, String> out = new LinkedHashMap<>();
        for (var p : level.players()) {
            if (p.getUUID().equals(requester) || isBot.test(Mc.name(p.getGameProfile()))) continue;
            BlockPos feet = p.blockPosition();
            for (BlockPos q : new BlockPos[] {feet, feet.above()}) {
                if (q.getX() >= lo[0] && q.getX() <= hi[0] && q.getY() >= lo[1] && q.getY() <= hi[1] && q.getZ() >= lo[2] && q.getZ() <= hi[2]
                        && kills.test(q)) {
                    out.put(p.getUUID(), Mc.name(p.getGameProfile()));
                }
            }
        }
        return out;
    }

    /**
     * Whether a placed block changes the world on later ticks by itself: fire spreads, a fluid flows (a source or a
     * waterlogged block).
     */
    public static boolean spreads(BlockState state) {
        return state.getBlock() instanceof BaseFireBlock || !state.getFluidState().isEmpty();
    }

    /**
     * Name a block out of the ordinary in {@code out}: one that spreads ({@link #spreads}; a waterlogged one by its
     * fluid), explodes, or is in {@code #almighty:never_build}; and one written with contents ({@code data}, null: none).
     */
    public static void unusual(BlockState state, CompoundTag data, Effect.Unusual out) {
        if (!state.getFluidState().isEmpty()) out.blocks().add(name(state.getFluidState().createLegacyBlock()));
        else if (spreads(state) || state.is(EXPLOSIVE_BLOCK)) out.blocks().add(name(state));
        if (state.is(ContentLimits.NEVER_BUILD)) out.blocks().add(name(state));
        // A template keeps each block entity's id and its empty lists: those are no contents.
        if (data != null) for (String k : Mc.keys(data)) {
            Tag v = data.get(k);
            if (k.equals("id") || v instanceof ListTag list && list.isEmpty()
                    || v instanceof CompoundTag c && c.isEmpty()) continue;
            out.filled().add(name(state));
            break;
        }
    }

    private static String name(BlockState state) {
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString();
    }

    /** {@link #carriedBlocks}: a block that spreads or flows ({@link #spreads}). */
    static final int SPREADING = 1;
    /** {@link #carriedBlocks}: a block in {@code #almighty:explosive} (TNT). */
    static final int EXPLODING = 2;

    /**
     * #562: what an entity's NBT carries as a block that lands as itself ({@code BlockState}: a falling block), read by
     * the version's own block-state reader, passengers' NBT the same way (depth 16 at most): {@link #SPREADING} for
     * fire or a fluid, {@link #EXPLODING} for TNT, 0 for none.
     */
    static int carriedBlocks(MinecraftServer server, CompoundTag tag, int depth) {
        if (depth > 16) return 0;
        int found = 0;
        if (tag.get("BlockState") instanceof CompoundTag saved) {
            // A copy: 26.3 renames a state's fields in place, and the argument is the command's own parse.
            CompoundTag copy = saved.copy();
            Mc.blockStateName(copy);
            var state = NbtUtils.readBlockState(server.registryAccess().lookupOrThrow(Registries.BLOCK), copy);
            if (spreads(state)) found |= SPREADING;
            if (state.is(EXPLOSIVE_BLOCK)) found |= EXPLODING;
        }
        if (tag.get("Passengers") instanceof ListTag list) {
            for (Tag t : list) {
                if (t instanceof CompoundTag p) found |= carriedBlocks(server, p, depth + 1);
            }
        }
        return found;
    }

    /** Blocks of levitation lift (level × seconds) that make a deadly fall (G94). */
    static final int LETHAL_LIFT = 20;
    /** A fall from this high is deadly without armour (G94). */
    static final int LETHAL_FALL = 20;

    /**
     * G74, G94: whether being put at {@code p} kills: below the world's floor; inside lava, fire or a solid block (feet or
     * head); or with no block to stand on within {@link #LETHAL_FALL} below. Read only through loaded chunks
     * ({@code getChunkNow}); a place in an unloaded chunk is not known safe and counts as deadly (G116).
     */
    static boolean deadly(ServerLevel level, BlockPos p, boolean unknownIsDeadly) {
        if (p.getY() < Mc.minBuildHeight(level)) return true;
        var chunk = level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4);
        // G116: an unloaded place is not known safe (no read loads a chunk): a move of someone else there waits for area.prepare.
        if (chunk == null) return unknownIsDeadly;
        for (BlockPos at : new BlockPos[] {p, p.above()}) {
            if (kills(chunk.getBlockState(at), level, at)) return true;
        }
        for (int dy = 1; dy <= LETHAL_FALL; dy++) {
            BlockPos below = p.below(dy);
            if (below.getY() < Mc.minBuildHeight(level)) return true;
            var state = chunk.getBlockState(below);
            if (!state.isAir() || !state.getFluidState().isEmpty()) return false;
        }
        return true;
    }

    /**
     * G65: the largest explosion an entity's NBT sets up, -1 for none: {@code ExplosionRadius} (creepers) and
     * {@code ExplosionPower} (fireballs) as named, an ignited creeper at its default radius, an explosive passenger
     * ({@code #almighty:explosive}) without a size of its own (0, as a summoned one), passengers' own NBT read the same
     * way (depth 16 at most).
     */
    static double explosiveNbt(MinecraftServer server, CompoundTag tag, int depth) {
        if (depth > 16) return -1;
        double size = -1;
        for (String key : Mc.keys(tag)) {
            Tag v = tag.get(key);
            if ((key.equals("ExplosionRadius") || key.equals("ExplosionPower")) && Mc.intValue(v) instanceof Integer n && n > 0) {
                size = Math.max(size, n);
            } else if (key.equals("ignited") && Mc.intValue(v) instanceof Integer n && n != 0) {
                size = Math.max(size, CREEPER_SIZE);
            } else if (key.equals("Passengers") && v instanceof ListTag list) {
                for (Tag t : list) {
                    if (!(t instanceof CompoundTag p)) continue;
                    ResourceLocation id = ResourceLocation.tryParse(Mc.string(p, "id"));
                    if (id != null && server.registryAccess().lookupOrThrow(Registries.ENTITY_TYPE)
                            .get(ResourceKey.create(Registries.ENTITY_TYPE, id)).map(h -> h.is(EXPLOSIVE)).orElse(false)) {
                        size = Math.max(size, 0);
                    }
                    size = Math.max(size, explosiveNbt(server, p, depth + 1));
                }
            }
        }
        return size;
    }
}
