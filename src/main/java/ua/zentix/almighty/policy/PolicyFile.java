package ua.zentix.almighty.policy;

import ua.zentix.almighty.documents.DocumentStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Small, exact edits to {@code policy.toml} that keep the owner's comments and layout: the new text must parse
 * before it replaces the file, so an edit never leaves a broken policy. Every write goes through the config root's
 * {@link DocumentStore} (E4.1): atomic, the old text kept in {@code policy.history/}, the live policy reloaded.
 *
 * <p>Own code beside NightConfig (#591): NightConfig reads and writes TOML as a config tree, and writing the tree back
 * loses the owner's layout (blank lines, comments inside arrays and after values, quoting, number forms); the owner's
 * file is theirs to read. So the {@code owners} array is
 * replaced as text, and the result is read with the real parser ({@code Policy.parse}) before it is written.
 */
public final class PolicyFile {
    private static final Pattern OWNERS = Pattern.compile("(?ms)^owners\\s*=\\s*\\[.*?\\]");

    private PolicyFile() {}

    /** One writer of policy.toml at a time: the bridge's file method, owner commands, undo. */
    public static final Object LOCK = new Object();

    /** Replace the owners list; returns null, or why nothing changed. */
    public static String owners(Path file, Set<UUID> owners) throws IOException {
        synchronized (LOCK) {
            return ownersLocked(file, owners);
        }
    }

    private static String ownersLocked(Path file, Set<UUID> owners) throws IOException {
        String old = Files.isRegularFile(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        // As the file route (ConfigFiles): the last owner is never removed, or nobody could run the server's policy.
        if (owners.isEmpty()) {
            try {
                if (!Policy.parse(old).owners().isEmpty()) return "This would remove the last owner: refused (add another owner first)";
            } catch (Policy.Invalid ignored) {
                // An unreadable file: the write below validates the new text.
            }
        }
        String list = "owners = [" + owners.stream().map(u -> "\"" + u + "\"").collect(Collectors.joining(", ")) + "]";
        Matcher m = OWNERS.matcher(old);
        String text = m.find() ? old.substring(0, m.start()) + list + old.substring(m.end()) : list + "\n" + old;
        return write(file, text);
    }

    /** The store of policy.toml's root, with the policy declared (its validator; {@link Policies} adds the reload). */
    public static DocumentStore store(Path file) {
        DocumentStore st = DocumentStore.at(file.toAbsolutePath().getParent());
        if (!st.has(name(file))) st.register(name(file), PolicyFile::invalid, null, false);
        return st;
    }

    /** Declares policy.toml in its store with the live policy's reload (the server's {@link Policies}). */
    static void declare(Path file, java.util.function.Supplier<String> reload) {
        DocumentStore.at(file.toAbsolutePath().getParent()).register(name(file), PolicyFile::invalid, reload, false);
    }

    static String name(Path file) {
        return file.getFileName().toString();
    }

    private static String invalid(String text) {
        try {
            Policy.parse(text);
            return null;
        } catch (Policy.Invalid e) {
            return e.getMessage();
        }
    }

    /** Validate and write {@code text} as the new policy; returns null, or the parse error (file untouched). */
    public static String write(Path file, String text) throws IOException {
        try {
            write(file, text, null);
            return null;
        } catch (DocumentStore.Invalid | DocumentStore.Conflict e) {
            return e.getMessage();
        }
    }

    /** As {@link #write(Path, String)}; {@code undoOf}: the history entry this write restores (the store's undo). */
    static DocumentStore.Result write(Path file, String text, String undoOf) throws IOException, DocumentStore.Invalid, DocumentStore.Conflict {
        synchronized (LOCK) {
            return store(file).write(name(file), text, null, undoOf);
        }
    }
}
