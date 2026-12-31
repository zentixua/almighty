package ua.zentix.almighty.policy.rights;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.documents.FileTree;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.policy.Grants;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Prompts;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.Roles;
import ua.zentix.almighty.scope.ScopePaths;
import ua.zentix.almighty.stream.Streams;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * What runs out says so: a given role, a right lifted for a role and a person's consent end by the clock, which nobody hears.
 * Each end is an event {@code end} on the stream of its own path ({@code file/rights/roles/<player>}, …) with the right as {@code
 * rights} shows it, so it is heard by those who may read it: a role by its player and the owner, a consent by its two sides and the
 * owner, a lift by all. Whom it was for reads a line, of a role or a consent also as they come back (kept in memory only); the mind a
 * consent was given to gets a note. An end while the server was off is said at its start. One taken back is not told here: whoever did
 * it knows. Server thread, once a second.
 */
public final class EndedRights {
    /** People to tell as they come back, at most: the event stays for whoever asks. */
    private static final int AWAY = 1000;
    private final GmServer gm;
    /** Ends up to here have been told. */
    private long until;
    /** Lines kept for one of them, at most: the newest. */
    private static final int LINES = 8;
    private final Map<UUID, Deque<BiConsumer<ServerPlayer, String>>> away = new LinkedHashMap<>();

    /** {@code since}: when the server was last up (0: never). */
    public EndedRights(GmServer gm, long since) {
        this.gm = gm;
        this.until = since > 0 ? since : System.currentTimeMillis();
    }

    public void tick() {
        tick(System.currentTimeMillis());
    }

    /** {@code now}: a test's own time. */
    public void tick(long now) {
        long from = until;
        if (now <= from) return;
        until = now;
        HeldRights form = new HeldRights(gm);
        gm.roles().ended(from, now).forEach((id, g) -> {
            say(form.role(g, id), FileTree.heardBy(Nodes.nameOf(id) != null ? Nodes.nameOf(id) : g.name(), id));
            tell(id, (p, lang) -> p.sendSystemMessage(Prompts.line("almighty.right.ended.role", lang, g.role().id(), Nodes.role(p.getUUID()).id())));
        });
        for (Roles.KindGrant g : gm.roles().liftsEnded(from, now)) {
            say(form.lift(g), null);
            String key = g.node().startsWith(Roles.EFFECT) ? HeldRights.bare(g) : Node.KIND + g.node();
            for (ServerPlayer p : List.copyOf(Logins.players(gm.server()))) {
                Role role = Nodes.role(p.getUUID());
                if (role == Role.OWNER || !role.atLeast(g.role()) || gm.bots().of(p) != null || form.holds(p.getUUID(), role, key)) continue;
                p.sendSystemMessage(Prompts.line("almighty.right.ended.lift", GmMessages.language(p), HeldRights.bare(g)));
            }
        }
        for (Grants.Grant g : gm.grants().all().values()) {
            if (g.until() <= from || g.until() > now) continue;
            JsonObject right = form.consent(g);
            say(right, gm.fileTree().readers(g.path()));
            tell(g.grantorId(), (p, lang) -> p.sendSystemMessage(Prompts.line("almighty.right.ended.consent", lang, Grants.shortName(g.grantee()))));
            note(g, right);
        }
    }

    /** Someone came: what ended for them while they were away. */
    public void joined(ServerPlayer p) {
        var lines = away.remove(p.getUUID());
        if (lines != null) lines.forEach(line -> line.accept(p, GmMessages.language(p)));
    }

    /** {@code readers}: the metadata of who may hear of it; null: every game master's. */
    private void say(JsonObject right, JsonObject readers) {
        JsonObject e = new JsonObject();
        String path = right.get("end").getAsString();
        e.addProperty("path", path);
        e.add("right", right);
        if (readers != null) e.add("meta", readers);
        // Lowercase, as a mind's drop has it.
        gm.streams().append("file/" + path.toLowerCase(Locale.ROOT), Streams.Source.SERVER, GmServer.typed("end", e));
    }

    private void tell(UUID person, BiConsumer<ServerPlayer, String> line) {
        ServerPlayer p = Logins.player(gm.server(), person);
        if (p != null) {
            line.accept(p, GmMessages.language(p));
            return;
        }
        if (away.size() >= AWAY && !away.containsKey(person)) return;
        Deque<BiConsumer<ServerPlayer, String>> lines = away.computeIfAbsent(person, k -> new ArrayDeque<>());
        lines.addLast(line);
        if (lines.size() > LINES) lines.removeFirst();
    }

    /** The mind that acted by this consent learns that it is over: what it does to the person next is refused. */
    private void note(Grants.Grant g, JsonObject right) {
        String root = ScopePaths.root(g.grantee());
        String mind = root.startsWith("mind:") ? root.substring("mind:".length()) : null;
        if (mind == null || !gm.minds().isLive(mind) || !g.sameMind(gm.minds()::openedAt)) return;
        JsonObject note = new JsonObject();
        note.addProperty("type", "note");
        note.addProperty("origin", "note");
        note.add("text", new JsonPrimitive("What " + g.grantor() + " allowed you has run out: " + String.join(", ", g.kinds().stream().sorted().toList())
                + ". Ask them again if the game goes on."));
        note.add("right", right);
        // The server's own words, nobody's: with the person as its author the mind could go on acting as them.
        gm.minds().note(mind, Streams.Source.SERVER, note, List.of());
    }
}
