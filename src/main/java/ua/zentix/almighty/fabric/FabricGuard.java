package ua.zentix.almighty.fabric;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import ua.zentix.almighty.client.door.Rewriter;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Puts the client's guard ({@code client/door}) behind Mixin on Fabric, which has no published place there: the loader
 * keeps Mixin's transformer in one field, and this one stands in front of it and works on what it gives. No flag, no
 * agent and no Unsafe. When it does not work out, nothing is seen, and the door stays shut.
 */
public final class FabricGuard {
    private FabricGuard() {}

    public static void install() {
        try {
            if (FabricLoader.getInstance().getEnvironmentType() != EnvType.CLIENT) return;
            // The game and the mods; what else the loader hands over (the game's libraries) is a library all the same.
            // So are the loader and what it carries, which stand among the mods in its list and are never handed over.
            List<Path> roots = FabricLoader.getInstance().getAllMods().stream().filter(m -> !m.getMetadata().getId().equals("java") && !ofLoader(m))
                    .flatMap(m -> m.getRootPaths().stream()).toList();
            Map<String, Boolean> game = new ConcurrentHashMap<>();
            Rewriter.begin(owner -> !game.computeIfAbsent(owner.substring(0, Math.max(0, owner.lastIndexOf('/'))),
                    p -> !owner.startsWith("java/") && roots.stream().anyMatch(r -> Files.isDirectory(r.resolve(p)))));
            Object delegate = field(FabricGuard.class.getClassLoader(), "delegate").get(FabricGuard.class.getClassLoader());
            Field transformer = field(delegate, "mixinTransformer");
            Object mixin = transformer.get(delegate);
            if (mixin == null) throw new IllegalStateException("Mixin's transformer is not there yet");
            transformer.set(delegate, Proxy.newProxyInstance(IMixinTransformer.class.getClassLoader(), new Class<?>[]{IMixinTransformer.class}, (self, m, args) -> {
                try {
                    Object made = m.invoke(mixin, args);
                    return m.getName().equals("transformClassBytes") && made instanceof byte[] bytes ? guarded(bytes) : made;
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            }));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            LoggerFactory.getLogger("Almighty").warn("The guard for client programs could not be put in; they will not reach the game", e);
        }
    }

    private static boolean ofLoader(ModContainer m) {
        return m.getMetadata().getId().equals("fabricloader") || m.getContainingMod().filter(FabricGuard::ofLoader).isPresent();
    }

    private static Field field(Object in, String name) throws NoSuchFieldException {
        Field f = in.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static byte[] guarded(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        if (!Rewriter.rewrite(node)) return bytes;
        ClassWriter w = new ClassWriter(0);
        node.accept(w);
        return w.toByteArray();
    }
}
