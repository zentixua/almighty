package ua.zentix.almighty.mixin;

import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/**
 * What a structure template holds and has no getter for: its blocks and entities. Vanilla hands them out only by placing
 * the whole template in one tick, or as the file's tag tree, which costs many times the memory of the list itself. An
 * accessor for the reason {@link EntitySelectorAccess} gives. Same fields on 1.21.1 and 26.x.
 */
@Mixin(StructureTemplate.class)
public interface StructureTemplateAccess {
    @Accessor("palettes")
    List<StructureTemplate.Palette> almighty$palettes();

    @Accessor("entityInfoList")
    List<StructureTemplate.StructureEntityInfo> almighty$entities();
}
