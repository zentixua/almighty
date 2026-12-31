package ua.zentix.almighty.documents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.Inbox;
import ua.zentix.almighty.platform.PlainText;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;

/**
 * The server's {@code logs/} folder as read-only files of the tree ({@link FileTree#LOGS}): its own log and those of other
 * mods, packed ones too, and the audit ({@code logs/almighty/}). Each is read in parts and searched line by line, never
 * taken whole: a log may be hundreds of megabytes. Unlike a file's, an {@code offset} here counts bytes, so a part
 * is found without reading what is before it; a read that gives none answers with the end, where the news is, and its
 * {@code next_offset} is where a later read goes on.
 */
public final class Logs {
    /** The audit's part of the folder: a right of its own. */
    private static final String AUDIT = FileTree.LOGS + "almighty/";
    /** What a read without an {@code offset} answers with, from the end. */
    static final int TAIL = 16_000;
    /** The longest line a search shows, and the longest it reads as one. */
    private static final int SHOWN = 400;
    private static final int LINE = 1 << 20;
    /** Bytes one search reads at most, the newest files first; a packed file is not read past it either. */
    static final long READ = 256L << 20;
    private static final int DEEP = 4;

    /** Refuses a caller who may not read the audit ({@code audit}) or the other logs. */
    public interface Rights {
        void require(Args a, boolean audit) throws RpcException;
    }

    /** Whether a path is hidden from the caller (a mind's {@code drop}). */
    interface Hidden {
        boolean test(String path);
    }

    private record Log(String path, Path file, long bytes, FileTime changed) {
        boolean packed() {
            return path.endsWith(".gz");
        }

        InputStream open() throws IOException {
            InputStream in = Files.newInputStream(file);
            return packed() ? new GZIPInputStream(in, 1 << 16) : in;
        }
    }

    private final Path root;
    private final Rights rights;

    public Logs(Path root, Rights rights) {
        this.root = root;
        this.rights = rights;
    }

    /** What the calls below read, once the caller's rights are known (bridge thread); then off it. */
    interface Reading {
        JsonObject get() throws IOException, RpcException;
    }

    Reading call(Args a, String action, String path, Hidden hidden) throws RpcException {
        boolean one = !path.endsWith("/") && !(path + "/").equals(FileTree.LOGS) && !(path + "/").equals(AUDIT);
        String folder = one || path.endsWith("/") ? path : path + "/";
        switch (action) {
            case "read" -> {
                rights.require(a, audit(path));
                if (hidden.test(path)) throw RpcException.notFound("No " + path);
                long offset = a.has("offset") ? a.integer("offset", 0, 0, Integer.MAX_VALUE) : -1;
                return () -> read(find(path), offset);
            }
            case "list", "search" -> {
                boolean audit = may(a, true), server = may(a, false);
                // Neither: the refusal of what was asked for says who may.
                if (audit(folder) ? !audit : !server && (one || !audit)) rights.require(a, audit(folder));
                Hidden no = p -> hidden.test(p) || !(audit(p) ? audit : server);
                if (action.equals("list")) return () -> list(folder, no);
                String query = a.string("query", "").strip();
                if (query.isEmpty()) throw RpcException.badRequest("query: the words to find in one line");
                return () -> search(folder, query, no);
            }
            default -> throw new RpcException(403, "policy", path + " is the server's log: read-only (read, list, search)");
        }
    }

    private static boolean audit(String path) {
        return path.startsWith(AUDIT);
    }

    private boolean may(Args a, boolean audit) {
        try {
            rights.require(a, audit);
            return true;
        } catch (RpcException e) {
            return false;
        }
    }

    /** The logs whose path begins with {@code prefix}, the newest first. A name the tree cannot spell is not one of its files. */
    private List<Log> logs(String prefix) throws IOException {
        List<Log> out = new ArrayList<>();
        if (!Files.isDirectory(root)) return out;
        Path real = root.toRealPath();
        try (Stream<Path> all = Files.walk(root, DEEP)) {
            for (Path p : (Iterable<Path>) all::iterator) {
                String path = FileTree.LOGS + root.relativize(p).toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                if (!path.startsWith(prefix) || !Files.isRegularFile(p) || !spelled(path)) continue;
                // A link leads out of the folder: what lies there is not a log.
                if (!p.toRealPath().startsWith(real)) continue;
                out.add(new Log(path, p, Files.size(p), Files.getLastModifiedTime(p)));
            }
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
        out.sort(Comparator.comparing(Log::changed).reversed().thenComparing(Log::path));
        return out;
    }

    private static boolean spelled(String path) {
        try {
            return FileTree.clean(path, false).equals(path);
        } catch (RpcException e) {
            return false;
        }
    }

    private Log find(String path) throws IOException, RpcException {
        for (Log l : logs(path)) if (l.path.equals(path)) return l;
        throw RpcException.notFound("No " + path + "; file {action: \"list\", path: \"" + FileTree.LOGS + "\"}");
    }

    private JsonObject list(String folder, Hidden hidden) throws IOException {
        JsonArray files = new JsonArray();
        int more = 0;
        for (Log l : logs(folder)) {
            if (hidden.test(l.path)) continue;
            if (files.size() >= FileTree.MAX_LISTED) {
                more++;
                continue;
            }
            JsonObject f = new JsonObject();
            f.addProperty("path", l.path);
            f.addProperty("bytes", l.bytes);
            f.addProperty("changed", l.changed.toInstant().truncatedTo(ChronoUnit.SECONDS).toString());
            f.addProperty("read_only", true);
            files.add(f);
        }
        JsonObject out = new JsonObject();
        out.addProperty("path", folder);
        out.add("files", files);
        if (more > 0) out.addProperty("more", more + " older");
        return out;
    }

    private static JsonObject read(Log log, long offset) throws IOException, RpcException {
        long size = log.packed() ? unpacked(log) : log.bytes;
        if (offset > size) throw RpcException.badRequest("offset: " + log.path + " has " + size + " bytes (a server's start begins a new one)");
        long start = offset >= 0 ? offset : Math.max(0, size - TAIL);
        byte[] part;
        try (InputStream in = log.open()) {
            in.skipNBytes(start);
            part = in.readNBytes((int) Math.min(size - start, FileTree.PART_CHARS));
        }
        int from = 0, to = part.length;
        // Whole lines, where there are any: the end begins with one, a part before the end ends with one.
        if (offset < 0 && start > 0) from = Math.max(0, indexOf(part, 0) + 1);
        if (start + to < size) {
            int last = to;
            while (last > from && part[last - 1] != '\n') last--;
            if (last > from) to = last;
            // One line longer than a part: never between the bytes of one character.
            else while (to > from + 1 && to > part.length - 4 && !boundary(part, to)) to--;
        }
        JsonObject out = new JsonObject();
        out.addProperty("path", log.path);
        out.addProperty("text", new String(part, from, to - from, StandardCharsets.UTF_8));
        out.add("untrusted", Inbox.untrusted("text"));
        out.addProperty("offset", start + from);
        out.addProperty("next_offset", start + to);
        out.addProperty("bytes", size);
        if (start + to >= size) out.addProperty("end", true);
        out.addProperty("read_only", true);
        return out;
    }

    /** Whether a character ends before {@code at}, which is where {@code part} is cut: the byte cut off there begins none of it. */
    private static boolean boundary(byte[] part, int at) {
        int lead = at - 1;
        while (lead > 0 && (part[lead] & 0xC0) == 0x80) lead--;
        int b = part[lead] & 0xFF, length = b < 0x80 ? 1 : b >= 0xF0 ? 4 : b >= 0xE0 ? 3 : 2;
        return lead + length == at;
    }

    private static int indexOf(byte[] part, int from) {
        for (int i = from; i < part.length; i++) if (part[i] == '\n') return i;
        return -1;
    }

    private static long unpacked(Log log) throws IOException, RpcException {
        try (InputStream in = log.open()) {
            long size = 0;
            byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) {
                if ((size += n) > READ) throw RpcException.badRequest(log.path + " is longer than " + (READ >> 20) + " MB unpacked: too long to read here");
            }
            return size;
        }
    }

    /** The lines that hold every word of {@code query}, the newest first, each with the offset to read on from. */
    private JsonObject search(String prefix, String query, Hidden hidden) throws IOException {
        String[] words = FileTree.words(query);
        List<JsonObject> hits = new ArrayList<>();
        int more = 0;
        long left = READ;
        List<String> unread = new ArrayList<>();
        for (Log l : logs(prefix)) {
            if (hidden.test(l.path)) continue;
            if (left <= 0 || hits.size() >= FileTree.MAX_FOUND) {
                unread.add(l.path);
                continue;
            }
            Deque<JsonObject> found = new ArrayDeque<>();
            int[] past = {0};
            int room = FileTree.MAX_FOUND - hits.size();
            left = lines(l, left, (at, line) -> {
                String low = line.toLowerCase(Locale.ROOT);
                for (String w : words) if (!low.contains(w)) return;
                JsonObject hit = new JsonObject();
                hit.addProperty("path", l.path);
                hit.addProperty("offset", at);
                hit.addProperty("line", PlainText.clip(PlainText.noControls(line), SHOWN));
                found.addFirst(hit);
                if (found.size() > room) {
                    found.removeLast();
                    past[0]++;
                }
            });
            if (left <= 0) unread.add(l.path + " (its end)");
            hits.addAll(found);
            more += past[0];
        }
        JsonObject out = FileTree.found(query, hits, more);
        out.add("untrusted", Inbox.untrusted("files"));
        if (!unread.isEmpty()) out.addProperty("unread", unread.size() + " older not searched (" + unread.getFirst() + (unread.size() > 1 ? " …" : "") + "): name one");
        return out;
    }

    private interface Line {
        void line(long at, String text);
    }

    /** Hands over the lines of {@code log} until {@code left} bytes are read; returns how many are left then. */
    private static long lines(Log log, long left, Line each) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        try (InputStream in = new BufferedInputStream(log.open(), 1 << 16); OutputStream ignored = line) {
            byte[] buffer = new byte[1 << 16];
            long at = 0, begun = 0;
            for (int n; left > 0 && (n = in.read(buffer, 0, (int) Math.min(buffer.length, left))) > 0; left -= n) {
                int from = 0;
                for (int i = 0; i < n; i++) {
                    if (buffer[i] != '\n') continue;
                    if (line.size() < LINE) line.write(buffer, from, i - from);
                    each.line(begun, line.toString(StandardCharsets.UTF_8).stripTrailing());
                    line.reset();
                    from = i + 1;
                    begun = at + from;
                }
                if (line.size() < LINE) line.write(buffer, from, n - from);
                at += n;
            }
            if (line.size() > 0) each.line(begun, line.toString(StandardCharsets.UTF_8).stripTrailing());
        }
        return left;
    }
}
