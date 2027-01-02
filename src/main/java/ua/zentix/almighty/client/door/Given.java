package ua.zentix.almighty.client.door;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * What a program gave the game that asked for it: a hook's answer, a function's, a method's of an extended class. Nobody holds the one who
 * asked. While the asking method and the two of the game above it run, what they do is the program's doing ({@link #near}): {@link Guard} refuses
 * them what it refuses a held thread, nothing they say is the player's, their functions go on by the same rule. A text travels further: it is known until the
 * program ends ({@link #text}). What the game keeps in a field and uses later is as with any field a program writes ({@link Words}).
 */
final class Given {
    private Given() {}

    /** One program, as far as it gives. */
    static final class Program {
        /** Hashes of its texts, the older and the newer ones: at 200,000 the older go. So 4 MB each at most, whatever it gives and for how long. */
        private LongOpenHashSet older = new LongOpenHashSet(), newer = new LongOpenHashSet();
        private final java.util.function.Consumer<String> end;
        private volatile boolean closed;

        Program(java.util.function.Consumer<String> end) {
            this.end = end;
            ALL.add(this);
        }

        void end(String why) {
            end.accept(why);
        }

        private synchronized void remember(String text) {
            if (newer.add(hash(text)) && newer.size() >= 200_000) {
                older = newer;
                newer = new LongOpenHashSet();
            }
        }

        private synchronized boolean gave(long hash) {
            return newer.contains(hash) || older.contains(hash);
        }

        /** What it gave may be at work right now: its texts are forgotten with the next frame, and {@link #near} as ever. */
        void close() {
            closed = true;
        }
    }

    private static final Set<Program> ALL = ConcurrentHashMap.newKeySet();

    private static long hash(String text) {
        long h = text.length();
        for (int i = 0; i < text.length(); i++) h = (h ^ text.charAt(i)) * 0x100000001b3L;
        return h;
    }

    /** Whose value decides what is done, and whether it is more than a number or a yes: that could name a thing outside the game. */
    record Steer(Program by, boolean text) {}

    /** @param depth of the outermost method that counts, from the thread's first */
    private record Near(int depth, String method, Steer by) {}

    /** What the thread does for as long as a function of the game's own runs that was made near such a value, or its method with a program's arguments. */
    private static final ThreadLocal<Steer> WHOLE = new ThreadLocal<>();

    /** Answers what was there before, for {@link #steered} to bring back. */
    static Steer steer(Steer by) {
        Steer was = WHOLE.get();
        if (was == null || !was.text || by.text) WHOLE.set(by); // within a text's work a number frees nothing
        any = true;
        return was;
    }

    static void steered(Steer was) {
        WHOLE.set(was);
    }

    /** What still counts on this thread, never more than its stack is deep for each program: one whose method has returned goes with the next question. */
    private static final ThreadLocal<List<Near>> NEAR = ThreadLocal.withInitial(ArrayList::new);
    /** Did any program ever give anything? Till then a question is one read. */
    private static volatile boolean any;

    private static final StackWalker STACK = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE); // for the descriptors, since Java 25
    private static final String OURS = Guard.class.getPackageName() + ".";
    /** The game's loop. Tests have one of their own. */
    static volatile String loop = "net.minecraft.client.Minecraft.";
    /** Between a caller and what it calls may stand any number of Java's own: a stream, a proxy. */
    private static final Pattern JAVA = Pattern.compile("(java|jdk|sun)\\..*|.*\\.\\$Proxy\\d+\\..*");

    /**
     * @param inside how many methods of the game's, the inmost first, are the asked one's own and not the asking
     * @param text   more than a number. A number asked for by the game's loop itself decides nothing for all that the loop does after.
     */
    static void near(Program by, int inside, boolean text) {
        List<String> all = stack();
        int first = Math.min(inside, all.size()), at = first;
        while (at + 1 < all.size() && at < first + 2 && !all.get(at).startsWith(loop) && !all.get(at + 1).startsWith(loop)) at++;
        if (at >= all.size() || !text && all.get(first).startsWith(loop)) return;
        List<Near> near = NEAR.get();
        near.removeIf(n -> !runs(n, all));
        Near n = new Near(all.size() - at, all.get(at), new Steer(by, text));
        if (!near.contains(n)) near.add(n);
        any = true;
    }

    /** Whose value decides what is done here, or null. One that is more than a number comes first. */
    static Steer near() {
        if (!any) return null;
        Steer whole = WHOLE.get();
        if (whole != null && whole.text) return whole;
        List<Near> near = NEAR.get();
        if (near.isEmpty()) return whole;
        List<String> all = stack();
        near.removeIf(n -> !runs(n, all));
        for (Near n : near) if (n.by.text) return n.by;
        return whole != null || near.isEmpty() ? whole : near.getFirst().by;
    }

    /** A new frame of the client thread's: of the last one hardly anything runs any more, and what is called again by the same way is another call. */
    static void anew() {
        ALL.removeIf(p -> p.closed);
        if (any) NEAR.get().removeIf(n -> n.method.startsWith(loop));
        near();
    }

    private static boolean runs(Near n, List<String> all) {
        return all.size() >= n.depth && all.get(all.size() - n.depth).equals(n.method);
    }

    /** The methods of the game and its mods that run now, the inmost first. */
    private static List<String> stack() {
        return STACK.walk(frames -> frames.map(f -> f.getClassName() + "." + f.getMethodName() + f.getDescriptor())
                .dropWhile(f -> f.startsWith(OURS)).filter(f -> !JAVA.matcher(f).matches()).toList());
    }

    /** Remembers the texts in what a program gave; whether it is more than a number. */
    static boolean remember(Program by, Object given) {
        return remember(by, given, 0);
    }

    private static boolean remember(Program by, Object o, int deep) {
        if (o == null || o instanceof Number && o.getClass().getName().startsWith("java.lang.") || o instanceof Boolean || o instanceof Enum<?>) return false; // another Number may hold a text
        if (deep > 4) return true;
        switch (o) {
            case CharSequence s -> by.remember(s.toString());
            case Character c -> by.remember(c.toString());
            case Object[] all -> {
                for (int i = 0; i < Math.min(all.length, 1000); i++) remember(by, all[i], deep + 1);
            }
            case Collection<?> all -> all.stream().limit(1000).forEach(x -> remember(by, x, deep + 1));
            case Map<?, ?> all -> all.values().stream().limit(1000).forEach(x -> remember(by, x, deep + 1));
            case Optional<?> x -> x.ifPresent(v -> remember(by, v, deep + 1));
            default -> { }
        }
        return true;
    }

    /** Who gave this very text some time, or null. */
    static Program text(String text) {
        if (ALL.isEmpty()) return null;
        long hash = hash(text);
        for (Program p : ALL) if (p.gave(hash)) return p;
        return null;
    }

    /** Who gave one of the texts in these arguments, or null. */
    static Program in(Object[] args) {
        for (Object o : args) {
            Program p = switch (o) {
                case null -> null;
                case CharSequence s -> text(s.toString());
                // As native code gets one: its end is a zero.
                case ByteBuffer b -> {
                    ByteBuffer bytes = b.duplicate();
                    int end = bytes.position();
                    while (end < bytes.limit() && bytes.get(end) != 0) end++;
                    yield text(StandardCharsets.UTF_8.decode(bytes.limit(end)).toString());
                }
                case ProcessBuilder b -> in(b.command().toArray());
                case Object[] all -> in(all);
                case Collection<?> all -> in(all.toArray());
                default -> null;
            };
            if (p != null) return p;
        }
        return null;
    }
}
