package ua.zentix.almighty.neoforge;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLLoader;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.client.door.Rewriter;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
//?}

/**
 * Puts the client's guard ({@code client/door}) behind Mixin in the loader's own line of class processors, so that what
 * mods mix into the game is seen too. The published ways in (a transformation service on 1.21.1, a class processor on
 * 26.x) are read from separate library jars only, not from a mod; the line itself is a plain collection in an open module, so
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

    private static Field field(Object in, String name) throws NoSuchFieldException {
        for (Class<?> c = in.getClass(); c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!f.getName().equals(name)) continue;
                f.setAccessible(true);
                return f;
            }
        }
        throw new NoSuchFieldException(in.getClass().getName() + "." + name);
    }

    //? if >=26.1 {
    /*// The processor joins the end of the list, in a copy: the list is being walked for the very class that brought us here.
    @SuppressWarnings("unchecked")
    private static <T> void append(Object in, String field, T processor) throws ReflectiveOperationException {
        Field f = field(in, field);
        List<T> all = new ArrayList<>((List<T>) f.get(in));
        all.add(processor);
        f.set(in, all);
    }

    private static Dist dist() {
        return FMLLoader.getCurrent().getDist();
    }

    private static ModuleLayer layer() {
        return FMLLoader.getCurrent().getGameLayer();
    }

    private static void join() throws ReflectiveOperationException {
        Object loader = NeoForgeGuard.class.getClassLoader();
        Object processors = read(read(loader, "classTransformer"), "processors");
        // Behind Mixin, where a class' frames may have to be computed: the loader lets only named processors stand there.
        Field allowed = field(processors, "allowedToRecomputeFrames");
        Set<Object> names = new HashSet<>((Set<?>) allowed.get(processors));
        names.add(Processor.NAME);
        allowed.set(processors, names);
        append(processors, "sortedProcessors", new Processor());
    }

    private static Object read(Object in, String field) throws ReflectiveOperationException {
        return field(in, field).get(in);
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
            return Rewriter.rewrite(context.node()) ? ComputeFlags.SIMPLE_REWRITE : ComputeFlags.NO_REWRITE;
        }
    }
    *///?} else {
    private static Dist dist() {
        return FMLLoader.getDist();
    }

    private static ModuleLayer layer() {
        return Launcher.INSTANCE.findLayerManager().flatMap(m -> m.getLayer(IModuleLayerManager.Layer.GAME)).orElseThrow();
    }

    /**
     * A launch plugin of our own, the last one. Not among Mixin's processors: ModLauncher computes all stack frames anew for what
     * those change, and a class that names a mod which is not installed could not be loaded any more.
     */
    @SuppressWarnings("unchecked")
    private static void join() throws ReflectiveOperationException {
        Object handler = field(Launcher.INSTANCE, "launchPlugins").get(Launcher.INSTANCE);
        Field plugins = field(handler, "plugins");
        Map<String, ILaunchPluginService> all = new LinkedHashMap<>((Map<String, ILaunchPluginService>) plugins.get(handler));
        all.put(Processor.NAME, new Processor());
        plugins.set(handler, all);
    }

    private static final class Processor implements ILaunchPluginService {
        private static final String NAME = "almighty_guard";
        private static final EnumSet<Phase> AFTER = EnumSet.of(Phase.AFTER), NEVER = EnumSet.noneOf(Phase.class);

        @Override
        public String name() {
            return NAME;
        }

        @Override
        public EnumSet<Phase> handlesClass(Type type, boolean empty) {
            return NEVER;
        }

        @Override
        public EnumSet<Phase> handlesClass(Type type, boolean empty, String reason) {
            return !empty && reason.equals(ITransformerActivity.CLASSLOADING_REASON) ? AFTER : NEVER;
        }

        @Override
        public int processClassWithFlags(Phase phase, ClassNode node, Type type, String reason) {
            return phase == Phase.AFTER && Rewriter.rewrite(node) ? ComputeFlags.COMPUTE_MAXS : ComputeFlags.NO_REWRITE;
        }
    }
    //?}
}
