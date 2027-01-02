package ua.zentix.almighty.platform;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Adds to {@code almighty.mixins.json} the mixins only some game versions have (the file is one for every node). */
public final class MixinPlugin implements IMixinConfigPlugin {
    @Override
    public List<String> getMixins() {
        List<String> all = new ArrayList<>();
        //? if >=26.4 {
        /*all.addAll(List.of("CommandBoxAccess", "ParseResultAccess"));
        *///?} else {
        // 26.4's own ticket tracker keeps the record on the server thread.
        all.add("PlayerTicketTrackerMixin");
        //?}
        //? if <26.1
        all.add("ChunkMapMixin");
        //? if >=26.3
        /*if (MixinEnvironment.getCurrentEnvironment().getSide() == MixinEnvironment.Side.CLIENT) all.add("client.PageWorldMixin");*/
        //? if >=26.4
        /*if (MixinEnvironment.getCurrentEnvironment().getSide() == MixinEnvironment.Side.CLIENT) all.addAll(List.of("client.StencilClearMixin", "client.StencilTestMixin"));*/
        return all;
    }

    /** Runs before the first class of the game is loaded: the only moment to put the client's guard in ({@code client/door}). */
    @Override
    public void onLoad(String mixinPackage) {
        //? if neoforge
        ua.zentix.almighty.neoforge.NeoForgeGuard.install();
        //? if fabric
        /*ua.zentix.almighty.fabric.FabricGuard.install();*/
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
