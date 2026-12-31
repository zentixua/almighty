package ua.zentix.almighty.documents;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Bridge;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.feed.Inbox;
import ua.zentix.almighty.platform.PlainText;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileVisitResult;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
    /**
     * One part's length as JSON at most, within what a model's client takes of a {@code file} answer ({@code mcp/ResultBudget}):
     * cut there, its {@code next_offset} would pass over what was cut.
     */
    static final int PART = 28_000;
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
                long offset = a.has("offset") ? a.longValue("offset", 0, 0, Long.MAX_VALUE) : -1;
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
        Files.walkFileTree(real, Set.of(), DEEP, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path p, BasicFileAttributes attributes) {
                String path = FileTree.LOGS + real.relativize(p).toString().replace('\\', '/').toLowerCase(Locale.ROOT);
                try {
                    // A link leads out of the folder: what lies there is not a log.
                    if (path.startsWith(prefix) && spelled(path) && Files.isRegularFile(p) && p.toRealPath().startsWith(real)) {
                        out.add(new Log(path, p, Files.size(p), Files.getLastModifiedTime(p)));
                    }
                } catch (IOException e) {
                    // Rotated away since the folder was listed.
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path p, IOException e) {
                return FileVisitResult.CONTINUE;
            }
        });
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
        if (offset > size) throw past(log, size);
        boolean tail = offset < 0;
        long start = tail ? Math.max(0, size - TAIL) : offset;
        byte[] part;
        try (InputStream in = log.open()) {
            in.skipNBytes(start);
            part = in.readNBytes((int) Math.min(size - start, tail ? TAIL : PART));
        } catch (EOFException e) {
            throw past(log, log.packed() ? size : Files.size(log.file));   // begun anew meanwhile
        }
        if (part.length == 0 && start < size) throw past(log, Files.size(log.file));
        // Whole lines, where there are any: the end begins with one, a part before the end ends with one.
        int from = tail && start > 0 ? begin(part, 0, part.length) : 0, to = start + part.length < size ? end(part, from, part.length) : part.length;
        for (int length; (length = Bridge.GSON.toJson(text(part, from, to)).length()) > PART; ) {
            int keep = Math.max(4, (int) ((long) (to - from) * PART / length * 9 / 10));
            if (tail) from = begin(part, to - keep, to);
            else to = end(part, from, from + keep);
        }
        JsonObject out = new JsonObject();
        out.addProperty("path", log.path);
        out.addProperty("text", text(part, from, to));
        out.add("untrusted", Inbox.untrusted("text"));
        out.addProperty("offset", start + from);
        out.addProperty("next_offset", start + to);
        out.addProperty("bytes", size);
        if (start + to >= size) out.addProperty("end", true);
        out.addProperty("read_only", true);
        return out;
    }

    private static RpcException past(Log log, long size) {
        return RpcException.badRequest("offset: " + log.path + " has " + size + " bytes (a server's start begins a new one)");
    }

    private static String text(byte[] part, int from, int to) {
        return new String(part, from, to - from, StandardCharsets.UTF_8);
    }

    /** Where the first line after {@code at} begins; where none does before {@code to}, the first character. */
    private static int begin(byte[] part, int at, int to) {
        for (int i = at; i < to - 1; i++) if (part[i] == '\n') return i + 1;
        while (at < to && (part[at] & 0xC0) == 0x80) at++;
        return at;
    }

    /** Where the last line that ends by {@code at} ends; where none does after {@code from}, the last character. */
    private static int end(byte[] part, int from, int at) {
        for (int i = at; i > from; i--) if (part[i - 1] == '\n') return i;
        int lead = at - 1;
        while (lead > from && (part[lead] & 0xC0) == 0x80) lead--;
        int b = part[lead] & 0xFF, length = b < 0x80 ? 1 : b >= 0xF0 ? 4 : b >= 0xE0 ? 3 : 2;
        // The character cut off there goes to the next part, unless it is all there is.
        return lead + length <= at || lead == from ? at : lead;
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
            long[] rest = {left};
            String why = null;
            try {
                why = lines(l, rest, (at, line) -> {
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
                }) ? null : l.packed() ? " (its end)" : " (its beginning)";
            } catch (IOException e) {
                why = " (" + (e.getMessage() == null ? "cut short" : e.getMessage()) + ")";   // half written, or gone: the others are searched all the same
            }
            left = rest[0];
            if (why != null) unread.add(l.path + why);
            hits.addAll(found);
            more += past[0];
        }
        JsonObject out = FileTree.found(query, hits, more);
        out.add("untrusted", Inbox.untrusted("files"));
        if (!unread.isEmpty()) out.addProperty("unread", "not searched: " + String.join(", ", unread.subList(0, Math.min(5, unread.size()))) + (unread.size() > 5 ? " and " + (unread.size() - 5) + " more" : ""));
        return out;
    }

    private interface Line {
        void line(long at, String text);
    }

    /**
     * Hands over the lines of {@code log}, at most {@code left[0]} bytes of it, which it takes from there: the newest of a plain
     * file, the first of a packed one. Returns whether that was all of it.
     */
    private static boolean lines(Log log, long[] left, Line each) throws IOException {
        long skip = log.packed() ? 0 : Math.max(0, log.bytes - left[0]);
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        try (InputStream in = new BufferedInputStream(log.open(), 1 << 16); OutputStream ignored = line) {
            in.skipNBytes(skip);
            byte[] buffer = new byte[1 << 16];
            long at = skip, begun = skip;
            // The line the skip fell into has no beginning.
            boolean whole = skip == 0;
            for (int n; left[0] > 0 && (n = in.read(buffer, 0, (int) Math.min(buffer.length, left[0]))) > 0; left[0] -= n) {
                int from = 0;
                for (int i = 0; i < n; i++) {
                    if (buffer[i] != '\n') continue;
                    if (line.size() < LINE) line.write(buffer, from, i - from);
                    if (whole) each.line(begun, line.toString(StandardCharsets.UTF_8).stripTrailing());
                    whole = true;
                    line.reset();
                    from = i + 1;
                    begun = at + from;
                }
                if (line.size() < LINE) line.write(buffer, from, n - from);
                at += n;
            }
            if (whole && line.size() > 0) each.line(begun, line.toString(StandardCharsets.UTF_8).stripTrailing());
            return skip == 0 && (left[0] > 0 || in.read() < 0);
        }
    }
}
