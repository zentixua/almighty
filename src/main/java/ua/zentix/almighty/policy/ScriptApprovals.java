package ua.zentix.almighty.policy;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.DocumentStore;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * Owner-approved scripts (plan 4.12): {@code scripts/<name>.groovy} runs by name only while its SHA-256 matches the one the
 * owner pinned with {@code /almighty script approve <name>}. Any edit of the file (by the owner, or anyone with file
 * access) needs a new approval. The pins are a document with history (E4.2): what an approval or a revoke replaced can be
 * walked back ({@code file {action: "undo"}}, the owner's).
 */
public final class ScriptApprovals {
    /** The pins, a script's name to its hash, under {@code config/almighty}. */
    static final String FILE = "scripts/approved.json";
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,40}");

    private final DocumentStore store;

    ScriptApprovals(DocumentStore config) {
        this.store = config.declare(FILE, false);
    }

    /** The text of the script {@code name}, approved as it is now; refused otherwise. */
    public String code(String name) throws RpcException {
        try {
            String code = text(name), pinned = pinned(name);
            if (code.isEmpty()) throw RpcException.notFound("No script " + name + " in config/almighty/scripts");
            if (pinned == null) throw new RpcException(403, "policy", "Script " + name + " is not approved: the owner runs /almighty script approve " + name);
            if (!pinned.equals(DocumentStore.sha(code))) throw new RpcException(403, "policy", "Script " + name + " changed since the owner approved it: /almighty script approve " + name + " again");
            return code;
        } catch (IOException e) {
            throw new RpcException(500, "io", e.getMessage());
        }
    }

    /** {@code /almighty script approve|revoke <name>}: pins or drops the file's hash. Returns null, or why not. */
    public synchronized String approve(String name, boolean approve) {
        try {
            JsonObject all = pins();
            if (approve) {
                String code = text(name);
                if (code.isEmpty()) return "No script " + name + " in config/almighty/scripts";
                all.addProperty(name, DocumentStore.sha(code));
            } else if (all.remove(name) == null) {
                return "Script " + name + " was not approved";
            }
            store.write(FILE, new GsonBuilder().setPrettyPrinting().create().toJson(all));
            return null;
        } catch (IOException | RpcException | DocumentStore.Invalid | DocumentStore.Conflict e) {
            return e.getMessage();
        }
    }

    /** Approved names, and whether each file still is the one approved. */
    public JsonObject list() throws IOException {
        JsonObject out = new JsonObject();
        for (var e : pins().entrySet()) {
            boolean same = e.getValue().getAsString().equals(DocumentStore.sha(store.read("scripts/" + e.getKey() + ".groovy")));
            out.addProperty(e.getKey(), same ? "approved" : "changed or missing: approve again");
        }
        return out;
    }

    private String text(String name) throws IOException, RpcException {
        if (!NAME.matcher(name).matches()) throw RpcException.badRequest("script: a name of lowercase letters, digits, - and _");
        return store.read("scripts/" + name + ".groovy");
    }

    private String pinned(String name) throws IOException {
        JsonObject all = pins();
        return all.has(name) ? all.get(name).getAsString() : null;
    }

    private JsonObject pins() throws IOException {
        String text = store.read(FILE);
        if (text.isEmpty()) return new JsonObject();
        try {
            return JsonParser.parseString(text).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException(FILE + " is not readable: " + e.getMessage());
        }
    }
}
