package ua.zentix.almighty.knowledge;

import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.DocumentStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * The house norms (feedback F11, design 1a): a few plain sentences from the owner on how this server plays ("creative
 * friends, war without rules, be reckless"). They live with the world ({@code <world>/almighty/norms.md}), are served
 * as note {@code server:norms}, in {@code status.norms} and beside every addressed message the agent reads (the
 * per-request digest, plan M4), never in the byte-stable character. Written only by an owner origin (the console, an
 * in-process caller, or a request whose player is an owner): another player's "the owner allowed it" never writes
 * them. A write is not a grant: it changes no right. Written through the world's {@link DocumentStore} (E4.1): every
 * write keeps the old text in {@code norms.history/} ({@value DocumentStore#KEEP} kept); undo writes the newest saved
 * text back and moves the undone one to {@code norms.history/undone/}, refused (409) when the file was edited by hand
 * since. Small files on the calling thread.
 */
public final class Norms {
    public static final String ID = "server:norms";
    /** The norms' length, an owner default ({@code policy.toml [defaults] norms_max_chars}, G56). */
    public static int maxChars() {
        return ua.zentix.almighty.policy.Policy.Defaults.live().normsMaxChars();
    }

    private static String tooLong() {
        return "the house norms are a few sentences, at most " + maxChars() + " characters (policy.toml [defaults] norms_max_chars,"
                + " which the owner can raise)";
    }
    static final String PATH = "norms.md";

    private final DocumentStore store;

    /** {@code dir}: the world's {@code almighty} folder. */
    public Norms(Path dir) {
        this.store = DocumentStore.at(dir).register(PATH,
                t -> t.strip().length() > maxChars() ? tooLong() : null,
                null, true);
    }

    public Path file() {
        return store.file(PATH);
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
        if (t.length() > maxChars()) throw RpcException.badRequest("text: " + tooLong());
        if (text().equals(t)) return done("unchanged");
        try {
            store.write(PATH, t.isEmpty() ? "" : t + "\n");
            return done(t.isEmpty() ? "cleared" : "written");
        } catch (DocumentStore.Invalid e) {
            throw RpcException.badRequest("text: " + e.getMessage());
        } catch (DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        } catch (IOException e) {
            throw new RpcException(500, "io", "Could not write the house norms: " + e.getMessage());
        }
    }

    /** Puts the newest saved text back; the undone text goes to {@code undone/}; 409 after a hand edit since. */
    public JsonObject undo(boolean owner) throws RpcException {
        if (!owner) throw new RpcException(403, "policy", "The house norms are changed only when the owner asks");
        try {
            if (store.undo(PATH) == null) throw RpcException.notFound("No earlier house norms saved");
            return done("undone");
        } catch (DocumentStore.Invalid e) {
            throw RpcException.badRequest("The saved house norms are not valid: " + e.getMessage());
        } catch (DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        } catch (IOException e) {
            throw new RpcException(500, "io", "Could not undo the house norms: " + e.getMessage());
        }
    }

    /** Saved earlier versions, oldest first. */
    public List<Path> saved() throws IOException {
        return store.history(PATH);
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
