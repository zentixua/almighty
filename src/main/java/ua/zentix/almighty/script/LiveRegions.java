package ua.zentix.almighty.script;

import groovy.lang.DelegatingMetaClass;
import groovy.lang.MetaClass;
import groovy.lang.MetaMethod;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.apache.commons.io.FileUtils;
import org.codehaus.groovy.runtime.metaclass.TransformMetaMethod;
import org.codehaus.groovy.runtime.wrappers.Wrapper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Collection;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Keeps a script from writing the running world's region files, judged by the place where a file is written, not by the
 * text of the script: only there does it corrupt the save (vanilla's {@code RegionFile} keeps each open file's sector
 * table in memory and writes chunks by it, over whatever else was put there). A copy of a world elsewhere is a plain
 * file, and reading harms neither. The metaclass of the JDK's, Groovy's, the game's and its libraries' ways to write a file
 * ({@link ScriptMetaClasses}); an accident guard as {@link ScriptGuard} is.
 */
public final class LiveRegions extends DelegatingMetaClass {
    private static final Set<Class<?>> OPENERS = Set.of(FileOutputStream.class, FileWriter.class, PrintWriter.class, RandomAccessFile.class,
            RegionFile.class, RegionFileStorage.class);
    private static final Set<Class<?>> TOOLS = Set.of(File.class, Files.class, FileChannel.class, NbtIo.class, FileUtils.class,
            com.google.common.io.Files.class);
    /** The methods of {@link #TOOLS} and Groovy's on a File that change a file; making a folder changes none. */
    private static final Pattern WRITE = Pattern.compile("(write|append|leftShift|set|create(?!Director)|delete|clean|force|touch|move|rename|copy)\\w*"
            + "|(new|with|open)\\w*(Writer|OutputStream)\\w*|as\\w*Sink");
    /** Of them, those that change all that is in a folder. */
    private static final Pattern TREE = Pattern.compile("(delete|clean|force|move|rename)\\w*|copyDirectory");
    /** In the world's folder: a dimension's region folder ({@code DimensionType.getStorageFolder}), and what is in it. */
    private static final Pattern REGION = Pattern.compile("(DIM-?1/|dimensions/[^/]+/.+/)?(region|entities|poi)(/.*)?");

    /** The running world's folder; null before the first. */
    private static volatile Path world;

    LiveRegions(MetaClass delegate) {
        super(delegate);
    }

    /** The server starts with this world: its region files are live from now on. */
    public static void world(Path folder) {
        world = real(folder);
    }

    static boolean writes(Class<?> type) {
        return OPENERS.contains(type) || TOOLS.contains(type);
    }

    @Override
    public Object invokeConstructor(Object[] arguments) {
        boolean reads = arguments.length == 2 && "r".equals(String.valueOf(plain(arguments[1])));
        if (OPENERS.contains(getTheClass()) && !reads) for (Object a : arguments) check(plain(a) instanceof CharSequence s ? file(s) : a, false);
        return super.invokeConstructor(arguments);
    }

    @Override
    public Object invokeMethod(Object object, String name, Object[] arguments) {
        called(object, name, arguments);
        return super.invokeMethod(object, name, arguments);
    }

    @Override
    @SuppressWarnings("rawtypes")
    public Object invokeMethod(Class sender, Object object, String name, Object[] arguments, boolean toSuper, boolean inside) {
        called(object, name, arguments);
        return super.invokeMethod(sender, object, name, arguments, toSuper, inside);
    }

    @Override
    public Object invokeStaticMethod(Object object, String name, Object[] arguments) {
        called(object, name, arguments);
        return super.invokeStaticMethod(object, name, arguments);
    }

    /** {@code file.bytes = ...}, {@code file.text = ...}. */
    @Override
    public void setProperty(Object object, String name, Object value) {
        check(object, false);
        super.setProperty(object, name, value);
    }

    @Override
    @SuppressWarnings("rawtypes")
    public void setProperty(Class sender, Object object, String name, Object value, boolean useSuper, boolean inside) {
        check(object, false);
        super.setProperty(sender, object, name, value, useSuper, inside);
    }

    /** A closure's {@code file.with { write(...) }} takes the method and calls it itself. */
    @Override
    @SuppressWarnings({"rawtypes", "deprecation"})
    public MetaMethod pickMethod(String name, Class[] arguments) {
        MetaMethod method = super.pickMethod(name, arguments);
        return method == null || !WRITE.matcher(name).matches() ? method : new TransformMetaMethod(method) {
            @Override
            public Object invoke(Object object, Object[] given) {
                called(object, name, given);
                return super.invoke(object, given);
            }
        };
    }

    private static void called(Object object, String name, Object[] arguments) {
        if (!WRITE.matcher(name).matches() && Arrays.stream(arguments).flatMap(LiveRegions::each)
                .noneMatch(a -> a instanceof StandardOpenOption o && o != StandardOpenOption.READ)) return;
        boolean tree = TREE.matcher(name).matches();
        check(object, tree);
        // A copy only reads its first path.
        for (int i = name.startsWith("copy") ? 1 : 0; i < arguments.length; i++) check(arguments[i], tree);
    }

    /** A value written {@code x as File} comes wrapped. */
    private static Object plain(Object value) {
        return value instanceof Wrapper w ? w.unwrap() : value;
    }

    private static Stream<?> each(Object given) {
        Object argument = plain(given);
        return argument instanceof Object[] many ? Arrays.stream(many) : argument instanceof Collection<?> many ? many.stream() : Stream.of(argument);
    }

    /** Refuse a live region file; with {@code tree} also a folder that holds one. */
    private static void check(Object given, boolean tree) {
        Object file = plain(given);
        Path root = world;
        Path path = file instanceof File f ? file(f.getPath()) : file instanceof Path p ? p : null;
        if (root == null || path == null) return;
        path = real(path);
        if (!live(root, path) && !(tree && holds(root, path))) return;
        throw new IllegalStateException("denied: " + path + " is or holds region files of the running world: the server writes them by the sector"
                + " table it holds in memory, so a write from outside corrupts them. Put blocks back with build (from a copy of the world"
                + " elsewhere, which is free to use), or restore a place with undo; to replace region files whole, stop the server first."
                + " The game's RegionFile opens for writing: to read a live file with it, copy the file elsewhere");
    }

    private static boolean live(Path root, Path path) {
        return path.startsWith(root) && REGION.matcher(root.relativize(path).toString().replace('\\', '/')).matches();
    }

    private static boolean holds(Path root, Path folder) {
        if (root.startsWith(folder)) return true;
        if (!folder.startsWith(root) || !Files.isDirectory(folder)) return false;
        try (Stream<Path> in = Files.walk(folder)) {
            return in.anyMatch(p -> live(root, p));
        } catch (IOException | UncheckedIOException e) {
            return false;
        }
    }

    private static Path file(CharSequence name) {
        try {
            return Path.of(name.toString());
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /** The place itself, links followed; of a file that does not exist yet, by its folder. */
    private static Path real(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            Path full = path.toAbsolutePath().normalize();
            return full.getParent() == null ? full : real(full.getParent()).resolve(full.getFileName());
        }
    }
}
