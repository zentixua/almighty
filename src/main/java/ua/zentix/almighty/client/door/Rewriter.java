package ua.zentix.almighty.client.door;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.CodeSizeEvaluator;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Puts {@link Guard}'s questions into one class on its way from the loader into the JVM, after Mixin: the loaders' parts
 * ({@code neoforge/}, {@code fabric/}) call it for every class of the game and the mods. Only calls are added: stack
 * frames stay right, and the sizes are raised here, so the loader has nothing to compute again.
 */
public final class Rewriter implements Opcodes {
    private static final String GUARD = "ua/zentix/almighty/client/door/Guard", OBJECT = "java/lang/Object", STRING = "java/lang/String";
    private static final String OURS = GUARD.substring(0, GUARD.lastIndexOf('/') + 1);

    /** Every class that came this way. The door opens no other. */
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();
    private static final LongAdder NANOS = new LongAdder(), CHANGED = new LongAdder();
    /** Packages with a class that was loaded before the guard came: another mod's Mixin plugin and what it uses. */
    private static volatile Set<String> early = Set.of();

    /** Almighty's script engine has the whole computer: nothing held enters it. */
    private static final String SCRIPTS = "ua/zentix/almighty/script/";
    /** The JDK's shapes of a task. A class that is one carries its hold itself. */
    private static final Pattern TASK = Pattern.compile("java/lang/Runnable|java/util/concurrent/Callable|java/util/function/.*|kotlin/jvm/functions/.*"),
            TASK_CLASS = Pattern.compile("java/lang/Thread|java/util/TimerTask|java/util/concurrent/(ForkJoinTask|Recursive.*|FutureTask|CountedCompleter)|kotlin/jvm/internal/Lambda"),
            TASK_RUNS = Pattern.compile("run|call|get(As.*)?|accept|apply(As.*)?|test|invoke|compute|exec");
    private static final Pattern INPUT = Pattern.compile("net/minecraft/client/(MouseHandler\\.(onPress|onButton|onScroll|onMove|handleAccumulatedMovement)"
            + "|KeyboardHandler\\.(keyPress|charTyped|textEditing|preedit\\w*))");
    /** Where a mod learns who wrote to its socket. A packet it made itself names a place it was let to already. */
    private static final Pattern HEARD = Pattern.compile("java/net/DatagramPacket\\.get(Socket)?Address|java/nio/channels/DatagramChannel\\.receive");
    /**
     * Whole works of the game that a program may start and that start threads or read files of their own ({@link Guard#own}). A
     * Fabric event makes the one function that calls all its listeners anew at each new listener: made held, it would hold every mod's.
     */
    private static final Pattern OWN = Pattern.compile("net/minecraft/client/(Minecraft\\.(reloadResourcePacks|resizeDisplay|resizeGui|framebufferSizeChanged)|sounds/SoundEngine\\.(stopAll|reload))"
            + "|net/fabricmc/fabric/impl/base/event/ArrayBackedEvent\\.update");
    /** Where a window makes its widgets anew; the last one every window may have of its own. */
    private static final Pattern REBUILDS = Pattern.compile("(rebuildWidgets|repositionElements)\\(\\)V|(init|resize)\\((Lnet/minecraft/client/Minecraft;)?II\\)V");
    /** Whose field is the window on the screen: the latter from 26.3 on. */
    private static final Pattern WINDOW = Pattern.compile("net/minecraft/client/(Minecraft|gui/Gui)");
    /** What a question to the guard needs on the stack at most: its two texts, the array, that again with a number and a value. */
    private static final int DEEPER = 6;
    private static final Set<String> WITH_ARGS = Set.of("read", "network", "process", "reflect", "start", "define", "serialize", "clipboard");

    private final ClassNode node;
    /** Methods with a question to the guard of their own: they lead out of the game or carry the player's name, and no program stands in one. */
    private final Set<MethodNode> closed = new HashSet<>();
    private int bridges;
    private boolean changed;

    private Rewriter(ClassNode node) {
        this.node = node;
    }

    static boolean seen(String name) {
        return SEEN.contains(name);
    }

    /** As before the first class (tests): else the door would take the game for loaded. */
    static void forget() {
        SEEN.clear();
    }

    static int seen() {
        return SEEN.size();
    }

    static String cost() {
        return SEEN.size() + " classes seen, " + CHANGED + " changed, " + NANOS.sum() / 1_000_000 + " ms in all";
    }

    /**
     * Called once by the loader's part, in the game's own class loader, before the first class of the game.
     *
     * @param library is this class (internal name) one the loader does not hand to {@link #rewrite}?
     */
    public static void begin(Predicate<String> library) throws ClassNotFoundException {
        ClassLoader loader = Rewriter.class.getClassLoader();
        // The rewriter must not wait for its own classes while it works on the first one.
        for (String own : List.of("Exits", "Exits$Out", "Addresses", "Addresses$Origins", "Guard", "Hooks")) Class.forName(Rewriter.class.getPackageName() + "." + own, true, loader);
        Set<String> packages = new HashSet<>();
        for (Package p : loader.getDefinedPackages()) packages.add(p.getName().replace('.', '/'));
        early = Set.copyOf(packages);
        Exits.library = library;
    }

    /** Did the guard come in time? It stands when the game's own first class came through it. */
    static boolean stands() {
        return SEEN.contains("net/minecraft/client/Minecraft");
    }

    /** @return whether the class changed; it is noted as seen either way */
    public static boolean rewrite(ClassNode node) {
        // The door asks before it acts, and is no door to itself. A library one loader hands over and another does not is
        // judged by Exits on both.
        if (node.name.startsWith(OURS) || Exits.library.test(node.name)) return false;
        long start = System.nanoTime();
        Addresses.note(node);
        boolean changed = new Rewriter(node).all();
        SEEN.add(node.name);
        NANOS.add(System.nanoTime() - start);
        if (changed) CHANGED.increment();
        return changed;
    }

    /** No program stands in these: "owner.name(descriptor)". */
    private static final Set<String> CLOSED = ConcurrentHashMap.newKeySet();
    private static final Pattern NOBODY = Pattern.compile("<.*|.*\\$almighty\\$held");
    /** Bytes past which Java never compiles a method, and what the question takes at most beside its arguments. */
    private static final int HUGE = 8000, QUESTION = 40;

    /** Does the method of a class seen here begin with the question of {@link Hooks}? */
    static boolean point(Method m) {
        Class<?> c = m.getDeclaringClass();
        String owner = Type.getInternalName(c);
        return SEEN.contains(owner) && !BOX.matcher(owner).matches() && !Addresses.raw(owner) && !Modifier.isAbstract(m.getModifiers()) && !Modifier.isNative(m.getModifiers()) && !m.isBridge()
                && !NOBODY.matcher(m.getName()).matches() && !hands(m) && !CLOSED.contains(owner + "." + m.getName() + Type.getMethodDescriptor(m));
    }

    /** Classes whose making asks the guard what it is made of: their final fields stay as they were made. */
    private static final Set<String> ASKS = ConcurrentHashMap.newKeySet();

    static boolean asks(String owner) {
        return ASKS.contains(owner);
    }

    /** Almighty itself and the engine its programs run in, which the loader takes for a mod's library: a question at each of its small methods would only make every program slow. */
    static final Pattern BOX = Pattern.compile("(ua/zentix/almighty|run/endive|io/roastedroot)/.*");

    /** The question of {@link Hooks} at the start of every method. */
    private void points() {
        if (BOX.matcher(node.name).matches()) return;
        // Such a class trusts its own numbers, and the guard asks it for the size of an image: nobody answers in its place.
        if (Addresses.raw(node.name)) return;
        boolean isInterface = (node.access & ACC_INTERFACE) != 0, any = false;
        for (MethodNode m : node.methods) {
            if (m.instructions.size() == 0 || (m.access & ACC_BRIDGE) != 0 || NOBODY.matcher(m.name).matches()) continue;
            if (hands(m)) {
                HANDS.add(node.name + "." + m.name + m.desc);
                continue;
            }
            if (closed.contains(m) || (node.version & 0xffff) < V1_8 || tooLong(m)) {
                CLOSED.add(node.name + "." + m.name + m.desc);
                continue;
            }
            any = true;
            point(m, isInterface);
        }
        if (!any) return;
        if (!isInterface) node.fields.add(new FieldNode(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, Hooks.FIELD, "Z", null, null));
        changed = true;
    }

    /** Methods that only hand out a field: Java puts one in the place of its call, and a question would make that dearer all over the game. Who wants another answer writes the field. */
    private static final Set<String> HANDS = ConcurrentHashMap.newKeySet();

    static boolean hands(Method m) {
        return HANDS.contains(Type.getInternalName(m.getDeclaringClass()) + "." + m.getName() + Type.getMethodDescriptor(m));
    }

    private static boolean hands(MethodNode m) {
        boolean field = false;
        for (AbstractInsnNode i : m.instructions) {
            int op = i.getOpcode();
            if (op == GETFIELD || op == GETSTATIC) field = true;
            else if (op >= IRETURN && op <= ARETURN) return field;
            else if (op >= 0 && op != ALOAD && op != CHECKCAST) return false;
        }
        return false;
    }

    private static boolean tooLong(MethodNode m) {
        if (m.instructions.size() < 1000) return false;
        CodeSizeEvaluator size = new CodeSizeEvaluator(null);
        m.accept(size);
        int longest = size.getMaxSize() + QUESTION + 2 * Type.getArgumentTypes(m.desc).length;
        return longest > 65_000 || longest > HUGE && size.getMinSize() <= HUGE;
    }

    private void point(MethodNode m, boolean isInterface) {
        boolean isStatic = (m.access & ACC_STATIC) != 0;
        Type[] args = Type.getArgumentTypes(m.desc);
        // By its name alone where the class has one of that name: what is said of each method weighs on every player's memory.
        boolean only = node.methods.stream().filter(x -> x.name.equals(m.name)).count() == 1;
        Object[] about = only ? new Object[0] : new Object[]{Type.getMethodType(m.desc)};
        LabelNode body = new LabelNode();
        InsnList l = new InsnList();
        l.add(isInterface ? new FieldInsnNode(GETSTATIC, HOOKS, "interfaces", "Z") : new FieldInsnNode(GETSTATIC, node.name, Hooks.FIELD, "Z"));
        l.add(new JumpInsnNode(IFEQ, body));
        l.add(new InvokeDynamicInsnNode(m.name, "()Z", HERE, about));
        l.add(new JumpInsnNode(IFEQ, body));
        List<Object> locals = new ArrayList<>();
        int at = 0;
        if (!isStatic) {
            l.add(new VarInsnNode(ALOAD, at++));
            locals.add(node.name);
        }
        for (Type t : args) {
            l.add(new VarInsnNode(t.getOpcode(ILOAD), at));
            at += t.getSize();
            locals.add(frame(t));
        }
        // Its "this" as any object: so the types are texts that many classes share.
        l.add(new InvokeDynamicInsnNode(m.name, isStatic ? m.desc : "(L" + OBJECT + ";" + m.desc.substring(1), isStatic ? AROUND_STATIC : AROUND));
        l.add(new InsnNode(Type.getReturnType(m.desc).getOpcode(IRETURN)));
        l.add(body);
        // The frames that follow count from this one, which is the method's own beginning: written the way the others are.
        boolean whole = false;
        for (AbstractInsnNode i : m.instructions) {
            if (!(i instanceof FrameNode f)) continue;
            whole = f.type == F_NEW;
            break;
        }
        l.add(whole ? new FrameNode(F_NEW, locals.size(), locals.toArray(), 0, new Object[0]) : new FrameNode(F_SAME, 0, null, 0, null));
        for (AbstractInsnNode i = m.instructions.getFirst(); i != null && i.getOpcode() < 0; i = i.getNext()) {
            if (!(i instanceof FrameNode)) continue;
            l.add(new InsnNode(NOP)); // two frames never stand at one place
            break;
        }
        m.instructions.insert(l);
        m.maxStack = Math.max(m.maxStack, at + 1);
    }

    private static final String HOOKS = OURS + "Hooks";
    private static final String LINK = "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/MethodType;";
    private static final Handle HERE = new Handle(H_INVOKESTATIC, HOOKS, "here", LINK + "[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;", false),
            AROUND = new Handle(H_INVOKESTATIC, HOOKS, "around", LINK + ")Ljava/lang/invoke/CallSite;", false),
            AROUND_STATIC = new Handle(H_INVOKESTATIC, HOOKS, "aroundStatic", LINK + ")Ljava/lang/invoke/CallSite;", false);

    private boolean all() {
        for (MethodNode m : node.methods) sizes(m); // as it came: what is added below would not be followed
        for (MethodNode m : List.copyOf(node.methods)) references(m);
        List<MethodNode> own = switch (node.name) {
            case MEMORY -> memory();
            case MESH -> mesh();
            default -> List.of();
        };
        boolean task = (node.access & ACC_INTERFACE) == 0
                && (TASK_CLASS.matcher(node.superName).matches() || node.interfaces.stream().anyMatch(i -> TASK.matcher(i).matches()));
        for (MethodNode m : List.copyOf(node.methods)) {
            if (m.instructions.size() == 0) continue;
            calls(m);
            vanilla(m);
            m.maxStack += DEEPER;
            boolean constructor = m.name.equals("<init>"), isStatic = (m.access & ACC_STATIC) != 0;
            if (node.name.startsWith(SCRIPTS) && !m.name.startsWith("<")) atStart(m, new LdcInsnNode("closed"), new LdcInsnNode(node.name), ask("out", STRING, STRING));
            if (constructor && Guard.SPEECH.matcher(node.name.replace('/', '.')).matches()) {
                made(m, "said");
                ASKS.add(node.name);
            }
            if (task && constructor) {
                made(m, "mark");
            }
            if (!own.isEmpty() && m.name.matches("close|discard")) around(m, "back", "leave", 0);
            if (task && !constructor && !isStatic && TASK_RUNS.matcher(m.name).matches()) around(m, "enter", "leave", 0);
            if (!isStatic && OWN.matcher(node.name + "." + m.name).matches()) around(m, "own", "sent", 0);
            if (!isStatic && (REBUILDS.matcher(m.name + m.desc).matches() && (node.name.equals("net/minecraft/client/gui/screens/Screen") || m.name.equals("resize")))) around(m, "rebuild", "rebuilt", 0);
            if (!isStatic && INPUT.matcher(node.name + "." + m.name).matches()) around(m, "screen", "leave", 0);
        }
        points();
        node.methods.addAll(own);
        return changed;
    }

    /**
     * The size of a piece of a mesh's memory is reckoned without an overflow, in whichever class and through whatever locals: what is written
     * goes by the numbers it is made of.
     */
    private void sizes(MethodNode m) {
        for (AbstractInsnNode i : Addresses.reckoned(node.name, m, c -> c.owner.equals(MEMORY) && c.name.equals("reserve") && c.desc.equals("(I)J"))) {
            m.instructions.set(i, switch (i.getOpcode()) {
                case IMUL -> new MethodInsnNode(INVOKESTATIC, "java/lang/Math", "multiplyExact", "(II)I", false);
                case IADD -> new MethodInsnNode(INVOKESTATIC, "java/lang/Math", "addExact", "(II)I", false);
                case ISUB -> new MethodInsnNode(INVOKESTATIC, "java/lang/Math", "subtractExact", "(II)I", false);
                case L2I -> new MethodInsnNode(INVOKESTATIC, "java/lang/Math", "toIntExact", "(J)I", false);
                default -> new MethodInsnNode(INVOKESTATIC, GUARD, "shifted", "(II)I", false);
            });
            changed = true;
        }
    }

    // ---- the memory a mesh is written into: its writer goes by numbers a program can have chosen, and by a place that can have moved ----

    private static final String MEMORY = "com/mojang/blaze3d/vertex/ByteBufferBuilder", MESH = "com/mojang/blaze3d/vertex/BufferBuilder";
    /** Our fields there: how often the memory moved or was given back; the thread that last took a piece; how often it had moved when the mesh got its place. */
    private static final String MOVED = "almighty$moved", TAKER = "almighty$taker", SINCE = "almighty$since";
    /** Our methods there: a piece behind another one; the place of the vertex, read and written. */
    private static final String BEHIND = "almighty$behind", PLACE = "almighty$place";
    /** More memory than was asked for. A vertex' last part may be written longer than its layout says, by less than this. */
    private static final long SPARE = 16;

    private boolean has(String... fields) {
        return Arrays.stream(fields).allMatch(name -> node.fields.stream().anyMatch(f -> f.name.equals(name)));
    }

    /** The memory itself: every piece taken is asked about ({@link Guard#piece}), and its moves are counted. */
    private List<MethodNode> memory() {
        if (!has("pointer", "writeOffset")) return List.of();
        String offset = node.fields.stream().filter(f -> f.name.equals("writeOffset")).findFirst().orElseThrow().desc;
        node.fields.add(new FieldNode(ACC_PUBLIC | ACC_SYNTHETIC, MOVED, "I", null, null));
        node.fields.add(new FieldNode(ACC_PRIVATE | ACC_SYNTHETIC, TAKER, "J", null, null));
        for (MethodNode m : node.methods) {
            for (AbstractInsnNode i : m.instructions.toArray()) {
                if (i instanceof MethodInsnNode c && c.owner.equals("org/lwjgl/system/MemoryUtil$MemoryAllocator") && c.name.matches("malloc|realloc")) m.instructions.insertBefore(i, list(new LdcInsnNode(SPARE), new InsnNode(LADD)));
            }
            if (m.name.equals("<init>")) made(m, "memory");
            if (m.name.matches("resize|close")) {
                m.instructions.insert(list(new VarInsnNode(ALOAD, 0), new InsnNode(DUP), field(GETFIELD, MOVED, "I"), new InsnNode(ICONST_1), new InsnNode(IADD), field(PUTFIELD, MOVED, "I")));
            }
            if (m.name.equals("reserve") && m.desc.equals("(I)J")) {
                InsnList l = list(new VarInsnNode(ALOAD, 0), field(GETFIELD, "pointer", "J"));
                l.add(offset(offset));
                l.add(list(new VarInsnNode(ILOAD, 1), new VarInsnNode(ALOAD, 0), field(GETFIELD, TAKER, "J"), new MethodInsnNode(INVOKESTATIC, GUARD, "piece", "(JJIJ)J", false),
                        new VarInsnNode(ALOAD, 0), new InsnNode(DUP_X2), new InsnNode(POP), field(PUTFIELD, TAKER, "J")));
                // 1.21.1 adds the two up as ints, without a thought of an overflow.
                if (offset.equals("I")) l.add(list(new VarInsnNode(ALOAD, 0), field(GETFIELD, "writeOffset", "I"), new VarInsnNode(ILOAD, 1), new MethodInsnNode(INVOKESTATIC, "java/lang/Math", "addExact", "(II)I", false), new InsnNode(POP)));
                m.instructions.insert(l);
            }
        }
        MethodNode behind = new MethodNode(ACC_PUBLIC | ACC_SYNTHETIC, BEHIND, "(I)J", null, null);
        behind.instructions.add(offset(offset));
        behind.instructions.add(list(new VarInsnNode(ILOAD, 1), new MethodInsnNode(INVOKESTATIC, GUARD, "behind", "(JI)V", false),
                new VarInsnNode(ALOAD, 0), new VarInsnNode(ILOAD, 1), new MethodInsnNode(INVOKEVIRTUAL, node.name, "reserve", "(I)J", false), new InsnNode(LRETURN)));
        behind.visitMaxs(3, 2);
        changed = true;
        return List.of(behind);
    }

    private InsnList offset(String type) {
        InsnList l = list(new VarInsnNode(ALOAD, 0), field(GETFIELD, "writeOffset", type));
        if (type.equals("I")) l.add(new InsnNode(I2L));
        return l;
    }

    /** Its writer: the place it writes to is still the memory's ({@link Guard#still}), and each part of a vertex lies in the vertex ({@link Guard#within}). */
    private List<MethodNode> mesh() {
        if (!has("vertexPointer", "vertexSize", "buffer")) return List.of();
        node.fields.add(new FieldNode(ACC_PRIVATE | ACC_SYNTHETIC, SINCE, "I", null, null));
        for (MethodNode m : node.methods) {
            if (m.name.startsWith("<") || (m.access & ACC_STATIC) != 0) continue; // a constructor has no memory yet
            for (AbstractInsnNode i : m.instructions.toArray()) {
                if (i instanceof FieldInsnNode f && f.owner.equals(node.name) && f.name.equals("vertexPointer")) {
                    m.instructions.set(i, new MethodInsnNode(INVOKESPECIAL, node.name, PLACE, f.getOpcode() == GETFIELD ? "()J" : "(J)V", false));
                } else if (i.getOpcode() == IALOAD || i instanceof MethodInsnNode c && c.name.equals("offset") && c.desc.equals("()I")) {
                    m.instructions.insert(i, list(new VarInsnNode(ALOAD, 0), field(GETFIELD, "vertexSize", "I"), new MethodInsnNode(INVOKESTATIC, GUARD, "within", "(II)I", false)));
                } else if (m.name.equals("endLastVertex") && i instanceof MethodInsnNode c && c.owner.equals(MEMORY) && c.name.equals("reserve")) {
                    c.name = BEHIND; // a copy of the vertex before it
                }
            }
        }
        FieldInsnNode moved = new FieldInsnNode(GETFIELD, MEMORY, MOVED, "I");
        MethodNode read = new MethodNode(ACC_PRIVATE | ACC_SYNTHETIC, PLACE, "()J", null, null), write = new MethodNode(ACC_PRIVATE | ACC_SYNTHETIC, PLACE, "(J)V", null, null);
        read.instructions.add(list(new VarInsnNode(ALOAD, 0), field(GETFIELD, "vertexPointer", "J"), new VarInsnNode(ALOAD, 0), field(GETFIELD, "buffer", "L" + MEMORY + ";"), moved.clone(null),
                new VarInsnNode(ALOAD, 0), field(GETFIELD, SINCE, "I"), new MethodInsnNode(INVOKESTATIC, GUARD, "still", "(JII)J", false), new InsnNode(LRETURN)));
        read.visitMaxs(4, 1);
        write.instructions.add(list(new VarInsnNode(ALOAD, 0), new VarInsnNode(LLOAD, 1), field(PUTFIELD, "vertexPointer", "J"),
                new VarInsnNode(ALOAD, 0), new VarInsnNode(ALOAD, 0), field(GETFIELD, "buffer", "L" + MEMORY + ";"), moved, field(PUTFIELD, SINCE, "I"), new InsnNode(RETURN)));
        write.visitMaxs(3, 3);
        changed = true;
        return List.of(read, write);
    }

    private FieldInsnNode field(int op, String name, String type) {
        return new FieldInsnNode(op, node.name, name, type);
    }

    /** The few places of the game itself where a program's doing takes on the player's name or outlives the call. */
    private void vanilla(MethodNode m) {
        if (m.name.equals("<init>") && LINES.matcher(node.name).matches()) ASKS.add(node.name);
        switch (node.name) {
            case "net/minecraft/network/Connection" -> {
                if (m.name.equals("send") && m.desc.startsWith("(Lnet/minecraft/network/protocol/Packet;")) around(m, "packet", "sent", 1);
            }
            case "net/minecraft/client/gui/screens/Screen", "net/minecraft/client/gui/screens/ChatScreen" -> {
                if (m.name.equals("<init>") && node.name.endsWith("/Screen")) made(m, "mark");
                if (m.name.equals("handleComponentClicked") && m.desc.startsWith("(Lnet/minecraft/network/chat/Style;")) around(m, "clicked", "leave", 1);
            }
            case "net/minecraft/client/multiplayer/ClientPacketListener" -> {
                if (m.name.matches("sendChat|sendCommand") && m.desc.endsWith(")V")) around(m, "line", "leave", 0);
            }
            case "net/minecraft/client/gui/components/ChatComponent" -> {
                if (m.name.equals("addRecentChat")) around(m, "kept", "leave", 0);
                if (m.name.equals("saveAsDraft")) around(m, "draft", "leave", 0);
            }
            case "net/minecraft/client/CommandHistory" -> {
                if (m.name.equals("addCommand")) around(m, "kept", "leave", 0);
            }
            // What Tab offers in the chat; the server's word comes by the same way, not held.
            case "net/minecraft/client/multiplayer/ClientSuggestionProvider", "net/minecraft/client/multiplayer/ClientSuggestionContext" -> {
                if (m.name.equals("modifyCustomCompletions")) atStart(m, new VarInsnNode(ALOAD, 0), ask("lines", OBJECT));
            }
            case "net/minecraft/network/chat/Style" -> {
                for (AbstractInsnNode i : m.instructions.toArray()) {
                    if (!(i instanceof FieldInsnNode f) || f.getOpcode() != PUTFIELD || !f.name.equals("insertion")) continue;
                    m.instructions.insertBefore(i, new MethodInsnNode(INVOKESTATIC, GUARD, "insertion", "(L" + STRING + ";)L" + STRING + ";", false));
                    changed = true;
                }
            }
            case "net/minecraft/client/gui/components/ChatComponent$Draft", "net/minecraft/client/gui/components/ChatComponent$State" -> {
                if (m.name.equals("<init>")) made(m, "lines");
            }
            case "net/minecraft/client/gui/font/TextFieldHelper" -> { // a sign's and a book's, where there is one
                if (m.name.equals("insertText")) atStart(m, new VarInsnNode(ALOAD, 0), new InsnNode(ACONST_NULL), ask("typed", OBJECT, OBJECT));
            }
            case "net/minecraft/client/gui/components/EditBox", "net/minecraft/client/gui/components/MultilineTextField" -> {
                for (AbstractInsnNode i : m.instructions.toArray()) {
                    if (!(i instanceof FieldInsnNode f) || f.getOpcode() != PUTFIELD || !f.name.equals("value") || m.name.equals("<init>")) continue;
                    m.instructions.insertBefore(i, list(new InsnNode(DUP2), ask("typed", OBJECT, OBJECT)));
                    changed = true;
                }
            }
            case "net/minecraft/network/chat/ClickEvent" -> { // up to 1.21.4 one class, its action the first value
                if (m.name.equals("<init>")) atStart(m, new VarInsnNode(ALOAD, 1), ask("click", OBJECT));
                if (m.name.equals("<init>")) made(m, "mark");
            }
            case "net/minecraft/network/chat/ClickEvent$SuggestCommand" -> {
                if (m.name.equals("<init>")) made(m, "mark");
            }
            case "net/minecraft/network/chat/ClickEvent$RunCommand", "net/minecraft/network/chat/ClickEvent$Custom", "net/minecraft/network/chat/ClickEvent$ShowDialog" -> {
                if (m.name.equals("<init>")) atStart(m, new LdcInsnNode(node.name.substring(node.name.indexOf('$') + 1)), ask("click", OBJECT));
            }
            case "com/mojang/blaze3d/vertex/VertexFormat", "com/mojang/renderpearl/api/vertex/VertexFormat" -> { // whoever writes vertices goes by it, other mods too
                if (!m.name.equals("<init>")) break;
                ASKS.add(node.name);
                int at = 1;
                for (Type t : Type.getArgumentTypes(m.desc)) {
                    if (t.getSort() == Type.INT) break;
                    at++;
                }
                atStart(m, new VarInsnNode(ALOAD, at - 1), new VarInsnNode(ILOAD, at), new MethodInsnNode(INVOKESTATIC, GUARD, "layout", "(Ljava/util/List;I)V", false));
            }
            case "com/mojang/blaze3d/vertex/MeshData$SortState" -> { // it writes one after the other what a sorter, which anyone may be, has answered
                for (AbstractInsnNode i : m.instructions.toArray()) {
                    if (!(i instanceof MethodInsnNode c) || !c.name.equals("sort") || !c.owner.equals("com/mojang/blaze3d/vertex/VertexSorting")) continue;
                    String points = c.desc.substring(1, c.desc.indexOf(')'));
                    m.instructions.insert(i, list(new VarInsnNode(ALOAD, 0), field(GETFIELD, "centroids", points), new MethodInsnNode(INVOKESTATIC, GUARD, "sorted", "([IL" + OBJECT + ";)[I", false)));
                    changed = true;
                }
            }
            case "com/mojang/blaze3d/platform/NativeImage" -> { // whose it is to give back (Bytes.close)
                if (m.name.equals("<init>")) made(m, "mine");
                // In the middle of its pixels it asks a function, which anyone may be: it keeps its memory until then.
                if (m.desc.contains("Ljava/util/function/IntUnaryOperator;")) {
                    m.access |= ACC_SYNCHRONIZED;
                    around(m, "walk", "walked", 0);
                }
                if (m.name.equals("close") && m.desc.equals("()V")) atStart(m, new VarInsnNode(ALOAD, 0), ask("closing", OBJECT));
                // It frees first and forgets the place after: Bytes, on the client thread, must not read between the two.
                if (m.name.equals("close") && m.desc.equals("()V")) {
                    m.access |= ACC_SYNCHRONIZED;
                    changed = true;
                }
                // 26.x hands these to the card without asking whether the image still has its memory.
                if (m.name.matches("getPointer|getPixelBytes")) atStart(m, new VarInsnNode(ALOAD, 0), new MethodInsnNode(INVOKESPECIAL, node.name, "checkAllocated", "()V", false));
                // 1.21.1 trusts sizes that come from elsewhere: a render target's, a sprite's.
                if (m.name.equals("downloadTexture") && m.desc.equals("(IZ)V")) sizes(m, "whole", 0, 1);
                if (m.name.equals("_upload") && m.desc.startsWith("(IIIIIII")) sizes(m, "part", 0, 4, 5, 6, 7);
            }
            case "com/mojang/blaze3d/opengl/GlCommandEncoder" -> { // 26.1: its caller adds the numbers up without a thought of an overflow
                if (m.name.equals("writeToTexture") && m.desc.endsWith("Lcom/mojang/blaze3d/platform/NativeImage;IIIIIIII)V")) sizes(m, "part", 2, 9, 10, 7, 8);
            }
            case "net/minecraft/client/User" -> {
                for (AbstractInsnNode i : m.instructions.toArray()) {
                    if (i instanceof FieldInsnNode f && f.getOpcode() == GETFIELD && f.name.equals("accessToken")) {
                        m.instructions.insert(i, new MethodInsnNode(INVOKESTATIC, GUARD, "token", "(L" + STRING + ";)L" + STRING + ";", false));
                        closed.add(m);
                        changed = true;
                    }
                }
            }
            default -> { }
        }
    }

    private static final Pattern LINES = Pattern.compile("net/minecraft/(network/chat/(Style|ClickEvent.*)|client/gui/components/ChatComponent\\$.*)");

    private static String packageOf(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? "" : name.substring(0, slash);
    }

    private void atStart(MethodNode m, AbstractInsnNode... first) {
        m.instructions.insert(list(first));
        closed.add(m);
        changed = true;
    }

    /** Shows the guard the width and height of the image in that place, and these numbers the method was given, before anything else. */
    private void sizes(MethodNode m, String question, int image, int... numbers) {
        String type = "com/mojang/blaze3d/platform/NativeImage";
        InsnList l = list(new VarInsnNode(ALOAD, image), new MethodInsnNode(INVOKEVIRTUAL, type, "getWidth", "()I", false),
                new VarInsnNode(ALOAD, image), new MethodInsnNode(INVOKEVIRTUAL, type, "getHeight", "()I", false));
        for (int n : numbers) l.add(new VarInsnNode(ILOAD, n));
        l.add(new MethodInsnNode(INVOKESTATIC, GUARD, question, "(" + "I".repeat(numbers.length + 2) + ")V", false));
        m.instructions.insert(l);
        changed = true;
    }

    /**
     * Hands the object a constructor makes to the guard, right after the call of {@code super(...)} or {@code this(...)}. Not at the
     * end: in the game as Mojang ships it the last frames leave {@code this} out, or its place holds another value by then. A
     * development run compiles the game anew and would not show it.
     */
    private void made(MethodNode m, String question) {
        int open = 0;
        for (AbstractInsnNode i : m.instructions.toArray()) {
            if (i.getOpcode() == NEW) open++;
            else if (i instanceof MethodInsnNode c && c.getOpcode() == INVOKESPECIAL && c.name.equals("<init>") && open-- == 0) {
                m.instructions.insert(i, list(new VarInsnNode(ALOAD, 0), ask(question, OBJECT)));
                changed = true;
                return;
            }
        }
    }

    // ---- calls ----

    private void calls(MethodNode m) {
        int free = -1;
        for (AbstractInsnNode i : m.instructions.toArray()) {
            if (i instanceof InvokeDynamicInsnNode made) {
                // In a class' own start the lambdas are the game's constants.
                if (made.bsm.getOwner().equals("java/lang/invoke/LambdaMetafactory") && !m.name.equals("<clinit>")) {
                    m.instructions.insert(i, list(new MethodInsnNode(INVOKESTATIC, GUARD, "carry", "(L" + OBJECT + ";)L" + OBJECT + ";", false),
                            new TypeInsnNode(CHECKCAST, Type.getReturnType(made.desc).getInternalName())));
                    changed = true;
                }
                continue;
            }
            if (i instanceof FieldInsnNode f && f.getOpcode() == PUTFIELD && f.desc.equals("Lnet/minecraft/client/gui/screens/Screen;") && WINDOW.matcher(f.owner).matches()) {
                // However a window comes to stand there: the loader has ways of its own past setScreen.
                m.instructions.insertBefore(i, list(new InsnNode(DUP), ask("shown", OBJECT)));
                changed = true;
                continue;
            }
            if (!(i instanceof MethodInsnNode call) || call.owner.startsWith("[") || call.owner.startsWith(OURS)) continue;
            boolean isStatic = call.getOpcode() == INVOKESTATIC, constructor = call.name.equals("<init>");
            String kind;
            if (Exits.library.test(call.owner)) {
                kind = Exits.kind(call.owner, call.name, call.desc);
            } else {
                if (early.contains(packageOf(call.owner)) && !call.owner.equals(node.name)) {
                    m.instructions.insertBefore(i, list(new LdcInsnNode(call.owner), ask("unseen", STRING)));
                    changed = true;
                }
                // Inherited from the JDK, perhaps: that shows by the object, not by the name.
                kind = isStatic ? null : call.name.equals("start") && call.desc.equals("()V") ? "start" : call.name.equals("defineClass") ? "define" : null;
            }
            if (HEARD.matcher(call.owner + "." + call.name).matches()) {
                m.instructions.insert(i, list(new InsnNode(DUP), ask("heard", OBJECT)));
                changed = true;
            }
            Type[] args = Type.getArgumentTypes(call.desc);
            boolean hands = kind == null && (Exits.hands(call.owner) && !constructor || call.owner.equals("java/lang/Thread") && constructor)
                    && Arrays.stream(args).anyMatch(Rewriter::task);
            if (kind == null && !hands) continue;
            changed = true;
            if (kind != null && !kind.equals("start")) closed.add(m);
            String what = call.owner + "." + call.name;
            if (!hands && !WITH_ARGS.contains(kind)) {
                m.instructions.insertBefore(i, list(new LdcInsnNode(kind), new LdcInsnNode(what), ask("out", STRING, STRING)));
                continue;
            }
            if (free < 0) free = firstFree(m);
            m.instructions.insertBefore(i, shown(m, call, args, free, hands ? null : kind, what));
        }
    }

    /** The arguments go into fresh locals, are shown to the guard (or, on the way to another thread, wrapped by it), and come back. */
    private InsnList shown(MethodNode m, MethodInsnNode call, Type[] args, int free, String kind, String what) {
        boolean constructor = call.name.equals("<init>"), self = call.getOpcode() != INVOKESTATIC && !constructor;
        List<Type> on = new ArrayList<>();
        if (self) on.add(Type.getObjectType(call.owner));
        on.addAll(List.of(args));
        int[] at = new int[on.size()];
        int next = free;
        for (int k = 0; k < at.length; k++) {
            at[k] = next;
            next += on.get(k).getSize();
        }
        m.maxLocals = Math.max(m.maxLocals, next);
        InsnList l = new InsnList();
        for (int k = at.length - 1; k >= 0; k--) l.add(new VarInsnNode(on.get(k).getOpcode(ISTORE), at[k]));
        if (kind != null) {
            l.add(new LdcInsnNode(kind));
            l.add(new LdcInsnNode(what));
            l.add(new LdcInsnNode(at.length));
            l.add(new TypeInsnNode(ANEWARRAY, OBJECT));
            for (int k = 0; k < at.length; k++) {
                boolean number = on.get(k).getSort() == Type.INT; // a port, say
                if (on.get(k).getSort() < Type.ARRAY && !number) continue;
                l.add(new InsnNode(DUP));
                l.add(new LdcInsnNode(k));
                l.add(new VarInsnNode(on.get(k).getOpcode(ILOAD), at[k]));
                if (number) l.add(new MethodInsnNode(INVOKESTATIC, "java/lang/Integer", "valueOf", "(I)Ljava/lang/Integer;", false));
                l.add(new InsnNode(AASTORE));
            }
            l.add(new MethodInsnNode(INVOKESTATIC, GUARD, "out", "(L" + STRING + ";L" + STRING + ";[L" + OBJECT + ";)V", false));
        }
        for (int k = 0; k < at.length; k++) {
            l.add(new VarInsnNode(on.get(k).getOpcode(ILOAD), at[k]));
            if (kind == null && task(on.get(k)) && (k > 0 || !self)) {
                l.add(new LdcInsnNode(on.get(k)));
                l.add(new MethodInsnNode(INVOKESTATIC, GUARD, "task", "(L" + OBJECT + ";Ljava/lang/Class;)L" + OBJECT + ";", false));
                l.add(new TypeInsnNode(CHECKCAST, on.get(k).getInternalName()));
            }
        }
        return l;
    }

    private static boolean task(Type t) {
        return t.getSort() == Type.OBJECT && !t.getInternalName().equals("java/lang/Thread") && (TASK.matcher(t.getInternalName()).matches() || TASK_CLASS.matcher(t.getInternalName()).matches());
    }

    /** A reference straight to a way out (Files::delete) becomes a small method of the class, whose call is then guarded like any. */
    private void references(MethodNode m) {
        for (AbstractInsnNode i : m.instructions) {
            if (!(i instanceof InvokeDynamicInsnNode made)) continue;
            for (int k = 0; k < made.bsmArgs.length; k++) {
                if (!(made.bsmArgs[k] instanceof Handle to) || to.getTag() < H_INVOKEVIRTUAL || !Exits.library.test(to.getOwner())) continue;
                if (Exits.kind(to.getOwner(), to.getName(), to.getDesc()) == null && !Exits.hands(to.getOwner())) continue;
                MethodNode bridge = bridge(to, Type.getArgumentTypes(made.desc));
                node.methods.add(bridge);
                changed = true;
                made.bsmArgs[k] = new Handle(H_INVOKESTATIC, node.name, bridge.name, bridge.desc, (node.access & ACC_INTERFACE) != 0);
            }
        }
    }

    /** @param captured the values the reference holds already: a static method must name their very types, a subclass of the owner's, say */
    private MethodNode bridge(Handle to, Type[] captured) {
        boolean isStatic = to.getTag() == H_INVOKESTATIC, constructor = to.getTag() == H_NEWINVOKESPECIAL;
        Type owner = Type.getObjectType(to.getOwner()), returns = constructor ? owner : Type.getReturnType(to.getDesc());
        List<Type> args = new ArrayList<>();
        if (!isStatic && !constructor) args.add(owner);
        args.addAll(List.of(Type.getArgumentTypes(to.getDesc())));
        for (int i = 0; i < captured.length && i < args.size(); i++) args.set(i, captured[i]);
        MethodNode b = new MethodNode(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, "almighty$guarded$" + bridges++, Type.getMethodDescriptor(returns, args.toArray(Type[]::new)), null, null);
        if (constructor) {
            b.visitTypeInsn(NEW, to.getOwner());
            b.visitInsn(DUP);
        }
        int at = 0;
        for (Type t : args) {
            b.visitVarInsn(t.getOpcode(ILOAD), at);
            at += t.getSize();
        }
        b.visitMethodInsn(isStatic ? INVOKESTATIC : constructor ? INVOKESPECIAL : to.isInterface() ? INVOKEINTERFACE : INVOKEVIRTUAL,
                to.getOwner(), to.getName(), to.getDesc(), to.isInterface());
        b.visitInsn(returns.getOpcode(IRETURN));
        b.visitMaxs(at + 2, at);
        return b;
    }

    /** The method moves aside, and a small one in its place asks the guard before it, about one of its values, and tells it after. */
    private void around(MethodNode m, String before, String after, int about) {
        MethodNode outer = new MethodNode(m.access & ~ACC_SYNCHRONIZED, m.name, m.desc, m.signature, m.exceptions.toArray(String[]::new));
        outer.visibleAnnotations = m.visibleAnnotations;
        m.visibleAnnotations = null;
        m.name += "$almighty$held";
        m.access = m.access & ~(ACC_PUBLIC | ACC_PROTECTED | ACC_BRIDGE | ACC_FINAL) | ACC_PRIVATE | ACC_SYNTHETIC;
        m.signature = null;
        Type[] args = Type.getArgumentTypes(m.desc);
        Type returns = Type.getReturnType(m.desc);
        int entered = 1;
        for (Type t : args) entered += t.getSize();
        Label from = new Label(), to = new Label(), thrown = new Label();
        outer.visitCode();
        outer.visitTryCatchBlock(from, to, thrown, null);
        outer.visitVarInsn(ALOAD, about);
        outer.visitMethodInsn(INVOKESTATIC, GUARD, before, "(L" + OBJECT + ";)I", false);
        outer.visitVarInsn(ISTORE, entered);
        List<Object> locals = new ArrayList<>(List.of(node.name));
        for (Type t : args) locals.add(frame(t));
        locals.add(INTEGER);
        if (Set.of("packet", "line", "kept", "draft", "back").contains(before)) {
            Label go = new Label();
            outer.visitVarInsn(ILOAD, entered);
            outer.visitIntInsn(BIPUSH, Guard.DROP);
            outer.visitJumpInsn(IF_ICMPNE, go);
            outer.visitInsn(RETURN);
            outer.visitLabel(go);
            outer.visitFrame(F_NEW, locals.size(), locals.toArray(), 0, new Object[0]);
        }
        outer.visitLabel(from);
        outer.visitVarInsn(ALOAD, 0);
        int at = 1;
        for (Type t : args) {
            outer.visitVarInsn(t.getOpcode(ILOAD), at);
            at += t.getSize();
        }
        outer.visitMethodInsn(INVOKESPECIAL, node.name, m.name, m.desc, (node.access & ACC_INTERFACE) != 0);
        outer.visitLabel(to);
        outer.visitVarInsn(ILOAD, entered);
        outer.visitMethodInsn(INVOKESTATIC, GUARD, after, "(I)V", false);
        outer.visitInsn(returns.getOpcode(IRETURN));
        outer.visitLabel(thrown);
        outer.visitFrame(F_NEW, locals.size(), locals.toArray(), 1, new Object[]{"java/lang/Throwable"});
        outer.visitVarInsn(ILOAD, entered);
        if (before.equals("screen") || before.equals("rebuild")) { // nobody above a key, a click or a layout would handle a refusal, and the game would end
            outer.visitMethodInsn(INVOKESTATIC, GUARD, before.equals("screen") ? "refused" : "unlaid", "(Ljava/lang/Throwable;I)V", false);
            outer.visitInsn(RETURN);
        } else {
            outer.visitMethodInsn(INVOKESTATIC, GUARD, after, "(I)V", false);
            outer.visitInsn(ATHROW);
        }
        outer.visitMaxs(entered + 3, entered + 1);
        outer.visitEnd();
        node.methods.add(outer);
        // Around a task or a window laid out anew the program may stand; the others are where the player's name and the computer begin.
        if (closed.contains(m) || !Set.of("enter", "rebuild").contains(before)) closed.add(outer);
        changed = true;
    }

    private static Object frame(Type t) {
        return switch (t.getSort()) {
            case Type.ARRAY, Type.OBJECT -> t.getInternalName();
            case Type.LONG -> LONG;
            case Type.DOUBLE -> DOUBLE;
            case Type.FLOAT -> FLOAT;
            default -> INTEGER;
        };
    }

    private static int firstFree(MethodNode m) {
        int v = (m.access & ACC_STATIC) != 0 ? 0 : 1;
        for (Type t : Type.getArgumentTypes(m.desc)) v += t.getSize();
        v = Math.max(v, m.maxLocals);
        for (AbstractInsnNode i : m.instructions) {
            if (i instanceof VarInsnNode x) v = Math.max(v, x.var + 2);
            else if (i instanceof IincInsnNode x) v = Math.max(v, x.var + 1);
        }
        return v;
    }

    /** A question that answers nothing. */
    private static MethodInsnNode ask(String name, String... args) {
        StringBuilder d = new StringBuilder("(");
        for (String a : args) d.append('L').append(a).append(';');
        return new MethodInsnNode(INVOKESTATIC, GUARD, name, d.append(")V").toString(), false);
    }

    private static InsnList list(AbstractInsnNode... of) {
        InsnList l = new InsnList();
        for (AbstractInsnNode i : of) l.add(i);
        return l;
    }
}
