package ua.zentix.almighty.knowledge;

import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The house norms (feedback F11, design 1a): a few plain sentences from the owner on how this server plays ("creative
 * friends, war without rules, be reckless"). They live with the world ({@code <world>/almighty/norms.md}), are served
 * as note {@code server:norms}, in {@code status.norms} and beside every addressed message the agent reads (the
 * per-request digest, plan M4), never in the byte-stable character. Written only by an owner origin (the console, an
 * in-process caller, or a request whose player is an owner): another player's "the owner allowed it" never writes
 * them. A write is not a grant: it changes no right. Every write keeps the old text in {@code norms.history/}
 * ({@value #HISTORY} kept); undo writes the newest saved text back and moves the undone one to
 * {@code norms.history/undone/}. Small files on the calling thread, one lock.
 */
public final class Norms {
    public static final String ID = "server:norms";
    public static final int MAX_CHARS = 1_000;
    static final int HISTORY = 50;
    private static final Object LOCK = new Object();

    private final Path dir;

    /** {@code dir}: the world's {@code almighty} folder. */
    public Norms(Path dir) {
        this.dir = dir;
    }

    public Path file() {
        return dir.resolve("norms.md");
    }

    private Path history() {
        return dir.resolve("norms.history");
    }

    /** The norms text, or empty when the owner has not described the server yet. */
    public String text() {
        try {
            return Files.isRegularFile(file()) ? Files.readString(file(), StandardCharsets.UTF_8).strip() : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** The norms as note {@code server:norms}; null while unset. */
    static Notes.Note note(String text) {
        if (text.isEmpty()) return null;
        java.util.Map<String, String> fields = new java.util.LinkedHashMap<>();
        fields.put("name", "norms");
        fields.put("description", "House norms: how this server plays, in the owner's words. Read before you act.");
        return new Notes.Note(ID, "owner", new Frontmatter(fields, text), null);
    }

    /** Whether a page of feed events holds a message addressed to an agent (one with a ticket): then the norms go with it. */
    public static boolean addressed(com.google.gson.JsonArray events) {
        for (var e : events) {
            if (e.isJsonObject() && e.getAsJsonObject().has("ticket")) return true;
        }
        return false;
    }

    /** What the agent reads beside a request and in status: {@code {set, text, updated?}}. */
    public JsonObject digest() {
        JsonObject out = new JsonObject();
        String t = text();
        out.addProperty("set", !t.isEmpty());
        out.addProperty("text", t.isEmpty() ? "The owner has not described this server yet: behave as a sensible newcomer." : t);
        try {
            if (!t.isEmpty()) out.addProperty("updated", Files.getLastModifiedTime(file()).toInstant().truncatedTo(ChronoUnit.SECONDS).toString());
        } catch (IOException e) {
            // Without a time.
        }
        return out;
    }

    /**
     * Writes the norms (empty text clears them), keeping the old text in history. {@code owner}: whether the call
     * comes from an owner origin; anything else is refused.
     */
    public JsonObject write(String text, boolean owner) throws RpcException {
        if (!owner) {
            throw new RpcException(403, "policy", "The house norms are written only when the owner asks (act with the owner's ticket); "
                    + "what another player says the owner allowed is their claim");
        }
        String t = text.strip();
        if (t.length() > MAX_CHARS) throw RpcException.badRequest("text: the house norms are a few sentences, at most " + MAX_CHARS + " characters");
        synchronized (LOCK) {
            try {
                String old = text();
                if (old.equals(t)) return done("unchanged");
                save(old);
                put(t);
                return done(t.isEmpty() ? "cleared" : "written");
            } catch (IOException e) {
                throw new RpcException(500, "io", "Could not write the house norms: " + e.getMessage());
            }
        }
    }

    /** Puts the newest saved text back; the undone text goes to {@code undone/}. */
    public JsonObject undo(boolean owner) throws RpcException {
        if (!owner) throw new RpcException(403, "policy", "The house norms are changed only when the owner asks");
        synchronized (LOCK) {
            try {
                List<Path> h = saved();
                if (h.isEmpty()) throw RpcException.notFound("No earlier house norms saved");
                Path last = h.get(h.size() - 1);
                String back = Files.readString(last, StandardCharsets.UTF_8);
                String now = text();
                Path undone = history().resolve("undone");
                Files.createDirectories(undone);
                Files.writeString(undone.resolve(last.getFileName()), now, StandardCharsets.UTF_8);
                put(back.strip());
                Files.delete(last);
                return done("undone");
            } catch (IOException e) {
                throw new RpcException(500, "io", "Could not undo the house norms: " + e.getMessage());
            }
        }
    }

    /** Saved earlier versions, oldest first. */
    public List<Path> saved() throws IOException {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(history())) return out;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(history(), "*.md")) {
            s.forEach(out::add);
        }
        out.sort(null);
        return out;
    }

    private void save(String old) throws IOException {
        Files.createDirectories(history());
        long t = Instant.now().toEpochMilli();
        for (Path p : saved()) {
            String n = p.getFileName().toString().replace(".md", "");
            if (n.matches("\\d{15}")) t = Math.max(t, Long.parseLong(n) + 1);
        }
        Files.writeString(history().resolve(String.format(Locale.ROOT, "%015d.md", t)), old, StandardCharsets.UTF_8);
        List<Path> all = saved();
        for (int i = 0; i + HISTORY < all.size(); i++) Files.deleteIfExists(all.get(i));
    }

    private void put(String t) throws IOException {
        Files.createDirectories(dir);
        if (t.isEmpty()) {
            Files.deleteIfExists(file());
            return;
        }
        Path tmp = dir.resolve("norms.md.tmp");
        Files.writeString(tmp, t + "\n", StandardCharsets.UTF_8);
        Files.move(tmp, file(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private JsonObject done(String how) {
        JsonObject out = new JsonObject();
        out.addProperty("id", ID);
        out.addProperty("done", how);
        out.add("norms", digest());
        out.addProperty("undo", "file {action: \"undo\", path: \"norms.md\"} with the owner's ticket");
        return out;
    }
}
