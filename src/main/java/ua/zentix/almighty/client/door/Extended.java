package ua.zentix.almighty.client.door;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import ua.zentix.almighty.client.program.BoxFunction;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * A class of the game extended by a program: a hidden class beside its parent, with the parent's constructors, one method for each function
 * of the program's and {@code super$name} for the parent's own. It holds no code of the program's, only the question to it.
 */
public final class Extended {
    private Extended() {}

    /** Asks the program; {@code parents} is the parent's own answer, or null where it has none. */
    interface Asked {
        Object ask(BoxFunction function, Method method, Object self, Object[] args, MethodHandle parents) throws Throwable;
    }

    private record Data(Asked asked, List<Method> methods, List<BoxFunction> functions) {}

    private static final Set<Class<?>> MADE = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    /** Was one ever made? */
    static volatile boolean any;

    static boolean made(Class<?> c) {
        return c.isHidden() && MADE.contains(c);
    }

    private static final Handle LINK = new Handle(Opcodes.H_INVOKESTATIC, Type.getInternalName(Extended.class), "link",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;I)Ljava/lang/invoke/CallSite;", false);

    static Class<?> make(Class<?> parent, Map<?, ?> named, Asked asked) throws ReflectiveOperationException {
        Reach.check(parent);
        if (parent.isInterface() || Modifier.isFinal(parent.getModifiers()) || parent.isSealed() || parent.isEnum() || parent.isArray() || parent.getModule() == Object.class.getModule()) {
            throw new IllegalArgumentException(parent.getName() + (parent.isInterface() ? " is an interface: game.as makes one" : " cannot be extended"));
        }
        if (parent.getName().startsWith("net.minecraft.network.")) throw new SecurityException(parent.getName() + " is what this client says to the server: it is not extended");
        for (Class<?> c : Reach.family(parent)) {
            if (Addresses.raw(Type.getInternalName(c))) throw new SecurityException(c.getName() + " works on raw memory and trusts its own methods: it is not extended");
        }
        List<Method> methods = new ArrayList<>();
        List<BoxFunction> functions = new ArrayList<>();
        Map<String, Method> all = overridable(parent);
        Set<Object> met = new HashSet<>();
        for (Method m : all.values()) {
            Object key = named.containsKey(m.getName()) ? m.getName() : m.getName() + Reach.parameters(m);
            if (!(named.get(key) instanceof BoxFunction f)) {
                if (Modifier.isAbstract(m.getModifiers())) throw new IllegalArgumentException(parent.getSimpleName() + " leaves " + m.getName() + Reach.parameters(m) + " to who extends it: give a function for it");
                continue;
            }
            if (!Reach.open(m)) throw new SecurityException(m.getName() + " is closed: it leads out of the game or takes an address in memory");
            met.add(key);
            methods.add(m);
            functions.add(f);
        }
        for (Object key : named.keySet()) if (!met.contains(key)) throw new NoSuchMethodException(parent.getSimpleName() + " has no method " + key + " that can be replaced; game.look(class) lists them");
        Class<?> made = beside(parent).defineHiddenClassWithClassData(bytes(parent, methods), new Data(asked, methods, functions), false).lookupClass();
        MADE.add(made);
        any = true;
        return made;
    }

    private static final Map<Class<?>, MethodHandles.Lookup> BESIDE = Collections.synchronizedMap(new WeakHashMap<>());

    /**
     * What may define a hidden class there. A lookup from our module into another's never may, but it defines an ordinary class; that one,
     * at home in the package, gives its own. One for each package, as such a class stays as long as the game.
     */
    private static MethodHandles.Lookup beside(Class<?> parent) throws ReflectiveOperationException {
        synchronized (BESIDE) {
            for (Map.Entry<Class<?>, MethodHandles.Lookup> e : BESIDE.entrySet()) {
                if (e.getKey().getPackageName().equals(parent.getPackageName()) && e.getKey().getClassLoader() == parent.getClassLoader()) return e.getValue();
            }
            String handles = "java/lang/invoke/MethodHandles", back = "()L" + handles + "$Lookup;";
            ClassWriter w = new ClassWriter(0);
            w.visit(Opcodes.V21, Opcodes.ACC_SUPER | Opcodes.ACC_SYNTHETIC, parent.getPackageName().replace('.', '/') + "/Almighty$Beside", null, "java/lang/Object", null);
            MethodVisitor m = w.visitMethod(Opcodes.ACC_STATIC, "lookup", back, null, null);
            m.visitCode();
            m.visitMethodInsn(Opcodes.INVOKESTATIC, handles, "lookup", back, false);
            m.visitInsn(Opcodes.ARETURN);
            m.visitMaxs(1, 0);
            w.visitEnd();
            MethodHandles.Lookup in = MethodHandles.privateLookupIn(parent, MethodHandles.lookup());
            Method own = in.defineClass(w.toByteArray()).getDeclaredMethod("lookup");
            own.setAccessible(true);
            MethodHandles.Lookup full = (MethodHandles.Lookup) own.invoke(null);
            BESIDE.put(parent, full);
            return full;
        }
    }

    /** By name and descriptor, the nearest one; without those a class cannot replace. */
    private static Map<String, Method> overridable(Class<?> parent) {
        Map<String, Method> all = new LinkedHashMap<>();
        for (Class<?> c : Reach.family(parent)) {
            for (Method m : c.getDeclaredMethods()) {
                int mod = m.getModifiers();
                boolean near = Modifier.isPublic(mod) || Modifier.isProtected(mod) || !Modifier.isPrivate(mod) && c.getPackageName().equals(parent.getPackageName());
                if (Modifier.isStatic(mod) || !near || c == Object.class && !m.getName().matches("toString|equals|hashCode")) continue;
                Method nearer = all.putIfAbsent(m.getName() + Type.getMethodDescriptor(m), m);
                // An interface's default, where a class above only leaves it open.
                if (nearer != null && Modifier.isAbstract(nearer.getModifiers()) && !Modifier.isAbstract(mod) && nearer.getDeclaringClass().isInterface()) all.put(m.getName() + Type.getMethodDescriptor(m), m);
            }
        }
        all.values().removeIf(m -> Modifier.isFinal(m.getModifiers()) || m.isBridge());
        return all;
    }

    private static byte[] bytes(Class<?> parent, List<Method> methods) {
        String up = Type.getInternalName(parent);
        ClassWriter w = new ClassWriter(0);
        w.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_SYNTHETIC, up + "$Almighty", null, up, null);
        for (Constructor<?> k : parent.getDeclaredConstructors()) {
            if (Modifier.isPrivate(k.getModifiers()) || !Reach.open(k)) continue;
            String d = Type.getConstructorDescriptor(k);
            MethodVisitor m = w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", d, null, null);
            int size = arguments(m, k);
            m.visitMethodInsn(Opcodes.INVOKESPECIAL, up, "<init>", d, false);
            m.visitInsn(Opcodes.RETURN);
            m.visitMaxs(size, size);
        }
        for (int i = 0; i < methods.size(); i++) {
            Method of = methods.get(i);
            String d = Type.getMethodDescriptor(of);
            int back = Type.getReturnType(of).getOpcode(Opcodes.IRETURN);
            MethodVisitor m = w.visitMethod(of.getModifiers() & (Modifier.PUBLIC | Modifier.PROTECTED), of.getName(), d, null, null);
            int size = arguments(m, of);
            m.visitInvokeDynamicInsn("ask", "(L" + up + ";" + d.substring(1), LINK, i);
            m.visitInsn(back);
            m.visitMaxs(size + 2, size);
            if (Modifier.isAbstract(of.getModifiers())) continue;
            m = w.visitMethod(Opcodes.ACC_PUBLIC, "super$" + of.getName(), d, null, null);
            arguments(m, of);
            m.visitMethodInsn(Opcodes.INVOKESPECIAL, up, of.getName(), d, false);
            m.visitInsn(back);
            m.visitMaxs(size + 2, size);
        }
        w.visitEnd();
        return w.toByteArray();
    }

    /** Loads {@code this} and the arguments; how much room they take. */
    private static int arguments(MethodVisitor m, Executable of) {
        m.visitCode();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        int at = 1;
        for (Class<?> p : of.getParameterTypes()) {
            Type t = Type.getType(p);
            m.visitVarInsn(t.getOpcode(Opcodes.ILOAD), at);
            at += t.getSize();
        }
        return at;
    }

    private static final MethodHandle ASK;

    static {
        try {
            ASK = MethodHandles.lookup().findStatic(Extended.class, "ask", MethodType.methodType(Object.class, Data.class, int.class, MethodHandle.class, Object[].class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Called by the class made: links its method number {@code nr} to the program's function. */
    public static CallSite link(MethodHandles.Lookup in, String name, MethodType type, int nr) throws ReflectiveOperationException {
        Data d = MethodHandles.classData(in, "_", Data.class);
        Method m = d.methods.get(nr);
        MethodHandle parents = null;
        if (!Modifier.isAbstract(m.getModifiers())) {
            parents = in.findVirtual(in.lookupClass(), "super$" + m.getName(), type.dropParameterTypes(0, 1));
            parents = parents.asType(parents.type().generic()).asSpreader(Object[].class, parents.type().parameterCount());
        }
        return new ConstantCallSite(MethodHandles.insertArguments(ASK, 0, d, nr, parents).asCollector(Object[].class, type.parameterCount()).asType(type));
    }

    private static Object ask(Data d, int nr, MethodHandle parents, Object[] all) throws Throwable {
        Object[] args = java.util.Arrays.copyOfRange(all, 1, all.length);
        return d.asked.ask(d.functions.get(nr), d.methods.get(nr), all[0], args, parents == null ? null : parents.bindTo(all));
    }
}
