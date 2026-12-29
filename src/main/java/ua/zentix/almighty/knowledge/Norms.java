package ua.zentix.almighty.knowledge;

import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.DocumentStore;
import ua.zentix.almighty.policy.Setup;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * The house norms (feedback F11, design 1a): a few plain sentences from the owner on how this server plays ("creative
 * friends, war without rules, be reckless"). They are the server's ({@code config/almighty/norms.md}, path
 * {@code norms.md}), so they outlive a world; a world may have its own instead ({@code <world>/almighty/norms.md}, path
 * {@code world/norms.md}), as the owner's copy of a profile wins over the shipped one. The server's norms, once written,
 * hold in this world too: its own go, so the owner's last word is never hidden by an older one. Served
 * in {@code status.norms} and beside every addressed message the agent reads (the
 * per-request digest, plan M4), never in the byte-stable character. Written only by an owner origin (the console, an
 * in-process caller, or a request whose player is an owner): another player's "the owner allowed it" never writes
 * them. A write is not a grant: it changes no right. Written through each level's {@link DocumentStore} (E4.1): every
 * write keeps the old text in {@code norms.history/} ({@value DocumentStore#KEEP} kept); undo writes the newest saved
 * text back and moves the undone one to {@code norms.history/undone/}, refused (409) when the file was edited by hand
 * since. Small files on the calling thread.
 */
public final class Norms {
    /** The norms' length, an owner default ({@code policy.toml [defaults] norms_max_chars}, G56). */
    public static int maxChars() {
        return ua.zentix.almighty.policy.Policy.Defaults.live().normsMaxChars();
    }

    private static String tooLong() {
        return "the house norms are a few sentences, at most " + maxChars() + " characters (policy.toml [defaults] norms_max_chars,"
                + " which the owner can raise)";
    }
    static final String PATH = "norms.md";

    private final DocumentStore server, world;

    /** {@code server}: {@code config/almighty}; {@code world}: the world's {@code almighty} folder. */
    public Norms(Path server, Path world) {
        this.server = store(server);
        this.world = store(world);
    }

    private static DocumentStore store(Path dir) {
        return DocumentStore.at(dir).register(PATH, t -> t.strip().length() > maxChars() ? tooLong() : null, null, true);
    }

    /** The server's norms, or this {@code world}'s own. */
    public Path file(boolean world) {
        return (world ? this.world : server).file(PATH);
    }

    /** One level's text, empty when it has none. */
    public String text(boolean world) {
        try {
            return Files.isRegularFile(file(world)) ? Files.readString(file(world), StandardCharsets.UTF_8).strip() : "";
        } catch (IOException e) {
            return "";
        }
    }

    /** Whether this world has norms of its own, which hold here instead of the server's. */
    public boolean worldsOwn() {
        return !text(true).isEmpty();
    }

    /** The norms in force here, or empty when the owner has not described the server yet. */
    public String text() {
        return text(worldsOwn());
    }

    /** Whether a page of feed events holds a message addressed to an agent (one with a ticket): then the norms go with it. */
    public static boolean addressed(com.google.gson.JsonArray events) {
        for (var e : events) {
            if (e.isJsonObject() && e.getAsJsonObject().has("ticket")) return true;
        }
        return false;
    }

    /** What the agent reads beside a request and in status: {@code {set, text, path?, updated?}} ({@code path}: the file they are in). */
    public JsonObject digest() {
        JsonObject out = new JsonObject();
        boolean own = worldsOwn();
        String t = text(own);
        out.addProperty("set", !t.isEmpty());
        out.addProperty("text", t.isEmpty() ? "The owner has not described this server yet: behave as a sensible newcomer." : t);
        if (!t.isEmpty()) out.addProperty("path", Setup.path(PATH, own));
        try {
            if (!t.isEmpty()) out.addProperty("updated", Files.getLastModifiedTime(file(own)).toInstant().truncatedTo(ChronoUnit.SECONDS).toString());
        } catch (IOException e) {
            // Without a time.
        }
        return out;
    }

    /**
     * Writes the server's norms, or this {@code world}'s own (empty text clears them), keeping the old text in history;
     * the server's take the place of this world's own. {@code owner}: whether the call comes from an owner origin;
     * anything else is refused.
     */
    public JsonObject write(String text, boolean owner, boolean world) throws RpcException {
        if (!owner) {
            throw new RpcException(403, "policy", "The house norms are written only when the owner asks (act with the owner's ticket); "
                    + "what another player says the owner allowed is their claim");
        }
        String t = text.strip();
        if (t.length() > maxChars()) throw RpcException.badRequest("text: " + tooLong());
        boolean replaced = !world && worldsOwn();
        if (text(world).equals(t) && !replaced) return done("unchanged", world, false);
        try {
            (world ? this.world : server).write(PATH, t.isEmpty() ? "" : t + "\n");
            if (replaced) this.world.write(PATH, "");
            return done(t.isEmpty() ? "cleared" : "written", world, replaced);
        } catch (DocumentStore.Invalid e) {
            throw RpcException.badRequest("text: " + e.getMessage());
        } catch (DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        } catch (IOException e) {
            throw new RpcException(500, "io", "Could not write the house norms: " + e.getMessage());
        }
    }

    /** Puts the newest saved text back; the undone text goes to {@code undone/}; 409 after a hand edit since. */
    public JsonObject undo(boolean owner, boolean world) throws RpcException {
        if (!owner) throw new RpcException(403, "policy", "The house norms are changed only when the owner asks");
        try {
            if ((world ? this.world : server).undo(PATH) == null) throw RpcException.notFound("No earlier house norms saved");
            return done("undone", world, false);
        } catch (DocumentStore.Invalid e) {
            throw RpcException.badRequest("The saved house norms are not valid: " + e.getMessage());
        } catch (DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        } catch (IOException e) {
            throw new RpcException(500, "io", "Could not undo the house norms: " + e.getMessage());
        }
    }

    /** Saved earlier versions, oldest first. */
    public List<Path> saved(boolean world) throws IOException {
        return (world ? this.world : server).history(PATH);
    }

    private JsonObject done(String how, boolean world, boolean replaced) {
        String path = Setup.path(PATH, world);
        JsonObject out = new JsonObject();
        out.addProperty("id", path);
        out.addProperty("done", how);
        out.add("norms", digest());
        out.addProperty("kept", Setup.kept(PATH, world));
        String undo = "file {action: \"undo\", path: \"" + path + "\"} with the owner's ticket";
        if (replaced) {
            out.addProperty("replaced", "this world's own norms");
            undo += ", then the same for " + Setup.path(PATH, true) + " to bring this world's own back";
        }
        out.addProperty("undo", undo);
        return out;
    }
}
