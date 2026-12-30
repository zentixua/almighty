package ua.zentix.almighty.neoforge;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLLoader;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.client.door.Rewriter;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

//? if >=26.1 {
/*import net.neoforged.neoforgespi.transformation.ClassProcessor;
import net.neoforged.neoforgespi.transformation.ProcessorName;
*///?} else {
import cpw.mods.modlauncher.Launcher;
import cpw.mods.modlauncher.api.IModuleLayerManager;
import cpw.mods.modlauncher.api.ITransformerActivity;
import cpw.mods.modlauncher.serviceapi.ILaunchPluginService;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.IClassProcessor;
//?}

/**
 * Puts the client's guard ({@code client/door}) behind Mixin in the loader's own line of class processors, so that what
 * mods mix into the game is seen too. The published ways in (a transformation service on 1.21.1, a class processor on
 * 26.x) are read from separate library jars only, not from a mod; the line itself is a plain list in an open module, so
 * this needs no flag, no agent and no Unsafe. When it does not work out, nothing is seen, and the door stays shut.
 */
public final class NeoForgeGuard {
    private NeoForgeGuard() {}

    public static void install() {
        try {
            if (dist() != Dist.CLIENT) return;
            Set<String> game = new HashSet<>();
            layer().modules().forEach(m -> game.addAll(m.getPackages()));
            Rewriter.begin(owner -> !game.contains(owner.substring(0, Math.max(0, owner.lastIndexOf('/'))).replace('/', '.')));
            join();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LoggerFactory.getLogger("Almighty").warn("The guard for client programs could not be put in; they will not reach the game", e);
        }
    }

    /** The processor joins the end of the list, in a copy: the list is being walked for the very class that brought us here. */
    @SuppressWarnings("unchecked")
    private static <T> void append(Object in, String field, T processor) throws ReflectiveOperationException {
        Field f = null;
        for (Class<?> c = in.getClass(); f == null; c = c.getSuperclass()) {
            if (c == null) throw new NoSuchFieldException(in.getClass().getName() + "." + field);
            for (Field own : c.getDeclaredFields()) if (own.getName().equals(field)) f = own;
        }
        f.setAccessible(true);
        List<T> all = new ArrayList<>((List<T>) f.get(in));
        all.add(processor);
        f.set(in, all);
    }

    //? if >=26.1 {
    /*private static Dist dist() {
        return FMLLoader.getCurrent().getDist();
    }

    private static ModuleLayer layer() {
        return FMLLoader.getCurrent().getGameLayer();
    }

    private static void join() throws ReflectiveOperationException {
        Object loader = NeoForgeGuard.class.getClassLoader();
        append(read(read(loader, "classTransformer"), "processors"), "sortedProcessors", new Processor());
    }

    private static Object read(Object in, String field) throws ReflectiveOperationException {
        Field f = in.getClass().getDeclaredField(field);
        f.setAccessible(true);
        return f.get(in);
    }

    private static final class Processor implements ClassProcessor {
        private static final ProcessorName NAME = new ProcessorName("almighty", "guard");

        @Override
        public ProcessorName name() {
            return NAME;
        }

        @Override
        public boolean handlesClass(SelectionContext context) {
            return true;
        }

        @Override
        public ComputeFlags processClass(TransformationContext context) {
            return Rewriter.rewrite(context.node()) ? ComputeFlags.COMPUTE_MAXS : ComputeFlags.NO_REWRITE;
        }
    }
    *///?} else {
    private static Dist dist() {
        return FMLLoader.getDist();
    }

    private static ModuleLayer layer() {
        return Launcher.INSTANCE.findLayerManager().flatMap(m -> m.getLayer(IModuleLayerManager.Layer.GAME)).orElseThrow();
    }

    private static void join() throws ReflectiveOperationException {
        append(Launcher.INSTANCE.environment().findLaunchPlugin("mixin").orElseThrow(), "processors", new Processor());
    }

    private static final class Processor implements IClassProcessor {
        private static final EnumSet<ILaunchPluginService.Phase> AFTER = EnumSet.of(ILaunchPluginService.Phase.AFTER), NEVER = EnumSet.noneOf(ILaunchPluginService.Phase.class);

        @Override
        public EnumSet<ILaunchPluginService.Phase> handlesClass(Type type, boolean empty, String reason) {
            return reason.equals(ITransformerActivity.CLASSLOADING_REASON) ? AFTER : NEVER;
        }

        @Override
        public boolean processClass(ILaunchPluginService.Phase phase, ClassNode node, Type type, String reason) {
            return phase == ILaunchPluginService.Phase.AFTER && Rewriter.rewrite(node);
        }

        @Override
        public boolean generatesClass(Type type) {
            return false;
        }

        @Override
        public boolean generateClass(Type type, ClassNode node) {
            return false;
        }
    }
    //?}
}
