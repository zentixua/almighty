import java.io.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Predicate;
import java.util.zip.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.ClassNode;

/**
 * Puts every class of an installed 1.21.1 client (and of a pack's mods, nested jars too) through the guard's Rewriter, then through
 * the JVM's own verifier. Development runs use the game recompiled from source, whose stack frames differ from the shipped ones,
 * so they cannot see this. Mixins are not applied. A minute at most; it starts no game.
 *
 * <pre>
 * L=.../libraries of an installed client      CP=every jar in it but the game's and neoforge-*-client.jar, joined by ':'
 * GAME=L/net/minecraft/client/.../client-*-srg.jar      NF=L/net/neoforged/neoforge/VERSION/neoforge-VERSION
 * javac -proc:none -cp CP -d out tools/client/VerifyRewrite.java
 * java -Xmx9G -cp out:almighty.jar:NF-client.jar:GAME:NF-universal.jar:CP VerifyRewrite report.txt GAME NF-universal.jar NF-client.jar [mods/*.jar]
 * </pre>
 * Later jars win, as NeoForge's patched classes do over the game's. Exit code 1 when a class fails to verify only once it is rewritten.
 * "Missing" is a class that names one of a mod not installed: rewritten, it can no longer be linked without that mod.
 */
public class VerifyRewrite {
    static final Map<String, byte[]> game = new HashMap<>(), all = new HashMap<>();
    static final Map<String, String> from = new HashMap<>();

    static void read(String jar, InputStream in, boolean top) throws IOException {
        Map<String, byte[]> own = new HashMap<>(), nested = new LinkedHashMap<>();
        boolean mod = top;
        String type = null;
        try (ZipInputStream z = new ZipInputStream(in)) {
            for (ZipEntry e; (e = z.getNextEntry()) != null;) {
                String n = e.getName();
                if (n.equals("META-INF/neoforge.mods.toml")) mod = true;
                if (n.equals("META-INF/MANIFEST.MF")) type = new String(z.readAllBytes());
                else if (n.endsWith(".class") && !n.startsWith("META-INF/") && !n.endsWith("module-info.class")) own.put(n.substring(0, n.length() - 6), z.readAllBytes());
                else if (n.endsWith(".jar")) nested.put(n, z.readAllBytes());
            }
        }
        if (type != null && type.contains("FMLModType: GAMELIBRARY")) mod = true;
        for (var e : own.entrySet()) { all.put(e.getKey(), e.getValue()); if (mod) { game.put(e.getKey(), e.getValue()); from.put(e.getKey(), jar); } }
        for (var e : nested.entrySet()) read(jar + ">" + e.getKey().replaceAll(".*/", ""), new ByteArrayInputStream(e.getValue()), false);
    }

    static final class Loader extends ClassLoader {
        final Map<String, byte[]> made;
        Loader(Map<String, byte[]> made) { super(VerifyRewrite.class.getClassLoader()); this.made = made; }
        @Override protected Class<?> loadClass(String name, boolean r) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> c = findLoadedClass(name);
                if (c != null) return c;
                String n = name.replace('.', '/');
                byte[] b = made.getOrDefault(n, all.get(n));
                if (b == null || n.startsWith("java/") || n.startsWith("ua/zentix/almighty/client/door/")) return super.loadClass(name, r);
                return defineClass(name, b, 0, b.length);
            }
        }
    }

    /** null: it links; else what the JVM says. */
    static Throwable link(Loader l, String n) {
        try { Class.forName(n.replace('/', '.'), false, l).getDeclaredMethods(); return null; }
        catch (Throwable t) { return t; }
    }

    public static void main(String[] a) throws Throwable {
        for (String j : Arrays.copyOfRange(a, 1, a.length)) try (InputStream in = Files.newInputStream(Path.of(j))) { read(Path.of(j).getFileName().toString(), in, true); }
        Set<String> packages = new HashSet<>();
        for (String n : game.keySet()) packages.add(n.substring(0, Math.max(0, n.lastIndexOf('/'))));
        Class<?> R = Class.forName("ua.zentix.almighty.client.door.Rewriter");
        R.getMethod("begin", Predicate.class).invoke(null, (Predicate<String>) o -> !packages.contains(o.substring(0, Math.max(0, o.lastIndexOf('/')))));
        Method rewrite = R.getMethod("rewrite", ClassNode.class);
        Map<String, byte[]> made = new HashMap<>();
        int threw = 0;
        try (PrintWriter out = new PrintWriter(a[0])) {
            for (var e : game.entrySet()) {
                try {
                    ClassNode node = new ClassNode();
                    new ClassReader(e.getValue()).accept(node, ClassReader.EXPAND_FRAMES);
                    if (!(boolean) rewrite.invoke(null, node)) continue;
                    ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
                    node.accept(w);
                    made.put(e.getKey(), w.toByteArray());
                } catch (Throwable t) { threw++; out.println("REWRITE " + e.getKey() + "\t" + from.get(e.getKey()) + "\t" + (t.getCause() == null ? t : t.getCause())); }
            }
            Loader now = new Loader(made), before = new Loader(Map.of());
            int ok = 0, bad = 0, missing = 0, both = 0;
            for (String n : new TreeSet<>(made.keySet())) {
                Throwable t = link(now, n);
                if (t == null) { ok++; continue; }
                Throwable was = link(before, n);
                if (was != null) { both++; continue; } // needs a class nobody here has: says nothing about us
                boolean absent = t instanceof NoClassDefFoundError;
                if (absent) missing++; else bad++;
                out.println((absent ? "MISSING " : "FAILS ") + n + "\t" + from.get(n) + "\t" + String.valueOf(t).lines().filter(s -> !s.isBlank()).limit(5).map(String::trim).reduce((x, y) -> x + " | " + y).orElse(""));
            }
            String sum = game.size() + " classes, " + made.size() + " changed: " + ok + " verify, " + bad + " fail only when rewritten, " + missing + " then miss a class of an absent mod, " + both + " cannot be linked either way, " + threw + " the rewriter threw on";
            out.println(sum); System.out.println(sum);
            if (bad + threw > 0) { out.flush(); System.exit(1); }
        }
    }
}
