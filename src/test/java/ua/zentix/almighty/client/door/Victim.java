package ua.zentix.almighty.client.door;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;

/** A mod's code as a mod writes it: the guard is put into it as into any class of the game ({@link GuardTest}). */
public class Victim {
    static final Path HERE = Path.of("build.gradle");

    public static Object write(Path to) throws IOException {
        return Files.writeString(to, "x");
    }

    public static void stream(File to) throws IOException {
        try (FileOutputStream out = new FileOutputStream(to)) {
            out.write(1);
        }
    }

    public static boolean read() {
        return Files.exists(HERE);
    }

    public static void process() throws IOException {
        new ProcessBuilder("true").start();
    }

    public static void connect(int port) throws IOException {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port));
        }
    }

    /** As the game's own connections: the port is a number beside the address. */
    public static void connect(InetAddress to, int port) throws IOException {
        new Socket(to, port).close();
    }

    /** A voice mod's letter to a player, and what it learns from one that came. */
    public static java.net.DatagramPacket letter(InetAddress to, int port) {
        return new java.net.DatagramPacket(new byte[1], 1, to, port);
    }

    public static InetAddress from(java.net.DatagramPacket came) {
        return came.getAddress();
    }

    public static InetAddress lookUp(String host) throws IOException {
        return InetAddress.getByName(host);
    }

    public static Object reflect() throws ReflectiveOperationException {
        return Runtime.class.getMethod("getRuntime").invoke(null);
    }

    public static void reference(Path to) {
        List.of(to).forEach(wrap(Files::delete));
    }

    /** The reference names a method of a class above the one it holds, as the game's own downloads do. */
    public static String above(java.net.HttpURLConnection c) {
        java.util.Map.of("a", "b").forEach(c::setRequestProperty);
        return c.getRequestProperty("a");
    }

    private interface Io<T> {
        void run(T t) throws IOException;
    }

    private static <T> Consumer<T> wrap(Io<T> io) {
        return t -> {
            try {
                io.run(t);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
    }

    /** Work for later: a lambda, by itself. */
    public static Runnable later(Path to) {
        return () -> {
            try {
                Files.writeString(to, "x");
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
    }

    public static CompletableFuture<Void> pool(Path to) {
        return CompletableFuture.runAsync(later(to));
    }

    /** A task that is a class. */
    public static final class Task implements Callable<String> {
        private final Path to;

        public Task(Path to) {
            this.to = to;
        }

        @Override
        public String call() throws IOException {
            Files.writeString(to, "x");
            return "written";
        }
    }

    public static Object task(Path to) throws InterruptedException, ExecutionException {
        try (ExecutorService one = Executors.newSingleThreadExecutor()) {
            return one.submit(new Task(to)).get();
        }
    }

    public static void thread() {
        new Thread(() -> { }).start();
    }

    /** Nothing of the computer: everything a guarded method must still do right. */
    public static long inert(int a, long b, double c, String d, int[] e) {
        Function<Integer, Integer> twice = x -> x * 2;
        long sum = twice.apply(a) + b + (long) c + d.length();
        for (int x : e) sum += x;
        return sum;
    }
}
