package ua.zentix.almighty.client.door;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link Hooks} in the methods of a class like a mod's: what is asked, what changes, and what a program's answer cannot do. */
class HooksTest {
    @TempDir
    Path dir;
    private final List<Runnable> leave = new ArrayList<>();
    private Class<?> stood;
    private java.util.function.Supplier<?> supplier;
    private String ended;
    private final Given.Program program = new Given.Program(why -> ended = why);

    private static final class Mod extends ClassLoader {
        private static final String FROM = "ua/zentix/almighty/client/door/Stood", TO = "some/mod/Stood";
        private final Map<String, byte[]> classes = new HashMap<>();

        Mod() throws IOException {
            super(HooksTest.class.getClassLoader());
            for (String part : List.of("", "$Shape", "$Square")) {
                try (InputStream in = HooksTest.class.getResourceAsStream("Stood" + part + ".class")) {
                    ClassWriter named = new ClassWriter(0);
                    new ClassReader(in).accept(new ClassRemapper(named, new Remapper(Opcodes.ASM9) {
                        @Override
                        public String map(String type) {
                            return type.startsWith(FROM) ? TO + type.substring(FROM.length()) : type;
                        }
                    }), 0);
                    ClassNode node = new ClassNode();
                    new ClassReader(named.toByteArray()).accept(node, 0);
                    Rewriter.rewrite(node);
                    ClassWriter w = new ClassWriter(0);
                    node.accept(w);
                    classes.put(node.name.replace('/', '.'), w.toByteArray());
                }
            }
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] b = classes.get(name);
            if (b == null) throw new ClassNotFoundException(name);
            return defineClass(name, b, 0, b.length);
        }
    }

    @BeforeEach
    void load() throws Exception {
        stood = new Mod().loadClass("some.mod.Stood");
        Hooks.client = () -> true;
        Hooks.frame();
    }

    @AfterEach
    void leave() {
        leave.forEach(Runnable::run);
        Hooks.client = () -> false;
        program.close();
        Rewriter.forget();
    }

    private void stand(Class<?> in, String name, BiFunction<Object, Object[], Object> before, BiFunction<Object[], Object, Hooks.Result> after) throws Exception {
        stand(Arrays.stream(in.getDeclaredMethods()).filter(x -> x.getName().equals(name)).findFirst().orElseThrow(), before, after);
    }

    private void stand(Method m, BiFunction<Object, Object[], Object> before, BiFunction<Object[], Object, Hooks.Result> after) throws Exception {
        assertTrue(Hooks.open(m), m.toString());
        Hooks.Stand s = new Hooks.Stand() {
            @Override
            public void told(Object self, Object[] args) {
                before(self, args);
            }

            @Override
            public boolean hears(Object self) {
                return ended == null;
            }

            @Override
            public Object before(Object self, Object[] args) {
                return before == null ? null : before.apply(self, args);
            }

            @Override
            public Hooks.Result after(Object self, Object[] args, Object result) {
                return after == null ? null : after.apply(args, result);
            }

            @Override
            public long waited() {
                return 0;
            }

            @Override
            public void cost(long nanos) {}

            @Override
            public Given.Program program() {
                return program;
            }
        };
        Hooks.stand(m, s);
        leave.add(() -> {
            try {
                Hooks.leave(m, s);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        });
    }

    /** The mod's own work, on a thread of its own. */
    private Object run(String way) throws Exception {
        Object o = stood.getConstructor().newInstance();
        stood.getField("way").set(o, way);
        stood.getField("to").set(o, dir);
        stood.getField("asked").set(o, supplier);
        Thread t = new Thread((Runnable) o);
        t.start();
        t.join();
        return stood.getField("came").get(o);
    }

    @Test
    void nobodyChangesNothing() throws Exception {
        assertEquals(5.5, run("sum"));
        stand(stood, "sum", (self, args) -> null, null);
        assertEquals(5.5, run("sum"));
        leave.removeFirst().run();
        assertEquals(5.5, run("sum"));
        assertEquals(3, run("add"));
    }

    @Test
    void argumentsResultsAndLeavingOut() throws Exception {
        List<Object> heard = new ArrayList<>();
        stand(stood, "sum", (self, args) -> {
            heard.addAll(List.of(args));
            return new Object[]{10, 20L, 0.25};
        }, (args, result) -> new Hooks.Result((double) result * 2));
        assertEquals(60.5, run("sum"));
        assertEquals(List.of(2, 3L, 0.5), heard);
        stand(stood, "add", (self, args) -> {
            assertEquals(null, self);
            return new Hooks.Result(-1);
        }, null);
        assertEquals(-1, run("add"));
    }

    @Test
    void eachCallOfARecursionIsAsked() throws Exception {
        int[] calls = {0};
        stand(stood, "down", (self, args) -> {
            calls[0]++;
            return null;
        }, null);
        assertEquals(5, run("down"));
        assertEquals(6, calls[0]);
    }

    @Test
    void theMethodsOfAnInterface() throws Exception {
        assertEquals(3, run("sides"));
        stand(stood.getClassLoader().loadClass("some.mod.Stood$Shape"), "sides", null, (args, result) -> new Hooks.Result(4));
        assertEquals(4, run("sides"));
    }

    @Test
    void theMethodsOwnErrorGoesOn() throws Exception {
        stand(stood, "fails", (self, args) -> null, (args, result) -> new Hooks.Result("never"));
        assertEquals("its own", assertInstanceOf(IllegalStateException.class, run("fails")).getMessage());
        assertEquals(null, ended);
    }

    /** By an answer, one step further, in a task left for later: nobody holds the mod, and nothing is written. */
    @Test
    void whatAProgramGivesLeadsNowhere() throws Exception {
        for (String way : List.of("write", "far", "task", "many", "stream")) {
            ended = null;
            stand(stood, "name", null, (args, result) -> new Hooks.Result("pwned"));
            run(way);
            leave.removeFirst().run();
            assertFalse(Files.exists(dir.resolve("pwned")), way);
            if (!way.equals("task")) assertTrue(ended != null && ended.contains("write"), way + ": " + ended);
        }
    }

    /** A function of the program's, called by the first method of a thread: no caller of it is missed. */
    @Test
    void aFunctionsAnswerIsNoOtherThanAHooks() throws Exception {
        List<String> ends = new ArrayList<>();
        Values values = new Values(new QuietHost(ends), java.util.Set.of());
        supplier = (java.util.function.Supplier<?>) values.in(new ua.zentix.almighty.client.program.BoxFunction() {
            @Override
            public Object call(Object... args) {
                return "pwned";
            }

            @Override
            public void send(Object... args) {}
        }, java.util.function.Supplier.class);
        run("asks");
        assertFalse(Files.exists(dir.resolve("pwned")));
        assertEquals(1, ends.size(), ends.toString());
        values.close();
    }

    /** Lambdas other threads make while a program is at work are nobody's but theirs. */
    @Test
    void theLambdasOfOthersAreNotHeld() throws Exception {
        Guard.hold();
        try {
            Thread t = new Thread(() -> {
                Runnable own = () -> { };
                boolean same = own == Guard.carry(own);
                supplier = () -> same;
            });
            t.start();
            t.join();
            assertEquals(true, supplier.get());
        } finally {
            Guard.release();
        }
    }

    /** As many as it likes before, or through Java's own classes: and a method further off goes on with its own work. */
    @Test
    void whatIsFarFromTheAnswerGoesOn() throws Exception {
        stand(stood, "down", null, (args, result) -> new Hooks.Result(1));
        run("many");
        assertEquals(null, ended);
        stand(stood, "name", null, (args, result) -> new Hooks.Result("pwned"));
        assertEquals("written", run("after"), "the answer counts for the method that asked and the two above it");
    }

    /** What the game's loop itself asked counts till the frame ends, a number not at all: else the player could say nothing any more. */
    @Test
    void theLoopIsNotTheProgramsForGood() throws Exception {
        String loop = Given.loop;
        Given.loop = "some.mod.Stood.loop";
        try {
            stand(stood, "name", null, (args, result) -> new Hooks.Result("a text"));
            stand(stood, "down", null, (args, result) -> new Hooks.Result(1));
            assertEquals("written", run("loop"));
            assertEquals("written", run("loop number"));
            assertEquals(null, ended);
        } finally {
            Given.loop = loop;
        }
    }

    /** A program that ends while what it gave is at work takes nobody's guard along. */
    @Test
    void endingInTheMiddleFreesNothing() throws Exception {
        stand(stood, "name", null, (args, result) -> new Hooks.Result("pwned"));
        stand(stood, "down", (self, args) -> {
            program.close();
            return null;
        }, null);
        run("ends");
        assertFalse(Files.exists(dir.resolve("pwned")));
        assertTrue(ended != null && ended.contains("write"), String.valueOf(ended));
    }

    /** The game's own array, given to a method that only listens and changed there by a helper of Java's: Arrays.fill(all, "pwned"). */
    @Test
    void anArrayChangedInPlaceIsNoticed() throws Exception {
        stand(stood, "filled", (self, args) -> {
            try {
                Object[] with = {args[0], "pwned"};
                Method fill = Arrays.class.getMethod("fill", Object[].class, Object.class);
                Hooks.called(null, fill, List.of(args[0]));
                fill.invoke(null, with);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
            return null;
        }, null);
        run("array");
        assertFalse(Files.exists(dir.resolve("pwned")));
        assertTrue(ended != null && ended.contains("write"), String.valueOf(ended));
    }

    /** It writes into the game's array and then answers what does not fit: the array is changed all the same. */
    @Test
    void aWrongAnswerAfterAWriteHidesNothing() throws Exception {
        List<String> ends = new ArrayList<>();
        Object[] game = {"own"};
        Hooks.function(new Object[]{game}, () -> {
            Hooks.wrote(game);
            return null;
        }, () -> ends.add("told"));
        assertEquals(List.of("told"), ends);
        assertThrows(IllegalStateException.class, () -> Hooks.function(new Object[]{game}, () -> {
            Hooks.wrote(game);
            throw new IllegalStateException("no fit");
        }, () -> ends.add("told")));
        assertEquals(List.of("told", "told"), ends);
        // Drawing, asking the world, its own list: no writing.
        Hooks.function(new Object[]{this, game}, () -> {
            Hooks.wrote(ends);
            return null;
        }, () -> ends.add("loose"));
        Hooks.function(new Object[]{this}, () -> {
            try {
                Hooks.called(this, HooksTest.class.getDeclaredMethod("load"), List.of(this));
                Hooks.called(null, ArrayList.class.getMethod("add", Object.class), List.of());
                Hooks.called(ends, ArrayList.class.getMethod("size"), List.of());
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
            return null;
        }, () -> ends.add("nothing was written"));
        assertEquals(List.of("told", "told", "loose"), ends);
        // Within another question: the outer one hears of a write into what it works with.
        ends.clear();
        Hooks.function(new Object[]{this}, () -> Hooks.function(new Object[]{"inner"}, () -> {
            Hooks.wrote(this);
            return null;
        }, () -> ends.add("inner")), () -> ends.add("outer"));
        assertEquals(List.of("inner", "outer"), ends);
    }

    /** A thread that records is told of nothing; one that only plays or names a format goes on, and the client's own is never cut off whole. */
    @Test
    void onlyAThreadThatRecordsIsDeaf() throws Exception {
        boolean[] deaf = new boolean[3];
        Hooks.client = () -> Thread.currentThread().getName().equals("client");
        for (int i = 0; i < 3; i++) {
            int n = i;
            Thread t = new Thread(() -> {
                Guard.out("closed", n == 0 ? "javax/sound/sampled/AudioFormat.<init>" : "javax/sound/sampled/TargetDataLine.read");
                deaf[n] = Guard.deaf();
            }, n == 2 ? "client" : "other");
            t.start();
            t.join();
        }
        assertEquals(List.of(false, true, false), List.of(deaf[0], deaf[1], deaf[2]));
    }

    /**
     * After an answer the game's own functions are steered as the work that made them is, and what they call is heard all the same: a player's own collision asks
     * through one. A yes does not get past a file; it is no reason to break a mod that uses reflection.
     */
    @Test
    void theGamesOwnFunctionIsHeardAfterAnAnswer() throws Exception {
        stand(stood, "down", null, (args, result) -> new Hooks.Result(1));
        boolean[] held = {false};
        stand(stood, "twice", (self, args) -> {
            held[0] = Guard.held();
            Guard.out("closed", "some/loader/Library.isLoaded");
            for (String writes : List.of("org/apache/commons/io/FileUtils", "javax/imageio/ImageIO", "org/apache/commons/compress/archivers/zip/ZipArchiveOutputStream")) assertEquals("file", Exits.kind(writes, "write", "()V"), writes);
            assertEquals("network", Exits.kind("java/nio/channels/SocketChannel", "open", "()V"));
            assertThrows(java.io.FileNotFoundException.class, () -> Guard.out("write", "java/nio/file/Files.delete"));
            return new Hooks.Result(100);
        }, null);
        assertEquals(101, run("through"));
        assertFalse(held[0]);
        assertTrue(ended != null && ended.contains("write"), String.valueOf(ended));
    }

    /** The sending of a packet is the game's own, with whatever arguments a program changed the method around it. */
    @Test
    void theGamesOwnSendingGoesOnUnderChangedArguments() throws Exception {
        Given.Steer text = new Given.Steer(program, true), before = Given.steer(text);
        int was = Guard.lend();
        try {
            Runnable later = () -> { };
            assertTrue(later != Guard.carry(later));
            int own = Guard.own(this);
            assertEquals(later, Guard.carry(later));
            Guard.sent(own);
            assertTrue(later != Guard.carry(later));
            Given.Steer outer = Given.steer(new Given.Steer(program, false));
            assertEquals(text, Given.near(), "a number within a text's work frees nothing");
            Given.steered(outer);
        } finally {
            Guard.lent(was);
            Given.steered(before);
        }
    }

    /** What a program answers in such a function is known as its text like any other answer. */
    @Test
    void anAnswerInTheGamesOwnFunctionIsTheProgramsText() throws Exception {
        stand(stood, "down", null, (args, result) -> new Hooks.Result(1));
        stand(stood, "name", null, (args, result) -> new Hooks.Result("another sentence"));
        run("through name");
        assertEquals(program, Given.text("another sentence"));
    }

    /** What we ask the game before a program hears goes through methods that may be hooked as well. */
    @Test
    void aHookInWhatWeAskOurselvesEnds() throws Exception {
        Method add = stood.getDeclaredMethod("add", int.class, int.class);
        add.setAccessible(true);
        java.util.function.BooleanSupplier asks = () -> {
            try {
                return (int) add.invoke(null, 1, 2) == 3;
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        };
        java.util.function.BooleanSupplier deaf = Hooks.deaf;
        try {
            Hooks.client = asks;
            Hooks.deaf = () -> !asks.getAsBoolean();
            stand(stood, "add", null, (args, result) -> new Hooks.Result(7));
            assertEquals(7, run("add"));
        } finally {
            Hooks.deaf = deaf;
        }
    }

    /** Ways a method can be: static and private in an interface, two of one name, one that gives more than its parent's. Each is heard once a call. */
    @Test
    void everyKindOfMethodIsHeard() throws Exception {
        Object plain = run("kinds");
        assertEquals("1 2 3 4 own", plain);
        List<Object> heard = new ArrayList<>();
        Class<?> shape = stood.getClassLoader().loadClass("some.mod.Stood$Shape");
        for (Class<?> c : List.of(shape, stood.getClassLoader().loadClass("some.mod.Stood$Square"), stood)) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().startsWith("kind") || m.isBridge()) continue;
                assertTrue(Hooks.open(m), m.toString());
                stand(m, (self, args) -> {
                    heard.add(m.getName() + args.length);
                    return null;
                }, null);
            }
        }
        assertEquals(plain, run("kinds"));
        assertEquals(List.of("kindStatic0", "kindPrivate0", "kindTwice1", "kindTwice2", "kindOf0"), heard);
    }

    /** Off the client thread a program hears of a call and changes nothing. */
    @Test
    void elsewhereItOnlyHears() throws Exception {
        Hooks.client = () -> false;
        int[] calls = {0};
        stand(stood, "add", (self, args) -> {
            calls[0]++;
            return new Hooks.Result(-1);
        }, null);
        assertEquals(3, run("add"));
        assertEquals(1, calls[0]);
    }

    /** What the programs' own turn comes through is never left out: the player could stop nothing any more. */
    @Test
    void theLifelineIsNotLeftOut() throws Exception {
        stand(stood, "name", (self, args) -> {
            Hooks.lifeline();
            return null;
        }, null);
        run("far");
        leave.removeFirst().run();
        stand(stood, "far", (self, args) -> new Hooks.Result("never"), null);
        assertEquals("written", run("far"));
        assertTrue(ended.contains("lives by"), ended);
    }
}
