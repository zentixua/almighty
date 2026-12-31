package ua.zentix.almighty.building;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.StairsShape;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mixin.StructureTemplateAccess;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.DenyList;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.Hazards;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * Reads a build's block strings and structure templates into {@link Cell}s, each with what the checks need to know, and
 * keeps them. Off the server thread: registries are read-only after startup, and vanilla's template manager is read by
 * world generation's threads too.
 */
public final class CellReader implements BuildPlan.Resolver<Cell> {
    private final ServerLevel level;
    private final HolderLookup<Block> blocks;
    private final boolean limited;
    private final boolean data;
    private final Collection<Cell> all = new ArrayList<>();
    /** Each block string is read and checked once, however many operations name it. */
    private final Map<String, Cell> named = new HashMap<>();
    private final Map<ResourceLocation, TemplateSave> saves = new LinkedHashMap<>();
    private final Effect.Unusual unusual = new Effect.Unusual(new TreeSet<>(), new TreeSet<>());
    private final List<TemplateEntity> entities = new ArrayList<>();
    private int entitiesLeft;

    /**
     * {@code limited}: below the owner, so content is checked ({@link ContentLimits}); {@code lifted}: the content kinds
     * the caller's rights hold.
     */
    public CellReader(ServerLevel level, boolean limited, Predicate<String> lifted) {
        this.level = level;
        this.blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
        this.limited = limited;
        this.data = !limited || lifted.test(ContentLimits.BLOCKS_DATA);
    }

    /** Whether any block of the build is so ({@code Cell::explosive}…). */
    public boolean any(Predicate<Cell> what) {
        return all.stream().anyMatch(what);
    }

    /** The templates the build saves. */
    public Collection<TemplateSave> saves() {
        return saves.values();
    }

    /** Its blocks a person asked about the build reads by name. */
    public Effect.Unusual unusual() {
        return unusual;
    }

    /** Entities in the templates it lays down, where it was asked for them. */
    public List<TemplateEntity> entities() {
        return entities;
    }

    /** Entities in the templates it lays down without them. */
    public int entitiesLeft() {
        return entitiesLeft;
    }

    private Cell cell(BlockInput block, BlockState state, CompoundTag nbt, boolean dataLeft, String text, BlockState shown) throws RpcException {
        // Below owner: block states only, never #almighty:never_build; block data or a never-built block a
        // row grants these rights (blocks.data, blocks.never_build) is built; what the data holds is still checked by its
        // own kinds, and what it carries is charged per placed block.
        ContentLimits.Amounts carried = limited ? ContentLimits.block(level.getServer(), text, shown, contents(nbt)) : ContentLimits.Amounts.NONE;
        Cell c = new Cell(block, state, nbt, dataLeft, null, carried, shown.is(Hazards.EXPLOSIVE_BLOCK),
                Hazards.kills(shown, level, BlockPos.ZERO), Hazards.spreads(shown));
        all.add(c);
        Hazards.unusual(shown, nbt, unusual);
        return c;
    }

    /** A template's block entity data without the entity's own id, which would be read as an item's. */
    private static CompoundTag contents(CompoundTag nbt) {
        if (nbt == null || !nbt.contains("id")) return nbt;
        CompoundTag out = nbt.copy();
        out.remove("id");
        return out;
    }

    @Override
    public Cell resolve(String s) throws RpcException {
        Cell known = named.get(s);
        if (known != null) return known;
        try {
            BlockStateParser.BlockResult r = BlockStateParser.parseForBlock(blocks, s, true);
            BlockInput block = new BlockInput(r.blockState(), r.properties().keySet(), r.nbt());
            // Whoever builds (#806). A template is not text of the caller: what it holds is in the world's files already.
            String why = DenyList.block(level.registryAccess(), s, block);
            if (why != null) throw new RpcException(403, "denied", why);
            Cell c = cell(block, null, r.nbt(), false, s, r.blockState());
            named.put(s, c);
            return c;
        } catch (CommandSyntaxException e) {
            throw RpcException.badRequest("block \"" + s + "\": " + e.getMessage());
        }
    }

    private static boolean inside(Vec3 p, int[] size) {
        return p.x >= 0 && p.x <= size[0] && p.y >= 0 && p.y <= size[1] && p.z >= 0 && p.z <= size[2];
    }

    /**
     * A state mirrored. A mirror makes left of right, which vanilla's {@code mirror} leaves out for corner stairs that face across it
     * (and some inner ones), and for double chests where NeoForge does not mend it (MC-134110). {@code /place template} hides
     * the stairs' fault by letting every block take its shape from its neighbours; a build writes the shapes as they are.
     */
    private static BlockState mirrored(BlockState state, Mirror flip) {
        BlockState out = state.mirror(flip);
        if (flip == Mirror.NONE) return out;
        if (state.hasProperty(BlockStateProperties.STAIRS_SHAPE)) {
            out = out.setValue(BlockStateProperties.STAIRS_SHAPE, switch (state.getValue(BlockStateProperties.STAIRS_SHAPE)) {
                case STRAIGHT -> StairsShape.STRAIGHT;
                case INNER_LEFT -> StairsShape.INNER_RIGHT;
                case INNER_RIGHT -> StairsShape.INNER_LEFT;
                case OUTER_LEFT -> StairsShape.OUTER_RIGHT;
                case OUTER_RIGHT -> StairsShape.OUTER_LEFT;
            });
        }
        if (state.hasProperty(BlockStateProperties.CHEST_TYPE)) out = out.setValue(BlockStateProperties.CHEST_TYPE, state.getValue(BlockStateProperties.CHEST_TYPE).getOpposite());
        return out;
    }

    private static <T> T named(String what, String name, T[] all, java.util.function.Function<T, String> names) throws RpcException {
        for (T t : all) if (names.apply(t).equals(name)) return t;
        throw RpcException.badRequest(what + ": " + String.join(", ", java.util.Arrays.stream(all).map(names).toList()) + ", not \"" + name + "\"");
    }

    private static ResourceLocation id(String name) throws RpcException {
        ResourceLocation id = ResourceLocation.tryParse(name);
        if (id == null) throw RpcException.badRequest("template: a name of a-z, 0-9, _, -, . and /, not \"" + name + "\"");
        return id;
    }

    /**
     * A structure template by its id, from wherever vanilla finds it (saved in the world, a datapack, a mod). Where the
     * caller may not write block data, each block comes without it, marked ({@link Cell#dataLeft}). Mirrored and turned by
     * vanilla's own rules (stairs, doors and signs with it), then moved so that its lowest corner is where it was.
     */
    @Override
    public BuildPlan.Cells<Cell> template(String name, int[] origin, String rotation, String mirror, boolean withEntities) throws RpcException {
        ResourceLocation id = id(name);
        Rotation turn = named("rotation", rotation, Rotation.values(), Rotation::getSerializedName);
        Mirror flip = named("mirror", mirror, Mirror.values(), Mirror::getSerializedName);
        StructureTemplate t = Mc.templates(level.getServer()).get(id).orElseThrow(() ->
                RpcException.notFound("No structure template " + id + " in the world, a datapack or a mod (op save makes one, in a call before this)"));
        StructureTemplateAccess in = (StructureTemplateAccess) t;
        int[] size = {t.getSize().getX(), t.getSize().getY(), t.getSize().getZ()};
        List<StructureTemplate.StructureBlockInfo> infos = in.almighty$palettes().isEmpty() ? new ArrayList<>() : new ArrayList<>(in.almighty$palettes().get(0).blocks());
        for (StructureTemplate.StructureBlockInfo b : infos) {
            for (int i = 0; i < 3; i++) {
                int at = i == 0 ? b.pos().getX() : i == 1 ? b.pos().getY() : b.pos().getZ();
                if (at < 0 || at >= Math.min(size[i], BuildPlan.Cells.MAX_SIDE)) throw RpcException.badRequest("template " + id + " has blocks outside its size");
            }
        }
        // Where the corners of its box go: the lowest of them is the new origin.
        BlockPos one = StructureTemplate.transform(BlockPos.ZERO, flip, turn, BlockPos.ZERO);
        BlockPos other = StructureTemplate.transform(new BlockPos(size[0] - 1, 0, size[2] - 1), flip, turn, BlockPos.ZERO);
        BlockPos low = new BlockPos(Math.min(one.getX(), other.getX()), 0, Math.min(one.getZ(), other.getZ()));
        if (withEntities) {
            BlockPos to = new BlockPos(origin[0], origin[1], origin[2]).subtract(low);
            for (StructureTemplate.StructureEntityInfo e : in.almighty$entities()) {
                // One a hand-made file puts outside its box would land where nobody checked.
                if (!(e.nbt.get("id") instanceof net.minecraft.nbt.StringTag) || !inside(e.pos, size) || !inside(Vec3.atCenterOf(e.blockPos), size)) {
                    entitiesLeft++;
                    continue;
                }
                entities.add(new TemplateEntity(TemplateEntity.clean(e.nbt.copy()), StructureTemplate.transform(e.pos, flip, turn, BlockPos.ZERO).add(Vec3.atLowerCornerOf(to)),
                        StructureTemplate.transform(e.blockPos, flip, turn, BlockPos.ZERO).offset(to), turn, flip));
            }
        } else entitiesLeft += in.almighty$entities().size();
        infos.replaceAll(b -> new StructureTemplate.StructureBlockInfo(StructureTemplate.transform(b.pos(), flip, turn, BlockPos.ZERO).subtract(low),
                mirrored(b.state(), flip).rotate(turn), b.nbt()));
        size[0] = Math.abs(one.getX() - other.getX()) + 1;
        size[2] = Math.abs(one.getZ() - other.getZ()) + 1;
        infos.sort(java.util.Comparator.comparingLong(b -> BuildPlan.Cells.at(b.pos().getX(), b.pos().getY(), b.pos().getZ())));
        long[] positions = new long[infos.size()];
        List<Cell> out = new ArrayList<>(positions.length);
        // One cell per state; a block with data has its own.
        Map<BlockState, Cell> plain = new IdentityHashMap<>(), without = new IdentityHashMap<>();
        for (int i = 0; i < positions.length; i++) {
            StructureTemplate.StructureBlockInfo b = infos.get(i);
            positions[i] = BuildPlan.Cells.at(b.pos().getX(), b.pos().getY(), b.pos().getZ());
            boolean left = b.nbt() != null && !data;
            Map<BlockState, Cell> known = left ? without : plain;
            Cell c = b.nbt() != null && data ? null : known.get(b.state());
            if (c == null) {
                c = cell(null, b.state(), data ? b.nbt() : null, left, BlockStateParser.serialize(b.state()), b.state());
                if (c.data() == null) known.put(b.state(), c);
            }
            out.add(c);
        }
        return new BuildPlan.Cells<>(size, positions, out);
    }

    /** A template as something to compare a place with, and how large it is, turned. Asked in the order its blocks are kept in. */
    public static Template compared(ServerLevel level, String name, String rotation, String mirror) throws RpcException {
        BuildPlan.Cells<Cell> cells = new CellReader(level, false, k -> false).template(name, new int[3], rotation, mirror, false);
        return new Template(cells.size(), new ua.zentix.almighty.view.BlockCompare.Other() {
            private int next;

            @Override
            public BlockState at(int x, int y, int z) {
                long at = BuildPlan.Cells.at(x, y, z);
                while (next < cells.positions().length && cells.positions()[next] < at) next++;
                return next < cells.positions().length && cells.positions()[next] == at ? cells.blocks().get(next).state() : null;
            }

            @Override
            public String absent() {
                return "left_open_there";
            }

            @Override
            public void describe(com.google.gson.JsonObject with) {
                with.addProperty("template", name);
            }
        });
    }

    public record Template(int[] size, ua.zentix.almighty.view.BlockCompare.Other blocks) {}

    @Override
    public Cell save(String name, int[] lo, int[] hi, boolean withEntities) throws RpcException {
        ResourceLocation id = id(name);
        double positions = 1;
        for (int i = 0; i < 3; i++) positions *= (double) hi[i] - lo[i] + 1;
        int most = ua.zentix.almighty.GmConfig.BUILD_MAX_BLOCKS.get();
        if (positions > most) throw RpcException.badRequest("save: larger than " + most + " positions: save the place as several templates");
        // Never over another: nothing would bring that one back, and two names cost nothing.
        if (Mc.templates(level.getServer()).get(id).isPresent() || saves.containsKey(id)) {
            throw RpcException.conflict("Structure template " + id + " exists: save under another name");
        }
        Path file;
        try {
            file = Mc.templateFile(level.getServer(), id);
        } catch (net.minecraft.ResourceLocationException e) {
            throw RpcException.badRequest("template: " + e.getMessage());
        }
        TemplateSave save = new TemplateSave(id, file, lo, hi, withEntities);
        saves.put(id, save);
        return new Cell(null, null, null, false, save, ContentLimits.Amounts.NONE, false, false, false);
    }
}
