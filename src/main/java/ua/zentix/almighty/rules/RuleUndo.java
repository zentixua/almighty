package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.audit.Journal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Rules are lever state, undone by the action's inverse (ADR-5, E5.2): every rule a journal change added or removed is
 * listed in {@code changes/<id>.rules.json} as {@code {op: added|removed, id, name, spec, replaced?}} (the spec as saved,
 * creator and expiry included), and the change is kept though it wrote no block. {@code undo {change}} applies the
 * inverses newest first: a rule it added goes while it is still that rule (same spec; one replaced since is a conflict),
 * a rule it removed (or replaced) comes back with its own creator and expiry while its name is free. Rules that were never
 * persisted live only in memory, so a file-level undo of {@code rules.json} cannot cover them (spike Q8): that is why the
 * record is the action, not the file, and why {@code rules.json} saves leave no file pointer (its history stays).
 * An undo is itself a call with effects: the inverses record into its own change, so an undo can be undone.
 *
 * <p>Why our own: the journal records block, entity and player states; no vanilla or loader mechanism records an
 * Almighty rule. The files sit beside the journal's and go when it drops the change.
 */
public final class RuleUndo {
    private static final Logger LOG = LoggerFactory.getLogger(RuleUndo.class);

    private final Journal journal;
    private final Path dir;

    /** {@code dir}: the journal's folder. */
    public RuleUndo(Journal journal, Path dir) {
        this.journal = journal;
        this.dir = dir;
        try {
            prune();
        } catch (IOException e) {
            LOG.warn("Almighty rules: {}", e.toString());
        }
    }

    /** Lists one rule action in the running change (none running: nothing to undo it by, as before). */
    void record(String op, long id, String name, JsonObject spec, JsonObject replaced) {
        Journal.Change c = Journal.current();
        if (c == null) return;
        JsonObject e = new JsonObject();
        e.addProperty("op", op);
        e.addProperty("id", id);
        if (name != null) e.addProperty("name", name);
        e.add("spec", spec.deepCopy());
        if (replaced != null) e.add("replaced", replaced.deepCopy());
        try {
            synchronized (this) {
                Path list = dir.resolve(c.id + ".rules.json");
                JsonArray all = read(list);
                all.add(e);
                write(list, all.toString());
            }
            c.keep();
        } catch (IOException ex) {
            LOG.warn("Almighty rules: change {} cannot record its rule {}: {}", c.id, name == null ? "#" + id : name, ex.toString());
        }
    }

    /** Whether change {@code id} added or removed rules. */
    public boolean has(long id) {
        return Files.isRegularFile(dir.resolve(id + ".rules.json"));
    }

    /**
     * Applies the inverses of change {@code id} to {@code rules}, newest first (server thread): {@code {removed: [...],
     * restored: [...], conflicts: [...]}}, or null when it touched no rule.
     */
    public JsonObject revert(long id, Rules rules) throws IOException {
        Path list = dir.resolve(id + ".rules.json");
        if (!Files.isRegularFile(list)) return null;
        JsonArray all;
        synchronized (this) {
            all = read(list);
        }
        JsonArray removed = new JsonArray(), restored = new JsonArray(), conflicts = new JsonArray();
        for (int i = all.size() - 1; i >= 0; i--) {
            JsonObject e = all.get(i).getAsJsonObject();
            String name = e.has("name") ? e.get("name").getAsString() : null;
            String label = name != null ? name : "#" + e.get("id").getAsLong();
            JsonObject spec = e.getAsJsonObject("spec");
            if (e.get("op").getAsString().equals("added")) {
                switch (rules.takeBack(e.get("id").getAsLong(), name, spec)) {
                    case GONE -> { }
                    case CHANGED -> conflicts.add(label + " (replaced since: kept)");
                    case DONE -> removed.add(label);
                }
                if (e.has("replaced")) {
                    String why = rules.putBack(e.getAsJsonObject("replaced"));
                    if (why == null) restored.add(label);
                    else conflicts.add(label + " (the rule it replaced: " + why + ")");
                }
            } else {
                String why = rules.putBack(spec);
                if (why == null) restored.add(label);
                else conflicts.add(label + " (" + why + ")");
            }
        }
        JsonObject out = new JsonObject();
        out.add("removed", removed);
        out.add("restored", restored);
        out.add("conflicts", conflicts);
        return out;
    }

    /** Lists of changes the journal no longer has go. */
    private void prune() throws IOException {
        if (!Files.isDirectory(dir)) return;
        try (DirectoryStream<Path> s = Files.newDirectoryStream(dir, "*.rules.json")) {
            for (Path f : s) {
                String n = f.getFileName().toString();
                try {
                    if (journal.describe(Long.parseLong(n.substring(0, n.indexOf('.')))) == null) Files.deleteIfExists(f);
                } catch (NumberFormatException ignored) {
                    // Not ours.
                }
            }
        }
    }

    private static JsonArray read(Path f) throws IOException {
        if (!Files.isRegularFile(f)) return new JsonArray();
        try {
            return JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonArray();
        } catch (RuntimeException e) {
            throw new IOException(f.getFileName() + ": " + e.getMessage());
        }
    }

    private static void write(Path f, String text) throws IOException {
        Files.createDirectories(f.toAbsolutePath().getParent());
        Path tmp = Files.createTempFile(f.toAbsolutePath().getParent(), f.getFileName().toString(), ".tmp");
        try {
            Files.writeString(tmp, text, StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
