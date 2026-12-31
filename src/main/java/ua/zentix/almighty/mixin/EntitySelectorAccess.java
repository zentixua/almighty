package ua.zentix.almighty.mixin;

import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;
import java.util.function.BiConsumer;

/**
 * What a parsed selector holds and has no getter for: its sort ({@code @r}, {@code sort=random}: the journal cannot
 * know whom it will pick), the place it counts from ({@code x=}, {@code y=}, {@code z=}, else the source's) and its entity type ({@code @e[type=item]} never reaches a player). An accessor rather than
 * reflection: the build checks the field exists on every node, and one accessor serves both loaders (NeoForge's access
 * transformers and Fabric's access wideners would be one file each). Same fields on 1.21.1 and 26.x.
 */
@Mixin(EntitySelector.class)
public interface EntitySelectorAccess {
    @Accessor("order")
    BiConsumer<Vec3, List<? extends Entity>> almighty$order();

    @Accessor("position")
    java.util.function.Function<Vec3, Vec3> almighty$position();

    /** The box it looks in ({@code distance=}, {@code dx=}), around where it counts from; null: a whole world. */
    @org.jetbrains.annotations.Nullable
    @Accessor("aabb")
    net.minecraft.world.phys.AABB almighty$aabb();

    @Accessor("type")
    EntityTypeTest<Entity, ?> almighty$type();
}
