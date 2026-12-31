package ua.zentix.almighty.client.door;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Where a number is a place in the machine's memory. The game draws through native code and keeps raw addresses as plain
 * {@code long}s; a program that could choose one would write anywhere in the process, past every check in Java. So a method that
 * passes a {@code long} on to a class that works on raw memory is closed, and such a class itself may only be asked ({@link #asks}): its
 * other numbers are lengths and places it trusts. What its memory holds a program gets as a copy ({@link Bytes}). Read from each class as it is loaded.
 */
final class Addresses {
    private Addresses() {}

    private static final Pattern MEMORY = Pattern.compile("sun/misc/Unsafe|jdk/internal/.*|org/lwjgl/system/(MemoryUtil|JNI|MemoryStack|Pointer.*|libc/.*)|java/lang/foreign/.*");

    /** Classes that read or write raw memory, or have native code of their own. */
    private static final Set<String> RAW = ConcurrentHashMap.newKeySet();
    /** "name(descriptor)" of the methods of raw classes that take a long: by an interface the class itself does not show. */
    private static final Set<String> RAW_METHODS = ConcurrentHashMap.newKeySet();
    /** "owner.name(descriptor)" to the calls it may pass an address or a buffer on to. An empty name: straight to a native library. */
    private static final Map<String, List<String>> PASSES = new ConcurrentHashMap<>();
    private static final Set<String> PASSING_CLASSES = ConcurrentHashMap.newKeySet();
    private static final String NATIVE = "";
    /** Classes that hand something to a native library or to raw memory: a long given to one may be kept and go there later. */
    private static final Set<String> NEAR = ConcurrentHashMap.newKeySet();

    /** Of the raw classes: "owner.name(descriptor)" of what only asks, to the calls into the game it makes meanwhile. */
    private static final Map<String, List<String>> ASKS = new ConcurrentHashMap<>();
    /** "name(descriptor)" to the raw classes that have such a method: an object answers by its own, where its parent only asks. */
    private static final Map<String, Set<String>> HAVE = new ConcurrentHashMap<>();
    /** Every class to its parent and its interfaces. */
    private static final Map<String, List<String>> ABOVE = new ConcurrentHashMap<>();

    static void note(ClassNode node) {
        List<String> above = new ArrayList<>(node.interfaces);
        if (node.superName != null) above.add(node.superName);
        ABOVE.put(node.name, List.copyOf(above));
        boolean raw = false;
        for (MethodNode m : node.methods) {
            if ((m.access & Opcodes.ACC_NATIVE) != 0) raw = true;
            Set<String> to = new HashSet<>();
            for (AbstractInsnNode i : m.instructions) {
                if (!(i instanceof MethodInsnNode call)) continue;
                boolean number = takesLong(call.desc);
                if (number && MEMORY.matcher(call.owner).matches()) raw = true;
                else if (!number && !takesBuffer(call.desc)) continue;
                else if (call.owner.startsWith("org/lwjgl/")) to.add(NATIVE);
                else if (!Exits.library.test(call.owner)) to.add(call.owner + "." + call.name + call.desc);
            }
            if (!to.isEmpty()) {
                PASSES.put(node.name + "." + m.name + m.desc, List.copyOf(to));
                PASSING_CLASSES.add(node.name);
                if (to.contains(NATIVE)) NEAR.add(node.name);
            }
        }
        if (!raw) return;
        RAW.add(node.name);
        for (MethodNode m : node.methods) {
            if (quiet(m)) ASKS.put(node.name + "." + m.name + m.desc, calls(m));
            HAVE.computeIfAbsent(m.name + m.desc, k -> ConcurrentHashMap.newKeySet()).add(node.name);
        }
        NEAR.add(node.name);
        for (MethodNode m : node.methods) if (takesLong(m.desc) && !m.name.startsWith("<")) RAW_METHODS.add(m.name + m.desc);
    }

    private static boolean takesLong(String descriptor) {
        for (int i = 1; descriptor.charAt(i) != ')'; i++) {
            char c = descriptor.charAt(i);
            if (c == 'J') return true;
            if (c == 'L') i = descriptor.indexOf(';', i);
        }
        return false;
    }

    /** A buffer shorter than what the native side is told to fill is a way past its end. */
    private static boolean takesBuffer(String descriptor) {
        int buffer = descriptor.indexOf("Ljava/nio/");
        return buffer >= 0 && buffer < descriptor.indexOf(')');
    }

    /** Of the JDK, what only computes. */
    private static final Pattern PURE = Pattern.compile("java/lang/(Math|StrictMath|String|StringBuilder|Integer|Float|Double|Boolean|Byte|Short|Character|Enum)");

    /** Writes nothing, takes no address or buffer, gives a plain value, and calls no native code itself. */
    private static boolean quiet(MethodNode m) {
        if ((m.access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT)) != 0 || m.name.startsWith("<") || !plain(m.desc.substring(m.desc.indexOf(')') + 1)) || takesLong(m.desc) || takesBuffer(m.desc) || m.desc.contains("Ljava/lang/foreign/")) return false;
        for (AbstractInsnNode i : m.instructions) {
            int op = i.getOpcode();
            if (op == Opcodes.PUTFIELD || op == Opcodes.PUTSTATIC || op >= Opcodes.IASTORE && op <= Opcodes.SASTORE || i instanceof InvokeDynamicInsnNode) return false;
            if (i instanceof MethodInsnNode call && Exits.library.test(call.owner) && !PURE.matcher(call.owner).matches()) return false;
        }
        return true;
    }

    /** A number but no long, a truth value, a text. An array or a list could be one of addresses, and a program writes into those it holds. */
    static boolean plain(String type) {
        return type.equals("Ljava/lang/String;") || type.length() == 1 && !type.equals("J") && !type.equals("V");
    }

    private static List<String> calls(MethodNode m) {
        Set<String> to = new HashSet<>();
        for (AbstractInsnNode i : m.instructions) if (i instanceof MethodInsnNode call && !Exits.library.test(call.owner)) to.add(call.owner + "." + call.name + call.desc);
        return List.copyOf(to);
    }

    /** Is the method of a raw class a mere question: it and all it calls of the game, by whichever class below as well, write nothing and touch no memory? */
    static boolean asks(String owner, String name, String descriptor) {
        Deque<String> next = new ArrayDeque<>(List.of(owner + "." + name + descriptor));
        Set<String> been = new HashSet<>();
        while (!next.isEmpty()) {
            String m = next.poll();
            if (!been.add(m)) continue;
            List<String> to = ASKS.get(m);
            if (to == null || been.size() > FAR) return false;
            next.addAll(to);
            int dot = m.indexOf('.');
            for (String c : HAVE.getOrDefault(m.substring(dot + 1), Set.of())) if (below(c, m.substring(0, dot))) next.add(c + m.substring(dot));
        }
        return true;
    }

    private static boolean below(String owner, String top) {
        Deque<String> next = new ArrayDeque<>(ABOVE.getOrDefault(owner, List.of()));
        while (!next.isEmpty()) {
            String c = next.poll();
            if (c.equals(top)) return true;
            next.addAll(ABOVE.getOrDefault(c, List.of()));
        }
        return false;
    }

    static boolean raw(String owner) {
        return RAW.contains(owner);
    }

    /** Does a class pass longs on to raw memory? Then its own long fields may be addresses. */
    static boolean holds(String owner) {
        return raw(owner) || PASSING_CLASSES.contains(owner) && PASSES.keySet().stream().anyMatch(m -> m.startsWith(owner + ".") && reaches(m));
    }

    /** Does the method hand a number it may have been given to raw memory or to a native library? */
    static boolean reaches(String owner, String name, String descriptor) {
        if (!takesLong(descriptor) && !takesBuffer(descriptor)) return false; // it chooses its addresses itself
        return takesLong(descriptor) && NEAR.contains(owner) || RAW_METHODS.contains(name + descriptor) || reaches(owner + "." + name + descriptor);
    }

    private static final int FAR = 200;

    private static boolean reaches(String method) {
        Deque<String> next = new ArrayDeque<>(List.of(method));
        Set<String> been = new HashSet<>();
        while (!next.isEmpty()) {
            String m = next.poll();
            if (!been.add(m)) continue;
            if (been.size() > FAR) return true;
            for (String to : PASSES.getOrDefault(m, List.of())) {
                if (to.equals(NATIVE)) return true;
                int dot = to.indexOf('.');
                if (takesLong(to.substring(to.indexOf('('))) && NEAR.contains(to.substring(0, dot)) || RAW_METHODS.contains(to.substring(dot + 1))) return true;
                next.add(to);
            }
        }
        return false;
    }
}
