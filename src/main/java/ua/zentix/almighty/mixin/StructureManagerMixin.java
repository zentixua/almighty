package ua.zentix.almighty.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import ua.zentix.almighty.act.Searches;

/**
 * On the search thread ({@code act/Searches}) a structure search reads that thread's own record of structures, never the
 * one the server thread writes ({@code StructureCheckMixin}). A mixin because vanilla's search takes the level's.
 */
@Mixin(StructureManager.class)
abstract class StructureManagerMixin {
    @ModifyExpressionValue(method = "checkStructurePresence", at = @At(value = "FIELD",
            target = "Lnet/minecraft/world/level/StructureManager;structureCheck:Lnet/minecraft/world/level/levelgen/structure/StructureCheck;"))
    private StructureCheck almighty$own(StructureCheck level) {
        return Searches.searching() ? Searches.record(level) : level;
    }
}
