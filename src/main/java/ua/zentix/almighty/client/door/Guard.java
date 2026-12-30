package ua.zentix.almighty.client.door;

import com.google.gson.JsonElement;
import com.google.gson.stream.JsonWriter;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;

import java.io.File;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.nio.file.FileSystems;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Keeps the player's computer out of a program's reach. {@link Rewriter} puts calls to this class into the game and its
 * mods as the loader loads them. A thread is <i>held</i> while it runs what a program asked for ({@link Door}); a held
 * thread is refused at every call that leads out of the loader's classes, except into what {@link Exits} knows to be
 * inert. A function or a task made while held is held whenever and wherever it runs. Plain Java, no agent, and nothing
 * of the JDK is changed.
 */
public final class Guard {
    /**
     * Of the thread: how many holds, at how many it was let through again (a hold after that counts anew), and which of them is the
     * player's own key in a program's window, if any: a hold above that one is the program's again.
     */
    private static final ThreadLocal<int[]> HELD = ThreadLocal.withInitial(() -> new int[3]);
    /** Holds on all threads: while it is 0, which is nearly always, a check is one read. */
    private static final AtomicInteger ACTIVE = new AtomicInteger();
    /** Tasks and windows a program made, which run held. */
    private static final Set<Ref> MARKED = ConcurrentHashMap.newKeySet();
    /** Text fields that hold a program's words. */
    private static final Set<Ref> FIELDS = ConcurrentHashMap.newKeySet();
    private static final ReferenceQueue<Object> GONE = new ReferenceQueue<>();

    /** Folders a held thread may read: the game's own files. */
    static volatile List<Path> readable = List.of();
    /** What a held thread may reach by reflection: the door's own rule. */
    static volatile Predicate<Member> open = m -> false;
    /** The window on the screen, for {@link #screen}. */
    static volatile Supplier<Object> window = () -> null;
    /** Does a window hold a thing like this, for {@link #programs}? */
    static volatile BiPredicate<Object, Predicate<Object>> holds = (shown, like) -> false;
    /** Tells the player that a program's words were not sent. */
    static volatile Runnable unsent = () -> { };
    private static volatile long refusals;
    private static volatile String lastRefusal = "";

    private Guard() {}

    private static final class Ref extends WeakReference<Object> {
        private final int hash;

        Ref(Object o, ReferenceQueue<Object> queue) {
            super(o, queue);
            hash = System.identityHashCode(o);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            return this == o || o instanceof Ref r && get() != null && r.get() == get();
        }
    }

    static boolean held() {
        if (ACTIVE.getPlain() == 0) return false;
        int[] held = HELD.get();
        return held[0] > held[1];
    }

    /** Is it the player's key in a program's window that runs, and no call of the program's? */
    private static boolean key() {
        int[] held = HELD.get();
        return held[2] > 0 && held[0] == held[2];
    }

    static void hold() {
        HELD.get()[0]++;
        ACTIVE.incrementAndGet();
    }

    static void release() {
        ACTIVE.decrementAndGet();
        HELD.get()[0]--;
    }

    /** Runs the box's own work, which is no doing of the program's, on a thread that may be held. */
    static <T> T free(Supplier<T> work) {
        int[] held = HELD.get();
        int was = held[1];
        held[1] = held[0];
        try {
            return work.get();
        } finally {
            held[1] = was;
        }
    }

    static long refusals() {
        return refusals;
    }

    static String lastRefusal() {
        return lastRefusal;
    }

    // ---- work left for later: called by rewritten code ----

    /** After every lambda and method reference: one made while held stays held. */
    public static Object carry(Object made) {
        if (ACTIVE.getPlain() == 0 || made == null || !held() || starting()) return made;
        return carried(made, made.getClass().getInterfaces());
    }

    /** An argument on its way to an executor of the JDK's or a library's. */
    public static Object task(Object task, Class<?> as) {
        if (task == null || !held() || Proxy.isProxyClass(task.getClass()) || marked(task)) return task;
        if (!as.isInterface()) refuse("thread", "a task made earlier: " + task.getClass().getName());
        return carried(task, new Class<?>[]{as});
    }

    private static Object carried(Object to, Class<?>[] as) {
        return Proxy.newProxyInstance(as[0].getClassLoader(), as, new Carried(to, key()));
    }

    /** @param key made by the player's key in a program's window, which it then goes on being */
    private record Carried(Object to, boolean key) implements InvocationHandler {
        @Override
        public Object invoke(Object self, Method m, Object[] args) throws Throwable {
            if (m.getDeclaringClass() == Object.class) {
                return switch (m.getName()) {
                    case "equals" -> self == args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    default -> to.toString();
                };
            }
            if (!m.trySetAccessible()) throw new IllegalAccessException(m.toString());
            hold();
            int[] held = HELD.get();
            int was = held[2];
            if (key) held[2] = held[0];
            try {
                return m.invoke(to, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            } finally {
                held[2] = was;
                release();
            }
        }
    }

    /** In the constructor of a class that is a task by itself, and for a window a program opened. */
    public static void mark(Object o) {
        if (o != null && held() && !starting()) note(o);
    }

    /** As a window comes to the screen. Brought back by the player's key in a program's one, it stays what it was. */
    public static void shown(Object shown) {
        if (!key()) mark(shown);
    }

    private static void note(Object o) {
        for (Object gone; (gone = GONE.poll()) != null; ) if (!MARKED.remove(gone)) FIELDS.remove(gone);
        MARKED.add(new Ref(o, GONE));
    }

    /**
     * As the text of a field changes: does it hold a program's words now? They are what a program typed, and a text a program brought
     * ({@link #brought}), taken from where it lay: a draft, what was typed before, a suggested command. Emptied, it is the player's again.
     */
    public static void typed(Object field, Object text) {
        if (held() && !key() || marked(text)) FIELDS.add(new Ref(field, GONE));
        else if ("".equals(text) && !FIELDS.isEmpty()) FIELDS.remove(new Ref(field, null));
    }

    /** Is the window a program's, by itself or by a field that holds a program's words? */
    private static boolean programs(Object shown) {
        return shown != null && (marked(shown) || !FIELDS.isEmpty() && holds.test(shown, o -> FIELDS.contains(new Ref(o, null))));
    }

    /**
     * A text on its way from a program into the game: a copy, to know this very object wherever the game keeps it. Java shares equal
     * texts, the empty one above all, and a mark on one of those would be on the player's own.
     */
    @SuppressWarnings("StringOperationCanBeSimplified")
    static String brought(String text) {
        if (text.isEmpty()) return text;
        String own = new String(text);
        note(own);
        return own;
    }

    /** Before the making of a click that acts as whoever clicks it. */
    public static void click(Object action) {
        if (held() && !key() && ACTS.matcher(String.valueOf(action)).matches()) refuse("speech", "a click that acts as the player; let your program hear the click");
    }

    private static final Pattern ACTS = Pattern.compile("(?i)run_?command|custom|show_?dialog");

    private static boolean marked(Object o) {
        return !MARKED.isEmpty() && o != null && MARKED.contains(new Ref(o, null));
    }

    /** Around the body of a task; {@link #leave} ends it. */
    public static int enter(Object task) {
        if (!marked(task)) return 0;
        hold();
        return 1 + HELD.get()[2];
    }

    /** Around the player's keys and clicks: in a window a program opened they do what the program may. */
    public static int screen(Object ignored) {
        if (MARKED.isEmpty() && FIELDS.isEmpty() || !programs(window.get())) return 0;
        hold();
        int[] held = HELD.get();
        int was = held[2];
        held[2] = held[0];
        return 1 + was;
    }

    /** What came out of a key or a click ({@link #screen}): a refusal ends it there, anything else goes on as thrown. */
    public static void refused(Throwable t, int entered) {
        leave(entered);
        for (Throwable c = t; entered > 0 && c != null; c = c.getCause()) {
            if (String.valueOf(c.getMessage()).startsWith(REFUSED)) {
                GamePart.LOG.info("The player's key in a program's window: {}", c.getMessage());
                return;
            }
        }
        Guard.<RuntimeException>raise(t);
    }

    public static void leave(int entered) {
        if (entered <= 0) return;
        release();
        HELD.get()[2] = entered - 1;
    }

    // ---- ways out: called by rewritten code ----

    /** Before a call that is a way out whatever its arguments are. */
    public static void out(String kind, String what) {
        if (held()) refuse(kind, what);
    }

    /** Before a call into a class that may have been loaded before the guard came, and so asks nothing itself. */
    public static void unseen(String owner) {
        if (held() && !Rewriter.seen(owner)) refuse("closed", owner);
    }

    /** Before a call where the arguments decide. */
    public static void out(String kind, String what, Object[] args) {
        if (!held()) {
            Words.check(kind, what, args);
            return;
        }
        switch (kind) {
            case "read" -> read(what, args);
            case "reflect" -> {
                boolean mine = args[0] instanceof Class<?> c ? open.test(constructor(c)) : args[0] instanceof Member m && open.test(m);
                if (!mine) refuse("reflection", String.valueOf(args[0]));
            }
            // start() and defineClass() of a class of the game's: whose they are shows only by the object.
            case "start" -> {
                if (args[0] instanceof Thread && !marked(args[0])) refuse("thread", args[0].getClass().getName());
            }
            case "define" -> {
                if (args[0] instanceof ClassLoader) refuse("code", what);
            }
            // Gson writes out the private fields of any object; a JSON tree has none.
            case "serialize" -> {
                for (int i = 1; i < args.length; i++) if (!plain(args[i])) refuse("reflection", what + " " + args[i].getClass().getName());
            }
            default -> refuse(kind, what + " " + shown(args));
        }
    }

    /** Not among them: what the game says of the chat by itself ({@code ChatAck}, {@code ChatSessionUpdate}); without it the player's next line ends the connection. */
    static final Pattern SPEECH = Pattern.compile("net\\.minecraft\\.network\\.protocol\\..*\\.Serverbound"
            + "(Chat(?!Ack|SessionUpdate)|SignedChat|UnsignedChat|ChatCommand|CustomPayload|SetCommand|SetStructure|SetJigsaw|JigsawGenerate|CustomClickAction|EditBook|SignUpdate"
            // What only an operator may send: a program would act with that player's rights, not with the game master's.
            + "|ChangeDifficulty|LockDifficulty|ChangeGameMode|SetGameRule|SetTestBlock|TestInstanceBlockAction|EntityTagQuery|BlockEntityTagQuery|DebugSubscriptionRequest|ClientCommand).*");

    private static boolean speaks(Object packet) {
        return SPEECH.matcher(packet.getClass().getName()).matches()
                // One class for three requests: to live again and to see the statistics are the game's, the rules an operator's.
                && !(packet instanceof ServerboundClientCommandPacket c && !c.getAction().name().equals("REQUEST_GAMERULE_VALUES"));
    }

    /** What the two below answer for "do not do it at all" ({@link Rewriter}). */
    static final int DROP = -2;

    /** In the making of a packet that speaks for the player: whoever sends it and when, it is the program that speaks. */
    public static void said(Object packet) {
        if (packet instanceof ServerboundClientCommandPacket) return; // which of its requests it is shows once it is made: at its sending
        if (held()) {
            if (!key()) refuse("speech", "in the player's name: " + packet.getClass().getSimpleName());
            mark(packet);
        } else if (!packet.getClass().getSimpleName().contains("CustomPayload") && programs(window.get())) {
            note(packet); // a program's window that closes by itself; a mod's own messages go on meanwhile
        }
    }

    private static void tell() {
        free(() -> {
            unsent.run();
            return null;
        });
    }

    /** Is one of the packet's texts a program's, wherever it was left: in a list, an array, a field of a window? */
    private static boolean carries(Object packet) {
        for (Field f : packet.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive() || !f.trySetAccessible()) continue;
            try {
                Object v = f.get(packet);
                boolean ours = switch (v) {
                    case String text -> marked(text);
                    case Object[] texts -> Arrays.stream(texts).anyMatch(Guard::marked);
                    case Collection<?> texts -> texts.stream().anyMatch(Guard::marked);
                    case null, default -> false;
                };
                if (ours) return true;
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
        return false;
    }

    /** Around a line of the chat, before the game signs it: a signed one that is not sent would break the player's next. */
    public static int line(Object ignored) {
        if (!held()) return 0;
        if (!key()) refuse("speech", "in the player's name");
        tell();
        return DROP;
    }

    /**
     * Around the sending of a packet. What the client says to the server in the player's name and with the player's rights
     * is the player's own; any other packet is written by the game as ever: a refusal inside its encoder would only drop
     * the connection. {@link #sent} ends it. By the player's own key in a program's window it is dropped, not refused: what
     * sends it goes on, and the window closes as ever.
     */
    public static int packet(Object packet) {
        if (packet != null && (marked(packet) || speaks(packet) && (held() ? key() : carries(packet)))) {
            GamePart.LOG.info("Not sent, for the words are a program's: {}", packet.getClass().getSimpleName());
            tell();
            return DROP;
        }
        if (!held()) return -1;
        if (packet != null && speaks(packet)) refuse("speech", "in the player's name: " + packet.getClass().getSimpleName());
        return own(packet);
    }

    /**
     * Around work that is the game's own whoever asks for it, and takes nothing of the program's: loading the packs anew, as F3+T
     * does, on many threads and with every mod in it; the sound engine's thread. Refused in the middle, it would leave the
     * game without its textures or its sound. {@link #sent} ends it.
     */
    public static int own(Object ignored) {
        if (!held()) return -1;
        int[] held = HELD.get();
        int was = held[1];
        held[1] = held[0];
        return was;
    }

    public static void sent(int was) {
        if (was >= 0) HELD.get()[1] = was;
    }

    /** The account token, which {@code User} hands to a held thread as nothing. */
    public static String token(String token) {
        return held() ? "" : token;
    }

    private static boolean plain(Object o) {
        return o == null || o instanceof JsonElement || o instanceof JsonWriter || o instanceof Appendable || o instanceof Type
                || o instanceof String || o instanceof Number || o instanceof Boolean;
    }

    private static Member constructor(Class<?> c) {
        try {
            return c.getDeclaredConstructor();
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static final Pattern READING = Pattern.compile("READ|SPARSE|SYNC|DSYNC|NOFOLLOW_LINKS");

    private static void read(String what, Object[] args) {
        Path path = null;
        for (int i = 0; i < args.length; i++) {
            Object o = args[i];
            if (o instanceof Path p) path = p;
            else if (o instanceof File f) path = f.toPath();
            else if (o instanceof String s && i == 0) path = Path.of(s);
            else if (o instanceof Object[] options) for (Object option : options) reading(what, path, option);
            else if (o instanceof Collection<?> options) for (Object option : options) reading(what, path, option);
        }
        if (path == null) refuse("read", what);
        if (path.getFileSystem() != FileSystems.getDefault()) return; // inside an opened jar
        Path real = path.toAbsolutePath().normalize();
        if (readable.stream().noneMatch(real::startsWith)) refuse("read", what + " " + real);
    }

    private static void reading(String what, Path path, Object option) {
        if (option instanceof OpenOption && !READING.matcher(option.toString()).matches()) refuse("write", what + " " + path);
    }

    private static String shown(Object[] args) {
        String s = Arrays.deepToString(args);
        return s.length() > 160 ? s.substring(0, 160) : s;
    }

    /**
     * Is a class being loaded or starting for the first time under the program's call? That is the game's doing: it
     * gets nothing of the program's, and a refusal there would break the class for good.
     */
    private static boolean starting() {
        String door = Door.class.getName(), carried = Carried.class.getName();
        return StackWalker.getInstance().walk(frames -> frames
                .takeWhile(f -> !f.getClassName().equals(door) && !f.getClassName().equals(carried))
                .anyMatch(f -> f.getMethodName().equals("<clinit>")
                        || f.getMethodName().equals("loadClass") && !Rewriter.seen(f.getClassName().replace('.', '/'))));
    }

    private static final String REFUSED = "refused to a program: ";

    static void refuse(String kind, String what) {
        if (held() && starting()) return;
        refusals++;
        lastRefusal = kind + ": " + what;
        String m = REFUSED + kind + " (" + what + ")" + (kind.equals("speech") ? "; the game master has the server's own commands and scripts" : "");
        // As the disk or the network would refuse, so that the game's own handling of a failure works.
        Guard.<RuntimeException>raise(switch (kind) {
            case "read", "write", "process" -> new java.io.FileNotFoundException(m);
            case "network" -> new java.net.ConnectException(m);
            default -> new SecurityException(m);
        });
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void raise(Throwable t) throws T {
        throw (T) t;
    }
}
