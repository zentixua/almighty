package ua.zentix.almighty.client.door;

import com.google.gson.JsonElement;
import com.google.gson.stream.JsonWriter;
import com.mojang.brigadier.suggestion.Suggestion;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;

import java.io.File;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.nio.file.FileSystems;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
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
     * player's own key in a program's window, if any: a hold above that one is the program's again; the number of the outermost hold.
     * Then 1 while a key of the player's is at work, 2 once a program gave something in it ({@link #touch}); how many lines of the player's own are
     * on their way out; how often the player's secrets were read; is it the box's own work; which hold, if any, is a method of the
     * game's own with a program's arguments ({@link #lend}): a hold above that one is the program's again.
     */
    private static final ThreadLocal<int[]> HELD = ThreadLocal.withInitial(() -> new int[9]);
    /** Holds on all threads: while it is 0, which is nearly always, a check is one read. */
    private static final AtomicInteger ACTIVE = new AtomicInteger();
    /** Tasks and windows a program made, which run held. */
    private static final Set<Ref> MARKED = ConcurrentHashMap.newKeySet();
    /** Text fields that hold a program's words. */
    private static final Set<Ref> FIELDS = ConcurrentHashMap.newKeySet();
    /** The memory of meshes made while held, to the hold it was made in. */
    private static final Map<Ref, Integer> MEMORY = new ConcurrentHashMap<>();
    private static final AtomicInteger HOLDS = new AtomicInteger();
    private static final ReferenceQueue<Object> GONE = new ReferenceQueue<>();

    /** Folders a held thread may read: the game's own files. */
    static volatile List<Path> readable = List.of();
    /** What a held thread may reach by reflection: the door's own rule. */
    static volatile Predicate<Member> open = m -> false;
    /** The window on the screen, for {@link #screen}. */
    static volatile Supplier<Object> window = () -> null;
    /** The text fields of a window, always in the same order; null for what is no window. */
    static volatile Function<Object, List<Object>> fields = shown -> null;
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
        int[] held = HELD.get();
        if (held[0]++ == 0) held[HOLD] = HOLDS.incrementAndGet();
        ACTIVE.incrementAndGet();
    }

    /** Holds the thread for one call of a program's, with a number of its own even within another hold: what this very call makes is its own ({@link #back}). {@link #called} ends it. */
    static int call() {
        hold();
        int[] held = HELD.get();
        int was = held[HOLD];
        held[HOLD] = HOLDS.incrementAndGet();
        return was;
    }

    static void called(int was) {
        HELD.get()[HOLD] = was;
        release();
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
        held[OWN]++;
        try {
            return work.get();
        } finally {
            held[OWN]--;
            held[1] = was;
        }
    }

    /** A program gave the game a value it asked for ({@link Given}). {@code inside}: {@link Given#near(Given.Program, int)}. */
    static void touch(Object given, int inside, Given.Program by) {
        if (held() && !games()) return; // given to the program's own call
        int[] held = HELD.get();
        // More than a number, it may come far: till the player's key that is at work ends, nothing is said for the player.
        boolean text = Given.remember(by, given);
        if (!text && saying()) return; // the player's line, let through already: a listener's yes changes none of its words
        Given.near(by, inside, text);
        if (text && held[KEYS] > 0) held[KEYS] = 2;
    }

    /** A program changed, in place, what the asking method works with. */
    static void changed(int inside, Given.Program by) {
        if (held() && !games()) return;
        Given.near(by, inside, true);
        int[] held = HELD.get();
        if (held[KEYS] > 0) held[KEYS] = 2;
    }

    /** Places in {@link #HELD}. */
    private static final int HOLD = 3, KEYS = 4, SAYING = 5, SECRETS = 6, OWN = 7, LENT = 8;

    /** Whose value decides what is done here, or null: as what the box and the game do for themselves. */
    private static Given.Steer near() {
        int[] held = HELD.get();
        return held[OWN] > 0 || held[0] > 0 && held[0] == held[1] ? null : Given.near(); // let through (own): the game's own sending, reloading
    }

    /** Is it a program's word that would be said here? */
    private static boolean touched() {
        return HELD.get()[KEYS] == 2 || near() != null;
    }

    /**
     * Where a number or a yes of a program's is refused too: it could say that something is to be done. At what else leads out (a file of their own they read, reflection, a handle, a library nobody
     * knows here, their loader, say) mods pass all the time with things of their own, and a refusal there would only break the game.
     */
    private static final Set<String> WAYS = Set.of("write", "file", "network", "process", "clipboard", "microphone", "native", "system", "define");

    /** Who steers an unheld thread at a way out, or null. A command or a copied text further from its giver is known by its words. */
    private static Given.Program steers(String kind, Object[] args) {
        if (kind.equals("start")) return null; // what the thread does was made here, and is steered as well
        Given.Steer by = near();
        if (by != null) return by.text() || WAYS.contains(kind) ? by.by() : null;
        return kind.equals("process") || kind.equals("clipboard") && HELD.get()[KEYS] == 2 ? Given.in(args) : null;
    }

    /** The guard's refusal of what a program steered ends that program; the game hears it as a failure of its own. */
    private static void ends(Given.Program by, Throwable t) {
        if (by != null && refusal(t) instanceof String why) by.end("what it gave the game led out of it: " + why);
    }

    /** A thread that has the microphone tells programs nothing. */
    private static final Set<Thread> DEAF = java.util.Collections.newSetFromMap(java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>()));

    static boolean deaf() {
        return DEAF.contains(Thread.currentThread());
    }

    /** The game itself reads what is the player's: whoever waits for the outcome of that is not told it. */
    private static void secret(String kind, String what) {
        boolean records = kind.equals("microphone") || RECORDS.matcher(what).matches();
        // The client's own thread does everything else too: there, as with the clipboard, only whoever waits for the outcome is told nothing.
        if (kind.equals("clipboard") || records && Hooks.client.getAsBoolean()) HELD.get()[SECRETS]++;
        else if (records) DEAF.add(Thread.currentThread());
    }

    /** Java's own way to the microphone. Its other sound classes play, or only name a format, and the game's sounds use them. */
    private static final Pattern RECORDS = Pattern.compile("javax/sound/sampled/(TargetDataLine\\..*|(AudioSystem|Mixer)\\.get(TargetDataLine|Line))");

    static int secrets() {
        return HELD.get()[SECRETS];
    }

    /** Is the player's own word on its way out? It was let through as it stood, and stays so. */
    static boolean saying() {
        return HELD.get()[SAYING] > 0;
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
        if (made == null) return null;
        boolean programs = held() && !games();
        Given.Steer by = programs ? null : near();
        if (!programs && by == null || starting()) return made;
        // Made by the game's own work, which a program only steers, it goes on as that work does; made in a program's call it is the program's.
        return programs ? carried(made, made.getClass().getInterfaces()) : carried(made, made.getClass().getInterfaces(), new Hooks.Games(made, by));
    }

    /** An argument on its way to an executor of the JDK's or a library's. */
    public static Object task(Object task, Class<?> as) {
        if (task == null || !held() || Proxy.isProxyClass(task.getClass()) || marked(task)) return task;
        if (!as.isInterface()) refuse("thread", "a task made earlier: " + task.getClass().getName());
        return carried(task, new Class<?>[]{as});
    }

    private static Object carried(Object to, Class<?>[] as) {
        return carried(to, as, new Carried(to, key()));
    }

    private static Object carried(Object to, Class<?>[] as, InvocationHandler how) {
        return Proxy.newProxyInstance(as[0].getClassLoader(), as, how);
    }

    /** @param key made by the player's key in a program's window, which it then goes on being */
    private record Carried(Object to, boolean key) implements InvocationHandler {
        @Override
        public Object invoke(Object self, Method m, Object[] args) throws Throwable {
            if (m.getDeclaringClass() == Object.class) return plain(self, to, m, args);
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

    /** What a carried one answers for itself. */
    static Object plain(Object self, Object to, Method m, Object[] args) {
        return switch (m.getName()) {
            case "equals" -> self == args[0];
            case "hashCode" -> System.identityHashCode(self);
            default -> to.toString();
        };
    }

    /** In the constructor of a class that is a task by itself, and for a window a program opened. */
    public static void mark(Object o) {
        if (o != null && held() && !starting()) note(o);
    }

    /** An image a program's own call makes is its to give back; one the game makes in a method whose arguments a program changed is the game's. */
    public static void mine(Object image) {
        if (!games()) mark(image);
    }

    /** Is what runs held the game's own method, with a program's arguments, and no call of the program's in it? */
    private static boolean games() {
        int[] held = HELD.get();
        return held[LENT] > 0 && held[0] == held[LENT];
    }

    /** Holds the thread for a method the game itself called, with a program's arguments. {@link #lent} ends it, with what this answers. */
    static int lend() {
        hold(); // the one whose arguments they are: Given.steer
        int[] held = HELD.get();
        int was = held[LENT];
        held[LENT] = held[0];
        return was;
    }

    static void lent(int was) {
        HELD.get()[LENT] = was;
        release();
    }

    /** As a window comes to the screen. Brought back by the player's key in a program's one, it stays what it was. */
    public static void shown(Object shown) {
        if (!key()) mark(shown);
    }

    private static void note(Object o) {
        sweep();
        MARKED.add(new Ref(o, GONE));
    }

    /**
     * As the text of a field changes: does it hold a program's words now? Emptied, it is the player's again. The mark is on the field and
     * not on the text: the game copies texts, and shares equal ones, the empty one above all.
     */
    public static void typed(Object field, Object text) {
        Rebuild now = rebuild;
        if (now != null && now.thread == Thread.currentThread() && calls == now.calls) return; // the window fills its new fields itself
        sweep();
        String taken = suggested;
        suggested = null;
        boolean programs = taken != null && text instanceof String line && !line.isEmpty() && taken.startsWith(line);
        Ref ref = new Ref(field, GONE);
        if ("".equals(text) ? !FIELDS.isEmpty() && FIELDS.remove(ref) : (held() ? !key() : programs || touched() || brought(field, text)) && FIELDS.add(ref)) asked = null;
    }

    /** What the line becomes by a suggestion of a program's making, until it stands there. */
    private static volatile String suggested;

    /** In place of a suggestion's own work, as the player takes it into the line: the offer may be a program's, by whatever list it came there. */
    public static String suggested(Suggestion offer, String line) {
        String made = offer.apply(line);
        suggested = Words.sentence(offer.getText()) || Given.text(offer.getText()) != null && offer.getText().indexOf(' ') >= 0 ? made : null;
        return made;
    }

    /** Does a text come into the field that a program gave the game some time? By more than a letter: those the player types. */
    private static boolean brought(Object field, Object text) {
        if (!(text instanceof String now) || !(field instanceof EditBox box)) return false;
        String was = box.getValue();
        int from = 0, end = 0, most = Math.min(was.length(), now.length());
        while (from < most && was.charAt(from) == now.charAt(from)) from++;
        while (end < most - from && was.charAt(was.length() - 1 - end) == now.charAt(now.length() - 1 - end)) end++;
        String came = now.substring(from, now.length() - end);
        return came.length() > 1 && (Given.text(came) != null || Given.text(now) != null);
    }

    /** A window that makes its widgets anew, for another size, say: which of its fields held a program's words. */
    private record Rebuild(Object window, Thread thread, int calls, List<Object> fields, List<Boolean> programs) {}

    private static volatile Rebuild rebuild;
    /** Calls through the door that run now, one in another: on the client thread alone. */
    static int calls;

    /**
     * Around that work: whose a text is does not change by it, whoever had the window made anew. A program's window is made anew held,
     * as the player's key in it is, for the work around it is the game's own ({@link #own}). Answers 1 for the first, and twice what
     * {@link #enter} would for the second.
     */
    public static int rebuild(Object window) {
        int key = 0;
        if (!held() && programs(window)) {
            hold();
            int[] held = HELD.get();
            key = 1 + held[2];
            held[2] = held[0];
        }
        if (rebuild != null || !held() && FIELDS.isEmpty()) return 2 * key;
        List<Object> had = fieldsOf(window);
        if (had == null) return 2 * key;
        rebuild = new Rebuild(window, Thread.currentThread(), calls, had, had.stream().map(Guard::programsField).toList());
        return 2 * key + 1;
    }

    public static void rebuilt(int entered) {
        if (entered % 2 == 1) carryOver();
        leave(entered / 2);
    }

    private static void carryOver() {
        Rebuild was = rebuild;
        rebuild = null;
        asked = null;
        if (!was.programs.contains(true)) return;
        List<Object> has = fieldsOf(was.window);
        // Another number of them: which is which is not known, and one was a program's.
        for (int i = 0; i < has.size(); i++) {
            boolean empty = has.get(i) instanceof EditBox box && box.getValue().isEmpty();
            if (!empty && (has.size() != was.fields.size() || was.programs.get(i))) FIELDS.add(new Ref(has.get(i), GONE));
        }
    }

    /** What came out of it, as {@link #refused} has it for a key. */
    public static void unlaid(Throwable t, int entered) {
        if (entered % 2 == 1) carryOver();
        refused(t, entered / 2);
    }

    /** A mod's window may not have its parts yet when it is first laid out, and say so by an exception: then it has no fields either. */
    private static List<Object> fieldsOf(Object window) {
        try {
            return fields.apply(window);
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static boolean programsField(Object field) {
        return field.getClass().isHidden() || FIELDS.contains(new Ref(field, null)); // a program's own class of one says what it likes
    }

    /** The last answer of {@link #programs}: a moving mouse asks for each step. */
    private record Asked(WeakReference<Object> window, long at, boolean answer) {}

    private static volatile Asked asked;
    private static final long FRAME = 15_000_000;

    /** Is the window a program's, by itself or by a field that holds a program's words? */
    private static boolean programs(Object shown) {
        if (shown == null) return false;
        if (marked(shown)) return true;
        sweep();
        if (FIELDS.isEmpty() && !Extended.any) return false;
        Asked last = asked;
        long now = System.nanoTime();
        if (last != null && last.window.get() == shown && now - last.at < FRAME) return last.answer;
        List<Object> has = fieldsOf(shown);
        boolean answer = has != null && has.stream().anyMatch(Guard::programsField);
        asked = new Asked(new WeakReference<>(shown), now, answer);
        return answer;
    }

    /** Forgets what is gone. */
    private static void sweep() {
        for (Object gone; (gone = GONE.poll()) != null; ) if (!MARKED.remove(gone) && !FIELDS.remove(gone)) MEMORY.remove(gone);
    }

    /** Before the making of a click that acts as whoever clicks it. */
    public static void click(Object action) {
        if (held() && !key() && ACTS.matcher(String.valueOf(action)).matches()) refuse("speech", "a click that acts as the player; let your program hear the click");
    }

    private static final Pattern ACTS = Pattern.compile("(?i)run_?command|custom|show_?dialog");
    private static final Pattern SUGGESTS = Pattern.compile("(?is).*suggest_?command.*");

    /**
     * Around the player's click on a line of text: a suggestion a program had made is typed into the chat by the program, not by the
     * player. The game suggests by itself as well, beside every wrong command, so the making is not refused.
     */
    public static int clicked(Object style) {
        if (MARKED.isEmpty() || !(style instanceof Style s) || s.getClickEvent() == null || !SUGGESTS.matcher(s.getClickEvent().toString()).matches()) return 0;
        return enter(s.getClickEvent());
    }


    /** Was it made by a program's call? */
    static boolean marked(Object o) {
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
        // Held already, it is a program that presses the key, or the player's own key at work.
        if (held()) return 0;
        Hooks.key();
        int[] held = HELD.get();
        if (MARKED.isEmpty() && FIELDS.isEmpty() && !Extended.any || !programs(window.get())) {
            if (held[KEYS] > 0) return 0;
            held[KEYS] = 1;
            return KEY;
        }
        hold();
        int was = held[2];
        held[2] = held[0];
        return 1 + was;
    }

    /** What came out of a key or a click ({@link #screen}): a refusal ends it there, anything else goes on as thrown. */
    public static void refused(Throwable t, int entered) {
        leave(entered);
        String refusal = entered > 0 || entered == KEY ? refusal(t) : null; // in the player's own window only what a program gave is refused
        if (refusal != null) {
            GamePart.LOG.info("In a program's window, at the player's key or as it was laid out: {}", refusal);
            return;
        }
        Guard.<RuntimeException>raise(t);
    }

    /** What {@link #screen} answers for a key in a window of the player's own, and {@link #line} and {@link #packet} for the player's own words. */
    private static final int KEY = -3, SAID = -4, ALONE = -5;

    public static void leave(int entered) {
        if (entered == KEY) HELD.get()[KEYS] = 0;
        if (entered == ALONE) HELD.get()[OWN]--;
        if (entered == SAID) HELD.get()[SAYING]--;
        if (entered <= 0) return;
        release();
        HELD.get()[2] = entered - 1;
    }

    // ---- ways out: called by rewritten code ----

    /** Before a call that is a way out whatever its arguments are. */
    public static void out(String kind, String what) {
        if (held()) refuse(kind, what);
        secret(kind, what);
        Given.Program by = steers(kind, NOTHING);
        if (by == null) return;
        try {
            refuse(kind, what);
        } catch (Throwable t) {
            ends(by, t);
            throw t;
        }
    }

    private static final Object[] NOTHING = {};

    /** Before a call into a class that may have been loaded before the guard came, and so asks nothing itself. */
    public static void unseen(String owner) {
        if (held() && !Rewriter.seen(owner)) refuse("closed", owner);
    }

    /** Before a call where the arguments decide. */
    public static void out(String kind, String what, Object[] args) {
        if (held()) {
            refusing(kind, what, args);
            return;
        }
        secret(kind, what);
        Given.Program by = steers(kind, args);
        if (by != null) {
            try {
                refusing(kind, what, args);
            } catch (Throwable t) {
                ends(by, t);
                throw t;
            }
        }
        Words.check(kind, what, args);
    }

    /** What a held thread may not, with these arguments. */
    private static void refusing(String kind, String what, Object[] args) {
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
            case "handle" -> {
                for (int i = 1; i < args.length; i++) if (!games(args[i])) refuse("code", what + " " + args[i].getClass().getName());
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
        } else if (!packet.getClass().getSimpleName().contains("CustomPayload") && (touched() || programs(window.get()))) {
            note(packet); // a program's window that closes by itself; a mod's own messages go on meanwhile
        }
    }

    private static void tell() {
        free(() -> {
            unsent.run();
            return null;
        });
    }

    /** Work of the game's own on an unheld thread, though a program's value brought it here. {@link #leave} ends it. */
    private static int alone() {
        if (near() == null) return -1;
        HELD.get()[OWN]++;
        return ALONE;
    }

    private static int said() {
        HELD.get()[SAYING]++;
        return SAID;
    }

    /** Around a line of the chat, before the game signs it: a signed one that is not sent would break the player's next. */
    public static int line(Object ignored) {
        if (!held() && !touched()) return said();
        if (held() && !key()) refuse("speech", "in the player's name");
        GamePart.LOG.info("Not sent, for the words are a program's: a line of the chat");
        tell();
        return DROP;
    }

    /**
     * Around what the chat keeps for the player's next line: a draft, the history the arrows bring back. A program's words there would go
     * out by the player's Enter later, when nobody knows any more whose they were.
     */
    public static int kept(Object ignored) {
        if (held() && !key()) refuse("speech", "left in the player's chat line");
        return held() || touched() || programs(window.get()) ? DROP : 0;
    }

    /** Around the draft: the chat leaves one as it closes, whoever closes it, and a refusal there would leave it half closed. */
    public static int draft(Object ignored) {
        return held() || touched() || programs(window.get()) ? DROP : 0;
    }

    /** What the player's shift-click on a line types into the chat: a line a program makes types nothing. */
    public static String insertion(String text) {
        return held() ? key() ? text : null : text != null && near() != null ? null : text;
    }

    /** Whom a socket of the game or a mod has heard from: it may answer. */
    public static void heard(Object from) {
        Words.heard(from);
    }

    /** The making of a thing that carries such lines. */
    public static void lines(Object made) {
        if (held() && !key()) refuse("speech", "left in the player's chat line");
    }

    /**
     * Around the sending of a packet. What the client says to the server in the player's name and with the player's rights
     * is the player's own; any other packet is written by the game as ever: a refusal inside its encoder would only drop
     * the connection. {@link #sent} ends it. By the player's own key in a program's window it is dropped, not refused: what
     * sends it goes on, and the window closes as ever.
     */
    public static int packet(Object packet) {
        if (packet != null && (marked(packet) || speaks(packet) && (held() ? key() : !(packet instanceof ServerboundCustomPayloadPacket) && touched()))) {
            GamePart.LOG.info("Not sent, for the words are a program's: {}", packet.getClass().getSimpleName());
            tell();
            return DROP;
        }
        if (!held()) return packet != null && speaks(packet) && !(packet instanceof ServerboundCustomPayloadPacket) ? said() : alone();
        if (packet != null && speaks(packet)) refuse("speech", "in the player's name: " + packet.getClass().getSimpleName());
        return own(packet);
    }

    /**
     * Around work that is the game's own whoever asks for it, and takes nothing of the program's: loading the packs anew, as F3+T
     * does, on many threads and with every mod in it; the sound engine's thread; laying the display out for another size, which mods answer
     * with libraries of their own. Refused in the middle, it would leave the
     * game without its textures or its sound. {@link #sent} ends it.
     */
    public static int own(Object ignored) {
        if (!held()) return alone();
        int[] held = HELD.get();
        int was = held[1];
        held[1] = held[0];
        return was;
    }

    public static void sent(int was) {
        if (was >= 0) HELD.get()[1] = was;
        else leave(was);
    }

    /** The account token, which {@code User} hands to a held thread as nothing. */
    public static String token(String token) {
        return held() ? "" : token;
    }

    /**
     * 1.21.1, before the bound texture is copied into an image: it fits, and lies row by row from the start, whatever was set before (the copy
     * sets neither the rows' length nor what is skipped). Whoever asks: a program may have changed either, and the game copies later.
     */
    public static void whole(int width, int height, int level) {
        //? if <26.1 {
        int w = com.mojang.blaze3d.platform.GlStateManager._getTexLevelParameter(3553, level, 4096), h = com.mojang.blaze3d.platform.GlStateManager._getTexLevelParameter(3553, level, 4097);
        if ((long) w * h > (long) width * height) throw new IllegalArgumentException("a texture of " + w + " x " + h + " does not fit an image of " + width + " x " + height);
        for (int skipped = 3330; skipped <= 3332; skipped++) com.mojang.blaze3d.platform.GlStateManager._pixelStore(skipped, 0); // GL_PACK_ROW_LENGTH, _SKIP_ROWS, _SKIP_PIXELS
        //?}
    }

    /** 1.21.1 and 26.1, before a part of an image goes into a texture: it lies in the image. */
    public static void part(int width, int height, int x, int y, int w, int h) {
        if (x < 0 || y < 0 || w < 0 || h < 0 || w > width - x || h > height - y) throw new IllegalArgumentException("a part outside the image, which is " + width + " x " + height);
    }

    /** In the making of the memory of a mesh. */
    public static void memory(Object made) {
        if (!held()) return;
        sweep();
        MEMORY.put(new Ref(made, GONE), HELD.get()[HOLD]);
    }

    /**
     * Around the memory of a mesh being given back or emptied: a program's call does it only to what this very call made, as the game does with
     * what it needs for a moment. Any other may be in use, by a mesh nobody has finished or on another thread, and stays as it is. The game's own method,
     * with whatever arguments, gives back as ever: kept, its memory would pile up with every call.
     */
    public static int back(Object memory) {
        return held() && !games() && !Integer.valueOf(HELD.get()[HOLD]).equals(MEMORY.get(new Ref(memory, null))) ? DROP : 0;
    }

    /** Before a piece of a mesh's memory is taken: there is such a piece, and no other thread's work is in it. Answers who takes it. */
    public static long piece(long memory, long used, int size, long taker) {
        if (memory == 0) throw new IllegalStateException("the memory of this mesh was given back");
        if (size < 0) throw new IllegalArgumentException("a piece of " + size + " bytes behind " + used);
        long me = Thread.currentThread().threadId();
        if (taker != 0 && taker != me && held()) refuse("thread", "the memory of a mesh another thread works on");
        return me;
    }

    /** Before a piece that begins as a copy of the one before it: there is one. */
    public static void behind(long used, int size) {
        if (used < size) throw new IllegalStateException("no vertex before this one");
    }

    /** The place a mesh writes its vertex to, if its memory lies where it lay when it got that place. */
    public static long still(long place, int moved, int then) {
        if (place != -1 && moved != then) throw new IllegalStateException("the memory of this mesh has moved since its last vertex was begun");
        return place;
    }

    /** {@code Math.multiplyExact} for a shift. */
    public static int shifted(int n, int by) {
        return Math.multiplyExact(n, 1 << (by & 31));
    }

    /** Longer than any card takes a vertex; the longest of the game's own has under a hundred bytes. */
    private static final int LONGEST_VERTEX = 1 << 16;

    /** In the making of a vertex' layout: where its parts lie, or the parts themselves, and how long it is. */
    public static void layout(List<?> parts, int size) {
        if (size < 0 || size > LONGEST_VERTEX) throw new IllegalArgumentException("a vertex of " + size + " bytes");
        for (Object p : parts) within(p instanceof Integer at ? at : place(p), size);
    }

    private static int place(Object part) {
        //? if >=26.4 {
        /*if (part instanceof com.mojang.blaze3d.vertex.VertexFormatElement e) return e.offset();
        *///?} elif >=26.3 {
        /*if (part instanceof com.mojang.renderpearl.api.vertex.VertexFormatElement e) return e.offset();
        *///?}
        throw new IllegalArgumentException("no part of a vertex: " + part);
    }

    /**
     * What a sorter answers: as many numbers as there are points, each the number of one. Another answer is an error of the program's that asks;
     * where the game asks by itself the points stay in their own order, for nobody there would handle an error.
     */
    public static int[] sorted(int[] order, Object points) {
        int n = points instanceof Object[] a ? a.length : count(points);
        String wrong = order == null ? "no order" : order.length != n ? order.length + " in order, of " + n : null;
        for (int i = 0; wrong == null && i < n; i++) if (order[i] < 0 || order[i] >= n) wrong = "number " + order[i] + " of " + n;
        if (wrong == null) return order;
        if (held()) throw new IllegalArgumentException(wrong);
        int[] own = new int[n];
        for (int i = 0; i < n; i++) own[i] = i;
        return own;
    }

    private static int count(Object points) {
        //? if >=26.1 {
        /*if (points instanceof com.mojang.blaze3d.vertex.CompactVectorArray a) return a.size();
        *///?}
        throw new IllegalArgumentException("no points");
    }

    /** Images whose pixels are being walked through by the thread that asks a function about each. */
    private static final ThreadLocal<List<Object>> WALKED = ThreadLocal.withInitial(ArrayList::new);

    public static int walk(Object image) {
        WALKED.get().add(image);
        return 0;
    }

    public static void walked(int ignored) {
        WALKED.get().removeLast();
    }

    /** Before an image gives its memory back. */
    public static void closing(Object image) {
        for (Object walked : WALKED.get()) if (walked == image) throw new IllegalStateException("its pixels are being read");
    }

    /** Where in a vertex a part of it lies. */
    public static int within(int at, int vertex) {
        if (at < 0 || at >= vertex) throw new IllegalArgumentException("a part at " + at + " of a vertex of " + vertex + " bytes");
        return at;
    }

    /** A thing of the game's or a number: no text, file or class, and nothing of the JDK's that could lead out of the game. */
    private static boolean games(Object o) {
        return o == null || o instanceof Boolean || o instanceof Number && o.getClass().getName().startsWith("java.lang.") || o.getClass().getClassLoader() != null && !o.getClass().isArray() && !(o instanceof Path || o instanceof File || o instanceof Thread || o instanceof ClassLoader || o instanceof CharSequence) && !Proxy.isProxyClass(o.getClass())
                && !Exits.library.test(org.objectweb.asm.Type.getInternalName(o.getClass()));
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
        String door = Door.class.getName(), carried = Carried.class.getName(), games = Hooks.Games.class.getName();
        return StackWalker.getInstance().walk(frames -> frames
                .takeWhile(f -> !f.getClassName().equals(door) && !f.getClassName().equals(carried) && !f.getClassName().equals(games))
                .anyMatch(f -> f.getMethodName().equals("<clinit>")
                        || f.getMethodName().equals("loadClass") && !Rewriter.seen(f.getClassName().replace('.', '/'))));
    }

    /** The guard's own words in an error, however deep, or null: then it is not the guard's. */
    static String refusal(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) if (String.valueOf(c.getMessage()).startsWith(REFUSED)) return c.getMessage();
        return null;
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
