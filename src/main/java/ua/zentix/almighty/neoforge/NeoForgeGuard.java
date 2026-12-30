package ua.zentix.almighty.neoforge;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLLoader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;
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
//?}

/**
 * Puts the client's guard ({@code client/door}) behind Mixin in the loader's own line of class processors, so that what
 * mods mix into the game is seen too. The published ways in (a transformation service on 1.21.1, a class processor on
 * 26.x) are read from separate library jars only, not from a mod; the line itself is a plain list in an open module, so
 * this needs no flag, no agent and no Unsafe. When it does not work out, nothing is seen, and the door stays shut.
 */
public final class NeoForgeGuard {
    /** Packages of the libraries with a module-info of their own: their modules do not read ours, and the guard's calls would stop them. */
    private static final Set<String> STRICT = new HashSet<>();
    private static final String OURS = NeoForgeGuard.class.getModule().getName();

    private NeoForgeGuard() {}

    public static void install() {
        try {
            if (dist() != Dist.CLIENT) return;
            Set<String> game = new HashSet<>();
            Module ours = NeoForgeGuard.class.getModule();
            for (Module m : ours.getLayer().modules()) if (!m.canRead(ours)) STRICT.addAll(m.getPackages());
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
        Field f = field(in, field);
        List<T> all = new ArrayList<>((List<T>) f.get(in));
        all.add(processor);
        f.set(in, all);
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

    /** A library with a module-info of its own does not read ours: its class says so itself, as only its module may. */
    private static void reads(ClassNode node) {
        int slash = node.name.lastIndexOf('/');
        if (slash < 0 || !STRICT.contains(node.name.substring(0, slash).replace('/', '.'))) return;
        MethodNode init = node.methods.stream().filter(m -> m.name.equals("<clinit>")).findFirst().orElse(null);
        if (init == null) {
            init = new MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
            init.instructions.add(new InsnNode(Opcodes.RETURN));
            node.methods.add(init);
        }
        MethodNode l = new MethodNode(Opcodes.ACC_STATIC, "x", "()V", null, null);
        Type self = Type.getObjectType(node.name);
        l.visitLdcInsn(self);
        l.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "getModule", "()Ljava/lang/Module;", false);
        l.visitInsn(Opcodes.DUP);
        l.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Module", "getLayer", "()Ljava/lang/ModuleLayer;", false);
        l.visitLdcInsn(OURS);
        l.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/ModuleLayer", "findModule", "(Ljava/lang/String;)Ljava/util/Optional;", false);
        l.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/util/Optional", "get", "()Ljava/lang/Object;", false);
        l.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/Module");
        l.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Module", "addReads", "(Ljava/lang/Module;)Ljava/lang/Module;", false);
        l.visitInsn(Opcodes.POP);
        init.instructions.insert(l.instructions);
        init.maxStack = Math.max(init.maxStack, 3);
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
            if (!Rewriter.rewrite(context.node())) return ComputeFlags.NO_REWRITE;
            reads(context.node());
            return ComputeFlags.SIMPLE_REWRITE;
        }
    }
    *///?} else {
    private static Dist dist() {
        return FMLLoader.getDist();
    }

    private static ModuleLayer layer() {
        return Launcher.INSTANCE.findLayerManager().flatMap(m -> m.getLayer(IModuleLayerManager.Layer.GAME)).orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static void join() throws ReflectiveOperationException {
        Field f = Launcher.class.getDeclaredField("launchPlugins");
        f.setAccessible(true);
        Object handler = f.get(Launcher.INSTANCE);
        Field p = handler.getClass().getDeclaredField("plugins");
        p.setAccessible(true);
        java.util.Map<String, ILaunchPluginService> all = new java.util.LinkedHashMap<>((java.util.Map<String, ILaunchPluginService>) p.get(handler));
        all.put("almighty_guard", new Processor());
        p.set(handler, all);
    }

    private static final class Processor implements ILaunchPluginService {
        @Override
        public String name() {
            return "almighty_guard";
        }

        @Override
        public EnumSet<ILaunchPluginService.Phase> handlesClass(Type type, boolean empty) {
            return NEVER;
        }

        @Override
        public int processClassWithFlags(ILaunchPluginService.Phase phase, ClassNode node, Type type, String reason) {
            return processClass(phase, node, type, reason) ? ILaunchPluginService.ComputeFlags.COMPUTE_MAXS : ILaunchPluginService.ComputeFlags.NO_REWRITE;
        }

        private static final EnumSet<ILaunchPluginService.Phase> AFTER = EnumSet.of(ILaunchPluginService.Phase.AFTER), NEVER = EnumSet.noneOf(ILaunchPluginService.Phase.class);

        @Override
        public EnumSet<ILaunchPluginService.Phase> handlesClass(Type type, boolean empty, String reason) {
            return reason.equals(ITransformerActivity.CLASSLOADING_REASON) ? AFTER : NEVER;
        }

        @Override
        public boolean processClass(ILaunchPluginService.Phase phase, ClassNode node, Type type, String reason) {
            if (phase != ILaunchPluginService.Phase.AFTER || !Rewriter.rewrite(node)) return false;
            reads(node);
            return true;
        }
    }
    //?}
}
