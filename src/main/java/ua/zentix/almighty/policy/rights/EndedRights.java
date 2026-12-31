package ua.zentix.almighty.policy.rights;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.feed.GmMessages;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Grants;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Prompts;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.policy.Roles;
import ua.zentix.almighty.scope.ScopePaths;
import ua.zentix.almighty.stream.Streams;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

/**
 * What runs out says so: a given role, a right lifted for a role and a person's consent end by the clock, which nobody hears.
 * Each end is an event {@code right.ended} on {@code system} with the right as {@code rights} shows it, and a line to whom it
 * was for, at once or as they come back; the mind a consent was given to gets a note. An end while the server was off is said at
 * its start. One taken back is not told here: whoever did it knows. Server thread, once a second.
 */
public final class EndedRights {
    /** People to tell as they come back, at most: the event stays for whoever asks. */
    private static final int AWAY = 1000;
    private final GmServer gm;
    /** Ends up to here have been told. */
    private long until;
    private final Map<UUID, BiConsumer<ServerPlayer, String>> away = new LinkedHashMap<>();

    /** {@code since}: when the server was last up (0: never). */
    public EndedRights(GmServer gm, long since) {
        this.gm = gm;
        this.until = since > 0 ? since : System.currentTimeMillis();
    }

    public void tick() {
        long now = System.currentTimeMillis(), from = until;
        if (now <= from) return;
        until = now;
        HeldRights form = new HeldRights(gm);
        gm.roles().ended(from, now).forEach((id, g) -> {
            say("role", form.role(g, id), id);
            tell(id, (p, lang) -> p.sendSystemMessage(Prompts.line("almighty.right.ended.role", lang, g.role().id(), Nodes.role(p.getUUID()).id())));
        });
        for (Roles.KindGrant g : gm.roles().liftsEnded(from, now)) {
            say("lift", form.lift(g), null);
            for (ServerPlayer p : List.copyOf(Logins.players(gm.server()))) {
                Role role = Nodes.role(p.getUUID());
                if (role == Role.OWNER || !role.atLeast(g.role()) || gm.bots().of(p) != null) continue;
                p.sendSystemMessage(Prompts.line("almighty.right.ended.lift", GmMessages.language(p), HeldRights.bare(g)));
            }
        }
        for (Grants.Grant g : gm.grants().all().values()) {
            if (g.until() <= from || g.until() > now) continue;
            JsonObject right = form.consent(g);
            say("consent", right, g.grantorId());
            tell(g.grantorId(), (p, lang) -> p.sendSystemMessage(Prompts.line("almighty.right.ended.consent", lang, Grants.shortName(g.grantee()))));
            note(g, right);
        }
    }

    /** Someone came: what ended for them while they were away. */
    public void joined(ServerPlayer p) {
        var line = away.remove(p.getUUID());
        if (line != null) line.accept(p, GmMessages.language(p));
    }

    private void say(String form, JsonObject right, UUID person) {
        JsonObject e = right.deepCopy();
        e.remove("end");
        e.addProperty("form", form);
        if (person != null) {
            e.addProperty("uuid", person.toString());
            String name = Nodes.nameOf(person);
            if (name != null) e.addProperty("player", name);
        }
        gm.streams().append("system", Streams.Source.SERVER, GmServer.typed("right.ended", e));
    }

    private void tell(UUID person, BiConsumer<ServerPlayer, String> line) {
        ServerPlayer p = Logins.player(gm.server(), person);
        if (p != null) line.accept(p, GmMessages.language(p));
        // Of several that ended while they were away the last is told: the role they act with is in it.
        else if (away.size() < AWAY || away.containsKey(person)) away.put(person, line);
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
        // It carries on what they allowed, and wakes nobody with more than their rights.
        gm.minds().note(mind, Streams.Source.SERVER, note, List.of(new Gate.Actor(g.grantorId(), g.grantor())));
    }
}
