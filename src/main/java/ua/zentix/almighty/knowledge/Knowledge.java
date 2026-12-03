package ua.zentix.almighty.knowledge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * The {@code notes} method: what the agent can learn about this server. One method, by parameters:
 * <ul>
 * <li>{@code {}}: index of all notes (id, source, one-line description);</li>
 * <li>{@code {id}}: one whole note;</li>
 * <li>{@code {query?, kind?, offset?, limit?}}: notes matching every word of the query, and catalog entries of this
 * server (mods, registries, tags, recipes, commands, events, config) matching it, paged;</li>
 * <li>{@code {id: "world:<name>", text}}: write a world note; empty text removes it.</li>
 * </ul>
 */
public final class Knowledge {
    private static volatile Catalog catalog;

    private Knowledge() {}

    private static Catalog catalog(MinecraftServer server) {
        Catalog c = catalog;
        if (c == null || c.server() != server) catalog = c = new Catalog(server);
        return c;
    }

    /** The owner's server-wide notes. */
    public static Path serverNotes() {
        return ua.zentix.almighty.platform.Platform.get().configDir().resolve("almighty").resolve("notes");
    }

    /** World notes: they follow the world into backups and restores. */
    public static Path worldNotes(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("notes");
    }

    /** Notes from server data: call on the server thread (the resource manager changes on {@code /reload}). */
    static List<Notes.Note> fromData(MinecraftServer server) {
        return Notes.fromData(server.getResourceManager());
    }

    public static CompletableFuture<JsonElement> notes(GmServer gm, Args a, Notes.Author author) throws RpcException {
        MinecraftServer server = gm.server();
        String id = a.string("id", null);
        if (a.has("text")) {
            if (id == null) throw RpcException.badRequest("text: give the note id, world:<name>");
            for (String other : List.of("query", "kind", "offset", "limit")) {
                if (a.has(other)) throw RpcException.badRequest(other + ": not with text");
            }
            String text = a.string("text");
            // The house norms: the owner's words, written only by an owner origin (the same rule as confirmed notes), or
            // a request whose rights hold almighty.file.norms (E4.5: the owner lowered that row).
            if (Norms.ID.equals(id)) {
                JsonObject done = gm.norms().write(text, author.confirmed() || gm.files().may(a, ua.zentix.almighty.policy.Node.FILE_NORMS));
                // Norms choose no rights: setup stays open until the profile is chosen (G45).
                String setup = gm.profiles().setupAfterNorms();
                if (setup != null) done.addProperty("setup", setup);
                return CompletableFuture.completedFuture(done);
            }
            Path dir = worldNotes(server);
            // A small file write, done on the bridge thread: the server thread never waits for the disk here.
            synchronized (Knowledge.class) {
                return CompletableFuture.completedFuture(Notes.write(dir, id, text, author));
            }
        }
        String query = a.string("query", null);
        String kind = a.string("kind", null);
        int limit = a.integer("limit", 50, 1, 200);
        int offset = a.integer("offset", 0, 0, Integer.MAX_VALUE);
        if (id != null && (query != null || kind != null || a.has("offset") || a.has("limit"))) {
            throw RpcException.badRequest("id reads one note: query, kind, offset and limit do not go with it");
        }
        if (kind != null && !Catalog.KINDS.contains(kind)) {
            throw RpcException.badRequest("kind: one of " + String.join(", ", Catalog.KINDS));
        }
        Path worldDir = worldNotes(server);
        if (query == null && kind == null) {
            // Data notes on the server thread; files from disk off it.
            return gm.onMain(() -> fromData(server)).thenApplyAsync(data -> {
                List<Notes.Note> all = withNorms(Notes.all(data, serverNotes(), worldDir), gm.norms(), role(gm, a));
                try {
                    // The base alone, by id only (the runner's system prompt; ADR-9).
                    if (Base.BASE_ID.equals(id)) return Base.baseNote().full();
                    if (id != null) return Notes.get(all, id);
                } catch (RpcException e) {
                    throw new CompletionException(e);
                }
                JsonObject index = Notes.index(all);
                JsonArray kinds = new JsonArray();
                Catalog.KINDS.forEach(kinds::add);
                index.add("catalog", kinds);
                return index;
            });
        }
        Catalog c = catalog(server);
        boolean withNotes = query != null && kind == null && offset == 0;
        // Snapshot on the server thread what a reload replaces; search off it.
        return gm.onMain(() -> {
            c.refresh();
            return withNotes ? fromData(server) : List.<Notes.Note>of();
        }).thenApplyAsync(data -> {
            try {
                JsonObject out = c.search(kind, query, offset, limit);
                if (withNotes) out.add("notes", Notes.search(withNorms(Notes.all(data, serverNotes(), worldDir), gm.norms(), role(gm, a)), query, limit));
                return out;
            } catch (RpcException e) {
                throw new CompletionException(e);
            }
        });
    }

    /**
     * The notes in ADR-9's order: the base first ({@link Base#NOTE_ID}, from the jar: a datapack or mod note with that id
     * is dropped, so nothing shadows it), with the asking agent's role after the base in the same note ({@link GmRoles},
     * E7.2), then the world's house norms as {@code server:norms}, then the rest.
     */
    static List<Notes.Note> withNorms(List<Notes.Note> notes, Norms norms, String role) {
        List<Notes.Note> out = new java.util.ArrayList<>();
        out.add(Base.note(role));
        Notes.Note n = Norms.note(norms.text());
        if (n != null) out.add(n);
        for (Notes.Note o : notes) {
            if (!o.id().equals(Norms.ID) && !o.id().equals(Base.NOTE_ID) && !o.id().equals(Base.BASE_ID) && !o.id().equals(GmRoles.NOTE_ID)) out.add(o);
        }
        // Last: a reference the owner's request leads to, not to push the working notes out of the instructions' cap.
        out.add(GmRoles.templatesNote());
        return out;
    }

    /** The asking agent's role (E7.2); the default agent's for an in-process caller. */
    static String role(GmServer gm, Args a) {
        String agent = a.caller().agent() != null ? a.caller().name() : "gm";
        return GmRoles.text(gm.files() == null ? null : gm.files().dir(), agent);
    }
}
