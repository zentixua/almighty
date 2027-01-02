package ua.zentix.almighty.client.door;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Where a number is a place in the machine's memory. The game draws through native code and keeps raw addresses as plain
 * {@code long}s; a program that could choose one would write anywhere in the process, past every check in Java. So a method that
 * passes a {@code long} on to a class that works on raw memory is closed, and such a class itself may only be asked ({@link #asks}): its
 * other numbers are lengths and places it trusts. A class that keeps such a number in a field of its own, a window's handle, say, is one of them
 * ({@link #handles}). What its memory holds a program gets as a copy ({@link Bytes}). Read from each class as it is loaded.
 */
final class Addresses {
    private Addresses() {}

    private static final Pattern MEMORY = Pattern.compile("sun/misc/Unsafe|jdk/internal/.*|org/lwjgl/system/(MemoryUtil|JNI|MemoryStack|Pointer.*|libc/.*)|java/lang/foreign/.*");

    /** Classes that read or write raw memory, have native code of their own, or keep a handle that native code goes by. */
    private static final Set<String> RAW = ConcurrentHashMap.newKeySet();
    /** "name(descriptor)" of the methods of raw classes that take a long: by an interface the class itself does not show. */
    private static final Set<String> RAW_METHODS = ConcurrentHashMap.newKeySet();
    /** "owner.name(descriptor)" to the calls it may pass an address or a buffer on to. An empty name: straight to a native library. */
    private static final Map<String, List<String>> PASSES = new ConcurrentHashMap<>();
    private static final Set<String> PASSING_CLASSES = ConcurrentHashMap.newKeySet();
    private static final String NATIVE = "";
    /** Classes that hand something to a native library or to raw memory: a long given to one may be kept and go there later. */
    private static final Set<String> NEAR = ConcurrentHashMap.newKeySet();

    /** "owner.name" of the fields whose number goes to native code as it stands, whoever hands it over. */
    private static final Set<String> HANDLES = ConcurrentHashMap.newKeySet();
    /** Classes a raw one takes arrays of numbers from: places and lengths it goes by. */
    private static final Set<String> MEASURES = ConcurrentHashMap.newKeySet();
    /** Counts what is learned: an answer given before may be another one after. */
    private static final AtomicInteger LEARNED = new AtomicInteger();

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
            boolean number = false;
            if ((m.access & Opcodes.ACC_NATIVE) != 0) raw = true;
            Set<String> to = new HashSet<>();
            for (AbstractInsnNode i : m.instructions) {
                if (!(i instanceof MethodInsnNode call)) continue;
                boolean takes = takesLong(call.desc);
                number |= takes && nativeCode(call.owner);
                if (takes && MEMORY.matcher(call.owner).matches()) raw = true;
                else if (!takes && !takesBuffer(call.desc)) continue;
                else if (call.owner.startsWith("org/lwjgl/")) to.add(NATIVE);
                else if (!Exits.library.test(call.owner)) to.add(call.owner + "." + call.name + call.desc);
            }
            if (!to.isEmpty()) {
                PASSES.put(node.name + "." + m.name + m.desc, List.copyOf(to));
                PASSING_CLASSES.add(node.name);
                if (to.contains(NATIVE) && NEAR.add(node.name)) LEARNED.incrementAndGet();
            }
            if (number && handles(node, m)) raw = true;
        }
        if (!raw) return;
        RAW.add(node.name);
        for (MethodNode m : node.methods) numbers(m, FEEDS);
        measures(node);
        for (MethodNode m : node.methods) {
            if (quiet(m)) ASKS.put(node.name + "." + m.name + m.desc, calls(m));
            HAVE.computeIfAbsent(m.name + m.desc, k -> ConcurrentHashMap.newKeySet()).add(node.name);
        }
        NEAR.add(node.name);
        for (MethodNode m : node.methods) if (takesLong(m.desc) && !m.name.startsWith("<")) RAW_METHODS.add(m.name + m.desc);
        LEARNED.incrementAndGet();
    }

    private static boolean nativeCode(String owner) {
        return owner.startsWith("org/lwjgl/") || MEMORY.matcher(owner).matches();
    }

    /** Notes the fields whose number the method hands to native code. Is one of them the class' own? */
    private static boolean handles(ClassNode node, MethodNode m) {
        boolean own = false;
        for (FieldInsnNode f : handed(node.name, m)) {
            NEAR.add(f.owner); // a number given to its constructor may go there
            if (HANDLES.add(f.owner + "." + f.name)) LEARNED.incrementAndGet();
            own |= f.owner.equals(node.name);
        }
        return own;
    }

    private static Set<FieldInsnNode> handed(String owner, MethodNode m) {
        Set<FieldInsnNode> from = new HashSet<>();
        try {
            Frame<SourceValue>[] frames = new Analyzer<>(new Origins()).analyze(owner, m);
            for (int i = 0; i < frames.length; i++) {
                if (frames[i] == null || !(m.instructions.get(i) instanceof MethodInsnNode call) || !nativeCode(call.owner)) continue;
                Type[] args = Type.getArgumentTypes(call.desc);
                for (int k = 0; k < args.length; k++) {
                    if (args[k].getSort() == Type.LONG) for (AbstractInsnNode x : frames[i].getStack(frames[i].getStackSize() - args.length + k).insns) field(x, from);
                }
            }
        } catch (AnalyzerException | RuntimeException | LinkageError e) {
            // Not to be followed: then every number it reads counts.
            for (AbstractInsnNode x : m.instructions) field(x, from);
        }
        return from;
    }

    private static void field(AbstractInsnNode x, Set<FieldInsnNode> to) {
        if (x instanceof FieldInsnNode f && f.desc.equals("J") && (f.getOpcode() == Opcodes.GETFIELD || f.getOpcode() == Opcodes.GETSTATIC) && !Exits.library.test(f.owner)) to.add(f);
    }

    /** Where a value came from, through whatever locals it went. */
    static final class Origins extends SourceInterpreter {
        Origins() {
            super(Opcodes.ASM9);
        }

        @Override
        public SourceValue copyOperation(AbstractInsnNode copy, SourceValue value) {
            return value;
        }
    }

    /** Whatever reckons, through locals and one after another, the last argument of such a call. */
    static Set<AbstractInsnNode> reckoned(String owner, MethodNode m, Predicate<MethodInsnNode> call) {
        Set<AbstractInsnNode> found = new HashSet<>();
        Deque<AbstractInsnNode> next = new ArrayDeque<>();
        for (AbstractInsnNode i : m.instructions) if (i instanceof MethodInsnNode c && call.test(c)) next.add(i);
        if (next.isEmpty()) return found;
        try {
            Frame<SourceValue>[] frames = new Analyzer<>(new Origins()).analyze(owner, m);
            while (!next.isEmpty()) {
                AbstractInsnNode i = next.poll();
                Frame<SourceValue> before = frames[m.instructions.indexOf(i)];
                if (before == null) continue;
                int operands = i instanceof MethodInsnNode || i.getOpcode() == Opcodes.L2I ? 1 : 2;
                for (int k = 1; k <= operands; k++) {
                    for (AbstractInsnNode x : before.getStack(before.getStackSize() - k).insns) if (reckons(x) && found.add(x)) next.add(x);
                }
            }
        } catch (AnalyzerException | RuntimeException | LinkageError e) {
            // Not to be followed: then every product in it counts.
            for (AbstractInsnNode x : m.instructions) if (x.getOpcode() == Opcodes.IMUL) found.add(x);
        }
        return found;
    }

    private static boolean reckons(AbstractInsnNode i) {
        return switch (i.getOpcode()) {
            case Opcodes.IMUL, Opcodes.IADD, Opcodes.ISUB, Opcodes.ISHL, Opcodes.L2I -> true;
            default -> false;
        };
    }

    private static void measures(ClassNode raw) {
        for (MethodNode m : raw.methods) {
            for (AbstractInsnNode i : m.instructions) {
                String owner = i instanceof MethodInsnNode c && numbers(c.desc.substring(c.desc.indexOf(')') + 1)) ? c.owner : i instanceof FieldInsnNode f && numbers(f.desc) ? f.owner : null;
                if (owner != null && !owner.equals(raw.name) && !Exits.library.test(owner)) MEASURES.add(owner);
            }
        }
    }

    private static boolean numbers(String type) {
        return type.length() == 2 && type.charAt(0) == '[';
    }

    /** Does a raw class go by the arrays of numbers this one keeps? Then a program gets a copy of them. */
    static boolean measures(String owner) {
        return MEASURES.contains(owner);
    }

    /** Is the field's number one that native code goes by? */
    static boolean handle(String owner, String name) {
        return HANDLES.contains(owner + "." + name);
    }

    static int learned() {
        return LEARNED.get();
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

    /** Is the method of a raw class a mere question: it and all it calls of the game, by a raw class below as well, write nothing and touch no memory? */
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

    // ---- numbers that shape raw memory ----

    /** "owner.name" and what follows of the fields and methods whose numbers a raw class works with: a size, an offset, a table of them. */
    private static final Set<String> FEEDS = ConcurrentHashMap.newKeySet();
    /** What those are made of in turn (by name, the classes), and how many there were as it was worked out: anew only after another raw class came, a few dozen small class files. */
    private static volatile Map<String, Set<String>> made = Map.of();
    private static volatile int madeOf;

    private static void numbers(MethodNode m, Set<String> to) {
        String kinds = WHOLE;
        for (AbstractInsnNode i : m.instructions) if (rounds(i)) kinds = ANY;
        for (AbstractInsnNode i : m.instructions) {
            if (i instanceof FieldInsnNode f && (f.getOpcode() == Opcodes.GETFIELD || f.getOpcode() == Opcodes.GETSTATIC) && number(f.desc, kinds) && !Exits.library.test(f.owner)) {
                to.add(f.owner + "." + f.name);
            } else if (i instanceof MethodInsnNode c && number(c.desc.substring(c.desc.indexOf(')') + 1), kinds) && !c.owner.startsWith("[") && !Exits.library.test(c.owner)) {
                to.add(c.owner + "." + c.name + c.desc);
            }
        }
    }

    /** Whole numbers, and with them those a method makes whole: elsewhere a fraction is a place or a colour, which goes into the memory and not about it. */
    private static final String WHOLE = "IJSBC", ANY = WHOLE + "FD";

    /** By itself, or by a method that takes a fraction and gives a whole number. */
    private static boolean rounds(AbstractInsnNode i) {
        int op = i.getOpcode();
        return op == Opcodes.F2I || op == Opcodes.F2L || op == Opcodes.D2I || op == Opcodes.D2L
                || i instanceof MethodInsnNode c && (c.desc.equals("(F)I") || c.desc.equals("(D)I") || c.desc.equals("(F)J") || c.desc.equals("(D)J"));
    }

    /** One of these kinds, or an array of them. */
    private static boolean number(String type, String kinds) {
        return type.length() <= 2 && kinds.indexOf(type.charAt(type.length() - 1)) >= 0;
    }

    /** Does raw memory's work go by this field or by what this method answers? */
    static boolean feeds(Member m) {
        return switch (m) {
            case Field f -> number(Type.getDescriptor(f.getType()), ANY) && feeds(f, f.getName());
            case Method e -> number(Type.getDescriptor(e.getReturnType()), ANY) && feeds(e, e.getName() + Type.getMethodDescriptor(e));
            default -> false;
        };
    }

    /** By that class, one above it or one below: the raw one names the class it knows, and the object answers with its own. */
    private static boolean feeds(Member m, String name) {
        String owner = Type.getInternalName(m.getDeclaringClass());
        for (String f : feeding().getOrDefault(name, Set.of())) if (f.equals(owner) || below(f, owner) || below(owner, f)) return true;
        return false;
    }

    private static Map<String, Set<String>> feeding() {
        if (madeOf == FEEDS.size()) return made;
        int of = FEEDS.size();
        Set<String> all = new HashSet<>();
        Deque<String> next = new ArrayDeque<>(FEEDS);
        Map<String, ClassNode> read = new HashMap<>();
        while (!next.isEmpty()) {
            String m = next.poll();
            if (!all.add(m) || m.indexOf('(') < 0) continue;
            String owner = m.substring(0, m.indexOf('.')), name = m.substring(m.indexOf('.') + 1);
            Set<String> to = new HashSet<>();
            // The class as its file has it: read again here, for what every method reads would be much to keep.
            for (MethodNode x : read.computeIfAbsent(owner, Addresses::file).methods) if ((x.name + x.desc).equals(name)) numbers(x, to);
            next.addAll(to);
        }
        Map<String, Set<String>> owners = new HashMap<>();
        for (String m : all) owners.computeIfAbsent(m.substring(m.indexOf('.') + 1), k -> new HashSet<>()).add(m.substring(0, m.indexOf('.')));
        made = owners;
        madeOf = of;
        return owners;
    }

    private static ClassNode file(String owner) {
        ClassNode node = new ClassNode();
        try (InputStream in = Addresses.class.getClassLoader().getResourceAsStream(owner + ".class")) {
            if (in != null) new ClassReader(in).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return node;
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
