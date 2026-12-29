package ua.zentix.almighty.script;

import groovy.lang.DelegatingMetaClass;
import groovy.lang.MetaClass;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;

import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Keeps a script from writing the running world's region files, judged by the place where a file is written, not by the
 * text of the script: only there does it corrupt the save (vanilla's {@code RegionFile} keeps each open file's sector
 * table in memory and writes chunks by it, over whatever else was put there). A copy of a world elsewhere is a plain
 * file, and reading harms neither. The metaclass of the JDK's, Groovy's and the game's ways to write a file
 * ({@link ScriptMetaClasses}); an accident guard as {@link ScriptGuard} is.
 */
public final class LiveRegions extends DelegatingMetaClass {
    private static final Set<Class<?>> OPENERS = Set.of(FileOutputStream.class, FileWriter.class, PrintWriter.class, RandomAccessFile.class,
            RegionFile.class, RegionFileStorage.class);
    private static final Set<Class<?>> TOOLS = Set.of(File.class, Files.class, FileChannel.class, NbtIo.class);
    /** The methods of {@link #TOOLS} and Groovy's on a File or Path that change a file. */
    private static final Pattern WRITE = Pattern.compile(
            "(write|append|leftShift|set|create|delete|move|rename|copy)\\w*|(new|with)\\w*(Writer|OutputStream)\\w*");
    /** In the world's folder: a region folder of any dimension, and what is in it. */
    private static final Pattern REGION = Pattern.compile("(.*/)?(region|entities|poi)(/.*)?");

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
        return OPENERS.contains(type) || TOOLS.contains(type) || Path.class.isAssignableFrom(type);
    }

    @Override
    public Object invokeConstructor(Object[] arguments) {
        boolean reads = arguments.length == 2 && "r".equals(String.valueOf(arguments[1]));
        if (OPENERS.contains(getTheClass()) && !reads) for (Object a : arguments) check(a instanceof CharSequence s ? file(s) : a);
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

    /** {@code file.bytes = ...}, {@code path.text = ...}. */
    @Override
    public void setProperty(Object object, String name, Object value) {
        check(object);
        super.setProperty(object, name, value);
    }

    @Override
    @SuppressWarnings("rawtypes")
    public void setProperty(Class sender, Object object, String name, Object value, boolean useSuper, boolean inside) {
        check(object);
        super.setProperty(sender, object, name, value, useSuper, inside);
    }

    private static void called(Object object, String name, Object[] arguments) {
        if (!WRITE.matcher(name).matches() && Arrays.stream(arguments).flatMap(a -> a instanceof Object[] many ? Arrays.stream(many) : java.util.stream.Stream.of(a))
                .noneMatch(a -> a instanceof StandardOpenOption o && o != StandardOpenOption.READ)) return;
        check(object);
        // Files.copy reads its first path.
        for (int i = name.equals("copy") ? 1 : 0; i < arguments.length; i++) check(arguments[i]);
    }

    private static void check(Object file) {
        Path root = world;
        Path path = file instanceof File f ? file(f.getPath()) : file instanceof Path p ? p : null;
        if (root == null || path == null) return;
        path = real(path);
        if (!path.startsWith(root) || !REGION.matcher(root.relativize(path).toString().replace('\\', '/')).matches()) return;
        throw new IllegalStateException("denied: " + path + " is a region file of the running world: the server writes it by the sector table it"
                + " holds in memory, so a write from outside corrupts it. Reading is fine, and so is a copy of a world elsewhere: put"
                + " its blocks back with build, or restore a place with undo; to replace region files whole, stop the server first");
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
