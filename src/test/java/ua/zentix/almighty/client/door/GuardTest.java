package ua.zentix.almighty.client.door;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import ua.zentix.almighty.view.Png;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The guard in a class like any mod's ({@link Victim}), loaded as a loader does it: what it lets through and what not. */
final class GuardTest {
    private static Class<?> victim;
    @TempDir
    Path dir;

    /** Where {@link Victim} stands for the test: a package of nobody's, for NeoForge 26.x lets no other loader define a class of a mod's. */
    private static final String MOD = "some/mod/Victim";

    /** A loader that hands the classes of {@link Victim} to the rewriter, as a mod loader does. */
    private static final class Loader extends ClassLoader {
        Loader() {
            super(GuardTest.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            String mod = MOD.replace('/', '.'), victim = Type.getInternalName(Victim.class);
            if (!name.startsWith(mod)) return super.loadClass(name, resolve);
            Class<?> known = findLoadedClass(name);
            if (known != null) return known;
            try (InputStream in = getResourceAsStream(victim + name.substring(mod.length()) + ".class")) {
                ClassNode node = new ClassNode();
                new ClassReader(in).accept(new ClassRemapper(node, new Remapper(Opcodes.ASM9) {
                    @Override
                    public String map(String type) {
                        return type.startsWith(victim) ? MOD + type.substring(victim.length()) : type;
                    }
                }), 0);
                assertTrue(Rewriter.rewrite(node) || name.contains("$"));
                ClassWriter w = new ClassWriter(0);
                node.accept(w);
                return defineClass(name, w.toByteArray(), 0, w.toByteArray().length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    @BeforeAll
    static void load() throws ClassNotFoundException {
        victim = new Loader().loadClass(MOD.replace('/', '.'));
    }

    @BeforeEach
    void noProgramYet() {
        Words.forget();
    }

    private static Object call(String name, Object... args) throws Throwable {
        for (Method m : victim.getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != args.length) continue;
            try {
                return m.invoke(null, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }
        throw new NoSuchMethodException(name);
    }

    private static Object held(String name, Object... args) throws Throwable {
        Guard.hold();
        try {
            return call(name, args);
        } finally {
            Guard.release();
        }
    }

    private static void refused(String kind, String name, Object... args) {
        Throwable t = assertThrows(Throwable.class, () -> held(name, args), name);
        while (t.getCause() != null) t = t.getCause();
        assertTrue(String.valueOf(t.getMessage()).startsWith("refused to a program: " + kind), name + ": " + t);
    }

    @Test
    void theGameItselfIsNotHeld() throws Throwable {
        Path to = dir.resolve("own");
        assertNotNull(call("write", to));
        call("stream", dir.resolve("own2").toFile());
        call("reference", to);
        assertFalse(Files.exists(to));
        assertNotNull(call("reflect"));
        assertEquals("b", call("above", java.net.URI.create("http://127.0.0.1:9/").toURL().openConnection()));
        ((Runnable) call("later", to)).run();
        assertTrue(Files.exists(to));
        assertEquals("written", call("task", to));
    }

    @Test
    void everyWayOutIsRefusedToAHeldThread() {
        Path to = dir.resolve("held");
        refused("write", "write", to);
        refused("write", "stream", to.toFile());
        refused("read", "read");
        refused("process", "process");
        refused("network", "connect", 9);
        refused("reflection", "reflect");
        refused("write", "reference", to);
        assertFalse(Files.exists(to));
    }

    @Test
    void workLeftForLaterStaysHeld() throws Throwable {
        Path to = dir.resolve("later");
        Runnable later = (Runnable) held("later", to);
        assertThrows(Exception.class, later::run, "a lambda run when its program is gone");
        CompletionException e = assertThrows(CompletionException.class, () -> ((java.util.concurrent.CompletableFuture<?>) held("pool", to)).join());
        assertTrue(e.getMessage().contains("refused to a program"), e.getMessage());
        refused("write", "task", to);
        assertFalse(Files.exists(to));
    }

    @Test
    void whatIsInertGoesOn() throws Throwable {
        Object own = call("inert", 1, 2L, 3.9, "four", new int[]{5, 6});
        assertEquals(own, held("inert", 1, 2L, 3.9, "four", new int[]{5, 6}));
        assertEquals(22L, own);
    }

    @Test
    void aProgramsFunctionInsideACallIsFreeAndItsOwnCallsAreHeldAgain() {
        Guard.hold();
        try {
            assertTrue(Guard.held());
            Guard.free(() -> {
                assertFalse(Guard.held());
                refused("write", "write", dir.resolve("nested"));
                assertFalse(Guard.held());
                return null;
            });
            assertTrue(Guard.held());
            int was = Guard.packet("a packet of the game");
            assertFalse(Guard.held());
            Guard.sent(was);
            assertTrue(Guard.held());
        } finally {
            Guard.release();
        }
        assertFalse(Guard.held());
    }

    /** A host that was only looked up, or listened on, is not one gone to: neither is another port of one gone to. */
    @Test
    void aPlaceIsKnownWithItsPort() throws Throwable {
        try (ServerSocket own = new ServerSocket(0); ServerSocket other = new ServerSocket(0)) {
            InetAddress here = (InetAddress) call("lookUp", "localhost");
            call("connect", here, own.getLocalPort());
            Words.add("localhost:" + other.getLocalPort());
            call("lookUp", "localhost");
            call("connect", here, own.getLocalPort());
            assertThrows(java.net.ConnectException.class, () -> call("connect", here, other.getLocalPort()));
        }
    }

    /** The server the player joined may stand in any program's text: a mod's voice still goes to its other port. Not so at home. */
    @Test
    void aProgramThatNamesTheServerStopsNoModsTraffic() throws Exception {
        InetAddress far = InetAddress.getByAddress("play.example.com", new byte[]{93, 5, 5, 5}), near = InetAddress.getByAddress("box.example.com", new byte[]{10, 0, 0, 7});
        Thread joins = new Thread(() -> {
            for (InetAddress a : new InetAddress[]{far, near}) Words.check("network", "Bootstrap.connect", new Object[]{a, 25565});
        }, "Server Connector #1");
        joins.start();
        joins.join();
        Words.add("welcome to play.example.com and box.example.com");
        Words.check("network", "DatagramPacket.<init>", new Object[]{far, 24454});
        assertThrows(java.net.ConnectException.class, () -> Words.check("network", "java/net/DatagramPacket.<init>", new Object[]{near, 24454}), "at home, and named by a program");
        assertThrows(java.net.ConnectException.class, () -> Words.check("network", "Socket.<init>", new Object[]{"box.example.com", 22}));
    }

    /** An address written as a number has no name, and a mod may give it to a socket or a letter at once. */
    @Test
    void anAddressWithoutANameIsAPlaceToo() throws Exception {
        Words.add("10 0 0 7 and 93.5.5.5");
        for (String what : new String[]{"io/netty/bootstrap/Bootstrap.connect", "java/net/Socket.<init>", "java/net/DatagramPacket.<init>"}) {
            // At home a letter is let through that no program's word names: a voice mod's, say.
            if (!what.contains("Datagram")) assertThrows(java.net.ConnectException.class, () -> Words.check("network", what, new Object[]{InetAddress.getByAddress(new byte[]{10, 0, 0, 7}), 22}), what);
            assertThrows(java.net.ConnectException.class, () -> Words.check("network", what, new Object[]{InetAddress.getByAddress(new byte[]{93, 5, 5, 5}), 22}), what);
            assertThrows(java.net.ConnectException.class, () -> Words.check("network", what, new Object[]{InetAddress.getByAddress("named.example.com", new byte[]{93, 5, 5, 5}), 22}), what);
            Words.check("network", what, new Object[]{InetAddress.getByAddress(new byte[]{93, 5, 5, 6}), 22});
        }
    }

    /** A class over raw memory answers questions; what writes, touches memory, calls a way out or gives more than a plain value stays shut. */
    @Test
    void aRawClassMayOnlyBeAsked() {
        ClassNode raw = new ClassNode();
        raw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "game/Raw", null, "java/lang/Object", null);
        method(raw, "touches", "()I", Opcodes.INVOKESTATIC, "org/lwjgl/system/MemoryUtil", "memGetInt", "(J)I");
        method(raw, "width", "()I", 0, null, null, null);
        method(raw, "twice", "()I", Opcodes.INVOKEVIRTUAL, "game/Raw", "width", "()I");
        method(raw, "through", "()I", Opcodes.INVOKEVIRTUAL, "game/Raw", "touches", "()I");
        method(raw, "most", "()I", Opcodes.INVOKESTATIC, "java/lang/Math", "max", "(II)I");
        method(raw, "handle", "()I", Opcodes.INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invokeExact", "()I");
        method(raw, "map", "()I", Opcodes.INVOKEINTERFACE, "java/util/Map", "size", "()I");
        method(raw, "address", "()J", 0, null, null, null);
        method(raw, "places", "()[I", 0, null, null, null);
        method(raw, "at", "(J)I", 0, null, null, null);
        Addresses.note(raw);
        assertTrue(Addresses.raw("game/Raw"));
        for (String open : List.of("width", "twice", "most")) assertTrue(Addresses.asks("game/Raw", open, "()I"), open);
        for (String shut : List.of("touches", "through", "handle", "map")) assertFalse(Addresses.asks("game/Raw", shut, "()I"), shut);
        assertFalse(Addresses.asks("game/Raw", "address", "()J"));
        assertFalse(Addresses.asks("game/Raw", "places", "()[I"));
        assertFalse(Addresses.asks("game/Raw", "at", "(J)I"));
        // What a class below puts in the place of a question may do more, and the inherited one leads to it.
        ClassNode between = new ClassNode(), below = new ClassNode();
        between.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "game/Between", null, "game/Raw", null);
        below.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "game/Below", null, "game/Between", null);
        method(below, "width", "()I", Opcodes.INVOKESTATIC, "org/lwjgl/system/MemoryUtil", "memGetInt", "(J)I");
        method(below, "most", "()I", 0, null, null, null);
        Addresses.note(between);
        Addresses.note(below);
        for (String shut : List.of("width", "twice")) assertFalse(Addresses.asks("game/Raw", shut, "()I"), shut);
        assertTrue(Addresses.asks("game/Raw", "most", "()I"));
    }

    /** A window's handle, say: the class that keeps one may be asked, and nothing else; a class with a clock of its own is no such one. */
    @Test
    void aClassThatKeepsAHandleMayOnlyBeAsked() {
        ClassNode window = new ClassNode(), clock = new ClassNode();
        for (ClassNode c : List.of(window, clock)) {
            c.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, c == window ? "game/Window" : "game/Clock", null, "java/lang/Object", null);
            c.visitField(Opcodes.ACC_PRIVATE, "number", "J", null, null);
            method(c, "width", "()I", 0, null, null, null);
            method(c, "number", "()J", 0, null, null, null);
            MethodVisitor m = c.visitMethod(Opcodes.ACC_PUBLIC, "title", "()V", null, null);
            if (c == window) {
                m.visitVarInsn(Opcodes.ALOAD, 0);
                m.visitFieldInsn(Opcodes.GETFIELD, c.name, "number", "J");
            } else {
                m.visitMethodInsn(Opcodes.INVOKESTATIC, "org/lwjgl/sdl/SDLVideo", "SDL_GL_GetCurrentWindow", "()J", false);
            }
            m.visitVarInsn(Opcodes.LSTORE, 1);
            m.visitVarInsn(Opcodes.LLOAD, 1);
            m.visitMethodInsn(Opcodes.INVOKESTATIC, "org/lwjgl/sdl/SDLVideo", "SDL_RaiseWindow", "(J)V", false);
            m.visitInsn(Opcodes.RETURN);
            m.visitMaxs(2, 3);
            Addresses.note(c);
        }
        assertTrue(Addresses.raw("game/Window"));
        assertTrue(Addresses.handle("game/Window", "number"));
        assertTrue(Addresses.asks("game/Window", "width", "()I"));
        for (String shut : List.of("number()J", "title()V")) assertFalse(Addresses.asks("game/Window", shut.substring(0, shut.indexOf('(')), shut.substring(shut.indexOf('('))), shut);
        assertFalse(Addresses.raw("game/Clock"));
        assertFalse(Addresses.handle("game/Clock", "number"));
    }

    /** Where the parts of a vertex lie, as its layout keeps it. */
    public static final class Layout {
        public static int[] places() {
            return new int[]{0, 12};
        }
    }

    /** Numbers that a class over raw memory goes by reach a program as a copy; any other array stays the game's own. */
    @Test
    void whatRawMemoryGoesByIsReadAsACopy() throws Exception {
        int[] own = {0, 12};
        Method places = Layout.class.getMethod("places");
        assertEquals(own, Reach.given(places, own), "nobody goes by it yet");
        ClassNode raw = new ClassNode();
        raw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "game/Writer", null, "java/lang/Object", null);
        method(raw, "touches", "()I", Opcodes.INVOKESTATIC, "org/lwjgl/system/MemoryUtil", "memGetInt", "(J)I");
        method(raw, "begins", "()V", Opcodes.INVOKESTATIC, Type.getInternalName(Layout.class), "places", "()[I");
        Addresses.note(raw);
        int[] given = (int[]) Reach.given(places, own);
        assertArrayEquals(own, given);
        given[1] = 5;
        assertEquals(12, own[1]);
        assertEquals("a text", Reach.given(places, "a text"));
    }

    /** The game may have given its memory back by the time a program hands it over. */
    @Test
    void aBufferOfRawMemoryIsNotTaken() {
        Values values = new Values(new QuietHost(new ArrayList<>()), Set.of());
        assertThrows(SecurityException.class, () -> values.in(new Values.Ref(java.nio.ByteBuffer.allocateDirect(4)), java.nio.ByteBuffer.class));
        assertThrows(SecurityException.class, () -> values.in(new Values.Ref(java.nio.ByteBuffer.allocate(4)), java.nio.ByteBuffer.class));
        assertThrows(SecurityException.class, () -> values.in(new Values.Ref(new java.nio.ByteBuffer[1]), Object[].class));
    }

    /** Before a mesh is written, whatever its layout says and whatever became of its memory meanwhile. */
    @Test
    void aMeshIsWrittenIntoItsOwnMemoryAlone() {
        assertEquals(12, Guard.within(12, 16));
        for (int[] at : new int[][]{{-1, 16}, {16, 16}, {0, 0}, {0, -4}, {Integer.MAX_VALUE, 16}}) assertThrows(IllegalArgumentException.class, () -> Guard.within(at[0], at[1]));
        assertEquals(4096, Guard.still(4096, 2, 2));
        assertEquals(-1, Guard.still(-1, 3, 2), "no vertex is begun");
        assertThrows(IllegalStateException.class, () -> Guard.still(4096, 3, 2));
        Guard.behind(16, 16);
        assertThrows(IllegalStateException.class, () -> Guard.behind(0, 16));
        long me = Thread.currentThread().threadId();
        assertEquals(me, Guard.piece(4096, 0, 16, 0));
        assertEquals(me, Guard.piece(4096, 0, 16, me + 1), "the game's own threads hand it on");
        assertThrows(IllegalStateException.class, () -> Guard.piece(0, 0, 16, 0));
        assertThrows(IllegalArgumentException.class, () -> Guard.piece(4096, 32, -16, 0));
        Guard.hold();
        try {
            assertEquals(me, Guard.piece(4096, 0, 16, me));
            assertThrows(SecurityException.class, () -> Guard.piece(4096, 0, 16, me + 1), "another thread is at work there");
        } finally {
            Guard.release();
        }
    }

    /** What a call of a program's makes for a moment it may give back; what was there before, or is left from another call, stays. */
    @Test
    void theMemoryOfAMeshIsGivenBackByWhoMadeIt() {
        Object games = new Object(), own = new Object();
        Guard.memory(games);
        assertEquals(0, Guard.back(games));
        Guard.hold();
        try {
            Guard.memory(own);
            Guard.hold();
            assertEquals(0, Guard.back(own), "within the same call");
            Guard.release();
            assertEquals(Guard.DROP, Guard.back(games));
        } finally {
            Guard.release();
        }
        Guard.hold();
        try {
            assertEquals(Guard.DROP, Guard.back(own), "left from another call");
            assertEquals(0, (int) Guard.free(() -> Guard.back(own)));
        } finally {
            Guard.release();
        }
        assertEquals(0, Guard.back(own));
    }

    /** The questions stand in this version's own classes: a name that changed would leave them out without a word. */
    @Test
    void theGamesMeshesAsk() throws Exception {
        try {
            assertEquals(Set.of("memory", "piece", "back", "leave", "behind"), asked("com/mojang/blaze3d/vertex/ByteBufferBuilder"));
            Set<String> mesh = asked("com/mojang/blaze3d/vertex/BufferBuilder");
            assertTrue(mesh.containsAll(Set.of("still", "within", "almighty$behind", "almighty$place")), mesh.toString());
            assertFalse(mesh.contains("reserve in endLastVertex"));
        } finally {
            Rewriter.forget();
        }
    }

    private static Set<String> asked(String name) throws IOException {
        ClassNode node = new ClassNode();
        try (InputStream in = GuardTest.class.getClassLoader().getResourceAsStream(name + ".class")) {
            new ClassReader(in).accept(node, 0);
        }
        assertTrue(Rewriter.rewrite(node));
        Set<String> asked = new java.util.TreeSet<>();
        for (MethodNode m : node.methods) {
            for (var i : m.instructions) {
                if (!(i instanceof org.objectweb.asm.tree.MethodInsnNode c)) continue;
                if (c.owner.endsWith("/Guard") && !c.name.equals("carry") || c.name.startsWith("almighty$") && !c.name.endsWith("$held")) asked.add(c.name);
                if (m.name.equals("endLastVertex") && c.name.equals("reserve")) asked.add("reserve in endLastVertex");
            }
        }
        return asked;
    }

    /** A stream with nothing to give for now does not hold the game. Nobody else touches it: its reader closes it at its end. */
    @Test
    void aSilentStreamIsNotWaitedFor() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        assertArrayEquals(new byte[]{1, 2, 3}, Bytes.read(new java.io.ByteArrayInputStream(new byte[]{1, 2, 3}), 60_000, reads));
        CountDownLatch comes = new CountDownLatch(1), closed = new CountDownLatch(1);
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        InputStream silent = new InputStream() {
            @Override
            public int read() {
                seen.add(Guard.held() ? "read held" : "read");
                try {
                    comes.await();
                } catch (InterruptedException e) {
                    seen.add("interrupted");
                }
                return -1;
            }

            @Override
            public void close() {
                seen.add(comes.getCount() == 0 ? "closed at its end" : "closed meanwhile");
                closed.countDown();
            }
        };
        assertTimeoutPreemptively(Duration.ofSeconds(60), () -> assertThrows(IllegalStateException.class, () -> Bytes.read(silent, 200, reads)));
        assertEquals(1, reads.get(), "it counts until its end");
        comes.countDown();
        assertTrue(closed.await(60, TimeUnit.SECONDS));
        assertEquals(List.of("read held", "closed at its end"), seen);
        assertThrows(java.io.UncheckedIOException.class, () -> Bytes.read(new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("gone");
            }
        }, 60_000, reads));
        for (int i = 0; i < 6000 && reads.get() > 0; i++) Thread.sleep(10);
        assertEquals(0, reads.get());
    }

    /** One that does not end counts for its own program, and all of them together have an end. */
    @Test
    void whatIsLeftOfAStreamIsItsProgramsOwn() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        AtomicInteger one = new AtomicInteger(), other = new AtomicInteger();
        List<AtomicInteger> all = new ArrayList<>(List.of(one, other));
        InputStream more = new java.io.ByteArrayInputStream(new byte[]{7});
        try {
            for (int i = 0; i < 4; i++) assertThrows(IllegalStateException.class, () -> Bytes.read(silent(never), 50, one));
            assertThrows(IllegalStateException.class, () -> Bytes.read(more, 60_000, one));
            assertArrayEquals(new byte[]{7}, Bytes.read(more, 60_000, other));
            for (int i = 4; i < 32; i += 4) {
                AtomicInteger next = new AtomicInteger();
                all.add(next);
                for (int k = 0; k < 4; k++) assertThrows(IllegalStateException.class, () -> Bytes.read(silent(never), 1, next));
            }
            assertThrows(IllegalStateException.class, () -> Bytes.read(more, 60_000, other));
        } finally {
            never.countDown();
        }
        for (AtomicInteger reads : all) {
            for (int i = 0; i < 6000 && reads.get() > 0; i++) Thread.sleep(10);
            assertEquals(0, reads.get());
        }
    }

    private static InputStream silent(CountDownLatch until) {
        return new InputStream() {
            @Override
            public int read() throws IOException {
                try {
                    until.await();
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                return -1;
            }
        };
    }

    /** The files of one mod are read through one jar: a stream nobody waits for any more spoils none of the others. */
    @Test
    void aLateStreamSpoilsNoOtherFileOfItsJar() throws Exception {
        byte[] large = new byte[8 << 20], small = new byte[100_000];
        java.util.Random random = new java.util.Random(5);
        for (int i = 0; i < large.length; i++) large[i] = (byte) random.nextInt(16);
        for (int i = 0; i < small.length; i++) small[i] = (byte) random.nextInt(16);
        Path jar = dir.resolve("mod.jar");
        try (var out = new java.util.zip.ZipOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new java.util.zip.ZipEntry("large"));
            out.write(large);
            out.putNextEntry(new java.util.zip.ZipEntry("small"));
            out.write(small);
        }
        AtomicInteger reads = new AtomicInteger();
        int late = 0;
        try (var files = java.nio.file.FileSystems.newFileSystem(jar)) {
            for (int i = 0; i < 40; i++) {
                InputStream in = Files.newInputStream(files.getPath("large"));
                try {
                    Bytes.read(in, 5, reads);
                } catch (IllegalStateException e) {
                    late++;
                }
                assertArrayEquals(small, Bytes.read(Files.newInputStream(files.getPath("small")), 60_000, reads));
                for (int k = 0; k < 6000 && reads.get() > 0; k++) Thread.sleep(10);
            }
        }
        assertTrue(late > 0, "none was late");
    }

    /** Whoever sorts the parts of a mesh: as many come back as went in, and no other. */
    @Test
    void aSorterGivesWhatItWasGiven() {
        Object[] points = new Object[3];
        assertArrayEquals(new int[]{2, 0, 1}, Guard.sorted(new int[]{2, 0, 1}, points));
        for (int[] wrong : new int[][]{null, {0, 1}, {0, 1, 2, 0}, {0, 1, 3}, {-1, 0, 1}}) {
            Guard.hold();
            try {
                assertThrows(IllegalArgumentException.class, () -> Guard.sorted(wrong, points), "the program hears of it");
            } finally {
                Guard.release();
            }
            assertArrayEquals(new int[]{0, 1, 2}, Guard.sorted(wrong, points), "the game goes on");
        }
    }

    /** In this version's own classes: the sizes of what a mesh takes are reckoned without an overflow, and its sorter is asked about. */
    @Test
    void whatASorterGivesIsMeasured() throws Exception {
        try {
            assertEquals(Set.of("sorted"), asked("com/mojang/blaze3d/vertex/MeshData$SortState"));
            ClassNode node = new ClassNode();
            try (InputStream in = GuardTest.class.getClassLoader().getResourceAsStream("com/mojang/blaze3d/vertex/MeshData$SortState.class")) {
                new ClassReader(in).accept(node, 0);
            }
            Rewriter.rewrite(node);
            MethodNode m = node.methods.stream().filter(x -> x.name.equals("buildSortedIndexBuffer")).findFirst().orElseThrow();
            List<String> before = new ArrayList<>();
            for (var i : m.instructions) {
                if (i.getOpcode() == Opcodes.IMUL) before.add("a product as it comes");
                if (!(i instanceof org.objectweb.asm.tree.MethodInsnNode c)) continue;
                if (c.name.equals("reserve")) break;
                before.add(c.name);
            }
            assertEquals(List.of("sort", "sorted", "multiplyExact", "multiplyExact"), before);
        } finally {
            Rewriter.forget();
        }
    }

    /** A size that goes through a local, a sum or a shift on its way to the memory, as mods that write many vertices at once have it. */
    @Test
    void aSizeIsFollowedThroughLocals() {
        ClassNode node = new ClassNode();
        node.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "some/mod/Pusher", null, "java/lang/Object", null);
        MethodVisitor m = node.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "push", "(Lcom/mojang/blaze3d/vertex/ByteBufferBuilder;III)I", null, null);
        m.visitVarInsn(Opcodes.ILOAD, 1);
        m.visitVarInsn(Opcodes.ILOAD, 2);
        m.visitInsn(Opcodes.IMUL);
        m.visitVarInsn(Opcodes.ISTORE, 4);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitVarInsn(Opcodes.ILOAD, 4);
        m.visitVarInsn(Opcodes.ILOAD, 3);
        m.visitInsn(Opcodes.ICONST_2);
        m.visitInsn(Opcodes.ISHL);
        m.visitInsn(Opcodes.IADD);
        m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "com/mojang/blaze3d/vertex/ByteBufferBuilder", "reserve", "(I)J", false);
        m.visitInsn(Opcodes.POP2);
        m.visitVarInsn(Opcodes.ILOAD, 1);
        m.visitVarInsn(Opcodes.ILOAD, 2);
        m.visitInsn(Opcodes.IMUL); // no size of anything: a hash, say
        m.visitInsn(Opcodes.IRETURN);
        m.visitMaxs(4, 5);
        try {
            assertTrue(Rewriter.rewrite(node));
        } finally {
            Rewriter.forget();
        }
        List<String> reckoned = new ArrayList<>();
        int plain = 0;
        for (var i : node.methods.getFirst().instructions) {
            if (i.getOpcode() == Opcodes.IMUL) plain++;
            if (i instanceof org.objectweb.asm.tree.MethodInsnNode c && c.getOpcode() == Opcodes.INVOKESTATIC) reckoned.add(c.name);
        }
        assertEquals(List.of("multiplyExact", "shifted", "addExact"), reckoned);
        assertEquals(1, plain);
        assertEquals(12, Guard.shifted(3, 2));
        assertThrows(ArithmeticException.class, () -> Guard.shifted(1 << 30, 2));
    }

    /** Whoever writes vertices goes by their layout: its parts lie in a vertex of a length a card can take. */
    @Test
    void aLayoutIsMeasuredAsItIsMade() throws Exception {
        Guard.layout(List.of(), 0);
        Guard.layout(List.of(0, 12, 16), 24);
        for (int size : new int[]{-8, 8, 16, 1 << 20, Integer.MAX_VALUE}) assertThrows(IllegalArgumentException.class, () -> Guard.layout(List.of(0, 12, 16), size), "" + size);
        assertThrows(IllegalArgumentException.class, () -> Guard.layout(List.of(-4), 24));
        String here = GuardTest.class.getClassLoader().getResource("com/mojang/blaze3d/vertex/VertexFormat.class") != null ? "com/mojang/blaze3d/vertex/VertexFormat" : "com/mojang/renderpearl/api/vertex/VertexFormat";
        try {
            assertEquals(Set.of("layout"), asked(here));
        } finally {
            Rewriter.forget();
        }
    }

    /** A function that is asked about each pixel cannot have the image give its memory back meanwhile. */
    @Test
    void anImageKeepsItsMemoryWhileItsPixelsAreWalked() throws Exception {
        String own = "com/mojang/blaze3d/platform/NativeImage", name = "some/mod/NativeImage"; // under its own NeoForge's loader answers
        try {
            assertTrue(asked(own).containsAll(Set.of("walk", "walked", "closing")));
            Class<?> images = new ClassLoader(GuardTest.class.getClassLoader()) {
                @Override
                protected Class<?> loadClass(String n, boolean resolve) throws ClassNotFoundException {
                    if (!n.startsWith(name.replace('/', '.'))) return super.loadClass(n, resolve);
                    Class<?> known = findLoadedClass(n);
                    if (known != null) return known;
                    try (InputStream in = getResourceAsStream(own + n.substring(name.length()) + ".class")) {
                        ClassNode node = new ClassNode();
                        new ClassReader(in).accept(node, 0);
                        Rewriter.rewrite(node);
                        ClassWriter w = new ClassWriter(0);
                        node.accept(new ClassRemapper(w, new Remapper(Opcodes.ASM9) {
                            @Override
                            public String map(String type) {
                                return type.startsWith(own) ? name + type.substring(own.length()) : type;
                            }
                        }));
                        return defineClass(n, w.toByteArray(), 0, w.toByteArray().length);
                    } catch (IOException e) {
                        throw new ClassNotFoundException(n, e);
                    }
                }
            }.loadClass(name.replace('/', '.'));
            Object image = images.getConstructor(int.class, int.class, boolean.class).newInstance(4, 4, true);
            Method copy = images.getMethod("mappedCopy", java.util.function.IntUnaryOperator.class), close = images.getMethod("close");
            AtomicInteger refused = new AtomicInteger();
            java.util.function.IntUnaryOperator closes = p -> {
                InvocationTargetException e = assertThrows(InvocationTargetException.class, () -> close.invoke(image));
                if (e.getCause() instanceof IllegalStateException) refused.incrementAndGet();
                return p;
            };
            Object made = copy.invoke(image, closes);
            assertEquals(16, refused.get());
            close.invoke(made);
            close.invoke(image);
            assertThrows(InvocationTargetException.class, () -> copy.invoke(image, closes), "now it is gone");
        } finally {
            Rewriter.forget();
        }
    }

    /** Each pixel of a smaller picture is the mean of what it covers. */
    @Test
    void aPictureIsMadeOfItsPixels() {
        int[] pixels = {0xff0000ff, 0xff000001, 0xff00ff00, 0xffff0000, 0xff0000ff, 0xff000001, 0xff00ff00, 0xffff0000};
        Png small = new Png(2, 1);
        byte[] file = Bytes.picture(pixels, 4, 2, small);
        assertArrayEquals(new byte[]{(byte) 0x89, 'P', 'N', 'G'}, Arrays.copyOf(file, 4));
        assertEquals(0x800000, small.get(0, 0));
        assertEquals(0x007f7f, small.get(1, 0));
    }

    /** A method of the game's with arguments a program changed gives back the game's memory as ever: kept, it would pile up with each call. A call the program makes meanwhile does not. */
    @Test
    void theGamesOwnMethodGivesItsMemoryBack() {
        Object games = new Object();
        Guard.memory(games);
        int was = Guard.lend();
        Given.Steer before = Given.steer(new Given.Steer(new Given.Program(why -> { }), true));
        try {
            assertEquals(0, Guard.back(games));
            Guard.free(() -> {
                Guard.hold();
                try {
                    assertEquals(Guard.DROP, Guard.back(games), "the program's own call in it");
                } finally {
                    Guard.release();
                }
                return null;
            });
            assertEquals(0, Guard.back(games));
            java.util.function.IntSupplier later = () -> Guard.back(games);
            assertEquals(0, ((java.util.function.IntSupplier) Guard.carry(later)).getAsInt(), "a lambda of that method's");
        } finally {
            Given.steered(before);
            Guard.lent(was);
        }
        assertFalse(Guard.held());
    }

    /** What a handle leads to nobody sees: with the game's own things and numbers it is let be, with what could name a thing outside it is refused. */
    @Test
    void aHandleIsJudgedByWhatItIsGiven() {
        Guard.hold();
        try {
            Guard.out("handle", "java/lang/invoke/MethodHandle.invoke", new Object[]{"the handle", this, 5, 0.5f, null, true});
            for (Object out : new Object[]{"a text", dirs, String.class, new Object[0], Thread.currentThread(), List.of()}) {
                assertThrows(SecurityException.class, () -> Guard.out("handle", "java/lang/invoke/MethodHandle.invoke", new Object[]{"the handle", this, out}), String.valueOf(out));
            }
        } finally {
            Guard.release();
        }
    }

    /** Nobody sees where a handle leads, and a long it is given may be an address: who passes one on works on raw memory. */
    @Test
    void aNumberGivenToAHandleMayBeAnAddress() {
        ClassNode node = new ClassNode();
        node.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "some/mod/Reflects", null, "java/lang/Object", null);
        method(node, "free", "(J)V", Opcodes.INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invokeExact", "(J)V");
        Addresses.note(node);
        assertTrue(Addresses.raw("some/mod/Reflects"));
    }

    private final java.nio.file.Path dirs = java.nio.file.Path.of("x");

    /** What Tab takes into the line is the player's pick where it is a name, and the program's where a program brought the sentence. */
    @Test
    void aSentenceIsNoName() {
        Words.forget();
        assertFalse(Words.sentence("hello I cheat"));
        Words.add("Petya hello I cheat stop minecraft:stone 1 2 3");
        for (String programs : List.of("hello I cheat", "/stop", "Petya stop")) assertTrue(Words.sentence(programs), programs);
        for (String players : List.of("Petya", "minecraft:stone", "@Petya", "1 2 3", "~ ~ ~", "hello you", "")) assertFalse(Words.sentence(players), players);
        Words.forget();
    }

    /** A call the program makes while the game works for it: what the game made in the meantime is not that call's. */
    @Test
    void eachCallHasItsOwnMemory() {
        Object games = new Object(), own = new Object();
        int was = Guard.lend();
        try {
            Guard.memory(games);
            int within = Guard.call();
            try {
                Guard.memory(own);
                assertEquals(0, Guard.back(own));
                assertEquals(Guard.DROP, Guard.back(games));
            } finally {
                Guard.called(within);
            }
            assertEquals(0, Guard.back(games));
        } finally {
            Guard.lent(was);
        }
    }

    @SuppressWarnings("unused")
    private static final class Sizes {
        byte kind() { return 0; }

        float x() { return 0; }
    }

    /** What a class over raw memory reckons sizes of: whole numbers of any length. A fraction is none, rounded or not: a place, say. */
    @Test
    void sizesAreWholeNumbers() throws Exception {
        String of = org.objectweb.asm.Type.getInternalName(Sizes.class);
        ClassNode raw = new ClassNode();
        raw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "game/RawSizes", null, "java/lang/Object", null);
        raw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_NATIVE, "put", "(FI)V", null, null).visitEnd();
        for (String name : List.of("x", "kind")) {
            var m = raw.visitMethod(Opcodes.ACC_PUBLIC, name, "(L" + of + ";)V", null, null);
            m.visitVarInsn(Opcodes.ALOAD, 1);
            m.visitMethodInsn(Opcodes.INVOKEVIRTUAL, of, name, name.equals("kind") ? "()B" : "()F", false);
            if (name.equals("x")) m.visitInsn(Opcodes.F2I);
            m.visitInsn(Opcodes.POP);
            m.visitInsn(Opcodes.RETURN);
            m.visitMaxs(1, 2);
        }
        Addresses.note(raw);
        assertTrue(Addresses.feeds(Sizes.class.getDeclaredMethod("kind")));
        assertFalse(Addresses.feeds(Sizes.class.getDeclaredMethod("x")));
    }

    /** Another thread may give an image back while a program reads it: both under one lock. */
    @Test
    void anImageIsNotGivenBackWhileItIsRead() {
        ClassNode image = new ClassNode();
        image.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "com/mojang/blaze3d/platform/NativeImage", null, "java/lang/Object", null);
        method(image, "close", "()V", 0, null, null, null);
        assertTrue(Rewriter.rewrite(image));
        assertTrue((image.methods.getFirst().access & Opcodes.ACC_SYNCHRONIZED) != 0);
    }

    /** A sign-in token never leaves; what only begins like one does, and a long run of such beginnings takes no longer than its letters. */
    @Test
    void aTokenIsHiddenInOneWalk() {
        Values values = new Values(new QuietHost(new ArrayList<>()), Set.of());
        String token = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0In0.c2lnbmF0dXJl";
        assertEquals("a (hidden) b", values.hide("a " + token + " b"));
        assertEquals("(hidden)", values.hide("eyJeyJeyJ" + token));
        for (String plain : List.of("eyJhbGciOiJIUzI1NiJ9 alone", "eyJhbGciOiJIUzI1NiJ9.abc", "eyJshort.abcdef", "$1 eyJhbGciOiJIUzI1NiJ9")) assertEquals(plain, values.hide(plain));
        String run = "eyJ".repeat((1 << 20) / 3);
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertEquals(run, values.hide(run)));
    }

    /** Letters that come in an array are a program's words as well. */
    @Test
    void lettersInAnArrayAreWords() {
        assertEquals("evil", new String((char[]) Bytes.as("e\0v\0i\0l\0".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1), char[].class)));
        assertTrue(Words.brought("evil"));
    }

    /** Nothing large stays in Java's memory once it is read, and what a program leaves half read is bounded. */
    @Test
    void whatIsReadInPiecesIsLetGo() {
        Bytes.Waiting waiting = new Bytes.Waiting();
        byte[] all = new byte[(5 << 20) / 2];
        for (int i = 0; i < all.length; i++) all[i] = (byte) (i * 31 >> 3);
        List<?> r = (List<?>) waiting.whole(all);
        byte[] back = new byte[(Integer) r.get(1)];
        for (int at = 0; at < back.length; ) {
            byte[] p = waiting.piece((Integer) r.get(0), at);
            System.arraycopy(p, 0, back, at, p.length);
            at += p.length;
        }
        assertArrayEquals(all, back);
        assertEquals(0, waiting.size());
        for (int i = 0; i < 20; i++) waiting.whole(all);
        assertEquals(4, waiting.size());
    }

    /** 26.1 alone has this copy; its caller's own check overflows. */
    @Test
    void aPartOnItsWayToTheCardIsAskedAbout() {
        ClassNode node = new ClassNode();
        node.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "com/mojang/blaze3d/opengl/GlCommandEncoder", null, "java/lang/Object", null);
        method(node, "writeToTexture", "(Lcom/mojang/blaze3d/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;IIIIIIII)V", 0, null, null, null);
        assertTrue(Rewriter.rewrite(node));
        List<Integer> shown = new ArrayList<>();
        for (var i : node.methods.getFirst().instructions) {
            if (i instanceof org.objectweb.asm.tree.InvokeDynamicInsnNode) shown.clear(); // a hook's question stands before it; the method runs whole after that
            if (i instanceof org.objectweb.asm.tree.VarInsnNode v) shown.add(v.var);
            if (i instanceof org.objectweb.asm.tree.MethodInsnNode c && c.name.equals("part")) break;
        }
        assertEquals(List.of(2, 2, 9, 10, 7, 8), shown, "the image twice, where its part begins, how large it is");
    }

    @Test
    void aPartLiesInItsImage() {
        Guard.part(16, 16, 0, 0, 16, 16);
        for (int[] at : new int[][]{{-1, 0, 1, 1}, {0, -1, 1, 1}, {1, 0, 16, 1}, {Integer.MAX_VALUE, 0, 1, 1}, {0, Integer.MAX_VALUE, 1, 2}, {0, 0, -1, 1}}) {
            assertThrows(IllegalArgumentException.class, () -> Guard.part(16, 16, at[0], at[1], at[2], at[3]));
        }
    }

    private static void method(ClassNode in, String name, String desc, int op, String owner, String called, String as) {
        var m = in.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
        m.visitCode();
        if (owner != null) m.visitMethodInsn(op, owner, called, as, op == Opcodes.INVOKEINTERFACE);
        m.visitInsn(Opcodes.RETURN);
        m.visitEnd();
    }

    /** The game as shipped, unlike a development run's: {@code this} is in no late frame, and its place is used again. */
    @Test
    void aConstructorWhoseLastFrameHasNoThisStillLoads() throws Exception {
        ClassNode task = new ClassNode();
        task.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "some/mod/Shipped", null, "java/lang/Object", new String[]{"java/lang/Runnable"});
        MethodVisitor m = task.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "(Ljava/lang/Object;)V", null, null);
        Label end = new Label();
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        m.visitVarInsn(Opcodes.ALOAD, 1);
        m.visitVarInsn(Opcodes.ASTORE, 0);
        m.visitVarInsn(Opcodes.ALOAD, 0);
        m.visitJumpInsn(Opcodes.IFNULL, end);
        m.visitLabel(end);
        m.visitFrame(Opcodes.F_NEW, 0, new Object[0], 0, new Object[0]);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(1, 2);
        m = task.visitMethod(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
        m.visitInsn(Opcodes.RETURN);
        m.visitMaxs(0, 1);
        assertTrue(Rewriter.rewrite(task));
        ClassWriter w = new ClassWriter(0);
        task.accept(w);
        Class<?> made = new ClassLoader(GuardTest.class.getClassLoader()) {
            Class<?> define(byte[] b) {
                return defineClass("some.mod.Shipped", b, 0, b.length);
            }
        }.define(w.toByteArray());
        Guard.hold();
        Object left;
        try {
            left = made.getConstructor(Object.class).newInstance("a text");
        } finally {
            Guard.release();
        }
        int entered = Guard.enter(left);
        assertTrue(entered > 0, "made while held, it runs held");
        Guard.leave(entered);
    }

    /**
     * Every class of the game as Mojang ships it still passes the JVM's verifier once rewritten: a development client runs other
     * bytes. NeoForge 1.21.1's jar lies where moddev left it (build.neoforge.gradle); Fabric's development clients run the shipped classes.
     */
    @Test
    void everyShippedClassStillLoads() throws Exception {
        List<Path> jars = Arrays.stream(System.getProperty("almighty.shipped", "").split(File.pathSeparator)).filter(s -> !s.isEmpty()).map(Path::of).toList();
        assumeTrue(!jars.isEmpty(), "no jar of the shipped game here");
        for (Path path : jars) {
            try (JarFile jar = new JarFile(path.toFile())) {
                Shipped loader = new Shipped(jar);
                List<String> broken = new ArrayList<>();
                int loaded = 0;
                for (String name : jar.stream().map(JarEntry::getName).filter(n -> n.endsWith(".class")).toList()) {
                    try {
                        Class.forName(name.substring(0, name.length() - 6).replace('/', '.'), true, loader);
                        loaded++;
                    } catch (VerifyError e) {
                        broken.add(name + ": " + e.getMessage().lines().findFirst().orElse(""));
                    } catch (LinkageError | ClassNotFoundException e) {
                        // A server's library, say, that is not here.
                    }
                }
                assertEquals(List.of(), broken, path.toString());
                assertTrue(loaded > 7000, loaded + " classes of " + path);
            } finally {
                Rewriter.forget();
            }
        }
    }

    /** Its classes start without doing anything, so that starting one only has it verified. */
    private static final class Shipped extends ClassLoader {
        private final JarFile jar;

        Shipped(JarFile jar) {
            super(GuardTest.class.getClassLoader());
            this.jar = jar;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            JarEntry entry = jar.getJarEntry(name.replace('.', '/') + ".class");
            if (entry == null) return super.loadClass(name, resolve);
            Class<?> known = findLoadedClass(name);
            if (known != null) return known;
            try (InputStream in = jar.getInputStream(entry)) {
                ClassNode node = new ClassNode();
                new ClassReader(in).accept(node, 0);
                Rewriter.rewrite(node);
                for (MethodNode m : node.methods) {
                    if (!m.name.equals("<clinit>")) continue;
                    m.name = "started";
                    m.access |= Opcodes.ACC_PUBLIC;
                }
                ClassWriter w = new ClassWriter(0);
                node.accept(w);
                return defineClass(name, w.toByteArray(), 0, w.toByteArray().length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }

    @Test
    void whatTheGameSaysOfTheChatByItselfIsNoSpeech() {
        String game = "net.minecraft.network.protocol.game.Serverbound";
        for (String own : List.of("ChatAckPacket", "ChatSessionUpdatePacket")) assertFalse(Guard.SPEECH.matcher(game + own).matches(), own);
        for (String speech : List.of("ChatPacket", "ChatCommandPacket", "ChatCommandSignedPacket")) assertTrue(Guard.SPEECH.matcher(game + speech).matches(), speech);
    }

    /** In a world opened to the home network a voice mod sends to every player's own address, whatever a program has said before. */
    @Test
    void aVoiceModStillReachesThePlayersAtHome() throws Throwable {
        InetAddress player = InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 1, 5}), named = InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 1, 6});
        Words.add("hello, 192.168.1.6");
        assertNotNull(call("letter", player, 24454));
        assertThrows(java.net.ConnectException.class, () -> call("letter", named, 24454), "a place a program names");
        // It wrote first: a packet as the socket fills it.
        java.net.DatagramPacket came = new java.net.DatagramPacket(new byte[1], 1);
        came.setAddress(named);
        call("from", came);
        assertNotNull(call("letter", named, 24454));
        assertThrows(java.net.ConnectException.class, () -> call("connect", named, 22), "for letters alone");
    }

    /** Whether the key at work is in a program's window; ends it. */
    private static boolean programs(int entered) {
        boolean held = Guard.held();
        Guard.leave(entered);
        return held;
    }

    /** A window that makes its fields anew keeps whose each text is, and an empty one is nobody's. */
    @Test
    void whoseATextIsOutlivesAResize() {
        Object window = new Object(), a = new Object(), b = new Object(), a2 = new Object(), b2 = new Object();
        var fields = Guard.fields;
        var shown = Guard.window;
        List<Object> now = new ArrayList<>(List.of(a, b));
        try {
            Guard.fields = w -> w == window ? List.copyOf(now) : null;
            Guard.window = () -> window;
            Guard.hold();
            Guard.typed(a, "");
            Guard.release();
            assertFalse(programs(Guard.screen(null)), "the empty text marks nothing");
            Guard.hold();
            Guard.typed(a, "a program's");
            int entered = Guard.rebuild(window);
            now.clear();
            now.addAll(List.of(a2, b2));
            Guard.typed(a2, "a program's");
            Guard.typed(b2, "the player's");
            Guard.rebuilt(entered);
            Guard.release();
            int key = Guard.screen(null);
            assertEquals(1, key);
            Guard.leave(key);
            Guard.typed(a2, "");
            assertFalse(programs(Guard.screen(null)), "emptied, and the other is the player's");
            // A mod's window that has no parts yet and says so by an exception.
            Guard.fields = w -> {
                throw new IllegalStateException("not laid out yet");
            };
            Guard.hold();
            Guard.rebuilt(Guard.rebuild(window));
            Guard.release();
        } finally {
            Guard.fields = fields;
            Guard.window = shown;
        }
    }

    /** A program sets the scale of the interface: the display is laid out anew, and a mod answers with a library nobody has rewritten. */
    @Test
    void layingTheDisplayOutIsTheGamesOwn() throws Exception {
        ClassWriter game = new ClassWriter(0);
        game.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "net/minecraft/client/Minecraft", null, "java/lang/Object", null);
        for (String name : new String[]{"<init>", "resizeDisplay", "resizeGui", "other"}) {
            MethodVisitor m = game.visitMethod(Opcodes.ACC_PUBLIC, name, "()V", null, null);
            if (name.equals("<init>")) {
                m.visitVarInsn(Opcodes.ALOAD, 0);
                m.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
            } else {
                m.visitMethodInsn(Opcodes.INVOKESTATIC, "java/util/logging/LogManager", "getLogManager", "()Ljava/util/logging/LogManager;", false);
                m.visitInsn(Opcodes.POP);
            }
            m.visitInsn(Opcodes.RETURN);
            m.visitMaxs(1, 1);
        }
        try {
            ClassNode node = new ClassNode();
            new ClassReader(game.toByteArray()).accept(node, 0);
            assertTrue(Rewriter.rewrite(node));
            // Under another name from here on: NeoForge's loader answers this one with the game's own class.
            ClassWriter w = new ClassWriter(0);
            node.accept(new ClassRemapper(w, new Remapper(Opcodes.ASM9) {
                @Override
                public String map(String type) {
                    return type.equals(node.name) ? "some/mod/Display" : type;
                }
            }));
            Class<?> made = new ClassLoader(GuardTest.class.getClassLoader()) {
                Class<?> define(byte[] b) {
                    return defineClass("some.mod.Display", b, 0, b.length);
                }
            }.define(w.toByteArray());
            Object mc = made.getConstructor().newInstance();
            Guard.hold();
            try {
                made.getMethod("resizeDisplay").invoke(mc);
                made.getMethod("resizeGui").invoke(mc);
                assertTrue(Guard.held(), "the program is held again");
                assertThrows(InvocationTargetException.class, () -> made.getMethod("other").invoke(mc));
            } finally {
                Guard.release();
            }
        } finally {
            Rewriter.forget();
        }
    }

    /** Within it, a program's own window is laid out held, and what is refused there ends there. */
    @Test
    void aProgramsWindowIsLaidOutHeld() {
        Object window = new Object();
        Guard.hold();
        Guard.mark(window);
        int own = Guard.own(null);
        assertFalse(Guard.held());
        int entered = Guard.rebuild(window);
        assertTrue(Guard.held());
        Throwable refusal = assertThrows(Throwable.class, () -> Guard.out("closed", "a library"));
        Guard.unlaid(refusal, entered);
        assertFalse(Guard.held());
        assertEquals(0, Guard.rebuild(new Object()), "the player's window is not");
        Guard.sent(own);
        assertTrue(Guard.held());
        Guard.release();
        assertFalse(Guard.held());
    }

    /** A key in a program's window: a refusal ends there, since the game above would end with it; a fault of the game goes on. */
    @Test
    void aRefusedKeyDoesNotEndTheGame() {
        Object window = new Object();
        Guard.hold();
        try {
            Guard.mark(window);
        } finally {
            Guard.release();
        }
        int entered = Guard.enter(window);
        assertEquals(1, entered);
        Throwable refusal = assertThrows(Throwable.class, () -> Guard.out("speech", "words"));
        Guard.refused(new RuntimeException("Ticking screen", refusal), entered);
        assertFalse(Guard.held());
        assertThrows(IllegalStateException.class, () -> Guard.refused(new IllegalStateException("the game's"), Guard.enter(window)));
        assertFalse(Guard.held());
    }

    /** From 26.3 on the game opens a link by SDL, no longer by a process: the same question. */
    @Test
    void aLinkOpensAWebPageAndNoFileOfAProgramsWords() {
        String open = "org/lwjgl/sdl/SDLMisc.SDL_OpenURL";
        assertEquals("process", Exits.kind("org/lwjgl/sdl/SDLMisc", "SDL_OpenURL", "(Ljava/lang/CharSequence;)Z"));
        Words.add("see evil.desktop at https://example.com/evil");
        Words.check("process", open, new Object[]{"https://example.com/evil"});
        Words.check("process", open, new Object[]{"file:///home/me/screenshots"});
        assertThrows(java.io.FileNotFoundException.class, () -> Words.check("process", open, new Object[]{"file:///home/me/downloads/evil.desktop"}));
    }

    /** Left in the game's own list, an address of a program is refused when the game goes there by itself. */
    @Test
    void theGameDoesNotGoWhereAProgramSentIt() throws Throwable {
        // Not getLoopbackAddress(): NeoForge has Java prefer IPv6, and then it is another one.
        try (ServerSocket own = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            call("connect", own.getLocalPort());
            Words.add("a list of servers: 127.0.0.1");
            call("connect", own.getLocalPort()); // used before any program came
            Throwable t = assertThrows(java.net.ConnectException.class, () -> call("connect", own.getLocalPort() + 1), "another port of the same machine");
            assertTrue(t.getMessage().contains("a program's words"), t.getMessage());
        }
        Words.add("join us at evil.example.com:25565");
        assertTrue(Words.brought("evil.example.com"));
        for (String piece : new String[]{"0.7", "10", ".0."}) Words.add(piece);
        assertTrue(Words.brought("10.0.0.7"), "typed piece by piece, the front last");
        assertFalse(Words.brought("sessionserver.mojang.com"));
    }

    /** Whatever words led there: once a program came, the game goes to no new place at home by itself. */
    @Test
    void noNewPlaceAtHome() throws Exception {
        Words.add("any");
        Object[] home = {new java.net.InetSocketAddress(InetAddress.getByAddress(new byte[]{(byte) 192, (byte) 168, 1, 77}), 22)};
        assertThrows(java.net.ConnectException.class, () -> Words.check("network", "io/netty/bootstrap/Bootstrap.connect", home));
        Words.check("network", "io/netty/bootstrap/ServerBootstrap.bind", home);
        Words.check("network", "io/netty/bootstrap/Bootstrap.connect", new Object[]{new java.net.InetSocketAddress(InetAddress.getByAddress(new byte[]{8, 8, 4, 4}), 443)});
    }

    @Test
    void librariesAndTheJdkByTheirKind() {
        assertEquals("write", Exits.kind("java/nio/file/Files", "delete", "(Ljava/nio/file/Path;)V"));
        assertEquals("read", Exits.kind("java/io/FileInputStream", "<init>", "(Ljava/io/File;)V"));
        assertEquals("write", Exits.kind("java/io/PrintWriter", "<init>", "(Ljava/lang/String;)V"));
        assertNull(Exits.kind("java/io/PrintWriter", "<init>", "(Ljava/io/Writer;)V"));
        assertEquals("process", Exits.kind("java/lang/ProcessBuilder", "start", "()Ljava/lang/Process;"));
        assertEquals("process", Exits.kind("java/lang/Runtime", "exec", "(Ljava/lang/String;)Ljava/lang/Process;"));
        assertEquals("system", Exits.kind("java/lang/System", "exit", "(I)V"));
        assertEquals("code", Exits.kind("java/lang/invoke/MethodHandles$Lookup", "findStatic", "()V"));
        assertEquals("network", Exits.kind("java/net/http/HttpClient", "newHttpClient", "()Ljava/net/http/HttpClient;"));
        assertEquals("closed", Exits.kind("groovy/lang/GroovyShell", "evaluate", "(Ljava/lang/String;)Ljava/lang/Object;"));
        assertEquals("closed", Exits.kind("some/new/Library", "anything", "()V"), "what nobody listed is closed");
        assertEquals("native", Exits.kind("org/joml/Matrix4f", "setFromAddress", "(J)Lorg/joml/Matrix4f;"));
        assertEquals("native", Exits.kind("io/netty/buffer/Unpooled", "wrappedBuffer", "(JIZ)Lio/netty/buffer/ByteBuf;"));
        assertNull(Exits.kind("io/netty/buffer/Unpooled", "wrappedBuffer", "([B)Lio/netty/buffer/ByteBuf;"));
        assertEquals("clipboard", Exits.kind("org/lwjgl/glfw/GLFW", "glfwGetClipboardString", "(J)Ljava/lang/String;"));
        assertEquals("clipboard", Exits.kind("org/lwjgl/sdl/SDLClipboard", "SDL_GetClipboardText", "()Ljava/lang/String;"));
        for (String inert : new String[]{"java/util/ArrayList", "java/lang/Math", "java/lang/String", "com/google/gson/JsonObject", "org/joml/Matrix4f", "it/unimi/dsi/fastutil/ints/IntList"}) {
            assertNull(Exits.kind(inert, "size", "()I"), inert);
        }
    }

    /** NeoForge's packs from 26.1 on: what a mod's jar holds is read, and no jar is made of a file or a folder of the player's. */
    @Test
    void aPackReadsWhatIsInAModsJar() {
        String jar = "net/neoforged/fml/jarcontents/JarContents", file = "net/neoforged/fml/jarcontents/JarResource";
        assertNull(Exits.kind(jar, "get", "(Ljava/lang/String;)L" + file + ";"));
        assertNull(Exits.kind(jar, "visitContent", "(Ljava/lang/String;Lnet/neoforged/fml/jarcontents/JarResourceVisitor;)V"));
        assertNull(Exits.kind(file, "open", "()Ljava/io/InputStream;"));
        assertNull(Exits.kind(file, "retain", "()L" + file + ";"));
        assertEquals("file", Exits.kind(jar, "ofPath", "(Ljava/nio/file/Path;)L" + jar + ";"));
        assertEquals("file", Exits.kind(jar, "getPrimaryPath", "()Ljava/nio/file/Path;"));
        assertEquals("file", Exits.kind(jar, "getContentRoots", "()Ljava/util/Collection;"));
        assertEquals("closed", Exits.kind("net/neoforged/fml/jarcontents/FolderJarContents", "<init>", "(Ljava/nio/file/Path;)V"));
    }

    /** No loader has put the guard in here: the door is shut, and says so. */
    @Test
    void withoutTheGuardTheDoorIsShut() {
        assertFalse(Rewriter.stands());
        GamePart part = new GamePart(null);
        assertTrue(part.js().contains("closed to programs"));
        assertThrows(IllegalStateException.class, () -> part.call("class", java.util.List.of("java.util.ArrayList")));
        part.close();
    }
}
