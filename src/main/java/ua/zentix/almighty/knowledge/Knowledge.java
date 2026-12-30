package ua.zentix.almighty.knowledge;

import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.FileTree;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * What the agent can learn about this server, served as read-only files of {@code file} (WP5): the mod's manual under
 * {@code notes/<namespace>/} (the base first, then the notes mods and datapacks ship, then the role templates) and the
 * live catalog under {@code catalog/<kind>}.
 */
public final class Knowledge {
    private static volatile Catalog catalog;

    private Knowledge() {}

    private static Catalog catalog(MinecraftServer server) {
        Catalog c = catalog;
        if (c == null || c.server() != server) catalog = c = new Catalog(server);
        return c;
    }

    /** The notes read from one resource manager: a {@code /reload} makes a new manager, so they are read again then; {@code manual}: with the rest, as rendered for {@code role}. */
    private record Read(Object resources, List<Notes.Note> notes, String role, List<FileTree.Manual> manual) {}

    private static volatile Read read;

    /**
     * The manual now, for any thread. The packs' notes are scanned on the server thread, once per resource manager (the
     * packs change only on {@code /reload}, which replaces it): only the first call after a reload waits for a tick.
     */
    public static List<FileTree.Manual> manual(GmServer gm) {
        String role = GmRoles.text(gm.files().dir(), "gm");
        Read r = read;
        if (r == null || r.resources() != gm.server().getResourceManager()) {
            r = gm.onMain(() -> {
                var resources = gm.server().getResourceManager();
                return new Read(resources, Notes.fromData(resources), null, List.of());
            }).join();
        }
        // Rendered once for a role: every call under notes/ asks, if only whether its path is a note's.
        if (!role.equals(r.role())) read = r = new Read(r.resources(), r.notes(), role, manual(r.notes(), role));
        return r.manual();
    }

    /** A note's path in the file tree: {@code <ns>:<name>} is {@code notes/<ns>/<name>.md}. */
    public static String path(String id) {
        int colon = id.indexOf(':');
        return "notes/" + id.substring(0, colon) + "/" + id.substring(colon + 1) + ".md";
    }

    /**
     * The manual as read-only files, in ADR-9's order: the base first ({@link Base#NOTE_ID}, from the jar: a datapack or
     * mod note with that id is dropped, so nothing shadows it) with {@code role} after it in the same note, the base
     * alone ({@link Base#BASE_ID}), the notes from data, then the role templates ({@link GmRoles}).
     */
    public static List<FileTree.Manual> manual(List<Notes.Note> data, String role) {
        List<FileTree.Manual> out = new ArrayList<>();
        for (Notes.Note n : ordered(data, role)) out.add(new FileTree.Manual(path(n.id()), text(n)));
        return List.copyOf(out);
    }

    static List<Notes.Note> ordered(List<Notes.Note> data, String role) {
        List<Notes.Note> out = new ArrayList<>();
        out.add(Base.note(role));
        out.add(Base.baseNote());
        for (Notes.Note o : data) {
            if (!o.id().equals(Base.NOTE_ID) && !o.id().equals(Base.BASE_ID) && !o.id().equals(GmRoles.NOTE_ID)) out.add(o);
        }
        // Last: a reference the owner's request leads to, not to push the working notes out of the instructions' cap.
        out.add(GmRoles.templatesNote());
        return out;
    }

    private static String text(Notes.Note n) {
        if (n.doc() == null) return "(this note could not be read: " + n.error() + ")";
        return n.doc().render();
    }

    /** The live catalog as {@code catalog/<kind>}: refreshed on the server thread, searched off it. */
    public static FileTree.Catalog catalog(GmServer gm) {
        return new FileTree.Catalog() {
            @Override
            public List<String> kinds() {
                return Catalog.KINDS;
            }

            @Override
            public CompletableFuture<JsonObject> search(String kind, String query, int offset, int limit) {
                Catalog c = catalog(gm.server());
                // Only the first search after a reload has something to take on the server thread.
                CompletableFuture<Catalog> ready = c.fresh() ? CompletableFuture.completedFuture(c) : gm.onMain(() -> {
                    c.refresh();
                    return c;
                });
                return ready.thenApplyAsync(cat -> {
                    try {
                        return cat.search(kind, query, offset, limit);
                    } catch (RpcException e) {
                        throw new CompletionException(e);
                    }
                });
            }
        };
    }
}
