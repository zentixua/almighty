package ua.zentix.almighty.mixin;

import com.mojang.datafixers.DataFixer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.storage.ChunkScanAccess;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.StructureCheck;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.act.Searches;

import java.util.function.Supplier;

/**
 * Vanilla's record of which chunk has which structure (one per level) can make a second one like itself, which the
 * search thread uses ({@code StructureManagerMixin}): the record is plain hash maps the server thread writes as chunks
 * load. It is a cache, so a second one answers the same from the saved chunks and the world's seed. A mixin because what
 * the record is made from is known only where the level makes it.
 */
@Mixin(StructureCheck.class)
abstract class StructureCheckMixin implements Searches.StructureRecord {
    @Unique
    private Supplier<StructureCheck> almighty$make;
    /** The search thread's own; used by it alone. */
    @Unique
    private StructureCheck almighty$searching;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void almighty$remember(ChunkScanAccess storage,
                                   //? if >=26.4 {
                                   /*net.minecraft.core.HolderGetter.Provider registries,
                                   *///?} else {
                                   RegistryAccess registries,
                                   //?}
                                   StructureTemplateManager templates, ResourceKey<Level> dimension, ChunkGenerator generator, RandomState random,
                                   LevelHeightAccessor height, BiomeSource biomes, long seed, DataFixer fixer, CallbackInfo info) {
        almighty$make = () -> new StructureCheck(storage, registries, templates, dimension, generator, random, height, biomes, seed, fixer);
    }

    @Override
    public StructureCheck almighty$searching() {
        if (almighty$searching == null) almighty$searching = almighty$make.get();
        return almighty$searching;
    }
}
