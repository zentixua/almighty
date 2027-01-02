package ua.zentix.almighty.client.door;

import net.minecraft.network.chat.LocalChatSession;
import net.minecraft.world.entity.player.ProfileKeyPair;
import org.objectweb.asm.Type;

import javax.crypto.SecretKey;

import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.security.KeyPair;
import java.security.PrivateKey;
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
 * What the door opens: any class of the game and its mods that the guard has seen, the inert libraries under them, and
 * the JDK's plain data. No list of the game's own names stands here but the few that are shut, each with its reason.
 */
final class Reach {
    private Reach() {}

    /** Collections, numbers, texts, functions, time. Any other JDK object is a handle without members. */
    private static final Pattern PLAIN = Pattern.compile(
            "java\\.util\\.(?!Timer|ServiceLoader|Scanner|Formatter|Properties|ResourceBundle|jar|logging|prefs|spi|zip\\.ZipFile|concurrent\\.(?!atomic|Concurrent|Completab|Completion))[\\w.$]+"
                    // Streams over bytes and letters, digests: computing alone. None that names a file, opens one or waits for another thread.
                    + "|java\\.io\\.((ByteArray|Buffered|Data|Filter|Sequence|Pushback)?(In|Out)putStream|(InputStream|OutputStream|String|CharArray|Buffered|Filter)?(Reader|Writer)"
                    + "|DataInput|DataOutput|Closeable|Flushable)"
                    + "|java\\.nio\\.charset\\.[\\w.$]+|java\\.security\\.MessageDigest"
                    + "|java\\.(time|math|text)\\.[\\w.$]+"
                    + "|java\\.lang\\.(Number|Integer|Long|Float|Double|Short|Byte|Boolean|Character|String|CharSequence|Enum|Iterable|Comparable|Record|Object|Math|Runnable)");

    private static final Pattern SHUT = Pattern.compile(String.join("|",
            // Almighty itself: its rights are the server's to give, and its scripts have the whole computer.
            "ua\\.zentix\\.almighty\\..*", "(run\\.endive|io\\.roastedroot)\\..*", "(org\\.(apache|codehaus)\\.)?groovy.*",
            // Native code and the JDK's insides.
            "org\\.lwjgl\\..*", "(jdk|sun)\\..*",
            // The server inside a single-player game has a door of its own, with rights.
            "net\\.minecraft\\.client\\.server\\..*",
            // The key that signs the player's chat.
            "net\\.minecraft\\.world\\.entity\\.player\\.ProfileKeyPair", "net\\.minecraft\\.network\\.chat\\.LocalChatSession",
            "net\\.minecraft\\.client\\.multiplayer\\.\\w*ProfileKeyPairManager", "net\\.minecraft\\.util\\.Crypt(\\$.*)?",
            // So are its events: forged on the loader's bus, they would speak to the server's own listeners.
            "net\\.neoforged\\.neoforge\\.event\\.(server\\..*|tick\\.ServerTick.*|ServerChatEvent|CommandEvent|RegisterCommandsEvent|entity\\.player\\.PlayerEvent\\$PlayerLogged.*)",
            "net\\.fabricmc\\.fabric\\.api\\.(event\\.lifecycle|message|entity\\.event|networking)\\.v1\\.([a-z]+\\.)*(Fabric)?Server(?!bound).*",
            "net\\.fabricmc\\.fabric\\.api\\.command\\.v2\\.CommandRegistrationCallback",
            // A mod's jar as a whole: a program reads what is in it as the game does, by a resource's name.
            "net\\.neoforged\\.fml\\.jarcontents\\..*",
            // Where the player connects is the player's to choose.
            "net\\.minecraft\\.client\\.gui\\.screens\\.ConnectScreen",
            "net\\.minecraft\\.server\\.(MinecraftServer|level\\.Server|players\\.|commands\\.|network\\.|dedicated\\.|rcon\\.).*"));

    /** Fields closed by name: the player's account, first of all. */
    private static final Set<String> SECRET = Set.of("net.minecraft.client.User.accessToken",
            // What Tab offers in the chat: a line of a program's there would go out as the player's own.
            "net.minecraft.client.multiplayer.ClientSuggestionProvider.customCompletionSuggestions", "net.minecraft.client.multiplayer.ClientSuggestionContext.customCompletionSuggestions",
            "net.minecraft.client.gui.components.CommandSuggestions.suggestions", "net.minecraft.client.gui.components.CommandSuggestions.pendingSuggestions",
            "net.minecraft.client.gui.components.CommandSuggestions$SuggestionsList.suggestionList");

    private static final Map<Class<?>, Boolean> OPEN = new ConcurrentHashMap<>();

    static boolean open(Class<?> c) {
        Boolean known = OPEN.get(c);
        if (known == null) OPEN.put(c, known = find(c)); // not computeIfAbsent: an answer may ask about another class
        return known;
    }

    /** The player's own secrets: a program gets no handle to one. */
    static boolean secret(Object o) {
        return o instanceof PrivateKey || o instanceof SecretKey || o instanceof KeyPair || o instanceof ProfileKeyPair || o instanceof LocalChatSession;
    }

    static Class<?> check(Class<?> c) {
        if (!open(c)) throw new SecurityException(c.getName() + " is not the game's, or is closed to programs");
        return c;
    }

    private static boolean find(Class<?> c) {
        while (c.isArray()) c = c.getComponentType();
        if (c.isPrimitive()) return true;
        if (Proxy.isProxyClass(c)) {
            for (Class<?> i : c.getInterfaces()) if (!open(i)) return false;
            return true;
        }
        if (Extended.made(c)) return true; // its parent was asked about
        String name = c.getName(), internal = Type.getInternalName(c);
        if (name.startsWith("java") || c.getModule() == Object.class.getModule()) return PLAIN.matcher(name).matches();
        if (c.isHidden() || SHUT.matcher(name).matches()) return false; // a hidden class is reached through what it implements
        if (Exits.library.test(internal)) return Exits.inert(internal);
        return Rewriter.seen(internal);
    }

    /** The door's rule for one member. */
    static boolean open(Member m) {
        Class<?> c = m.getDeclaringClass();
        if (!open(c)) return false;
        String internal = Type.getInternalName(Extended.made(c) ? c.getSuperclass() : c);
        return switch (m) {
            case Field f -> !SECRET.contains(c.getName() + "." + f.getName()) && !Addresses.handle(internal, f.getName()) && (!Addresses.raw(internal) || Addresses.plain(Type.getDescriptor(f.getType())));
            // They hold the client thread for as long as somebody else likes: then(), or getNow.
            case Executable e when internal.startsWith("java/util/concurrent/Comp") && name(e).matches("join|get|resultNow|exceptionNow") -> false;
            // Its function would run on threads nobody holds.
            case Executable e when internal.startsWith("java/") && (name(e).startsWith("parallel") || internal.contains("/Concurrent") && descriptor(e).startsWith("(J")) -> false;
            case Executable e when Exits.library.test(internal) || internal.startsWith("java/") -> Exits.kind(internal, name(e), descriptor(e)) == null;
            case Executable e when Addresses.raw(internal) -> Addresses.asks(internal, name(e), descriptor(e));
            case Executable e -> !Addresses.reaches(internal, name(e), descriptor(e));
            default -> false;
        };
    }

    /** May a program answer in the method's place, by a hook or in a class of its own? Not where raw memory goes by the number. */
    static boolean answers(Method m) {
        return open(m) && !Addresses.feeds(m);
    }

    /** May a program write the field? Not where the number may be an address the native side goes to. */
    static void checkWrite(Field f) {
        Class<?> in = f.getDeclaringClass();
        String owner = Type.getInternalName(in);
        if (Addresses.raw(owner)) throw new SecurityException(f.getName() + " belongs to a class that works on raw memory: it is read-only");
        if (Modifier.isFinal(f.getModifiers())) {
            // Java itself lets nobody write these two; an object's own final field it lets.
            if (Modifier.isStatic(f.getModifiers())) throw new IllegalArgumentException(f.getName() + " is final for the whole class: Java keeps it");
            if (in.isRecord()) throw new IllegalArgumentException(f.getName() + " is final, a record's: make a new " + in.getSimpleName());
            if (Rewriter.asks(owner)) throw new SecurityException(f.getName() + " is final, and set where the guard looks: make a new " + in.getSimpleName());
        }
        if (Addresses.feeds(f)) throw new SecurityException(f.getName() + " counts bytes of the machine's memory: it is read-only");
        if (f.getType() == long.class && Addresses.holds(owner)) throw new SecurityException(f.getName() + " may be an address in memory: it is read-only");
    }

    private static String name(Executable e) {
        return e instanceof Method m ? m.getName() : "<init>";
    }

    private static String descriptor(Executable e) {
        return e instanceof Method m ? Type.getMethodDescriptor(m) : Type.getConstructorDescriptor((Constructor<?>) e);
    }

    // ---- finding members ----

    private record Name(Class<?> in, boolean isStatic, String name) {}

    private static final Map<Name, List<Method>> METHODS = new ConcurrentHashMap<>();
    private static final Map<Name, List<Field>> FIELDS = new ConcurrentHashMap<>();
    private static final Pattern OF_ANY = Pattern.compile("toString|equals|hashCode|getClass");

    private static volatile int learned;

    /** A class loaded since may have shown that a number is an address, or that a question touches memory: found anew then. */
    private static void fresh() {
        int now = Addresses.learned();
        if (now == learned) return;
        learned = now;
        METHODS.clear();
        FIELDS.clear();
    }

    /**
     * What the game gave, for a program. An array of numbers that a class over raw memory goes by is a copy: written into, the game's own
     * would send it past the end of its memory.
     */
    static Object given(Member by, Object v) {
        return v != null && v.getClass().isArray() && v.getClass().getComponentType().isPrimitive()
                && (Addresses.measures(Type.getInternalName(by.getDeclaringClass())) || Addresses.feeds(by)) ? copy(v) : v;
    }

    private static Object copy(Object array) {
        int n = Array.getLength(array);
        Object made = Array.newInstance(array.getClass().getComponentType(), n);
        System.arraycopy(array, 0, made, 0, n);
        return made;
    }

    /** The methods of that name a program may call, the class' own first. */
    static List<Method> methods(Class<?> in, boolean isStatic, String name) {
        fresh();
        return METHODS.computeIfAbsent(new Name(in, isStatic, name), n -> findMethods(in, isStatic, name));
    }

    private static List<Method> findMethods(Class<?> in, boolean isStatic, String name) {
        List<Method> found = new ArrayList<>();
        Set<String> descriptors = new HashSet<>(), shut = new HashSet<>();
        for (Class<?> c : family(in)) {
            if (!open(c) || Proxy.isProxyClass(c) || c == Object.class && !OF_ANY.matcher(name).matches()) continue;
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.isBridge() || Modifier.isStatic(m.getModifiers()) != isStatic) continue;
                // What it overrides leads to it as well; an interface's methods are judged by themselves.
                if (Addresses.raw(Type.getInternalName(c)) && !open(m)) {
                    shut.add(Type.getMethodDescriptor(m));
                    continue;
                }
                if (!c.isInterface() && shut.contains(Type.getMethodDescriptor(m))) continue;
                if (!m.trySetAccessible()) continue; // of the JDK only what its public interfaces show
                if (descriptors.add(Type.getMethodDescriptor(m))) found.add(m);
            }
        }
        return List.copyOf(found);
    }

    /** The field a name means, or null. */
    static Field field(Class<?> in, boolean isStatic, String name) {
        fresh();
        List<Field> found = FIELDS.computeIfAbsent(new Name(in, isStatic, name), n -> {
            for (Class<?> c : family(in)) {
                if (!open(c)) continue;
                for (Field f : c.getDeclaredFields()) {
                    if (f.getName().equals(name) && (Modifier.isStatic(f.getModifiers()) || !isStatic) && open(f) && f.trySetAccessible()) return List.of(f);
                }
            }
            return List.of();
        });
        return found.isEmpty() ? null : found.getFirst();
    }

    /** A class, its superclasses and all their interfaces, near before far. */
    static List<Class<?>> family(Class<?> of) {
        List<Class<?>> all = new ArrayList<>();
        Deque<Class<?>> next = new ArrayDeque<>(List.of(of));
        while (!next.isEmpty()) {
            Class<?> c = next.poll();
            if (all.contains(c)) continue;
            all.add(c);
            if (c.getSuperclass() != null) next.add(c.getSuperclass());
            next.addAll(List.of(c.getInterfaces()));
        }
        return all;
    }

    /** What an object or a class has, for a program that looks around: fields and methods, the closed ones left out. */
    static List<Object> describe(Class<?> of) {
        List<Object> lines = new ArrayList<>();
        lines.add(of.getName() + (open(of) ? "" : " (closed)"));
        for (Class<?> c : family(of)) {
            if (c == Object.class || !open(c)) continue;
            if (c != of) lines.add("from " + c.getName() + ":");
            for (Field f : c.getDeclaredFields()) {
                if (!f.isSynthetic() && open(f)) lines.add(before(f.getModifiers()) + f.getType().getSimpleName() + " " + f.getName());
            }
            for (Constructor<?> k : c == of ? c.getDeclaredConstructors() : new Constructor<?>[0]) {
                if (open(k)) lines.add("new " + parameters(k));
            }
            for (Method m : c.getDeclaredMethods()) {
                if (!m.isSynthetic() && open(m)) lines.add(before(m.getModifiers()) + m.getName() + parameters(m) + ": " + m.getReturnType().getSimpleName());
            }
        }
        return lines;
    }

    private static String before(int modifiers) {
        return Modifier.isStatic(modifiers) ? "static " : "";
    }

    static String parameters(Executable e) {
        List<String> types = new ArrayList<>();
        for (Class<?> p : e.getParameterTypes()) types.add(p.getSimpleName());
        return "(" + String.join(", ", types) + ")";
    }
}
