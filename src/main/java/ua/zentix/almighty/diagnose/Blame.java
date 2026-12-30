package ua.zentix.almighty.diagnose;

import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedStackTrace;
import org.objectweb.asm.Type;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;
import ua.zentix.almighty.platform.Platform;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who answers for a moment of a thread: the innermost method on its stack that belongs to a mod, or the game when none does.
 *
 * @param mod    the mod's id, or {@link #GAME}
 * @param chain  the mods on the stack, outermost first ({@code slowmod > iris}: slowmod called into iris)
 * @param method the method that answers; for the game its innermost own
 */
record Blame(String mod, String chain, String method) {
    static final String GAME = "minecraft";
    /** To the mod, by class, method and descriptor, and by class; empty: the game, the loader or a library. A class never changes its mod. */
    private static final Map<String, Optional<String>> OWNERS = new ConcurrentHashMap<>(), CLASSES = new ConcurrentHashMap<>();
    /** Of each class seen, read once: one that cannot be read would log its reason at every sample. */
    private static final Map<String, Method[]> METHODS = new ConcurrentHashMap<>();

    static Blame of(RecordedStackTrace stack) {
        String mod = null, method = null, game = null;
        Deque<String> chain = new ArrayDeque<>();
        if (stack != null) for (RecordedFrame f : stack.getFrames()) {
            if (!f.isJavaFrame()) continue;
            RecordedMethod m = f.getMethod();
            String cls = m.getType().getName(), name = cls + "." + m.getName();
            if (game == null && (cls.startsWith("net.minecraft.") || cls.startsWith("com.mojang."))) game = name;
            Optional<String> owner = OWNERS.computeIfAbsent(name + m.getDescriptor(), k -> owner(cls, m.getName(), m.getDescriptor()));
            if (owner.isEmpty()) continue;
            if (mod == null) {
                mod = owner.get();
                method = name;
            }
            if (!chain.contains(owner.get())) chain.addFirst(owner.get());
        }
        if (mod == null) return new Blame(GAME, GAME, game == null ? "?" : game);
        return new Blame(mod, String.join(" > ", chain), method);
    }

    private static Optional<String> owner(String cls, String method, String descriptor) {
        if (cls.startsWith("java.") || cls.startsWith("jdk.") || cls.startsWith("sun.")) return Optional.empty();
        String mixin = mixin(cls, method, descriptor);
        return CLASSES.computeIfAbsent(mixin == null ? cls : mixin, c -> Optional.ofNullable(Platform.get().modOf(c)));
    }

    /** The mixin that put this method into the class (Mixin marks what it merges), or null. */
    private static String mixin(String cls, String method, String descriptor) {
        for (Method m : METHODS.computeIfAbsent(cls, Blame::methods)) {
            if (!m.getName().equals(method) || !Type.getMethodDescriptor(m).equals(descriptor)) continue;
            MixinMerged mark = m.getAnnotation(MixinMerged.class);
            return mark == null ? null : mark.mixin();
        }
        return null;
    }

    private static Method[] methods(String cls) {
        try {
            return Class.forName(cls, false, Blame.class.getClassLoader()).getDeclaredMethods();
        } catch (ClassNotFoundException | LinkageError | RuntimeException e) {
            // A hidden class (a lambda's), one naming a class that is not installed, or, on a server, one of the game's
            // client (NeoForge refuses it with a RuntimeException): its own name decides.
            return new Method[0];
        }
    }
}
